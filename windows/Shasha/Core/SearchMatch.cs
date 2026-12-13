using System.Globalization;
using System.Text;

namespace Shasha.Core;

/// <summary>
/// Forgiving name search: case, accents, punctuation and Arabic letter variants don't matter,
/// the words can come in any order, "spiderman" finds "Spider-Man", and small typos or a
/// half-typed word still match (those come after the exact matches).
/// </summary>
public sealed class SearchQuery
{
    readonly string _text;
    readonly string[] _words;

    public SearchQuery(string raw)
    {
        _text = Normalise(raw);
        _words = _text.Split(' ', StringSplitOptions.RemoveEmptyEntries);
    }

    public bool IsEmpty => _words.Length == 0;

    /// <summary>How well the name matches: lower is better, null means it doesn't.</summary>
    public int? Score(string name)
    {
        if (_words.Length == 0) return 0;
        var n = Normalise(name);
        if (n.StartsWith(_text, StringComparison.Ordinal)) return 0;
        if (n.Contains(_text, StringComparison.Ordinal)) return 1;
        var squashed = n.Replace(" ", "");
        string[]? nameWords = null;
        var fuzzy = false;
        foreach (var w in _words)
        {
            if (n.Contains(w, StringComparison.Ordinal) || squashed.Contains(w, StringComparison.Ordinal)) continue;
            nameWords ??= n.Split(' ', StringSplitOptions.RemoveEmptyEntries);
            if (!nameWords.Any(nw => CloseWord(w, nw))) return null;
            fuzzy = true;
        }
        return fuzzy ? 3 : 2;
    }

    public bool Matches(string name) => Score(name) != null;

    /// <summary>The items whose names match, best matches first (the original order otherwise).</summary>
    public static List<T> Search<T>(IEnumerable<T> items, string query, Func<T, string> name)
    {
        var q = new SearchQuery(query);
        if (q.IsEmpty) return items.ToList();
        return items
            .Select(i => (item: i, score: q.Score(name(i))))
            .Where(x => x.score != null)
            .OrderBy(x => x.score)
            .Select(x => x.item)
            .ToList();
    }

    /// <summary>Lower case, no accents or punctuation, Arabic letter variants unified, single spaces.</summary>
    public static string Normalise(string s)
    {
        var d = s.ToLowerInvariant().Normalize(NormalizationForm.FormD);
        var sb = new StringBuilder(d.Length);
        var space = true;
        foreach (var c in d)
        {
            if (CharUnicodeInfo.GetUnicodeCategory(c) == UnicodeCategory.NonSpacingMark || c == 'ـ') continue;
            if (char.IsLetterOrDigit(c))
            {
                sb.Append(c switch { 'أ' or 'إ' or 'آ' => 'ا', 'ة' => 'ه', 'ى' => 'ي', _ => c });
                space = false;
            }
            else if (!space)
            {
                sb.Append(' ');
                space = true;
            }
        }
        return sb.ToString().TrimEnd();
    }

    /// <summary>A small typo away from the name word or its beginning (a word still being typed):
    /// one slip for words of 4-6 letters, two from 7. Shorter words have to match exactly.</summary>
    static bool CloseWord(string word, string nameWord)
    {
        if (word.Length < 4 || nameWord.Length < 3) return false;
        // The first letter is rarely the typo (long words may slip there too); this also skips most words quickly.
        if (word[0] != nameWord[0] && (word.Length < 7 || word[1] != nameWord[1])) return false;
        var max = word.Length >= 7 ? 2 : 1;
        if (nameWord.Length < word.Length - max) return false;
        return PrefixDistance(word, nameWord) <= max;
    }

    /// <summary>The fewest edits (insert, delete, change, swap two neighbours) turning a into b or any beginning of b.</summary>
    static int PrefixDistance(string a, string b)
    {
        var n = a.Length;
        var m = Math.Min(b.Length, a.Length + 2);
        var prev2 = new int[m + 1];
        var prev = new int[m + 1];
        var cur = new int[m + 1];
        for (var j = 0; j <= m; j++) prev[j] = j;
        for (var i = 1; i <= n; i++)
        {
            cur[0] = i;
            for (var j = 1; j <= m; j++)
            {
                var cost = a[i - 1] == b[j - 1] ? 0 : 1;
                var v = Math.Min(Math.Min(prev[j] + 1, cur[j - 1] + 1), prev[j - 1] + cost);
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = Math.Min(v, prev2[j - 2] + 1);
                cur[j] = v;
            }
            (prev2, prev, cur) = (prev, cur, prev2);
        }
        return prev.Min();
    }
}
