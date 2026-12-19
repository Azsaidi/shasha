using System.Collections.Concurrent;
using System.Globalization;
using System.Net.Http;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;

namespace Shasha.Core;

/// <summary>A person found by a search, and what of theirs is in the library.</summary>
public sealed record PersonWorks(string Name, List<StreamItem> Items);

/// <summary>
/// Search by actor or director. Providers' lists have no cast, so the person's films and series come from
/// Wikidata (free, no key) and are matched to the library by title (English or Arabic) and year.
/// Wikidata's search API, not its query service: that took 30+ seconds or failed.
/// </summary>
public static class PeopleSearch
{
    const string Api = "https://www.wikidata.org/w/api.php?format=json&";
    const int MaxWorks = 200;

    static readonly HttpClient Client = MakeClient();
    static HttpClient MakeClient()
    {
        var c = new HttpClient { Timeout = TimeSpan.FromSeconds(12) };
        c.DefaultRequestHeaders.UserAgent.ParseAdd("Shasha/1.1 (IPTV player app)");
        return c;
    }

    sealed record Work(List<string> Keys, int? Year, bool IsSeries);
    sealed record Credits(string Name, List<Work> Works);
    sealed record Index(string Sign, Dictionary<string, List<StreamItem>> ByKey);

    static Task<Index> _films = Task.FromResult(new Index("", new()));
    static Task<Index> _shows = Task.FromResult(new Index("", new()));
    static string _filmsSign = "", _showsSign = "";
    static readonly object Lock = new();
    /// <summary>Looked-up queries; null credits when the query names nobody.</summary>
    static readonly ConcurrentDictionary<string, Credits?> Lookups = new();

    /// <summary>Whether Find would look the query up (so the page can show it's looking).</summary>
    public static bool LooksUp(string query)
    {
        var q = query.Trim();
        return q.Length >= 4 && q.Any(char.IsLetter);
    }

    /// <summary>Starts indexing the library's titles (when not started for these lists yet).</summary>
    public static void Warm(List<StreamItem> movies, List<StreamItem> series)
    {
        lock (Lock)
        {
            var fs = Sign(movies);
            if (fs != _filmsSign) { _filmsSign = fs; _films = Task.Run(() => BuildIndex(movies)); }
            var ss = Sign(series);
            if (ss != _showsSign) { _showsSign = ss; _shows = Task.Run(() => BuildIndex(series)); }
        }
    }

    /// <summary>The person the query names and what of theirs the library has; null when it names nobody (or nothing matched).</summary>
    public static async Task<PersonWorks?> Find(string query, List<StreamItem> movies, List<StreamItem> series)
    {
        var q = Regex.Replace(query.Trim(), @"\s+", " ");
        if (!LooksUp(q)) return null;
        Warm(movies, series);
        var credits = await LookUp(q);
        if (credits == null) return null;
        Task<Index> fj, sj;
        lock (Lock) { fj = _films; sj = _shows; }
        var films = await fj;
        var shows = await sj;
        return await Task.Run(() =>
        {
            var output = new List<StreamItem>();
            var seen = new HashSet<string>();
            foreach (var w in credits.Works)
            {
                foreach (var idx in w.IsSeries ? new[] { shows, films } : new[] { films, shows })
                {
                    List<StreamItem>? hit = null;
                    foreach (var k in w.Keys)
                    {
                        if (idx.ByKey.TryGetValue(k, out var list))
                        {
                            var fits = list.Where(i => YearFits(w, i)).ToList();
                            if (fits.Count > 0) { hit = fits; break; }
                        }
                    }
                    if (hit != null)
                    {
                        foreach (var i in hit) if (seen.Add(i.Uid)) output.Add(i);
                        break;
                    }
                }
            }
            return output.Count == 0 ? null : new PersonWorks(credits.Name, output);
        });
    }

