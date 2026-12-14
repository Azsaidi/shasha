using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Shasha.Core;
using static Shasha.Core.Loc;

namespace Shasha.UI;

/// <summary>Sign in to a Shasha account, create one, or choose a new password.</summary>
public sealed class CloudForm : UserControl
{
    enum Mode { SignIn, SignUp, Forgot, Code, Change }

    readonly Action _done;
    readonly Action? _back;
    readonly bool _changing;
    readonly TextBox _email = Kit.Field(L("cloud_email"));
    readonly TextBox _code = Kit.Field(L("cloud_code"));
    readonly PasswordBox _current = new();
    readonly PasswordBox _password = new();
    readonly TextBlock _error = Kit.Text("", wrap: true, color: Kit.Brush("Danger"));
    Button? _submit;
    Mode _mode;
    bool _busy;

    /// <param name="done">Signed in, and this device's data and the account are together.</param>
    /// <param name="back">Shown as "Back" when there's no other way back.</param>
    /// <param name="changing">The signed-in account gets a new password.</param>
    public CloudForm(bool signUp, Action done, Action? back = null, bool changing = false)
    {
        _changing = changing;
        _done = done;
        _back = back;
        _email.Text = Cloud.Email ?? "";
        foreach (var box in new Control[] { _email, _code, _current, _password })
        {
            // These read left to right, in Arabic too.
            box.FlowDirection = FlowDirection.LeftToRight;
            box.KeyDown += (_, e) => { if (e.Key == Key.Enter) Submit(); };
        }
        Show(changing ? Mode.Change : signUp ? Mode.SignUp : Mode.SignIn);
        Loaded += (_, _) => ((Control)(changing ? _current : _email.Text.Length == 0 ? _email : _password)).Focus();
    }

    static TextBlock Label(string text)
    {
        var t = Kit.Text(text, "Caption", size: 13);
        t.Margin = new Thickness(2, 4, 0, -4);
        return t;
    }

    string SubmitText => _mode switch
    {
        Mode.SignIn => L("cloud_sign_in"),
        Mode.SignUp => L("cloud_sign_up"),
        Mode.Forgot => L("cloud_send_code"),
        _ => L("cloud_set_password"),
    };

    void Show(Mode mode, string? message = null)
    {
        _mode = mode;
        // The boxes move to the new form.
        foreach (var box in new FrameworkElement[] { _email, _code, _current, _password, _error }) (box.Parent as Panel)?.Children.Remove(box);
        _error.Visibility = Visibility.Collapsed;
        _email.IsEnabled = mode != Mode.Code && !_changing;

        var form = Kit.Column(10);
        void Add(UIElement e) => form.Children.Add(Spaced(e));
        var logo = Kit.Logo(56);
        logo.HorizontalAlignment = HorizontalAlignment.Left;
        Add(logo);
        Add(Kit.Text(mode switch
        {
            Mode.SignIn or Mode.SignUp => L("cloud_account"),
            Mode.Change => L("cloud_change_password"),
            _ => L("cloud_forgot").TrimEnd('?', '؟'),
        }, "H2"));
        Add(Kit.Text(message ?? L(mode switch
        {
            Mode.Forgot => "cloud_forgot_body",
            Mode.Change => "cloud_change_body",
            _ => "cloud_intro",
        }), "Caption", wrap: true));
        Add(Label(L("cloud_email")));
        Add(_email);
        if (mode == Mode.Code)
        {
            Add(Label(L("cloud_code")));
            Add(_code);
        }
        if (mode == Mode.Change)
        {
            Add(Label(L("cloud_current_password")));
            Add(_current);
        }
        if (mode != Mode.Forgot)
        {
            Add(Label(mode == Mode.SignIn ? L("password") : L("cloud_new_password")));
            Add(_password);
        }
        Add(_error);
        _submit = Kit.Button(SubmitText, Submit, style: "AccentButton");
        _submit.HorizontalAlignment = HorizontalAlignment.Stretch;
        Add(_submit);

        var links = new WrapPanel();
        void Link(string text, Action action)
        {
            var b = Kit.Button(text, action);
            b.Margin = new Thickness(0, 0, 8, 8);
            links.Children.Add(b);
        }
        if (mode == Mode.SignIn)
        {
            Link(L("cloud_sign_up"), () => Show(Mode.SignUp));
            Link(L("cloud_forgot"), () => Show(Mode.Forgot));
        }
        else if (mode == Mode.Change) Link(L("cloud_forgot"), () => Show(Mode.Forgot));
        else if (!_changing) Link(L("cloud_have_account"), () => Show(Mode.SignIn));
        if (_back != null) Link(L("back"), _back);
        Add(links);
        if (mode == Mode.SignUp) Add(Kit.Text(L("cloud_privacy"), "Caption", wrap: true));
        Content = Kit.Card(form, padding: 24);
    }

