using System.IO;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Media;
using System.Windows.Threading;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;
using Shasha.Core;
using Shasha.Player;
using static Shasha.Core.Loc;

namespace Shasha.UI;

/// <summary>The YouTube trailers some providers list with their films and series.</summary>
public static class Trailers
{
    static readonly Regex Id = new("^[A-Za-z0-9_-]{11}$");
    static readonly Regex InLink = new("(?:[?&]v=|youtu\\.be/|/embed/|/shorts/|/v/|/live/)([A-Za-z0-9_-]{11})(?![A-Za-z0-9_-])");
    static readonly Dictionary<string, bool> Known = new();
    static Task<CoreWebView2Environment>? _environment;

    /// <summary>The video's id. Providers send the id by itself or any kind of YouTube link.</summary>
    public static string? IdOf(string? text)
    {
        var t = text?.Trim() ?? "";
        if (Id.IsMatch(t)) return t;
        var m = InLink.Match(t);
        return m.Success ? m.Groups[1].Value : null;
    }

    /// <summary>Asks YouTube whether the video still exists and may be shown inside other apps.</summary>
    public static async Task<bool> Playable(string id)
    {
        if (Known.TryGetValue(id, out var known)) return known;
        try
        {
            using var r = await Http.Client.GetAsync($"https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D{id}");
            // Anything but a clear answer (too many requests, a server error) is asked again next time.
            if (r.IsSuccessStatusCode || (int)r.StatusCode is >= 400 and <= 404) Known[id] = r.IsSuccessStatusCode;
            return r.IsSuccessStatusCode;
        }
        catch (Exception e) when (e is HttpRequestException or TaskCanceledException) { return false; }
    }

    /// <summary>YouTube's player refused this one after all.</summary>
    public static void Refused(string id) => Known[id] = false;

    /// <summary>Whether Windows has the Edge web view the player needs (Windows 11 always does).</summary>
    public static bool Supported
    {
        get
        {
            try { return !string.IsNullOrEmpty(CoreWebView2Environment.GetAvailableBrowserVersionString()); }
            catch { return false; }
        }
    }

    public static Task<CoreWebView2Environment> Environment() => _environment ??= CoreWebView2Environment.CreateAsync(
        null, Path.Combine(Store.Root, "webview"), new CoreWebView2EnvironmentOptions("--autoplay-policy=no-user-gesture-required"));
}

/// <summary>
/// YouTube's own player in a web view. <see cref="Event"/> gets "playing", "time" (seconds), "ended", and
/// "failed" when YouTube won't play the video here or nothing has started after a while.
/// </summary>
sealed class TrailerPlayer : IDisposable
{
    // YouTube only plays for apps that say who they are, through the page's address.
    const string Origin = "https://com.azsaidi.shasha";

    readonly FrameworkElement _view;
    readonly IWebView2 _web;
    readonly DispatcherTimer _giveUp = new() { Interval = TimeSpan.FromSeconds(20) };
    readonly bool _controls;
    bool _done, _disposed, _muted;

    public event Action<string, int>? Event;
    public FrameworkElement View => _view;

    /// <param name="inPage">Drawn as part of the page (so it scrolls and clips with it) instead of in a window of its own.</param>
    public TrailerPlayer(string id, bool muted, bool controls, int start, bool inPage)
    {
        _muted = muted;
        _controls = controls;
        _view = inPage ? new WebView2CompositionControl() : new WebView2();
        _web = (IWebView2)_view;
        _web.DefaultBackgroundColor = System.Drawing.Color.Black;
        _view.FlowDirection = FlowDirection.LeftToRight;
        _view.Focusable = controls;
        _giveUp.Tick += (_, _) => Finish("failed");
        _giveUp.Start();
        _ = Start(id, start);
    }