    /// <summary>Wikidata: the person, then everything they acted in or directed. Null on no person or no network.</summary>
    static async Task<Credits?> LookUp(string q)
    {
        var cacheKey = q.ToLowerInvariant();
        if (Lookups.TryGetValue(cacheKey, out var known)) return known;
        try
        {
            var lang = q.Any(c => c >= '\u0600' && c <= '\u06FF') ? "ar" : "en";
            using var search = JsonDocument.Parse(await Get(Api + $"action=wbsearchentities&type=item&limit=7&language={lang}&uselang={lang}&search=" + Uri.EscapeDataString(q)));
            if (!search.RootElement.TryGetProperty("search", out var hits)) return null;
            // Films, series, episodes and songs share names with people: not those ("actor and film
            // producer" is a person, "1994 film directed by…" is not).
            var personWords = new Regex("actor|actress|director|filmmaker|producer|comedian|singer|presenter|writer|rapper|ممثل|مخرج|مغني|كاتب", RegexOptions.IgnoreCase);
            var workWords = new Regex("film|series|episode|season|album|song|single|novel|book|video game|band|فيلم|مسلسل|حلقة|ألبوم|أغنية|رواية|كتاب", RegexOptions.IgnoreCase);
            var people = hits.EnumerateArray()
                .Select(h => (Id: Str(h, "id"), Label: Str(h, "label"), About: Str(h, "description") ?? ""))
                .Where(p => p.Id != null && (personWords.IsMatch(p.About) || !workWords.IsMatch(p.About)))
                .Take(2).ToList();
            Credits? found = null;
            foreach (var p in people)
            {
                var ids = await WorkIds(p.Id!);
                if (ids.Count == 0) continue;
                var parts = await Task.WhenAll(ids.Take(MaxWorks).Chunk(50).Select(c => Details(c)));
                found = new Credits(string.IsNullOrWhiteSpace(p.Label) ? q : p.Label!, parts.SelectMany(x => x).ToList());
                break;
            }
            Lookups[cacheKey] = found;
            return found;
        }
        catch (Exception e)
        {
            // No network: try again next time.
            Trace.Write($"PeopleSearch \"{q}\" failed: {e.Message}");
            return null;
        }
    }

    static string? Str(JsonElement e, string name) =>
        e.ValueKind == JsonValueKind.Object && e.TryGetProperty(name, out var v) && v.ValueKind == JsonValueKind.String ? v.GetString() : null;

    /// <summary>What the person acted in (cast or voice) or directed, most relevant first.</summary>
    static async Task<List<string>> WorkIds(string person)
    {
        using var doc = JsonDocument.Parse(await Get(Api + $"action=query&list=search&srlimit={MaxWorks}&srprop=&srsearch="
            + Uri.EscapeDataString($"haswbstatement:P161={person}|P57={person}|P725={person}")));
        if (!doc.RootElement.TryGetProperty("query", out var query) || !query.TryGetProperty("search", out var list)) return new();
        return list.EnumerateArray().Select(x => Str(x, "title")).OfType<string>().Where(t => t.StartsWith('Q')).ToList();
    }

    /// <summary>Titles (English and Arabic) and year of up to 50 works. Many English titles are now only "mul" (all languages).</summary>
    static async Task<List<Work>> Details(string[] ids)
    {
        var output = new List<Work>();
        try
        {
            using var doc = JsonDocument.Parse(await Get(Api + "action=wbgetentities&props=labels%7Cdescriptions&languages=en%7Cmul%7Car&ids="
                + Uri.EscapeDataString(string.Join("|", ids))));
            if (!doc.RootElement.TryGetProperty("entities", out var entities)) return output;
            foreach (var id in ids)
            {
                if (!entities.TryGetProperty(id, out var e)) continue;
                var titles = new List<string>();
                if (e.TryGetProperty("labels", out var labels))
                    foreach (var l in new[] { "en", "mul", "ar" })
                        if (labels.TryGetProperty(l, out var lv) && Str(lv, "value") is { } t && !string.IsNullOrWhiteSpace(t)) titles.Add(t);
                if (titles.Count == 0) continue;
                var about = e.TryGetProperty("descriptions", out var d) && d.TryGetProperty("en", out var de) ? Str(de, "value") ?? "" : "";
                var ym = Regex.Match(about, @"\b(18|19|20)\d{2}\b");
                int? year = ym.Success ? int.Parse(ym.Value) : null;
                var series = Regex.IsMatch(about, "series|show|sitcom|soap|telenovela|miniseries", RegexOptions.IgnoreCase);
                output.Add(new Work(titles.Select(Key).Where(k => k.Length > 0).Distinct().ToList(), year, series));
            }
        }
        catch { }
        return output;
    }

    static bool YearFits(Work w, StreamItem item)
    {
        // Very short titles ("Up", "It") only with a matching year.
        if (w.Year is not int a || item.Year is not int b) return w.Keys.Any(k => k.Length > 3);
        // A series' year is when it began; the provider may give a later season's.
        return w.IsSeries ? b >= a - 1 : Math.Abs(a - b) <= 1;
    }