    /// <summary>Same gap as <see cref="Kit.Column"/>, for children added one by one.</summary>
    static UIElement Spaced(UIElement e)
    {
        if (e is FrameworkElement f && f.Margin == default) f.Margin = new Thickness(0, 5, 0, 5);
        return e;
    }

    async void Submit()
    {
        if (_busy || _submit == null) return;
        _error.Visibility = Visibility.Collapsed;
        var email = _email.Text.Trim();
        var password = _password.Password;
        if (_mode == Mode.Change && _current.Password.Length == 0) { ShowError(L("cloud_err_current")); return; }
        if (_changing && _mode != Mode.Forgot && password.Length < 8) { ShowError(L("cloud_err_weak")); return; }
        if (_mode == Mode.Change && password == _current.Password) { ShowError(L("cloud_err_same")); return; }
        var missing = !email.Contains('@') || (_mode != Mode.Forgot && password.Length == 0) || (_mode == Mode.Code && _code.Text.Trim().Length == 0);
        if (missing) { ShowError(_mode == Mode.Forgot ? L("cloud_err_email") : _mode == Mode.Code ? L("cloud_err_code") : L("cloud_err_fill")); return; }
        if (_mode is Mode.SignUp or Mode.Code && password.Length < 8) { ShowError(L("cloud_err_weak")); return; }

        _busy = true;
        _submit.IsEnabled = false;
        _submit.Content = L("checking");
        try
        {
            switch (_mode)
            {
                case Mode.SignIn:
                    await Cloud.SignIn(email, password);
                    Finish();
                    break;
                case Mode.SignUp:
                    if (await Cloud.SignUp(email, password)) Finish();
                    else Show(Mode.SignIn, L("cloud_confirm_mail"));
                    break;
                case Mode.Forgot:
                    await Cloud.SendResetCode(email);
                    _password.Clear();
                    Show(Mode.Code, L("cloud_code_sent", email));
                    break;
                case Mode.Change:
                    await Cloud.ChangePassword(_current.Password, password);
                    Finish();
                    break;
                default:
                    await Cloud.ResetPassword(email, _code.Text.Trim(), password);
                    Finish();
                    break;
            }
        }
        catch (Exception e) { ShowError(Cloud.Friendly(e)); }
        finally
        {
            _busy = false;
            _submit.IsEnabled = true;
            _submit.Content = SubmitText;
        }
    }

    void Finish()
    {
        _password.Clear();
        _current.Clear();
        Toast.Show(L(_changing ? "cloud_password_changed" : "cloud_signed_in"));
        _done();
    }

    void ShowError(string text)
    {
        _error.Text = text;
        _error.Visibility = Visibility.Visible;
    }
}

/// <summary>The account form as a page, opened from Settings.</summary>
public sealed class CloudPage : Page
{
    readonly bool _changing;

