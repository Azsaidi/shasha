import Foundation

/// Forgiving name search: case, accents, punctuation and Arabic letter variants don't matter,
/// the words can come in any order, "spiderman" finds "Spider-Man", and small typos or a
/// half-typed word still match (those come after the exact matches).
struct SearchQuery {
    private let text: String
    private let words: [String]

    init(_ raw: String) {
        text = normaliseForSearch(raw)
        words = text.split(separator: " ").map(String.init)
    }

    var isEmpty: Bool { words.isEmpty }

    /// How well `name` matches: lower is better, nil means it doesn't.
    func score(_ name: String) -> Int? {
        if words.isEmpty { return 0 }
        let n = normaliseForSearch(name)
        if n.hasPrefix(text) { return 0 }
        if n.contains(text) { return 1 }
        let squashed = n.replacingOccurrences(of: " ", with: "")
        var nameWords: [[Character]]?
        var fuzzy = false
        for w in words {
            if n.contains(w) || squashed.contains(w) { continue }
            let list = nameWords ?? n.split(separator: " ").map { Array($0) }
            nameWords = list
            let chars = Array(w)
            if !list.contains(where: { closeWord(chars, $0) }) { return nil }
            fuzzy = true
        }
        return fuzzy ? 3 : 2
    }

    func matches(_ name: String) -> Bool { score(name) != nil }
}

extension Array {
    /// The items whose names match `query`, best matches first (the original order otherwise).
    func searched(_ query: String, name: (Element) -> String) -> [Element] {
        let q = SearchQuery(query)
        if q.isEmpty { return self }
        return enumerated()
            .compactMap { i, item in q.score(name(item)).map { (item, $0, i) } }
            .sorted { $0.1 != $1.1 ? $0.1 < $1.1 : $0.2 < $1.2 }
            .map { $0.0 }
    }
}

/// Lower case, no accents or punctuation, Arabic letter variants unified, single spaces.
func normaliseForSearch(_ s: String) -> String {
    let folded = s.folding(options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive], locale: nil)
    var out = ""
    out.reserveCapacity(folded.count)
    var space = true
    for scalar in folded.unicodeScalars {
        if scalar.properties.generalCategory == .nonspacingMark || scalar == "\u{0640}" { continue }
        if CharacterSet.alphanumerics.contains(scalar) {
            switch scalar {
            case "أ", "إ", "آ": out.append("ا")
            case "ة": out.append("ه")
            case "ى": out.append("ي")
            default: out.unicodeScalars.append(scalar)
            }
            space = false
        } else if !space {
            out.append(" ")
            space = true
        }
    }
    while out.hasSuffix(" ") { out.removeLast() }
    return out
}

/// True if `word` is a small typo away from `nameWord` or from its beginning (a word still being
/// typed): one slip for words of 4-6 letters, two from 7. Shorter words have to match exactly.
private func closeWord(_ word: [Character], _ nameWord: [Character]) -> Bool {
    if word.count < 4 || nameWord.count < 3 { return false }
    // The first letter is rarely the typo (long words may slip there too); this also skips
    // most words quickly.
    if word[0] != nameWord[0] && (word.count < 7 || word[1] != nameWord[1]) { return false }
    let maxEdits = word.count >= 7 ? 2 : 1
    if nameWord.count < word.count - maxEdits { return false }
    return prefixDistance(word, nameWord) <= maxEdits
}

/// The fewest edits (insert, delete, change, swap two neighbours) turning `a` into `b` or into
/// any beginning of `b`.
private func prefixDistance(_ a: [Character], _ b: [Character]) -> Int {
    let n = a.count
    let m = Swift.min(b.count, a.count + 2)
    var prev2 = [Int](repeating: 0, count: m + 1)
    var prev = Array(0...m)
    var cur = [Int](repeating: 0, count: m + 1)
    for i in 1...n {
        cur[0] = i
        if m > 0 {
            for j in 1...m {
                let cost = a[i - 1] == b[j - 1] ? 0 : 1
                var v = Swift.min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
                if i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1] { v = Swift.min(v, prev2[j - 2] + 1) }
                cur[j] = v
            }
        }
        (prev2, prev, cur) = (prev, cur, prev2)
    }
    return prev.min() ?? n
}
