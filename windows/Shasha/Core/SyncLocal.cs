using System.Text.Json.Nodes;
using Shasha.Player;
using static Shasha.Core.Loc;

namespace Shasha.Core;

/// <summary>This device's data as rows of the Shasha account, and back. The row format is in supabase/SYNC.md.</summary>
public sealed class SyncLocal : ISyncLocal
{
    /// <summary>Changes from the account are being put in: saving them isn't a change made here.</summary>
    public bool Applying { get; private set; }

    static readonly Dictionary<HomeRow, string> RowNames = new()
    {
        [HomeRow.ContinueWatching] = "CONTINUE",
        [HomeRow.Downloads] = "DOWNLOADS",
        [HomeRow.FavouriteChannels] = "FAVOURITE_CHANNELS",
        [HomeRow.FavouriteVod] = "FAVOURITE_VOD",
        [HomeRow.RecentChannels] = "RECENT_CHANNELS",
        [HomeRow.NewMovies] = "NEW_MOVIES",
        [HomeRow.NewSeries] = "NEW_SERIES",
    };

    static readonly Dictionary<FavouriteSort, string> SortNames = new()
    {
        [FavouriteSort.Name] = "NAME",
        [FavouriteSort.NameDesc] = "NAME_DESC",
        [FavouriteSort.Newest] = "NEWEST",
        [FavouriteSort.Oldest] = "OLDEST",
    };

    static bool Is(string id, string prefix) => id.StartsWith(prefix, StringComparison.Ordinal);
    static long Ms(DateTime time) => new DateTimeOffset(time.ToUniversalTime()).ToUnixTimeMilliseconds();
    static double Round(float v) => Math.Round(v, 3);
    static string RowText(IEnumerable<HomeRow> rows) => string.Join(",", rows.Select(r => RowNames[r]));
    static string ItemId(string kind, string rid, StreamItem f) => $"{kind}:{rid}:{f.Type.ToString().ToUpperInvariant()}:{f.Id}";
    static string FavId(string rid, StreamItem f) => ItemId("fav", rid, f);
    static string HideId(string rid, StreamItem f) => ItemId("hide", rid, f);
    static string HistId(string rid, WatchEntry h) => $"hist:{rid}:{h.Kind.ToString().ToUpperInvariant()}:{h.StreamId}";
    static string SearchId(string q) => "search:" + q.ToLowerInvariant();

    /// <summary>No file at all is normal on a new device, but not once playlists have synced.</summary>
    public List<Account>? Accounts(SyncState state) => Store.ReadableAccounts(out var missing) ?? (missing && state.Profiles.Count == 0 ? new() : null);

    public List<SyncItem>? Snapshot(SyncState state)
    {
        var accounts = Accounts(state);
        if (accounts == null) return null;
        var items = new List<SyncItem>();
        foreach (var acc in accounts)
        {
            if (!state.Profiles.TryGetValue(acc.Id, out var rid)) continue;
            items.Add(new SyncItem($"profile:{rid}", new JsonObject()
                .With("name", acc.Name).With("server", acc.Server).With("username", acc.Username).With("password", acc.Password), 1));
            var data = Store.ReadableAccountData(acc.Id, out var missing);
            if (data == null)
            {
                if (!missing) return null;
                // Lost here but not in the account: fetch it again instead of deleting it there.
                if (state.Rows.Keys.Any(id => !Is(id, "profile:") && SyncEngine.ProfileOf(id) == rid)) SyncEngine.Reset(state);
                continue;
            }
            foreach (var f in data.Favourites) items.Add(new SyncItem(FavId(rid, f), FavData(f), 0));
            foreach (var f in data.Hidden) items.Add(new SyncItem(HideId(rid, f), FavData(f), 0));
            foreach (var h in data.History) items.Add(new SyncItem(HistId(rid, h), HistData(h), Math.Max(2, Ms(h.UpdatedAt))));
        }
        foreach (var q in Store.Settings.Searches) items.Add(new SyncItem(SearchId(q), new JsonObject().With("text", q), 0));
        foreach (var (key, s) in Store.Settings.ClaritySettings)
            items.Add(new SyncItem("clarity:" + key, s == null ? new JsonObject { ["off"] = true } : new JsonObject
            {
                ["dialogue"] = Round(s.Dialogue), ["air"] = Round(s.Air), ["treble"] = Round(s.Treble), ["mud"] = Round(s.Mud),
                ["focus"] = Round(s.Focus), ["tame"] = Round(s.Tame), ["balance"] = Round(s.Balance),
            }, 1));
        Setting("hideAdult", Store.Settings.HideAdult, true);
        Setting("downloadWhileWatching", Store.Settings.DownloadWhileWatching, true);
        Setting("autoTrailers", Store.Settings.AutoTrailers, true);
        Setting("autoRefreshDays", Store.Settings.AutoRefreshDays, 7);
        Setting("favouriteSort", SortNames[HomeLayout.FavouriteSort], "NAME");
        Setting("homeRows", RowText(HomeLayout.Rows), RowText(HomeLayout.DefaultRows));
        Setting("homeHidden", RowText(HomeLayout.Hidden), "");
        return items;

        // One never touched isn't sent, so it can't override a choice made on another device.
        void Setting<T>(string name, T value, T normal)
        {
            var id = "setting:" + name;
            if (Equals(value, normal) && !state.Rows.ContainsKey(id)) return;
            items.Add(new SyncItem(id, new JsonObject { ["value"] = JsonValue.Create(value) }, 1));
        }
    }

