using System.Diagnostics;
using System.Windows;
using System.Windows.Controls;
using Shasha.Core;
using static Shasha.Core.Loc;

namespace Shasha.UI;

public sealed class SettingsPage : Page
{
    readonly StackPanel _col = new();

    public SettingsPage()
    {
        var all = new StackPanel { Margin = new Thickness(32, 28, 32, 40) };
        all.Children.Add(Kit.WithProfile(Kit.Text(L("tab_settings"), "H1")));
        // As wide as the page up to 820, whatever the texts are.
        var sized = new Grid();
        sized.ColumnDefinitions.Add(new ColumnDefinition { MaxWidth = 820 });
        sized.Children.Add(_col);
        all.Children.Add(sized);
        Content = new ScrollViewer { Content = all, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        Session.AccountChanged += Build;
        Session.HiddenChanged += Build;
        HomeLayout.Changed += Build;
        Build();
    }

    public override void Closed()
    {
        Session.AccountChanged -= Build;
        Session.HiddenChanged -= Build;
        HomeLayout.Changed -= Build;
    }

    void Header(string title)
    {
        var header = Kit.Text(title, "H2");
        header.Margin = new Thickness(0, 26, 0, 10);
        _col.Children.Add(header);
    }

    StackPanel Section(string title)
    {
        Header(title);
        var body = new StackPanel();
        _col.Children.Add(Kit.Card(body, padding: 10));
        return body;
    }

    /// <summary>The same sections, in the same order, as the Android and iPhone apps.</summary>
    void Build()
    {
        _col.Children.Clear();
        var acc = Session.Account;
        if (acc == null) return;

        if (Cloud.Available)
        {
            Header(L("cloud_account"));
            _col.Children.Add(new CloudPanel());
        }

        // Playlists
        var a = Section(L("settings_playlists"));
        a.Children.Add(Info("\uE8FD", L("playlist_name"), acc.Name));
        a.Children.Add(Info("\uE774", L("server"), acc.Server));
        a.Children.Add(Info("\uE77B", L("username"), acc.Username));
        var auth = Session.Auth;
        if (auth?.Status != null) a.Children.Add(Info("\uE930", L("status"), auth.Status));
        a.Children.Add(Info("\uE787", L("expires"), Session.ExpiryDate?.ToString("d MMMM yyyy", L10n.Culture) ?? L("never")));
        if (auth?.MaxConnections != null)
            a.Children.Add(Info("\uE8CE", L("connections"), L("connections_in_use", auth.ActiveConnections ?? "0", auth.MaxConnections)));
        a.Children.Add(Kit.SettingRow("\uE70F", L("edit_playlist"), null, () => MainWindow.Push(new LoginPage(acc))));
        a.Children.Add(Kit.SettingRow("\uE8AB", L("switch_account"), null, SwitchAccount));
        var remove = Kit.SettingRow("\uE74D", L("remove_account"), null, () =>
        {
            if (!Kit.Confirm(L("remove_account_title", acc.Name), L(Cloud.Email != null ? "cloud_remove_everywhere" : "remove_account_body"), L("remove"), danger: true)) return;
            Store.Remove(acc);
            var next = Store.Accounts.FirstOrDefault();
            if (next != null) Session.Open(next); else Session.Close();
        });
        remove.Foreground = Kit.Brush("Danger");
        a.Children.Add(remove);

        // Home screen
        var r = Section(L("settings_home"));
        var rows = HomeLayout.Rows;
        for (var i = 0; i < rows.Count; i++) r.Children.Add(HomeRowLine(rows[i], i, rows.Count));
        r.Children.Add(Kit.SettingRow("\uE72C", L("reset_order"), null, HomeLayout.Reset));
        if (Session.Hidden.Count > 0)
        {
            var title = Kit.Text(L("hidden_titles"), size: 14);
            title.Margin = new Thickness(10, 12, 10, 2);
            r.Children.Add(title);
            foreach (var item in Session.Hidden) r.Children.Add(HiddenLine(item));
        }
        r.Children.Add(Caption(L("hide_hint")));

        // Channels, films and series
        var c = Section(L("settings_library"));
        c.Children.Add(Padded(Kit.Switch(L("hide_adult"), null, Session.HideAdult, Session.SetHideAdult)));
        c.Children.Add(Choice("\uE823", L("auto_refresh"), null,
            new[] { (0, L("refresh_off")), (3, L("refresh_3_days")), (7, L("refresh_week")) },
            Store.Settings.AutoRefreshDays, v => { Store.Settings.AutoRefreshDays = v; Store.SaveSettings(); }));
        c.Children.Add(Kit.SettingRow("\uE72C", L("refresh_all"), null, () => Session.RefreshAll()));

        // Playback
        var p = Section(L("settings_playback"));
        p.Children.Add(Choice("\uE7F4", L("live_format"), L("live_format_hint"),
            new[] { ("auto", L("format_auto")), ("ts", "TS"), ("m3u8", "HLS") },
            Store.Settings.LiveFormat, v => { Store.Settings.LiveFormat = v; Store.SaveSettings(); }));
        p.Children.Add(Padded(Kit.Switch(L("auto_trailers"), null, Store.Settings.AutoTrailers, v =>
        {
            Store.Settings.AutoTrailers = v;
            Store.SaveSettings();
        })));

        // Downloads
        var d = Section(L("tab_downloads"));
        d.Children.Add(Padded(Kit.Switch(L("download_while_watching"), L("download_while_watching_desc"), Store.Settings.DownloadWhileWatching, v =>
        {
            Store.Settings.DownloadWhileWatching = v;
            Store.SaveSettings();
            Downloads.Kick();
        })));
        d.Children.Add(Kit.SettingRow("\uE8B7", L("downloads_folder"), Store.DownloadsFolder, ChangeFolder));
        d.Children.Add(Kit.SettingRow("\uE838", L("open_folder"), null, () =>
        {
            try { Process.Start(new ProcessStartInfo { FileName = Store.DownloadsFolder, UseShellExecute = true }); } catch { }
        }));

        // History
        var h = Section(L("history_section"));
        h.Children.Add(Kit.SettingRow("\uE81C", L("clear_watch_history"), null, () =>
        {
            if (!Kit.Confirm(L("clear_watch_history"), L("clear_watch_history_body"), L("clear"), danger: true)) return;
            Session.ClearHistory();
            Toast.Show(L("history_cleared"));
        }));
        h.Children.Add(Kit.SettingRow("\uE721", L("clear_search_history"), null, () =>
        {
            if (!Kit.Confirm(L("clear_search_history"), L("clear_search_history_body"), L("clear"), danger: true)) return;
            Session.ClearSearches();
            Toast.Show(L("searches_cleared"));
        }));

        // Language
        var l = Section(L("language"));
        l.Children.Add(Choice("\uE774", L("language"), null,
            new[] { (L10n.System, L("lang_system")), (L10n.English, L("lang_en")), (L10n.Arabic, L("lang_ar")) },
            Store.Settings.Language, v =>
            {
                if (v == Store.Settings.Language) return;
                Store.Settings.Language = v;
                Store.SaveSettings();
                Restart();
            }));

        // About
        var u = Section(L("settings_about"));
        u.Children.Add(Kit.SettingRow("\uE895", L("check_updates"), L("version_line", Updater.CurrentVersion), CheckUpdates));
        u.Children.Add(Caption(L("keyboard_hint")));
    }

    static TextBlock Caption(string text)
    {
        var t = Kit.Text(text, "Caption", wrap: true);
        t.Margin = new Thickness(10, 6, 10, 8);
        return t;
    }

    /// <summary>A title kept off Home, with a button that brings it back.</summary>
    static FrameworkElement HiddenLine(StreamItem item)
    {
        var row = new DockPanel { Margin = new Thickness(10, 2, 6, 2) };
        var show = Kit.IconButton("\uE7B3", L("show_on_home"), () => Session.SetHidden(item, false));
        DockPanel.SetDock(show, Dock.Right);
        row.Children.Add(show);
        var name = Kit.Text(item.Name, "Caption", size: 14);
        name.VerticalAlignment = VerticalAlignment.Center;
        row.Children.Add(name);
        return row;
    }

    /// <summary>One Home row: shown or not, and Move up / Move down.</summary>
    static FrameworkElement HomeRowLine(HomeRow row, int index, int count)
    {
        var grid = new Grid { Margin = new Thickness(6, 4, 6, 4) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(70) });
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var title = L(HomeLayout.TitleKey(row));
        var shown = HomeLayout.IsShown(row);
        var box = new CheckBox { Style = Kit.Style("Switch"), IsChecked = shown, VerticalAlignment = VerticalAlignment.Center, HorizontalAlignment = HorizontalAlignment.Left };
        System.Windows.Automation.AutomationProperties.SetName(box, title);
        box.Checked += (_, _) => HomeLayout.SetShown(row, true);
        box.Unchecked += (_, _) => HomeLayout.SetShown(row, false);
        grid.Children.Add(box);
        var t = Kit.Text(title, size: 14, color: shown ? null : Kit.Brush("Subtle"));
        t.VerticalAlignment = VerticalAlignment.Center;
        Grid.SetColumn(t, 1);
        grid.Children.Add(t);
        var up = Kit.IconButton("\uE70E", L("move_up"), () => HomeLayout.Move(row, -1));
        up.IsEnabled = index > 0;
        var down = Kit.IconButton("\uE70D", L("move_down"), () => HomeLayout.Move(row, 1));
        down.IsEnabled = index < count - 1;
        var buttons = Kit.Row(4, up, down);
        Grid.SetColumn(buttons, 2);
        grid.Children.Add(buttons);
        return grid;
    }