    static Index BuildIndex(List<StreamItem> list)
    {
        var map = new Dictionary<string, List<StreamItem>>(list.Count * 2);
        foreach (var item in list)
            foreach (var k in KeysOf(item.Name))
            {
                if (!map.TryGetValue(k, out var l)) map[k] = l = new List<StreamItem>(1);
                l.Add(item);
            }
        return new Index(Sign(list), map);
    }

    static string Sign(List<StreamItem> list) =>
        $"{list.Count}|{list.FirstOrDefault()?.Id}|{list.LastOrDefault()?.Id}|{(list.Count > 0 ? list[list.Count / 2].Id : "")}";

    static readonly Regex Brackets = new(@"[\[(（][^\])）]*[\])）]", RegexOptions.Compiled);
    static readonly Regex LangPrefix = new(@"^\s*\|?\s*[A-Za-z]{2,3}\s*[|:-]\s+", RegexOptions.Compiled);
    static readonly Regex Quality = new(@"\b(4K|UHD|FHD|HD|SD|HEVC|H\.?265|MULTI|VOSTFR)\b", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    static readonly Regex TrailingYear = new(@"\b(19|20)\d{2}\s*$", RegexOptions.Compiled);
    static readonly Regex Bars = new(@"[|_]+", RegexOptions.Compiled);
    static readonly Regex Spaces = new(@"\s+", RegexOptions.Compiled);
    static readonly Regex NumberPrefix = new(@"^\s*\d{1,4}\s*[-.)]\s*", RegexOptions.Compiled);
    static readonly Regex DubSuffix = new(@"\s*(مدبلج|مترجم|dubbed|subbed)\s*$", RegexOptions.Compiled | RegexOptions.IgnoreCase);
    static readonly Regex PartSplit = new(@"\s[-–|]\s", RegexOptions.Compiled);

    /// <summary>The name without "EN - ", "[4K]", "(2008)" and the like.</summary>
    static string CleanName(string name)
    {
        var s = Brackets.Replace(name, " ");
        s = LangPrefix.Replace(s, " ");
        s = Quality.Replace(s, " ");
        s = TrailingYear.Replace(s, " ");
        s = Bars.Replace(s, " ");
        s = Spaces.Replace(s, " ");
        return s.Trim(' ', '-', ':', '.');
    }

    /// <summary>
    /// "Dance of the Wild (2026) رقصة البرية", "025-The Green Mile ( 1999 )", "Toy Story 4 - حكاية لعبة 4 ( 2019 ) مدبلج":
    /// the whole name, each part between dashes, and each language's part on its own.
    /// </summary>
    static IEnumerable<string> KeysOf(string name)
    {
        var clean = DubSuffix.Replace(NumberPrefix.Replace(CleanName(name), ""), "");
        var output = new List<string>();
        void Add(string k, int min = 1) { if (k.Length >= min && !output.Contains(k)) output.Add(k); }
        Add(Key(clean));
        var parts = PartSplit.Split(clean);
        if (parts.Length > 1) foreach (var p in parts) Add(Key(p), 2);
        var latin = new string(clean.Where(c => c < '\u0600' || c > '\u06FF').ToArray());
        var arabic = new string(clean.Where(c => (c >= '\u0600' && c <= '\u06FF') || c == ' ').ToArray());
        if (arabic.Any(c => c != ' ') && latin.Any(char.IsLetter))
        {
            Add(Key(latin));
            Add(Key(arabic));
        }
        return output;
    }

    /// <summary>
    /// Lowercase words with single spaces: no accents or marks (so أ, إ, آ are ا), ة as ه, ى as ي, &amp; as "and",
    /// no leading "the".
    /// </summary>
    static string Key(string title)
    {
        var text = title.Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(text.Length);
        var gap = false;
        void Word(string s)
        {
            if (gap && sb.Length > 0) sb.Append(' ');
            gap = false;
            sb.Append(s);
        }
        foreach (var ch in text)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(ch) == UnicodeCategory.NonSpacingMark) continue;
            if (ch == 'ة') Word("ه");
            else if (ch == 'ى') Word("ي");
            else if (ch == '&') { gap = true; Word("and"); gap = true; }
            else if (char.IsLetterOrDigit(ch)) Word(char.ToLowerInvariant(ch).ToString());
            else gap = true;
        }
        var s = sb.ToString();
        return s.StartsWith("the ") ? s[4..] : s;
    }

    static async Task<string> Get(string url)
    {
        using var reply = await Client.GetAsync(url);
        reply.EnsureSuccessStatusCode();
        return await reply.Content.ReadAsStringAsync();
    }
}