    static JsonObject FavData(StreamItem f) => new JsonObject()
        .With("name", f.Name).With("icon", f.Icon).With("categoryId", f.CategoryId).With("ext", f.Ext)
        .With("rating", f.Rating).With("added", f.Added).With("year", f.Year);

    static JsonObject HistData(WatchEntry h)
    {
        var o = new JsonObject().With("title", h.Title).With("subtitle", h.Subtitle).With("image", h.Image).With("ext", h.Ext)
            .With("seriesId", h.SeriesId).With("seriesName", h.SeriesName);
        o["pos"] = Math.Round(h.Position, 3);
        o["dur"] = Math.Round(h.Duration, 3);
        o["finished"] = h.Finished;
        o["upNext"] = h.UpNext;
        o["at"] = Ms(h.UpdatedAt);
        return o;
    }

    public void Apply(IReadOnlyList<CloudRow> rows, SyncState state)
    {
        Applying = true;
        try
        {
            var before = state.Profiles.Count;
            var edited = Profiles(rows, state);
            var added = state.Profiles.Count > before;
            foreach (var (localId, rid) in state.Profiles.ToList()) Data(localId, rid, rows, state);
            if (edited != null) Session.AccountEdited(edited, null);
            Searches(rows, state);
            Settings(rows);
            // Signed in on a device with nothing on it: open the playlist that just arrived.
            if (added && Session.Account == null && Store.Accounts is { Count: 1 } only) Session.Open(only[0]);
        }
        finally { Applying = false; }
    }

    /// <summary>Adds, edits and removes playlists. Returns the open one if its details changed.</summary>
    static Account? Profiles(IReadOnlyList<CloudRow> rows, SyncState state)
    {
        Account? edited = null;
        foreach (var r in rows.Where(r => Is(r.Id, "profile:")))
        {
            var rid = r.Id["profile:".Length..];
            var localId = state.Profiles.FirstOrDefault(p => p.Value == rid).Key;
            if (r.Deleted)
            {
                SyncEngine.DropProfile(state, rid);
                if (Store.Accounts.FirstOrDefault(a => a.Id == localId) is not { } gone) continue;
                var open = Session.Account?.Id == gone.Id;
                Store.Remove(gone);
                if (!open) continue;
                if (Store.Accounts.FirstOrDefault() is { } next) Session.Open(next); else Session.Close();
                continue;
            }
            if (r.Data?.Text("server") is not { } server || r.Data.Text("username") is not { } username) continue;
            var acc = new Account
            {
                Id = localId ?? Guid.NewGuid().ToString(),
                Name = r.Data.Text("name") ?? L("default_playlist"),
                Server = server,
                Username = username,
                Password = r.Data.Text("password") ?? "",
            };
            state.Profiles[acc.Id] = rid;
            Store.Upsert(acc);
            if (Session.Account?.Id == acc.Id) edited = acc;
        }
        return edited;
    }