    public CloudPage(bool signUp, bool changing = false)
    {
        _changing = changing;
        var form = new CloudForm(signUp, () => MainWindow.Current?.Back(), changing: changing)
        {
            Width = 440, HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Top, Margin = new Thickness(0, 40, 0, 40),
        };
        Content = new ScrollViewer { Content = form, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
    }

    public override string Title => L(_changing ? "cloud_change_password" : "cloud_account");
}

/// <summary>The Shasha account: who's signed in, syncing, signing out. In Settings and on its own page.</summary>
public sealed class CloudPanel : UserControl
{
    readonly StackPanel _rows = new();

    public CloudPanel()
    {
        Content = Kit.Card(_rows, padding: 10);
        Loaded += (_, _) => { Cloud.Changed -= Build; Cloud.Changed += Build; Build(); };
        Unloaded += (_, _) => Cloud.Changed -= Build;
        Build();
    }

    void Build()
    {
        _rows.Children.Clear();
        if (Cloud.Email is not { } email)
        {
            var intro = Kit.Text(L("cloud_intro"), "Caption", wrap: true);
            intro.Margin = new Thickness(10, 4, 10, 6);
            _rows.Children.Add(intro);
            _rows.Children.Add(Kit.SettingRow("\uE77B", L("cloud_sign_in"), null, () => MainWindow.Push(new CloudPage(false))));
            _rows.Children.Add(Kit.SettingRow("\uE8FA", L("cloud_sign_up"), null, () => MainWindow.Push(new CloudPage(true))));
            return;
        }
        _rows.Children.Add(SettingsPage.Info("\uE77B", L("cloud_email"), email));
        var ended = Cloud.Status == CloudStatus.Ended;
        if (ended)
            _rows.Children.Add(Kit.SettingRow("\uE7BA", L("cloud_sign_in"), L("cloud_ended"), () => MainWindow.Push(new CloudPage(false))));
        else
            _rows.Children.Add(Kit.SettingRow("\uE895", L("cloud_sync_now"), Cloud.Status switch
            {
                CloudStatus.Syncing => L("cloud_syncing"),
                CloudStatus.Offline => L("cloud_offline"),
                _ => Cloud.LastSync is { } at ? L("cloud_synced", at.ToString("g", L10n.Culture)) : null,
            }, async () => { try { await Cloud.SyncNow(); } catch (Exception e) { Toast.Show(Cloud.Friendly(e)); } }));
        if (!ended)
            _rows.Children.Add(Kit.SettingRow("\uE8D7", L("cloud_change_password"), null, () => MainWindow.Push(new CloudPage(false, changing: true))));
        _rows.Children.Add(Kit.SettingRow("\uF3B1", L("cloud_sign_out"), null, () =>
        {
            var menu = Kit.Menu(
                ("\uE73E", L("cloud_keep_here"), () => _ = Cloud.SignOut(false)),
                ("\uE74D", L("cloud_remove_here"), () => _ = Cloud.SignOut(true)));
            menu.Placement = System.Windows.Controls.Primitives.PlacementMode.MousePoint;
            menu.IsOpen = true;
        }));
        if (ended) return;
        var delete = Kit.SettingRow("\uE74D", L("cloud_delete"), null, async () =>
        {
            if (!Kit.Confirm(L("cloud_delete"), L("cloud_delete_body"), L("cloud_delete"), danger: true)) return;
            try
            {
                await Cloud.DeleteAccount();
                Toast.Show(L("cloud_deleted"));
            }
            catch (Exception e) { Toast.Show(Cloud.Friendly(e)); }
        });
        delete.Foreground = Kit.Brush("Danger");
        _rows.Children.Add(delete);
    }
}

/// <summary>Everywhere the account is signed in; clicking another device signs it out.</summary>
public sealed class DevicesPanel : UserControl
{
    readonly StackPanel _rows = new();

