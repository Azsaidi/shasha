using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using Shasha.Core;
using static Shasha.Core.Loc;

namespace Shasha.UI;

/// <summary>Search, Continue watching, recent channels, favourites and what's new.</summary>
public sealed class HomePage : Page
{
    readonly StackPanel _sections = new() { Margin = new Thickness(32, 24, 32, 32) };
    readonly TextBox _search;
    readonly ScrollViewer _scroll;
    bool _dirty = true;

    public HomePage()
    {
        _search = Kit.Field(L("home_search_hint"));
        _search.MaxWidth = 640;
        _search.HorizontalAlignment = HorizontalAlignment.Left;
        _search.KeyDown += (_, e) =>
        {
            if (e.Key == Key.Enter && _search.Text.Trim().Length > 0)
            {
                MainWindow.Push(new SearchPage(_search.Text.Trim()));
                _search.Text = "";
            }
        };
        var top = new StackPanel { Margin = new Thickness(32, 28, 32, 0) };
        top.Children.Add(Kit.WithProfile(Kit.Text(L("tab_home"), "H1")));
        _search.Margin = new Thickness(0, 16, 0, 0);
        top.Children.Add(_search);
        var all = new StackPanel();
        all.Children.Add(top);
        all.Children.Add(_sections);
        _scroll = new ScrollViewer { Content = all, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        Content = _scroll;

        Session.HistoryChanged += MarkDirty;
        Session.FavouritesChanged += MarkDirty;
        Session.HiddenChanged += MarkDirty;
        Session.ListsChanged += MarkDirty;
        HomeLayout.Changed += MarkDirty;
        Downloads.Changed += OnDownloads;
    }

    public override TextBox? SearchBox => _search;

    void MarkDirty()
    {
        _dirty = true;
        if (IsVisible) Build();
    }

    string _downloadsShown = "";
    void OnDownloads()
    {
        // Rebuilt when one is added, removed, finishes or fails (not on every progress tick).
        var now = string.Join(",", Downloads.Items.Select(i => i.Key + ":" + (Downloads.StatusOf(i)?.State.ToString() ?? "")));
        if (now != _downloadsShown) { _downloadsShown = now; MarkDirty(); }
    }

    public override void Shown()
    {
        if (_dirty) Build();
    }

    public override void Closed()
    {
        Session.HistoryChanged -= MarkDirty;
        Session.FavouritesChanged -= MarkDirty;
        Session.HiddenChanged -= MarkDirty;
        Session.ListsChanged -= MarkDirty;
        HomeLayout.Changed -= MarkDirty;
        Downloads.Changed -= OnDownloads;
    }

    async void Build()
    {
        _dirty = false;
        var offset = _scroll.VerticalOffset;
        _sections.Children.Clear();

        // The rows chosen in Settings, in their order (favourites after Continue watching by default). Each row
        // has its own slot, so the new-items rows, which load later, still land in their place.
        var slots = new Dictionary<HomeRow, StackPanel>();
        // What's downloaded or downloading: after Continue watching (first with that row hidden), only when there is something.
        var downloadsSlot = new StackPanel();
        var rows = HomeLayout.Rows.Where(HomeLayout.IsShown).ToList();
        if (!rows.Contains(HomeRow.ContinueWatching)) _sections.Children.Add(downloadsSlot);
        foreach (var row in rows)
        {
            slots[row] = new StackPanel();
            _sections.Children.Add(slots[row]);
            if (row == HomeRow.ContinueWatching) _sections.Children.Add(downloadsSlot);
        }
        var downloads = Downloads.Items.OrderByDescending(i => i.AddedAt).ToList();
        if (downloads.Count > 0)
            AddShelf(downloadsSlot, L("tab_downloads"), "PosterTemplate", downloads.Select((d, i) => DownloadCard(d, i)).ToList(),
                (c, _) =>
                {
                    var d = (DownloadItem)c.Model!;
                    if (Downloads.IsDownloaded(d.Kind, d.StreamId)) Playback.Downloaded(d);
                    else MainWindow.Current?.SwitchTab("downloads");
                },
                _ => null);
        var favourites = Session.Favourites.Where(f => !Session.IsHidden(f)).SortedFavourites();

        var cont = Session.ContinueWatching().Where(e => !Session.IsHidden(e)).ToList();
        if (cont.Count > 0 && slots.ContainsKey(HomeRow.ContinueWatching))
            AddShelf(slots[HomeRow.ContinueWatching], L("continue_watching"), "WideTemplate", cont.Select((e, i) => ItemActions.Card(e, i)).ToList(),
                (c, _) => ItemActions.Open((WatchEntry)c.Model!), c => ItemActions.HomeMenu((WatchEntry)c.Model!));

        var recent = Session.RecentChannels().Where(e => !Session.IsHidden(e)).ToList();
        if (recent.Count > 0 && slots.ContainsKey(HomeRow.RecentChannels))
            AddShelf(slots[HomeRow.RecentChannels], L("recent_channels"), "ChannelTileTemplate",
                recent.Select((e, i) => new CardVM { Title = e.Title, Image = e.Image, Model = e, Index = i }).ToList(),
                (c, _) => Playback.RecentChannels(recent, c.Index), c => ItemActions.HomeMenu((WatchEntry)c.Model!));

        var favChannels = favourites.Where(f => f.Type == ContentType.Live).ToList();
        if (favChannels.Count > 0 && slots.ContainsKey(HomeRow.FavouriteChannels))
            AddShelf(slots[HomeRow.FavouriteChannels], L("favourite_channels"), "ChannelTileTemplate", favChannels.Select((f, i) => ItemActions.Card(f, i)).ToList(),
                (c, _) => ItemActions.Open((StreamItem)c.Model!, favChannels), c => ItemActions.HomeMenu((StreamItem)c.Model!, favChannels));

        var favVod = favourites.Where(f => f.Type != ContentType.Live).ToList();
        if (favVod.Count > 0 && slots.ContainsKey(HomeRow.FavouriteVod))
            AddShelf(slots[HomeRow.FavouriteVod], L("favourite_vod"), "PosterTemplate", favVod.Select((f, i) => ItemActions.Card(f, i)).ToList(),
                (c, _) => ItemActions.Open((StreamItem)c.Model!), c => ItemActions.HomeMenu((StreamItem)c.Model!));

        _ = Dispatcher.InvokeAsync(() => _scroll.ScrollToVerticalOffset(offset), System.Windows.Threading.DispatcherPriority.Loaded);

        // Recently added (needs the lists, which may still be loading).
        foreach (var (type, row, title) in new[] { (ContentType.Movie, HomeRow.NewMovies, L("new_movies")), (ContentType.Series, HomeRow.NewSeries, L("new_series")) })
        {
            if (!slots.ContainsKey(row)) continue;
            Library lib;
            try { lib = await Session.Load(type); }
            catch { continue; }
            if (_dirty) return;
            var items = Session.FilterAdult(lib, Session.HideAdult).Items
                .Where(i => i.Added != null && !Session.IsHidden(i)).OrderByDescending(i => i.Added).Take(24).ToList();
            if (items.Count == 0) continue;
            AddShelf(slots[row], title, "PosterTemplate", items.Select((f, i) => ItemActions.Card(f, i)).ToList(),
                (c, _) => ItemActions.Open((StreamItem)c.Model!), c => ItemActions.HomeMenu((StreamItem)c.Model!));
        }

        if (slots.Values.All(s => s.Children.Count == 0) && downloadsSlot.Children.Count == 0)
            _sections.Children.Add(Kit.Message(Kit.Logo(64), L("app_name"), L("home_empty")));
    }

    /// <summary>A download as a poster: the episode, or how it's getting on.</summary>
    static CardVM DownloadCard(DownloadItem d, int index)
    {
        var status = Downloads.StatusOf(d);
        var done = Downloads.IsDownloaded(d.Kind, d.StreamId);
        var episode = d.Kind == WatchKind.Episode && d.Season > 0 ? $"S{d.Season} E{d.Episode}" : null;
        var line = done ? episode : string.Join(" · ", new[] { episode, Downloads.StatusText(status) }.Where(x => !string.IsNullOrEmpty(x)));
        return new CardVM
        {
            Title = d.Kind == WatchKind.Episode ? d.SeriesName ?? d.Title : d.Title,
            Subtitle = line,
            Image = d.Image,
            Progress = done ? 0 : Math.Max(status?.Fraction ?? 0, 0.01),
            Downloaded = done,
            Model = d,
            Index = index,
        };
    }

    static void AddShelf(StackPanel slot, string title, string template, List<CardVM> cards, Action<CardVM, string?> click, Func<CardVM, ContextMenu?> menu)
    {
        var header = Kit.Text(title, "H2");
        header.Margin = new Thickness(0, 22, 0, 12);
        var shelf = Kit.Shelf(template, cards);
        ItemActions.Wire(shelf, click, menu);
        slot.Children.Add(header);
        slot.Children.Add(shelf);
    }
}

/// <summary>Searches channels, films and series at once.</summary>
public sealed class SearchPage : Page
{
    readonly TextBox _box;
    readonly StackPanel _results = new();
    CancellationTokenSource? _cts;
    readonly System.Windows.Threading.DispatcherTimer _debounce = new() { Interval = TimeSpan.FromMilliseconds(300) };

