using System.Globalization;

namespace Shasha.Core;

/// <summary>The rows on the Home page. Which ones show, and their order, is chosen in Settings.</summary>
public enum HomeRow { ContinueWatching, Downloads, FavouriteChannels, FavouriteVod, RecentChannels, NewMovies, NewSeries }

/// <summary>How favourites are listed (Favourites page and the Home rows).</summary>
public enum FavouriteSort { Name, NameDesc, Newest, Oldest }

/// <summary>Home row order and favourites order, saved in the settings. Same as the Android and iPhone apps.</summary>
public static class HomeLayout
{
    /// <summary>Favourites straight after Continue watching.</summary>
    public static readonly IReadOnlyList<HomeRow> DefaultRows = Enum.GetValues<HomeRow>();

    public static event Action? Changed;

    public static IReadOnlyList<HomeRow> Rows
    {
        get
        {
            var saved = (Store.Settings.HomeRows ?? new List<string>())
                .Select(n => Enum.TryParse<HomeRow>(n, out var r) ? (HomeRow?)r : null)
                .Where(r => r != null).Select(r => r!.Value);
            return WithNewRows(saved.ToList());
        }
    }

    /// <summary>
    /// A saved order from before Downloads was a row: it goes after Continue watching (where it always
    /// showed); other rows added in later versions go to the end.
    /// </summary>
    public static List<HomeRow> WithNewRows(List<HomeRow> saved)
    {
        if (saved.Count > 0 && !saved.Contains(HomeRow.Downloads)) saved.Insert(saved.IndexOf(HomeRow.ContinueWatching) + 1, HomeRow.Downloads);
        return saved.Concat(DefaultRows).Distinct().ToList();
    }


    /// <summary>Rows the person doesn't want on Home.</summary>
    public static IReadOnlyList<HomeRow> Hidden => DefaultRows.Where(r => Store.Settings.HomeHidden.Contains(r.ToString())).ToList();

    public static bool IsShown(HomeRow row) => !Store.Settings.HomeHidden.Contains(row.ToString());

    public static void SetShown(HomeRow row, bool shown) =>
        SetHidden(shown ? Hidden.Where(r => r != row) : Hidden.Append(row));

    public static void SetHidden(IEnumerable<HomeRow> rows)
    {
        Store.Settings.HomeHidden = rows.Select(r => r.ToString()).Distinct().ToList();
        Store.SaveSettings();
        Changed?.Invoke();
    }

    public static FavouriteSort FavouriteSort =>
        Enum.TryParse<FavouriteSort>(Store.Settings.FavouriteSort, out var s) ? s : FavouriteSort.Name;

    public static string TitleKey(HomeRow row) => row switch
    {
        HomeRow.ContinueWatching => "continue_watching",
        HomeRow.Downloads => "tab_downloads",
        HomeRow.FavouriteChannels => "favourite_channels",
        HomeRow.FavouriteVod => "favourite_vod",
        HomeRow.RecentChannels => "recent_channels",
        HomeRow.NewMovies => "new_movies",
        _ => "new_series",
    };

    public static string LabelKey(FavouriteSort sort) => sort switch
    {
        FavouriteSort.Name => "sort_name",
        FavouriteSort.NameDesc => "sort_name_desc",
        FavouriteSort.Newest => "sort_fav_newest",
        _ => "sort_fav_oldest",
    };

    /// <summary>Moves <paramref name="row"/> up (-1) or down (+1).</summary>
    public static void Move(HomeRow row, int delta)
    {
        var list = Rows.ToList();
        var from = list.IndexOf(row);
        var to = from + delta;
        if (from < 0 || to < 0 || to >= list.Count) return;
        list.RemoveAt(from);
        list.Insert(to, row);
        Save(list);
    }

    public static void Reset()
    {
        Store.Settings.HomeHidden = new();
        Save(DefaultRows.ToList());
    }

    public static void Save(List<HomeRow> list)
    {
        Store.Settings.HomeRows = list.Select(r => r.ToString()).ToList();
        Store.SaveSettings();
        Changed?.Invoke();
    }

    public static void SortFavouritesBy(FavouriteSort sort)
    {
        Store.Settings.FavouriteSort = sort.ToString();
        Store.SaveSettings();
        Changed?.Invoke();
    }

    /// <summary>
    /// Favourites in the chosen order. The saved list keeps the newest first; names compare the way
    /// people read them (accents and Arabic included), ignoring case.
    /// </summary>
    public static List<StreamItem> SortedFavourites(this IEnumerable<StreamItem> items, FavouriteSort? sort = null)
    {
        var byName = StringComparer.Create(CultureInfo.CurrentCulture, ignoreCase: true);
        return (sort ?? FavouriteSort) switch
        {
            FavouriteSort.Name => items.OrderBy(i => i.Name.Trim(), byName).ToList(),
            FavouriteSort.NameDesc => items.OrderByDescending(i => i.Name.Trim(), byName).ToList(),
            FavouriteSort.Oldest => items.Reverse().ToList(),
            _ => items.ToList(),
        };
    }
}