    static void Data(string localId, string rid, IReadOnlyList<CloudRow> rows, SyncState state)
    {
        string fav = $"fav:{rid}:", hide = $"hide:{rid}:", hist = $"hist:{rid}:";
        var favRows = rows.Where(r => Is(r.Id, fav)).ToList();
        var hideRows = rows.Where(r => Is(r.Id, hide)).ToList();
        var histRows = rows.Where(r => Is(r.Id, hist)).ToList();
        if (favRows.Count == 0 && hideRows.Count == 0 && histRows.Count == 0) return;
        var data = Store.LoadAccountData(localId);
        // A list of titles with the changes put in, newest first.
        List<StreamItem> Merged(List<StreamItem> list, List<CloudRow> changes, string prefix, Func<StreamItem, string> id)
        {
            if (changes.Count == 0) return list;
            var changed = changes.Select(r => r.Id).ToHashSet();
            return list.Where(f => !changed.Contains(id(f)))
                .Concat(changes.Select(r => Title(r, prefix)).OfType<StreamItem>())
                .OrderByDescending(f => state.Rows.TryGetValue(id(f), out var row) ? row.At : 0).ToList();
        }
        data.Favourites = Merged(data.Favourites, favRows, fav, f => FavId(rid, f));
        data.Hidden = Merged(data.Hidden, hideRows, hide, f => HideId(rid, f));
        if (histRows.Count > 0)
        {
            var changed = histRows.Select(r => r.Id).ToHashSet();
            data.History = Session.Trimmed(data.History.Where(h => !changed.Contains(HistId(rid, h)))
                .Concat(histRows.Select(r => History(r, hist)).OfType<WatchEntry>())
                .OrderByDescending(h => h.UpdatedAt).ToList());
        }
        Store.SaveAccountData(localId, data);
        Session.DataSynced(localId, data);
    }

    public string? OpenAccount => Session.Account?.Id;

    public void Merge(Account keep, Account other, string rid, IReadOnlySet<string> take, IReadOnlySet<string> drop, SyncState state)
    {
        Applying = true;
        try
        {
            AccountData mine = Store.LoadAccountData(keep.Id), theirs = Store.LoadAccountData(other.Id);
            IEnumerable<T> Both<T>(List<T> a, List<T> b, Func<T, string> id) =>
                a.Where(x => !take.Contains(id(x)) && !drop.Contains(id(x))).Concat(b.Where(x => take.Contains(id(x))));
            List<StreamItem> Newest(List<StreamItem> a, List<StreamItem> b, Func<StreamItem, string> id) =>
                Both(a, b, id).OrderByDescending(f => state.Rows.TryGetValue(id(f), out var row) ? row.At : 0).ToList();
            mine.Favourites = Newest(mine.Favourites, theirs.Favourites, f => FavId(rid, f));
            mine.Hidden = Newest(mine.Hidden, theirs.Hidden, f => HideId(rid, f));
            mine.History = Session.Trimmed(Both(mine.History, theirs.History, h => HistId(rid, h)).OrderByDescending(h => h.UpdatedAt).ToList());
            Store.SaveAccountData(keep.Id, mine);
            Session.DataSynced(keep.Id, mine);
            Downloads.AccountMerged(other.Id, keep.Id);
            Store.Upsert(keep);
            Store.Remove(other);
            Session.AccountEdited(keep, null);
        }
        finally { Applying = false; }
    }

    /// <summary>"MOVIE:123" → its two parts.</summary>
    static bool Split<T>(string id, string prefix, out T kind, out string streamId) where T : struct, Enum
    {
        var rest = id[prefix.Length..];
        var colon = rest.IndexOf(':');
        kind = default;
        streamId = colon > 0 ? rest[(colon + 1)..] : "";
        return streamId.Length > 0 && Enum.TryParse(rest[..colon], true, out kind) && Enum.IsDefined(kind);
    }

