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
    /// <summary>How often to look for changes: with the live connection only to be sure, without it in its place.</summary>
    static readonly TimeSpan WhenLive = TimeSpan.FromSeconds(60), WhenNot = TimeSpan.FromSeconds(15);
    static readonly TimeSpan AfterChange = TimeSpan.FromMilliseconds(300);
    /// <summary>While watching, the place is sent this often. Pausing or leaving sends it at once.</summary>
    static readonly TimeSpan Between = TimeSpan.FromSeconds(15);
    static readonly TimeSpan NoteEvery = TimeSpan.FromMinutes(30);

    static CloudApi? _api;
    static CloudData? _data;
    static SyncEngine? _engine;
    static CloudLive? _live;
    static DispatcherTimer? _poll, _notice, _soon;
    static Task? _running;
    static DateTime _lastTry, _lastOk, _lastSent, _soonDue, _lastNoted;
    /// <summary>Another device changed something that hasn't been read yet.</summary>
    static bool _behind = true, _catchingUp;
    static readonly SyncLocal Local = new();

    public static bool Available => _api != null;
    public static string? Email => _data?.Login.Email;
    public static CloudStatus Status { get; private set; } = CloudStatus.SignedOut;
    public static DateTime? LastSync => _data is { LastSync: > 0 } d ? DateTimeOffset.FromUnixTimeMilliseconds(d.LastSync).LocalDateTime : null;
    public static event Action? Changed;
    /// <summary>Everywhere the account is signed in, this device first; null until <see cref="LoadDevices"/> got them.</summary>
    public static List<CloudDevice>? Devices { get; private set; }
    public static event Action? DevicesChanged;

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
        _live = new CloudLive(_api, url, key, CatchUp, CheckDevice);
        _poll = new DispatcherTimer { Interval = WhenNot };
        _poll.Tick += (_, _) =>
        {
            var inFront = System.Windows.Application.Current?.Windows.OfType<System.Windows.Window>().Any(w => w.IsActive) == true;
            var every = _live.On || !inFront ? WhenLive : WhenNot;
            if (DateTime.UtcNow - _lastTry > every - TimeSpan.FromSeconds(1)) SyncSoon();
            if (inFront && _data is { Ended: false } && DateTime.UtcNow - _lastNoted > NoteEvery) CheckDevice();
        };
        _notice = new DispatcherTimer { Interval = AfterChange };
        _notice.Tick += (_, _) => Notice();
        _soon = new DispatcherTimer();
        _soon.Tick += (_, _) => SendNow();
        Store.Saved += () => Ui.Post(LocalChange);
        if (Store.Cloud is { } saved && saved.Login.RefreshToken.Length > 0) Use(saved);
    }

    static void Use(CloudData data)
    {
        _data = data;
        _api!.Login = data.Login;
        _engine = new SyncEngine(data.Sync, Local, _api, () => _api.Now, Save);
        SetStatus(data.Ended ? CloudStatus.Ended : CloudStatus.Ok);
        _behind = true;
        _live!.Stop();
        if (!data.Ended) _live.Start();
        _poll!.Start();
        CheckDevice();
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
        if (_engine == null || Local.Applying || _notice == null || _notice.IsEnabled) return;
        _notice.Start();
    }

    /// <summary>Something was saved a moment ago: if it's something that syncs, send it.</summary>
    static void Notice()
    {
        _notice!.Stop();
        // The change gets its time now, even if it can only be sent later.
        if (_engine == null || !_engine.Scan() || !_engine.HasChanges) return;
        var now = DateTime.UtcNow;
        var due = _engine.OnlyWatching && _lastSent + Between > now ? _lastSent + Between : now;
        if (_soon!.IsEnabled && _soonDue <= due) return;
        _soon.Stop();
        _soonDue = due;
        _soon.Interval = due - now;
        _soon.Start();
    }

    /// <summary>Sends what changed here without waiting: a video was paused or left, and may go on elsewhere.</summary>
    public static async void SendNow()
    {
        if (_engine is not { } engine) return;
        _notice!.Stop();
        _soon!.Stop();
        try
        {
            if (!engine.Scan() || !engine.HasChanges) return;
            // A sync that's under way may have passed the point of sending this.
            if (_running is { IsCompleted: false } running) try { await running; } catch { }
            if (_engine != engine || !engine.HasChanges) return;
            _lastSent = DateTime.UtcNow;
            await SyncNow();
        }
        catch (Exception e) { Trace.Write("send: " + e.Message); }
    }

    /// <summary>Another device changed something, or may have: read it now.</summary>
    static async void CatchUp()
    {
        _behind = true;
        if (_catchingUp) return;
        _catchingUp = true;
        try
        {
            while (_behind && _engine != null && _data is { Ended: false })
            {
                // (One that's under way may have read before the change.)
                if (_running is { IsCompleted: false } running) try { await running; } catch { }
                if (_behind) await SyncNow();
                if (Status == CloudStatus.Offline) break;
            }
        }
        catch (Exception e) { Trace.Write("catch up: " + e.Message); }
        finally { _catchingUp = false; }
    }

    /// <summary>
    /// Waits until the newest stop position is here, before playing something. Usually it already is;
    /// a slow or missing connection doesn't hold up the video for long.
    /// </summary>
    public static async Task Ready()
    {
        if (_engine == null || _data is not { Ended: false }) return;
        var busy = _running is { IsCompleted: false };
        var now = DateTime.UtcNow;
        if (!busy && (_live!.On && !_behind || now - _lastOk < TimeSpan.FromSeconds(5))) return;
        if (!busy && Status == CloudStatus.Offline && now - _lastTry < TimeSpan.FromSeconds(30)) return;
        try { await SyncNow().WaitAsync(TimeSpan.FromSeconds(1.5)); } catch { }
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
        if (DateTime.UtcNow - _lastTry > TimeSpan.FromSeconds(3)) SyncSoon();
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
        _behind = false;
        SetStatus(CloudStatus.Syncing);
        try
        {
            var done = await engine.Sync();
            if (_data != data) return;
            if (done)
            {
                _lastOk = DateTime.UtcNow;
                data.LastSync = DateTimeOffset.UtcNow.ToUnixTimeMilliseconds();
            }
            else _behind = true;
            Save();
            SetStatus(done ? CloudStatus.Ok : CloudStatus.Offline);
        }
        catch (Exception e)
        {
            if (_data != data) return;
            _behind = true;
            if (e is CloudException { Code: "session_ended" }) HasEnded(data);
            else
            {
                // The server takes nothing from a device that was signed out.
                if (e is CloudException { Status: 403 }) CheckDevice();
                Save();
                SetStatus(CloudStatus.Offline);
            }
            throw;
        }
    }

    /// <summary>The sign-in stopped working: the password was changed, or this device was signed out from another one.</summary>
    static void HasEnded(CloudData data)
    {
        data.Ended = true;
        _behind = true;
        _live!.Stop();
        Save();
        SetStatus(CloudStatus.Ended);
        CheckDevice();
    }

    // Devices

    static async void CheckDevice() => await NoteDevice();

    /// <summary>
    /// Puts this computer in the account's list. If it was signed out from another device, the account's
    /// playlists and history are removed from it, as if that was chosen here.
    /// </summary>
    static async Task NoteDevice()
    {
        if (_data is not { } data || _api == null) return;
        try
        {
            if (!data.Ended)
            {
                _lastNoted = DateTime.UtcNow;
                var login = data.Login;
                if (await _api.NoteDevice(Environment.MachineName, "computer", Updater.CurrentVersion)) return;
                // (The password may have been changed here meanwhile: that was about the old sign-in.)
                if (_data == data && data.Login == login) HasEnded(data);
            }
            else if (await _api.SignedOutElsewhere(data.Login) && _data == data && data.Ended)
            {
                Forget(true);
                Toast.Show(L("cloud_was_signed_out"));
            }
        }
        catch (Exception e)
        {
            Trace.Write("device: " + e.Message);
            if (_data == data && !data.Ended && e is CloudException { Code: "session_ended" }) HasEnded(data);
        }
    }

    /// <summary>Gets the list of devices; it stays as it was when that isn't possible.</summary>
    public static async Task LoadDevices()
    {
        if (_data is not { } data || _api == null) return;
        await NoteDevice();
        if (_data != data || data.Ended) return;
        try
        {
            var list = await _api.Devices();
            if (_data != data) return;
            Devices = list.Count > 0 ? list : null;
            DevicesChanged?.Invoke();
        }
        catch (Exception e) { Trace.Write("devices: " + e.Message); }
    }

    /// <summary>Signs out one of the other devices, or all of them (null).</summary>
    public static async Task SignOutDevice(string? id)
    {
        await _api!.SignOutDevice(id);
        await LoadDevices();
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

    /// <summary>This computer stays signed in, the other devices have to sign in again.</summary>
    public static async Task ChangePassword(string current, string password)
    {
        var email = _data?.Login.Email ?? throw new CloudException("signed_out", 401);
        var login = await _api!.ChangePassword(email, current, password);
        // (A sync that's under way may still end with the old sign-in.)
        if (_running is { IsCompleted: false } running) try { await running; } catch { }
        await Begin(login);
    }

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
        _notice?.Stop();
        _soon?.Stop();
        _live?.Stop();
        _data = null;
        _engine = null;
        _running = null;
        Devices = null;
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
            "wrong_current" or "current_password_mismatch" => L("cloud_err_current"),
            "same_password" => L("cloud_err_same"),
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