    public SearchPage(string query)
    {
        _box = Kit.Field(L("search_everything"), query);
        _box.MaxWidth = 640;
        _box.HorizontalAlignment = HorizontalAlignment.Left;
        _box.TextChanged += (_, _) => { _debounce.Stop(); _debounce.Start(); };
        _box.KeyDown += (_, e) => { if (e.Key == Key.Enter) { _debounce.Stop(); Run(true); } };
        _debounce.Tick += (_, _) => { _debounce.Stop(); Run(false); };
        var col = new StackPanel { Margin = new Thickness(32, 12, 32, 32) };
        col.Children.Add(_box);
        _results.Margin = new Thickness(0, 8, 0, 0);
        col.Children.Add(_results);
        Content = new ScrollViewer { Content = col, VerticalScrollBarVisibility = ScrollBarVisibility.Auto };
        Loaded += (_, _) => { _box.Focus(); _box.CaretIndex = _box.Text.Length; };
        Run(true);
    }

    public override string Title => L("search");
    public override TextBox? SearchBox => _box;
    public override void Closed() => _cts?.Cancel();

    async void Run(bool remember)
    {
        _cts?.Cancel();
        var cts = _cts = new CancellationTokenSource();
        var q = _box.Text.Trim();
        _results.Children.Clear();
        if (q.Length == 0)
        {
            ShowRecent();
            return;
        }
        if (remember) Session.RememberSearch(q);
        _results.Children.Add(Kit.Text(L("searching"), "Caption"));
        var found = 0;
        var sections = new List<(string, List<StreamItem>, ContentType)>();
        foreach (var type in new[] { ContentType.Live, ContentType.Movie, ContentType.Series })
        {
            Library lib;
            try { lib = await Session.Load(type); }
            catch { continue; }
            if (cts.IsCancellationRequested) return;
            var hide = Session.HideAdult;
            var matches = await Task.Run(() => Match(Session.FilterAdult(lib, hide).Items, q), cts.Token).ContinueWith(t => t.IsCompletedSuccessfully ? t.Result : new());
            if (cts.IsCancellationRequested) return;
            sections.Add((L(type.TitleKey()), matches, type));
            found += matches.Count;
        }
        _results.Children.Clear();
        // An actor's or director's name: their films and series, looked up online (Wikidata) while the
        // title matches show.
        var personSlot = new StackPanel();
        _results.Children.Add(personSlot);
        if (PeopleSearch.LooksUp(q)) _ = ShowPerson(q, personSlot, cts, found == 0);
        else if (found == 0)
        {
            _results.Children.Add(Kit.Message("\uE721", L("nothing_found", q)));
            return;
        }
        foreach (var (title, items, type) in sections.Where(s => s.Item2.Count > 0))
        {
            var header = Kit.Text($"{title} ({items.Count})", "H2");
            header.Margin = new Thickness(0, 22, 0, 12);
            _results.Children.Add(header);
            var shown = items.Take(60).ToList();
            var shelf = Kit.Shelf(type == ContentType.Live ? "ChannelTileTemplate" : "PosterTemplate", shown.Select((s, i) => ItemActions.Card(s, i)).ToList());
            ItemActions.Wire(shelf, (c, _) => ItemActions.Open((StreamItem)c.Model!, type == ContentType.Live ? shown : null),
                c => ItemActions.Menu((StreamItem)c.Model!, type == ContentType.Live ? shown : null));
            _results.Children.Add(shelf);
        }
    }