    /// <summary>A favourite or a title hidden from Home.</summary>
    static StreamItem? Title(CloudRow r, string prefix)
    {
        if (r.Deleted || r.Data is not { } d || !Split<ContentType>(r.Id, prefix, out var type, out var id)) return null;
        return new StreamItem
        {
            Id = id, Type = type, Name = d.Text("name") ?? "", Icon = d.Text("icon"), CategoryId = d.Text("categoryId"), Ext = d.Text("ext"),
            Rating = d.Text("rating"), Added = (long?)d.Number("added"), Year = (int?)d.Number("year"),
        };
    }

    static WatchEntry? History(CloudRow r, string prefix)
    {
        if (r.Deleted || r.Data is not { } d || !Split<WatchKind>(r.Id, prefix, out var kind, out var id)) return null;
        return new WatchEntry
        {
            Kind = kind, StreamId = id, Title = d.Text("title") ?? "", Subtitle = d.Text("subtitle"), Image = d.Text("image"), Ext = d.Text("ext"),
            SeriesId = d.Text("seriesId"), SeriesName = d.Text("seriesName"), Position = d.Number("pos") ?? 0, Duration = d.Number("dur") ?? 0,
            Finished = d.Flag("finished") ?? false, UpNext = d.Flag("upNext") ?? false,
            UpdatedAt = DateTimeOffset.FromUnixTimeMilliseconds((long)(d.Number("at") ?? r.ChangedAt)).UtcDateTime,
        };
    }

    static void Searches(IReadOnlyList<CloudRow> rows, SyncState state)
    {
        var changed = rows.Where(r => Is(r.Id, "search:")).ToDictionary(r => r.Id);
        if (changed.Count == 0) return;
        Session.SetSearches(Store.Settings.Searches.Where(q => !changed.ContainsKey(SearchId(q)))
            .Concat(changed.Values.Where(r => !r.Deleted).Select(r => r.Data?.Text("text")).OfType<string>())
            .OrderByDescending(q => state.Rows.TryGetValue(SearchId(q), out var row) ? row.At : 0).Take(10).ToList());
    }

    static void Settings(IReadOnlyList<CloudRow> rows)
    {
        foreach (var r in rows)
        {
            if (r.Deleted || r.Data is not { } d) continue;
            if (Is(r.Id, "clarity:"))
            {
                float F(string k) => (float)(d.Number(k) ?? 0);
                Store.SetClarity(r.Id["clarity:".Length..], d.Flag("off") == true ? null
                    : new ClaritySettings(F("dialogue"), F("air"), F("treble"), F("mud"), F("focus"), F("tame"), F("balance")));
                continue;
            }
            switch (r.Id)
            {
                case "setting:hideAdult" when d.Flag("value") is { } v && v != Session.HideAdult:
                    Session.SetHideAdult(v);
                    break;
                case "setting:downloadWhileWatching" when d.Flag("value") is { } v:
                    Store.Settings.DownloadWhileWatching = v;
                    break;
                case "setting:autoTrailers" when d.Flag("value") is { } v:
                    Store.Settings.AutoTrailers = v;
                    break;
                case "setting:autoRefreshDays" when d.Number("value") is { } v:
                    Store.Settings.AutoRefreshDays = (int)v;
                    break;
                case "setting:favouriteSort" when SortNames.ContainsValue(d.Text("value") ?? ""):
                    var sort = SortNames.First(p => p.Value == d.Text("value")).Key;
                    if (sort != HomeLayout.FavouriteSort) HomeLayout.SortFavouritesBy(sort);
                    break;
                case "setting:homeRows" when d.Text("value") is { } v && v != RowText(HomeLayout.Rows):
                    HomeLayout.Save(HomeLayout.WithNewRows(RowNames.Where(p => v.Split(',').Contains(p.Value))
                        .OrderBy(p => Array.IndexOf(v.Split(','), p.Value)).Select(p => p.Key).ToList()));
                    break;
                // (Empty when every row shows again.)
                case "setting:homeHidden" when (d.Text("value") ?? "") is var v && v != RowText(HomeLayout.Hidden):
                    HomeLayout.SetHidden(RowNames.Where(p => v.Split(',').Contains(p.Value)).Select(p => p.Key));
                    break;
            }
        }
        Store.SaveSettings();
    }
}