    async Task Start(string id, int start)
    {
        try
        {
            await _web.EnsureCoreWebView2Async(await Trailers.Environment());
            if (_disposed) return;
            var core = _web.CoreWebView2;
            core.Settings.AreDevToolsEnabled = false;
            core.Settings.AreDefaultContextMenusEnabled = false;
            core.Settings.IsStatusBarEnabled = false;
            core.AddWebResourceRequestedFilter(Origin + "/*", CoreWebView2WebResourceContext.Document);
            core.WebResourceRequested += (_, e) => e.Response = core.Environment.CreateWebResourceResponse(
                new MemoryStream(Encoding.UTF8.GetBytes(Page(id, _muted, _controls, start))), 200, "OK", "Content-Type: text/html; charset=utf-8");
            core.WebMessageReceived += (_, e) =>
            {
                var parts = e.TryGetWebMessageAsString().Split(':');
                if (_done || parts.Length != 2 || !int.TryParse(parts[1], out var value)) return;
                switch (parts[0])
                {
                    case "playing": _giveUp.Stop(); Event?.Invoke("playing", 0); break;
                    case "time": Event?.Invoke("time", value); break;
                    case "ended" or "failed": Finish(parts[0]); break;
                }
            };
            // The YouTube logo and title open in the person's browser, not in here.
            core.NewWindowRequested += (_, e) =>
            {
                e.Handled = true;
                if (!e.IsUserInitiated || !e.Uri.StartsWith("https://")) return;
                try { System.Diagnostics.Process.Start(new System.Diagnostics.ProcessStartInfo { FileName = e.Uri, UseShellExecute = true }); } catch { }
            };
            core.NavigationStarting += (_, e) => { if (!e.Uri.StartsWith(Origin)) e.Cancel = true; };
            core.ProcessFailed += (_, _) => _view.Dispatcher.BeginInvoke(() => Finish("failed"));
            core.Navigate(Origin + "/trailer");
        }
        catch (Exception e)
        {
            if (_disposed) return;
            Trace.Write("trailer: " + e.Message);
            Finish("failed");
        }
    }

    public bool Muted
    {
        get => _muted;
        set
        {
            _muted = value;
            if (!_disposed && _web.CoreWebView2 != null) _ = _web.ExecuteScriptAsync($"sound({(value ? "false" : "true")})");
        }
    }

    void Finish(string what)
    {
        if (_done || _disposed) return;
        _done = true;
        _giveUp.Stop();
        Event?.Invoke(what, 0);
    }

    public void Dispose()
    {
        if (_disposed) return;
        _disposed = true;
        _giveUp.Stop();
        ((IDisposable)_view).Dispose();
    }

    static string Page(string id, bool muted, bool controls, int start) => $$"""
        <!doctype html><html><head><meta name="referrer" content="strict-origin-when-cross-origin">
        <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%;border:0}</style>
        </head><body><div id="p"></div><script>
        var p, ready = false, wanted = {{(muted ? "false" : "true")}};
        function tell(n, v) { chrome.webview.postMessage(n + ':' + (v | 0)) }
        function sound(on) { wanted = on; if (ready) { if (on) { p.unMute(); p.setVolume(100) } else p.mute() } }
        function onYouTubeIframeAPIReady() {
          p = new YT.Player('p', {
            width: '100%', height: '100%', videoId: '{{id}}', host: 'https://www.youtube-nocookie.com',
            playerVars: { autoplay: 1, mute: {{(muted ? 1 : 0)}}, controls: {{(controls ? 1 : 0)}}, playsinline: 1, rel: 0, fs: 0,
              disablekb: {{(controls ? 0 : 1)}}, iv_load_policy: 3, start: {{start}}, hl: '{{L10n.Code}}', origin: '{{Origin}}' },
            events: {
              onReady: function () { ready = true; sound(wanted); p.playVideo() },
              onStateChange: function (e) { if (e.data == 1) tell('playing', 0); if (e.data === 0) tell('ended', 0) },
              onError: function (e) { tell('failed', e.data) }
            }
          });
        }
        setInterval(function () { if (ready && p.getCurrentTime) tell('time', p.getCurrentTime()) }, 500);
        </script><script src="https://www.youtube.com/iframe_api" onerror="tell('failed', 0)"></script></body></html>
        """;
}

/// <summary>The trailer on a film or series page: nothing at all until there is one that plays.</summary>
public sealed class TrailerBox : StackPanel
{
    static readonly List<WeakReference<TrailerBox>> Open = new();
    string? _id;
    TrailerPlayer? _player;
    int _seconds;
    bool _closed;

    /// <summary>The Trailer button should appear or go.</summary>
    public event Action? Changed;

    public TrailerBox()
    {
        Visibility = Visibility.Collapsed;
        Open.Add(new WeakReference<TrailerBox>(this));
        // Another page or tab on top of this one.
        Unloaded += (_, _) => Stop();
    }

    /// <summary>There's a trailer that isn't playing on the page.</summary>
    public bool Offer => _id != null && _player == null;

    /// <summary>Something else is about to play.</summary>
    public static void StopAll()
    {
        foreach (var r in Open.ToList())
            if (r.TryGetTarget(out var box)) box.Stop(); else Open.Remove(r);
    }