    async Task ShowPerson(string q, StackPanel slot, CancellationTokenSource cts, bool nothingElse)
    {
        var looking = Kit.Text(L("looking_for_people", q), "Caption");
        looking.Margin = new Thickness(0, 16, 0, 0);
        slot.Children.Add(looking);
        PersonWorks? person = null;
        try
        {
            var hide = Session.HideAdult;
            var movies = Session.FilterAdult(await Session.Load(ContentType.Movie), hide).Items.ToList();
            var series = Session.FilterAdult(await Session.Load(ContentType.Series), hide).Items.ToList();
            if (cts.IsCancellationRequested) return;
            person = await PeopleSearch.Find(q, movies, series);
        }
        catch { }
        if (cts.IsCancellationRequested) return;
        slot.Children.Clear();
        if (person == null)
        {
            if (nothingElse) slot.Children.Add(Kit.Message("\uE721", L("nothing_found", q)));
            return;
        }
        var header = Kit.Text(L("with_person", person.Name), "H2");
        header.Margin = new Thickness(0, 22, 0, 12);
        slot.Children.Add(header);
        var shown = person.Items.Take(60).ToList();
        var shelf = Kit.Shelf("PosterTemplate", shown.Select((s, i) => ItemActions.Card(s, i)).ToList());
        ItemActions.Wire(shelf, (c, _) => ItemActions.Open((StreamItem)c.Model!, null), c => ItemActions.Menu((StreamItem)c.Model!, null));
        slot.Children.Add(shelf);
    }

    /// <summary>Forgiving search (typos, word order, punctuation); the best matches come first.</summary>
    public static List<StreamItem> Match(IEnumerable<StreamItem> items, string query) =>
        SearchQuery.Search(items, query, i => i.Name);

    void ShowRecent()
    {
        if (Session.Searches.Count == 0) return;
        var header = Kit.Text(L("recent_searches"), "H2");
        header.Margin = new Thickness(0, 22, 0, 12);
        _results.Children.Add(header);
        var wrap = new WrapPanel();
        foreach (var s in Session.Searches)
        {
            var chip = Kit.Button(s, () => { _box.Text = s; Run(true); }, "\uE81C");
            chip.Margin = new Thickness(0, 0, 8, 8);
            chip.Height = 34;
            chip.ContextMenu = Kit.Menu(("\uE711", L("remove_search"), () => { Session.RemoveSearch(s); Run(false); }));
            wrap.Children.Add(chip);
        }
        _results.Children.Add(wrap);
    }
}