    public DevicesPanel()
    {
        var title = Kit.Text(L("cloud_devices"), "H2");
        title.Margin = new Thickness(0, 26, 0, 12);
        var col = new StackPanel();
        col.Children.Add(title);
        col.Children.Add(Kit.Card(_rows, padding: 10));
        Content = col;
        Loaded += (_, _) =>
        {
            Cloud.Changed -= StatusChanged;
            Cloud.DevicesChanged -= Build;
            Cloud.Changed += StatusChanged;
            Cloud.DevicesChanged += Build;
            Build();
            _ = Cloud.LoadDevices();
        };
        Unloaded += (_, _) => { Cloud.Changed -= StatusChanged; Cloud.DevicesChanged -= Build; };
        Build();
    }

    void StatusChanged()
    {
        Build();
        // Signed in just now.
        if (Cloud.Devices == null && Cloud.Status == CloudStatus.Ok) _ = Cloud.LoadDevices();
    }

    void Build()
    {
        _rows.Children.Clear();
        var devices = Cloud.Email == null || Cloud.Status == CloudStatus.Ended ? null : Cloud.Devices;
        Visibility = devices == null ? Visibility.Collapsed : Visibility.Visible;
        if (devices == null) return;
        foreach (var device in devices)
        {
            var name = NameOf(device);
            var glyph = device.Kind switch { "tv" => "\uE7F4", "tablet" => "\uE70A", "computer" => "\uE7F8", _ => "\uE8EA" };
            if (device.IsThis)
            {
                var row = Kit.SettingRow(glyph, name, L("cloud_this_device"), () => { });
                row.IsHitTestVisible = false;
                row.Focusable = false;
                _rows.Children.Add(row);
                continue;
            }
            var seen = DateTimeOffset.FromUnixTimeMilliseconds(device.SeenAt).LocalDateTime.ToString("g", L10n.Culture);
            var other = Kit.SettingRow(glyph, name, L("cloud_device_seen", seen), () =>
            {
                var body = L(device.Version == null ? "cloud_device_out_old" : "cloud_device_out_body");
                if (Kit.Confirm(L("cloud_device_out", name), body, L("cloud_sign_out"), danger: true)) SignOut(device.Id);
            });
            other.ToolTip = L("cloud_sign_out");
            _rows.Children.Add(other);
        }
        if (devices.Count(d => !d.IsThis) < 2) return;
        var all = Kit.SettingRow("\uF3B1", L("cloud_devices_out"), null, () =>
        {
            if (Kit.Confirm(L("cloud_devices_out"), L("cloud_devices_out_body"), L("cloud_sign_out"), danger: true)) SignOut(null);
        });
        all.Foreground = Kit.Brush("Danger");
        _rows.Children.Add(all);
    }

    static string NameOf(CloudDevice device) => device.Name ?? L(device.Kind switch
    {
        "android" => "cloud_device_android",
        "computer" => "cloud_device_windows",
        _ => "cloud_device_iphone",
    });

    static async void SignOut(string? id)
    {
        try
        {
            await Cloud.SignOutDevice(id);
            Toast.Show(L("cloud_device_done"));
        }
        catch (Exception e) { Toast.Show(Cloud.Friendly(e)); }
    }
}

/// <summary>The account page behind the button at the top right.</summary>
public sealed class ProfilePage : Page
{
    public ProfilePage()
    {
        var logo = Kit.Logo(72);
        logo.HorizontalAlignment = HorizontalAlignment.Left;
        var title = Kit.Text(L("cloud_account"), "H1");
        title.Margin = new Thickness(0, 14, 0, 18);
        var col = new StackPanel { MaxWidth = 560, Margin = new Thickness(32, 28, 32, 40) };
        col.Children.Add(logo);
        col.Children.Add(title);
        col.Children.Add(new CloudPanel());
        col.Children.Add(new DevicesPanel());
        Content = new ScrollViewer { Content = col, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
    }

    public override string Title => L("cloud_account");
}
