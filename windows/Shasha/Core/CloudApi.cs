using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.Json;
using System.Text.Json.Nodes;

namespace Shasha.Core;

/// <summary>Where Shasha accounts live. The key is the public one: it only reaches what each person's own sign-in allows.</summary>
public static class CloudConfig
{
#if DEBUG
    // Testing against a server on this PC.
    public static readonly string Url = Environment.GetEnvironmentVariable("SHASHA_CLOUD_URL") ?? ProjectUrl;
    public static readonly string Key = Environment.GetEnvironmentVariable("SHASHA_CLOUD_KEY") ?? ProjectKey;
#else
    public static readonly string Url = ProjectUrl;
    public static readonly string Key = ProjectKey;
#endif
    const string ProjectUrl = "https://lrxiwqbwarfczjcimjto.supabase.co";
    const string ProjectKey = "sb_publishable_E7o7KCRyghQI_yY9cgoquA_m5pbLs9e";
}

/// <summary>The signed-in Shasha account.</summary>
public sealed class CloudLogin
{
    public string UserId { get; set; } = "";
    public string Email { get; set; } = "";
    public string AccessToken { get; set; } = "";
    public string RefreshToken { get; set; } = "";
    /// <summary>Unix ms.</summary>
    public long ExpiresAt { get; set; }
}

/// <summary>
/// A device signed in to the account. One with an older Shasha has no name.
/// <paramref name="Kind"/>: "tv", "phone", "tablet", "computer" or "android".
/// </summary>
public sealed record CloudDevice(string Id, string? Name, string Kind, string? Version, long SeenAt, bool IsThis);

public sealed class CloudException : Exception
{
    /// <summary>The server's error code, e.g. "invalid_credentials".</summary>
    public string Code { get; }
    public int Status { get; }
    public CloudException(string code, int status, string? message = null) : base(message ?? code) { Code = code; Status = status; }
}

/// <summary>Talks to the account server (Supabase): sign-in and the synced rows.</summary>
public sealed class CloudApi : ISyncServer
{
    static readonly HttpClient Client = new(new SocketsHttpHandler
    {
        ConnectTimeout = TimeSpan.FromSeconds(15),
        PooledConnectionLifetime = TimeSpan.FromMinutes(5),
    }) { Timeout = TimeSpan.FromSeconds(40) };

    readonly string _url, _key;
    readonly SemaphoreSlim _refreshing = new(1, 1);

    /// <summary>Names this run of the app, so it can tell its own changes from another device's.</summary>
    public string Device { get; } = Guid.NewGuid().ToString("N");

    /// <summary>Who's signed in. <see cref="LoginChanged"/> tells when it must be saved again.</summary>
    public CloudLogin? Login { get; set; }
    public event Action? LoginChanged;

    /// <summary>How far this device's clock is from the server's (ms), so "newest wins" is fair.</summary>
    public long ClockOffset { get; private set; }
    public long Now => DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + ClockOffset;

    public CloudApi(string url, string key)
    {
        _url = url.TrimEnd('/');
        _key = key;
    }

    async Task<JsonNode?> Send(HttpMethod method, string path, JsonNode? body = null, string? token = null, string? prefer = null)
    {
        using var request = new HttpRequestMessage(method, _url + path);
        request.Headers.Add("apikey", _key);
        request.Headers.Add("x-shasha-device", Device);
        if (token != null) request.Headers.Authorization = new AuthenticationHeaderValue("Bearer", token);
        if (prefer != null) request.Headers.Add("Prefer", prefer);
        if (body != null) request.Content = new StringContent(body.ToJsonString(), Encoding.UTF8, "application/json");
        using var response = await Client.SendAsync(request);
        if (response.Headers.Date is { } date) ClockOffset = OffsetFrom(date);
        var text = await response.Content.ReadAsStringAsync();
        JsonNode? json = null;
        try { if (text.Length > 0) json = JsonNode.Parse(text); } catch (JsonException) { }
        if (response.IsSuccessStatusCode) return json;
        var o = json as JsonObject;
        var code = o?.Text("error_code") ?? o?.Text("code") ?? o?.Text("error") ?? "";
        throw new CloudException(code, (int)response.StatusCode, o?.Text("msg") ?? o?.Text("message") ?? o?.Text("error_description"));
    }

