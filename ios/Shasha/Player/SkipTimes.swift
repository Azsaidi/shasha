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

    /// From TheIntroDB, for a film by its TMDB number. Empty when it doesn't know it.
    @MainActor
    static func lookUp(tmdbId: String) async -> [Part] {
        guard let n = Int64(tmdbId) else { return [] }
        return await ask("tmdb_id=\(n)")
    }

    /// From TheIntroDB, one episode of a series found by the series' name. The provider gives no
    /// number for a series, so TVmaze (a free show database) turns the name into TheTVDB's number,
    /// which TheIntroDB goes by.
    @MainActor
    static func lookUpEpisode(seriesName: String, season: Int, episode: Int) async -> [Part] {
        guard let show = await showId(seriesName) else { return [] }
        return await ask("\(show)&season=\(season)&episode=\(episode)")
    }

    /// "tvdb_id=…" or "imdb_id=…" for a series name, or nil. Remembered, also when there's none.
    @MainActor
    private static func showId(_ seriesName: String) async -> String? {
        let name = cleanName(seriesName)
        guard name.count >= 2 else { return nil }
        let key = "show:" + name.lowercased()
        if let saved = UserDefaults.standard.string(forKey: key) { return saved.isEmpty ? nil : saved }
        var parts = URLComponents(string: "https://api.tvmaze.com/singlesearch/shows")!
        parts.queryItems = [URLQueryItem(name: "q", value: name)]
        var request = URLRequest(url: parts.url!)
        request.timeoutInterval = 8
        // No network: ask again next time.
        guard let reply = try? await URLSession.shared.data(for: request),
              let status = (reply.1 as? HTTPURLResponse)?.statusCode, status == 200 || status == 404 else { return nil }
        var found = ""
        if status == 200,
           let json = (try? JSONSerialization.jsonObject(with: reply.0)) as? [String: Any],
           let ext = json["externals"] as? [String: Any] {
            if let tvdb = (ext["thetvdb"] as? NSNumber)?.int64Value, tvdb > 0 {
                found = "tvdb_id=\(tvdb)"
            } else if let imdb = ext["imdb"] as? String, imdb.range(of: "^tt[0-9]{7,8}$", options: .regularExpression) != nil {
                found = "imdb_id=" + imdb
            }
        }
        UserDefaults.standard.set(found, forKey: key)
        return found.isEmpty ? nil : found
    }

    /// The name as TVmaze would know it: without "EN - ", "[4K]", "(2008)" and the like.
    static func cleanName(_ name: String) -> String {
        var s = name
        for (pattern, ci) in [("[\\[(（][^\\])）]*[\\])）]", false),
                              ("^\\s*\\|?\\s*[A-Za-z]{2,3}\\s*[|:-]\\s+", false),
                              ("\\b(4K|UHD|FHD|HD|SD|HEVC|H\\.?265|MULTI|VOSTFR)\\b", true),
                              ("\\b(19|20)[0-9]{2}\\s*$", false),
                              ("[|_]+", false),
                              ("\\s+", false)] {
            s = s.replacingOccurrences(of: pattern, with: " ", options: ci ? [.regularExpression, .caseInsensitive] : .regularExpression)
        }
        return s.trimmingCharacters(in: CharacterSet(charactersIn: " -:."))
    }

    @MainActor
    private static func ask(_ query: String) async -> [Part] {
        if let known = looked[query] { return known }
        guard let url = URL(string: "https://api.theintrodb.org/v4/media?" + query) else { return [] }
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
        looked[query] = parts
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