    static FrameworkElement Padded(FrameworkElement e)
    {
        e.Margin = new Thickness(10, 8, 10, 8);
        return e;
    }

    internal static FrameworkElement Info(string glyph, string title, string value)
    {
        var grid = new Grid { Margin = new Thickness(6, 10, 6, 10) };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(36) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(160) });
        grid.ColumnDefinitions.Add(new ColumnDefinition());
        grid.Children.Add(Kit.Glyph(glyph, 16, Kit.Brush("Subtle")));
        var t = Kit.Text(title, "Caption", size: 14);
        Grid.SetColumn(t, 1);
        grid.Children.Add(t);
        var plain = new TextBlock { Text = value, FontSize = 14 };
        Grid.SetColumn(plain, 2);
        grid.Children.Add(plain);
        return grid;
    }

    /// <summary>A setting with a few options shown as chips.</summary>
    static FrameworkElement Choice<T>(string glyph, string title, string? detail, (T value, string label)[] options, T current, Action<T> changed)
    {
        var chips = new WrapPanel { Margin = new Thickness(36, 8, 0, 0) };
        var group = Guid.NewGuid().ToString();
        foreach (var (value, label) in options)
        {
            var chip = new RadioButton { Style = Kit.Style("Chip"), GroupName = group, Content = label, IsChecked = Equals(value, current), Margin = new Thickness(0, 0, 8, 4) };
            chip.Checked += (_, _) => changed(value);
            chips.Children.Add(chip);
        }
        var head = Kit.Row(0, new Border { Width = 36, Child = Kit.Glyph(glyph, 16, Kit.Brush("Accent")) }, Kit.Text(title, size: 14));
        var col = Kit.Column(2, head);
        if (detail != null)
        {
            var dt = Kit.Text(detail, "Caption", wrap: true);
            dt.Margin = new Thickness(36, 2, 0, 0);
            col.Children.Add(dt);
        }
        col.Children.Add(chips);
        col.Margin = new Thickness(6, 10, 6, 10);
        return col;
    }

    void SwitchAccount()
    {
        var items = Store.Accounts
            .Select(acc => ((string, string, Action)?)(acc.Id == Session.Account?.Id ? "\uE73E" : "\uE8FD", acc.Name, () =>
            {
                if (acc.Id != Session.Account?.Id) Session.Open(acc);
            }))
            .ToList();
        items.Add(null);
        items.Add(("\uE710", L("add_account"), () => MainWindow.Push(new LoginPage(null))));
        var menu = Kit.Menu(items.ToArray());
        menu.Placement = System.Windows.Controls.Primitives.PlacementMode.MousePoint;
        menu.IsOpen = true;
    }

    void ChangeFolder()
    {
        var dlg = new Microsoft.Win32.OpenFolderDialog { InitialDirectory = Store.DownloadsFolder, Title = L("downloads_folder") };
        if (dlg.ShowDialog(Window.GetWindow(this)) != true) return;
        Store.DownloadsFolder = dlg.FolderName;
        Build();
    }

    static void Restart()
    {
        try
        {
            var exe = Environment.ProcessPath;
            if (exe != null) Process.Start(new ProcessStartInfo(exe) { UseShellExecute = true });
        }
        catch { }
        Application.Current.Shutdown();
    }

    async void CheckUpdates()
    {
        Toast.Show(L("checking_updates"));
        try
        {
            var release = await Updater.Check();
            if (release == null) Toast.Show(L("up_to_date", Updater.CurrentVersion));
            else OfferUpdate(release);
        }
        catch (Exception e)
        {
            Toast.Show(L("update_failed", Http.Friendly(e)));
        }
    }

    static bool _offering;

    /// <summary>Asks to install a newer version, then downloads it with progress.</summary>
    public static async void OfferUpdate(Updater.Release release)
    {
        if (_offering) return;
        _offering = true;
        try
        {
            if (!Kit.Confirm(L("update_available"), L("update_available_body_win", release.Version, Updater.CurrentVersion), L("update_install"))) return;
            var progress = new Progress<double>(p => Toast.Show(L("update_downloading", (int)(p * 100))));
            await Updater.Install(release, progress, CancellationToken.None);
        }
        catch (Exception e)
        {
            Toast.Show(L("update_failed", Http.Friendly(e)));
        }
        finally { _offering = false; }
    }
}