    /// <summary>The Date header has whole seconds, so small differences mean nothing.</summary>
    static long OffsetFrom(DateTimeOffset date)
    {
        var offset = date.ToUnixTimeMilliseconds() - DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
        return Math.Abs(offset) < 3000 ? 0 : offset;
    }

    CloudLogin? LoginFrom(JsonNode? json, string email)
    {
        if (json is not JsonObject o || o.Text("access_token") is not { } access || o.Text("refresh_token") is not { } refresh) return null;
        var user = o["user"] as JsonObject;
        return new CloudLogin
        {
            AccessToken = access,
            RefreshToken = refresh,
            ExpiresAt = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds() + (long)((o.Number("expires_in") ?? 3600) * 1000),
            UserId = user?.Text("id") ?? Login?.UserId ?? "",
            Email = user?.Text("email") ?? email,
        };
    }

    static JsonObject Credentials(string email, string password) => new() { ["email"] = email, ["password"] = password };

    /// <summary>Creates an account. Null means the address has to be confirmed by email first.</summary>
    public async Task<CloudLogin?> SignUp(string email, string password) =>
        LoginFrom(await Send(HttpMethod.Post, "/auth/v1/signup", Credentials(email, password)), email);

    public async Task<CloudLogin> SignIn(string email, string password) =>
        LoginFrom(await Send(HttpMethod.Post, "/auth/v1/token?grant_type=password", Credentials(email, password)), email)
        ?? throw new CloudException("unexpected", 200);

    /// <summary>Emails a code for choosing a new password.</summary>
    public Task SendResetCode(string email) => Send(HttpMethod.Post, "/auth/v1/recover", new JsonObject { ["email"] = email });

    /// <summary>Signs in with the emailed code and sets the new password.</summary>
    public async Task<CloudLogin> ResetPassword(string email, string code, string password)
    {
        var login = LoginFrom(await Send(HttpMethod.Post, "/auth/v1/verify",
            new JsonObject { ["type"] = "recovery", ["email"] = email, ["token"] = code }), email) ?? throw new CloudException("unexpected", 200);
        try { await Send(HttpMethod.Put, "/auth/v1/user", new JsonObject { ["password"] = password }, login.AccessToken); }
        catch (CloudException e) when (e.Code == "same_password") { }
        return login;
    }

    /// <summary>
    /// Checks the current password and sets a new one. The server then ends every other sign-in, this computer's
    /// old one too: it goes on with the one returned.
    /// </summary>
    public async Task<CloudLogin> ChangePassword(string email, string current, string password)
    {
        CloudLogin login;
        try { login = await SignIn(email, current); }
        catch (CloudException e) when (e.Code is "invalid_credentials" or "invalid_grant") { throw new CloudException("wrong_current", e.Status, e.Message); }
        try
        {
            await Send(HttpMethod.Put, "/auth/v1/user", new JsonObject { ["password"] = password, ["current_password"] = current }, login.AccessToken);
        }
        catch
        {
            try { await Send(HttpMethod.Post, "/auth/v1/logout?scope=local", null, login.AccessToken); } catch { }
            throw;
        }
        return login;
    }

    public async Task SignOut()
    {
        if (Login is { } login) await Send(HttpMethod.Post, "/auth/v1/logout?scope=local", null, login.AccessToken);
    }

    /// <summary>Deletes the account and everything in it.</summary>
    public Task DeleteAccount() => Authorized(t => Send(HttpMethod.Post, "/rest/v1/rpc/delete_my_account", new JsonObject(), t));

    /// <summary>Puts this device's name on its sign-in. False when it was signed out from another device.</summary>
    public async Task<bool> NoteDevice(string name, string kind, string version) => await Authorized(t => Send(HttpMethod.Post,
        "/rest/v1/rpc/note_device", new JsonObject { ["p_name"] = name, ["p_kind"] = kind, ["p_version"] = version }, t)) is not JsonValue v
        || !v.TryGetValue(out bool known) || known;

    /// <summary>Everywhere the account is signed in, this device first.</summary>
    public async Task<List<CloudDevice>> Devices() =>
        (await Authorized(t => Send(HttpMethod.Post, "/rest/v1/rpc/my_devices", new JsonObject(), t)) as JsonArray)?.OfType<JsonObject>()
        .Select(o => new CloudDevice(o.Text("id") ?? "", o.Text("name"), o.Text("kind") ?? "", o.Text("version"),
            o.Text("seen_at") is { } at ? CloudTime.Parse(at) : 0, o.Flag("this_one") ?? false)).ToList() ?? new();

