using System.Net.Http;
using System.Windows.Threading;
using static Shasha.Core.Loc;

namespace Shasha.Core;

/// <summary>What's kept on disk about the Shasha account.</summary>
public sealed class CloudData
{
    public CloudLogin Login { get; set; } = new();
    public SyncState Sync { get; set; } = new();
    public long LastSync { get; set; }
    /// <summary>The server ended the sign-in; changes keep being noted until the person signs in again.</summary>
    public bool Ended { get; set; }
}

public enum CloudStatus { SignedOut, Ok, Syncing, Offline, Ended }

/// <summary>
/// The optional Shasha account: playlists, favourites, watch history, searches and settings on every device.
/// Used from the UI thread only. The app works the same without one.
/// </summary>
public static class Cloud
{
    static readonly TimeSpan Every = TimeSpan.FromSeconds(60);
    static readonly TimeSpan AfterChange = TimeSpan.FromSeconds(4);
    /// <summary>Watching saves its place every few seconds: send it at most this often.</summary>
    static readonly TimeSpan Between = TimeSpan.FromSeconds(30);

    static CloudApi? _api;
    static CloudData? _data;
    static SyncEngine? _engine;
    static DispatcherTimer? _poll, _soon;
    static Task? _running;
    static DateTime _lastTry, _lastSent;
    static readonly SyncLocal Local = new();

    public static bool Available => _api != null;
    public static string? Email => _data?.Login.Email;
    public static CloudStatus Status { get; private set; } = CloudStatus.SignedOut;
    public static DateTime? LastSync => _data is { LastSync: > 0 } d ? DateTimeOffset.FromUnixTimeMilliseconds(d.LastSync).LocalDateTime : null;
    public static event Action? Changed;

    public static void Start()
    {
        var (url, key) = (CloudConfig.Url, CloudConfig.Key);
        if (url.Length == 0 || key.Length == 0) return;
        _api = new CloudApi(url, key);
        _api.LoginChanged += () => Ui.Post(() =>
        {
            if (_data == null || _api.Login == null) return;
            _data.Login = _api.Login;
            Save();
        });
        _poll = new DispatcherTimer { Interval = Every };
        _poll.Tick += (_, _) => SyncSoon();
        _soon = new DispatcherTimer();
        _soon.Tick += (_, _) => { _soon!.Stop(); _lastSent = DateTime.UtcNow; SyncSoon(); };
        Store.Saved += () => Ui.Post(LocalChange);
        if (Store.Cloud is { } saved && saved.Login.RefreshToken.Length > 0) Use(saved);
    }

    static void Use(CloudData data)
    {
        _data = data;
        _api!.Login = data.Login;
        _engine = new SyncEngine(data.Sync, Local, _api, () => _api.Now, Save);
        SetStatus(data.Ended ? CloudStatus.Ended : CloudStatus.Ok);
        _poll!.Start();
        SyncSoon();
    }

    static void Save()
    {
        if (_data != null) Store.Cloud = _data;
    }

    static void SetStatus(CloudStatus status)
    {
        if (Status == status) return;
        Status = status;
        Changed?.Invoke();
    }

    static void LocalChange()
    {
        if (_engine == null || Local.Applying || _soon == null || _soon.IsEnabled) return;
        var wait = _lastSent + Between - DateTime.UtcNow;
        _soon.Interval = wait > AfterChange ? wait : AfterChange;
        _soon.Start();
        // The change gets its time now, even if it can only be sent later.
        _engine.Scan();
    }

    /// <summary>Syncs in the background; problems only show in Settings.</summary>
    static async void SyncSoon()
    {
        try { await SyncNow(); }
        catch (Exception e) { Trace.Write("sync: " + e.Message); }
    }

    /// <summary>The window came to the front: something may have been watched on another device.</summary>
    public static void AppActivated()
    {
        if (DateTime.UtcNow - _lastTry > TimeSpan.FromSeconds(15)) SyncSoon();
    }

    /// <summary>Syncs now. Callers at the same time share one run.</summary>
    public static Task SyncNow()
    {
        if (_engine == null || _data == null || _data.Ended) return Task.CompletedTask;
        if (_running is { IsCompleted: false }) return _running;
        return _running = Run(_engine, _data);
    }