    /// <summary>Looks up the trailer in <paramref name="link"/> and starts it by itself, without sound.</summary>
    public async void Look(string? link)
    {
        try
        {
            if (_id != null || Trailers.IdOf(link) is not { } id || !Trailers.Supported || !await Trailers.Playable(id) || _closed) return;
            _id = id;
            if (Store.Settings.AutoTrailers && PlayerWindow.Playing == null && IsLoaded) Play();
            Changed?.Invoke();
        }
        catch (Exception e) { Trace.Write("trailer: " + e.Message); }
    }

    void Play()
    {
        var player = _player = new TrailerPlayer(_id!, muted: true, controls: false, start: 0, inPage: true);
        player.Event += (what, value) =>
        {
            if (player != _player) return;
            if (what == "time") _seconds = value;
            else if (what == "ended") Stop();
            else if (what == "failed") { Trailers.Refused(_id!); _id = null; Stop(); }
        };
        var picture = new Border { Background = Brushes.Black, Child = player.View, Cursor = Cursors.Hand };
        picture.SetBinding(HeightProperty, new System.Windows.Data.Binding("ActualWidth") { Source = this, Converter = new Wide() });
        // Rounded like the poster.
        picture.SizeChanged += (_, e) => picture.Clip = new RectangleGeometry(new Rect(e.NewSize), 14, 14);
        picture.PreviewMouseLeftButtonUp += (_, e) => { e.Handled = true; FullScreen(); };
        var buttons = new WrapPanel { Margin = new Thickness(0, 10, 0, 0) };
        void Buttons()
        {
            buttons.Children.Clear();
            buttons.Children.Add(Small(player.Muted ? L("trailer_sound") : L("mute"), player.Muted ? "" : "", () => { player.Muted = !player.Muted; Buttons(); }));
            buttons.Children.Add(Small(L("full_screen"), "", FullScreen));
        }
        Buttons();
        Children.Clear();
        Children.Add(picture);
        Children.Add(buttons);
        Visibility = Visibility.Visible;
    }

    static Button Small(string label, string glyph, Action onClick)
    {
        var b = Kit.Button(label, onClick, glyph, "FlatButton");
        b.Margin = new Thickness(0, 0, 10, 10);
        return b;
    }

    public void FullScreen()
    {
        if (_id is not { } id) return;
        var from = _player == null ? 0 : _seconds;
        Stop();
        TrailerWindow.Show(id, from);
    }

    public void Stop()
    {
        if (_player == null && Visibility == Visibility.Collapsed) return;
        var player = _player;
        _player = null;
        Children.Clear();
        Visibility = Visibility.Collapsed;
        player?.Dispose();
        Changed?.Invoke();
    }

    public void Closed()
    {
        _closed = true;
        Stop();
    }

    sealed class Wide : System.Windows.Data.IValueConverter
    {
        public object Convert(object value, Type t, object p, System.Globalization.CultureInfo c) => (double)value * 9 / 16;
        public object ConvertBack(object value, Type t, object p, System.Globalization.CultureInfo c) => throw new NotSupportedException();
    }
}

/// <summary>The trailer full screen, with sound. Esc or the button at the top closes it.</summary>
sealed class TrailerWindow : Window
{
    readonly TrailerPlayer _player;

    TrailerWindow(string id, int start)
    {
        Title = L("trailer");
        Background = Brushes.Black;
        WindowStyle = WindowStyle.None;
        ResizeMode = ResizeMode.NoResize;
        ShowInTaskbar = false;
        FlowDirection = L10n.Direction;
        Owner = MainWindow.Current;
        // On the screen Shasha is on.
        WindowStartupLocation = WindowStartupLocation.CenterOwner;
        Loaded += (_, _) => WindowState = WindowState.Maximized;
        _player = new TrailerPlayer(id, muted: false, controls: true, start, inPage: false);
        _player.Event += (what, _) =>
        {
            if (what == "failed") Trailers.Refused(id);
            if (what is "ended" or "failed") Close();
        };
        var close = Kit.IconButton("", L("close"), Close);
        close.HorizontalAlignment = HorizontalAlignment.Right;
        close.Margin = new Thickness(6);
        var grid = new Grid();
        grid.RowDefinitions.Add(new RowDefinition { Height = GridLength.Auto });
        grid.RowDefinitions.Add(new RowDefinition());
        grid.Children.Add(close);
        Grid.SetRow(_player.View, 1);
        grid.Children.Add(_player.View);
        Content = grid;
        PreviewKeyDown += (_, e) => { if (e.Key == Key.Escape) { e.Handled = true; Close(); } };
        Closed += (_, _) => _player.Dispose();
    }

    public static void Show(string id, int start) => new TrailerWindow(id, start).Show();
}