    /// <summary>Signs out one of the account's other devices, or all of them (null).</summary>
    public Task SignOutDevice(string? id) =>
        Authorized(t => Send(HttpMethod.Post, "/rest/v1/rpc/sign_out_device", new JsonObject { ["p_id"] = id }, t));

    /// <summary>Whether <paramref name="login"/> ended because it was signed out from another device.</summary>
    public async Task<bool> SignedOutElsewhere(CloudLogin login)
    {
        string? session;
        try
        {
            var part = login.AccessToken.Split('.')[1].Replace('-', '+').Replace('_', '/');
            part += new string('=', (4 - part.Length % 4) % 4);
            session = (JsonNode.Parse(Convert.FromBase64String(part)) as JsonObject)?.Text("session_id");
        }
        catch (Exception e) when (e is FormatException or IndexOutOfRangeException or JsonException) { return false; }
        if (session == null) return false;
        return await Send(HttpMethod.Post, "/rest/v1/rpc/device_signed_out", new JsonObject { ["p_session"] = session }) is JsonValue v
            && v.TryGetValue(out bool yes) && yes;
    }

    /// <summary>Runs a request with a valid sign-in, renewing it when it ran out.</summary>
    async Task<T> Authorized<T>(Func<string, Task<T>> request)
    {
        var token = await Token(null);
        try { return await request(token); }
        catch (CloudException e) when (e.Status == 401) { return await request(await Token(refused: token)); }
    }

    /// <summary>A sign-in token that's still good, for the live connection.</summary>
    public Task<string> AccessToken() => Token(null);

    async Task<string> Token(string? refused)
    {
        await _refreshing.WaitAsync();
        try
        {
            var login = Login ?? throw new CloudException("signed_out", 401);
            // (Another request may have renewed a refused one while this one waited.)
            if (login.AccessToken != refused && login.ExpiresAt - 60_000 > DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()) return login.AccessToken;
            CloudLogin fresh;
            try
            {
                fresh = LoginFrom(await Send(HttpMethod.Post, "/auth/v1/token?grant_type=refresh_token",
                    new JsonObject { ["refresh_token"] = login.RefreshToken }), login.Email) ?? throw new CloudException("unexpected", 200);
            }
            catch (CloudException e) when (e.Status is 400 or 401 or 403)
            {
                // The sign-in itself ended: password changed, account deleted, signed out elsewhere.
                throw new CloudException("session_ended", e.Status, e.Message);
            }
            if (Login == login)
            {
                Login = fresh;
                LoginChanged?.Invoke();
            }
            return fresh.AccessToken;
        }
        finally { _refreshing.Release(); }
    }

    static List<CloudRow> Rows(JsonNode? json) => (json as JsonArray)?.OfType<JsonObject>().Select(o => new CloudRow(
        o.Text("id") ?? "", o["data"] as JsonObject, o.Flag("deleted") ?? false,
        o.Text("changed_at") is { } at ? CloudTime.Parse(at) : 0, o.Text("server_at") ?? "")).ToList() ?? new();

    public Task<List<CloudRow>> Pull(string? since, int limit)
    {
        var query = $"/rest/v1/sync_items?select=id,data,deleted,changed_at,server_at&order=server_at.asc,id.asc&limit={limit}";
        if (since != null) query += "&server_at=gte." + Uri.EscapeDataString(since);
        return Authorized(async t => Rows(await Send(HttpMethod.Get, query, null, t)));
    }

    public Task<List<CloudRow>> Push(IReadOnlyList<CloudChange> changes)
    {
        var body = new JsonArray(changes.Select(c => (JsonNode)new JsonObject
        {
            ["id"] = c.Id,
            ["data"] = c.Data?.DeepClone(),
            ["deleted"] = c.Deleted,
            ["changed_at"] = CloudTime.Format(c.ChangedAt),
        }).ToArray());
        return Authorized(async t => Rows(await Send(HttpMethod.Post,
            "/rest/v1/sync_items?on_conflict=user_id,id&select=id,changed_at,server_at", body, t, "resolution=merge-duplicates,return=representation")));
    }
}