    static async Task Run(SyncEngine engine, CloudData data)
    {
        _lastTry = DateTime.UtcNow;
        SetStatus(CloudStatus.Syncing);
        try
        {
            var done = await engine.Sync();
            if (_data != data) return;
            if (done) data.LastSync = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            Save();
            SetStatus(done ? CloudStatus.Ok : CloudStatus.Offline);
        }
        catch (Exception e)
        {
            if (_data != data) return;
            data.Ended = e is CloudException { Code: "session_ended" };
            Save();
            SetStatus(data.Ended ? CloudStatus.Ended : CloudStatus.Offline);
            throw;
        }
    }

    // Signing in and out

    /// <summary>Signs in and brings this device's data and the account together.</summary>
    public static async Task SignIn(string email, string password) => await Begin(await _api!.SignIn(email, password));

    /// <summary>Creates an account and puts this device's data in it. False when the email must be confirmed first.</summary>
    public static async Task<bool> SignUp(string email, string password)
    {
        if (await _api!.SignUp(email, password) is not { } login) return false;
        await Begin(login);
        return true;
    }

    public static Task SendResetCode(string email) => _api!.SendResetCode(email);

    public static async Task ResetPassword(string email, string code, string password) =>
        await Begin(await _api!.ResetPassword(email, code, password));

    static async Task Begin(CloudLogin login)
    {
        // The same person again (the sign-in had ended): carry on, with the changes made meanwhile.
        var data = _data is { } old && old.Login.UserId == login.UserId ? old : new CloudData();
        data.Login = login;
        data.Ended = false;
        _running = null;
        Use(data);
        Save();
        try { await SyncNow(); }
        catch (Exception e) { Trace.Write("first sync: " + e.Message); }
    }

    /// <summary>Signs out. What's on this device stays unless <paramref name="removeData"/>.</summary>
    public static async Task SignOut(bool removeData)
    {
        try { await SyncNow().WaitAsync(TimeSpan.FromSeconds(10)); } catch { }
        try { await _api!.SignOut(); } catch { }
        Forget(removeData);
    }

    /// <summary>Deletes the account on the server. What's on this device stays.</summary>
    public static async Task DeleteAccount()
    {
        await _api!.DeleteAccount();
        Forget(false);
    }

    static void Forget(bool removeData)
    {
        _poll?.Stop();
        _soon?.Stop();
        _data = null;
        _engine = null;
        _running = null;
        if (_api != null) _api.Login = null;
        Store.Cloud = null;
        if (removeData)
        {
            foreach (var acc in Store.Accounts) Store.Remove(acc);
            Session.ClearSearches();
            Session.Close();
        }
        SetStatus(CloudStatus.SignedOut);
    }

    /// <summary>The app is closing: send what was just watched, waiting a few seconds at most.</summary>
    public static void Flush()
    {
        if (_engine == null || _api == null || _data is not { Ended: false } data) return;
        try
        {
            if (!_engine.Scan() || !_engine.HasChanges) return;
            var changes = _engine.Changes();
            var api = _api;
            if (changes.Count is 0 or > 400) return;
            // It stays marked as unsent: sending it again next time does no harm.
            Task.Run(() => api.Push(changes)).Wait(TimeSpan.FromSeconds(4));
            if (api.Login != null) data.Login = api.Login;
            Save();
        }
        catch (Exception e) { Trace.Write("sync at exit: " + e.Message); }
    }

    /// <summary>Plain-language message for an account error.</summary>
    public static string Friendly(Exception e) => e is not CloudException c
        ? e is HttpRequestException or TaskCanceledException ? L("cloud_err_network") : L("err_generic")
        : c.Code switch
        {
            "invalid_credentials" or "invalid_grant" => L("cloud_err_credentials"),
            "user_already_exists" or "email_exists" => L("cloud_err_exists"),
            "weak_password" => L("cloud_err_weak"),
            "email_address_invalid" or "validation_failed" => L("cloud_err_email"),
            "email_not_confirmed" => L("cloud_err_confirm"),
            "otp_expired" => L("cloud_err_code"),
            "session_ended" => L("cloud_ended"),
            "email_address_not_authorized" => L("cloud_err_no_mail"),
            _ when c.Status == 429 => L("cloud_err_busy"),
            _ => L("cloud_err_server", c.Status),
        };
}
