import Foundation

/// Where intros and recaps are, for the "Skip intro" / "Skip recap" button.
/// Two sources: TheIntroDB (a free shared database, looked up by the film's TMDB number), and what
/// this app learns from you: skip past the intro once in a series and later episodes offer it.
enum SkipTimes {
    enum Kind { case intro, recap }

    /// One part to skip, in seconds. `learned` ones are a guess, so they're offered a little early.
    struct Part: Equatable {
        let kind: Kind
        let start: Double
        let end: Double
        var learned = false
    }

    @MainActor private static var looked: [String: [Part]] = [:]

    /// From TheIntroDB, for a film. Empty when it doesn't know it.
    @MainActor
    static func lookUp(tmdbId: String) async -> [Part] {
        if let known = looked[tmdbId] { return known }
        guard let n = Int64(tmdbId), let url = URL(string: "https://api.theintrodb.org/v4/media?tmdb_id=\(n)") else { return [] }
        var request = URLRequest(url: url)
        request.timeoutInterval = 8
        // No network: ask again next time.
        guard let reply = try? await URLSession.shared.data(for: request) else { return [] }
        let (data, response) = reply
        var parts: [Part] = []
        if (response as? HTTPURLResponse)?.statusCode == 200,
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any] {
            for (name, kind) in [("recap", Kind.recap), ("intro", Kind.intro)] {
                for o in json[name] as? [[String: Any]] ?? [] {
                    // "To the end" makes no sense for an intro or recap.
                    guard let end = (o["end_ms"] as? NSNumber)?.doubleValue else { continue }
                    let start = (o["start_ms"] as? NSNumber)?.doubleValue ?? 0
                    if end - start >= 5000 { parts.append(Part(kind: kind, start: start / 1000, end: end / 1000)) }
                }
            }
        }
        parts.sort { $0.start < $1.start }
        looked[tmdbId] = parts
        return parts
    }

    /// The intro this app saw you skip in another episode of the series, if any.
    static func learned(_ seriesKey: String) -> Part? {
        guard let saved = UserDefaults.standard.string(forKey: "skip:" + seriesKey) else { return nil }
        let v = saved.split(separator: ":").compactMap { Double($0) }
        guard v.count == 2 else { return nil }
        return Part(kind: .intro, start: v[0], end: v[1], learned: true)
    }

    /// You jumped forward from `from` to `to` in an episode: if it looks like skipping the intro
    /// (near the start, 20 s to 4 min long), remember it for the rest of the series.
    static func learn(_ seriesKey: String, from: Double, to: Double) {
        let length = to - from
        guard from <= 12 * 60, length >= 20, length <= 4 * 60 else { return }
        UserDefaults.standard.set("\(from):\(to)", forKey: "skip:" + seriesKey)
    }
}
