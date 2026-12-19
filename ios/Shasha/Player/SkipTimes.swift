import Foundation

/// Where intros, recaps and end credits are, for the "Skip intro" / "Skip recap" button and the
/// "next episode" card (shown as the credits start).
/// From TheIntroDB, a free shared database: films by their TMDB number, series found through TVmaze.
enum SkipTimes {
    enum Kind { case intro, recap, credits }

    /// One part to skip, in seconds.
    struct Part: Equatable {
        let kind: Kind
        let start: Double
        let end: Double
    }

    @MainActor private static var looked: [String: [Part]] = [:]

    /// A film by its TMDB number: from TheIntroDB, then what it lacks (often the credits) from
    /// PublicMetaDB, then SkipDB. Empty when none knows it.
    @MainActor
    static func lookUp(tmdbId: String) async -> [Part] {
        guard let n = Int64(tmdbId) else { return [] }
        var parts = await ask("tmdb_id=\(n)")
        func complete() -> Bool { parts.contains { $0.kind == .intro } && parts.contains { $0.kind == .credits } }
        func add(_ more: [Part]) {
            parts = (parts + more.filter { m in !parts.contains { $0.kind == m.kind } }).sorted { $0.start < $1.start }
        }
        if !complete() { add(await publicMetaDb("tmdb_id=\(n)&media_type=movie")) }
        if !complete(), let imdb = await imdbId(n) { add(await skipDb(imdb)) }
        return parts
    }

    /// SkipDB (free, open, no key): by IMDb number. Its "outro" is the end credits.
    @MainActor
    private static func skipDb(_ imdb: String) async -> [Part] {
        let key = "skipdb:" + imdb
        if let known = looked[key] { return known }
        guard let url = URL(string: "https://api.skipdb.tv/api/segments?imdb_id=" + imdb) else { return [] }
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        request.setValue("Shasha/1.1 (IPTV player app)", forHTTPHeaderField: "User-Agent")
        guard let reply = try? await URLSession.shared.data(for: request) else { return [] }
        let (data, response) = reply
        var parts: [Part] = []
        if (response as? HTTPURLResponse)?.statusCode == 200,
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let segments = json["segments"] as? [String: Any] {
            for (name, kind) in [("recap", Kind.recap), ("intro", Kind.intro), ("outro", Kind.credits)] {
                guard let o = segments[name] as? [String: Any],
                      let start = (o["start_ms"] as? NSNumber)?.doubleValue,
                      let end = (o["end_ms"] as? NSNumber)?.doubleValue ?? (kind == .credits ? Double.infinity : nil)
                else { continue }
                if end - start >= 5000 { parts.append(Part(kind: kind, start: start / 1000, end: end / 1000)) }
            }
        }
        parts.sort { $0.start < $1.start }
        looked[key] = parts
        return parts
    }

    /// A film's IMDb number from its TMDB number, through Wikidata (remembered once found).
    @MainActor
    private static func imdbId(_ tmdbId: Int64) async -> String? {
        let saved = "tmdb-imdb:\(tmdbId)"
        if let known = UserDefaults.standard.string(forKey: saved) { return known }
        var comps = URLComponents(string: "https://query.wikidata.org/sparql")!
        comps.queryItems = [URLQueryItem(name: "query", value: "SELECT ?i WHERE { ?f wdt:P4947 \"\(tmdbId)\"; wdt:P345 ?i } LIMIT 1")]
        guard let url = comps.url else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 12)
        request.setValue("application/sparql-results+json", forHTTPHeaderField: "Accept")
        request.setValue("Shasha/1.1 (IPTV player app)", forHTTPHeaderField: "User-Agent")
        guard let reply = try? await URLSession.shared.data(for: request),
              (reply.1 as? HTTPURLResponse)?.statusCode == 200,
              let json = (try? JSONSerialization.jsonObject(with: reply.0)) as? [String: Any],
              let rows = (json["results"] as? [String: Any])?["bindings"] as? [[String: Any]],
              let value = (rows.first?["i"] as? [String: Any])?["value"] as? String,
              value.range(of: "^tt[0-9]{7,9}$", options: .regularExpression) != nil
        else { return nil }
        UserDefaults.standard.set(value, forKey: saved)
        return value
    }

    /// PublicMetaDB, through Shasha's relay (it holds the key). Remembered like TheIntroDB.
    @MainActor
    private static func publicMetaDb(_ query: String) async -> [Part] {
        let key = "pmdb:" + query
        if let known = looked[key] { return known }
        guard let url = URL(string: CloudConfig.url + "/functions/v1/skips?" + query) else { return [] }
        var request = URLRequest(url: url)
        request.timeoutInterval = 10
        request.setValue(CloudConfig.key, forHTTPHeaderField: "apikey")
        guard let reply = try? await URLSession.shared.data(for: request) else { return [] }
        let (data, response) = reply
        var parts: [Part] = []
        if (response as? HTTPURLResponse)?.statusCode == 200,
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let items = json["items"] as? [[String: Any]] {
            // Several people may have sent times: the first that has each part.
            for (name, kind) in [("recap", Kind.recap), ("intro", Kind.intro), ("credits", Kind.credits)] {
                for o in items {
                    guard let start = (o["\(name)_start_ms"] as? NSNumber)?.doubleValue else { continue }
                    guard let end = (o["\(name)_end_ms"] as? NSNumber)?.doubleValue ?? (kind == .credits ? Double.infinity : nil) else { continue }
                    if end - start >= 5000 {
                        parts.append(Part(kind: kind, start: start / 1000, end: end / 1000))
                        break
                    }
                }
            }
        }
        parts.sort { $0.start < $1.start }
        looked[key] = parts
        return parts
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
            for (name, kind) in [("recap", Kind.recap), ("intro", Kind.intro), ("credits", Kind.credits)] {
                for o in json[name] as? [[String: Any]] ?? [] {
                    // "To the end": only the credits (an intro or recap can't run to the end).
                    guard let end = (o["end_ms"] as? NSNumber)?.doubleValue ?? (kind == .credits ? Double.infinity : nil) else { continue }
                    let start = (o["start_ms"] as? NSNumber)?.doubleValue ?? 0
                    if end - start >= 5000 { parts.append(Part(kind: kind, start: start / 1000, end: end / 1000)) }
                }
            }
        }
        parts.sort { $0.start < $1.start }
        looked[query] = parts
        return parts
    }
}

// MARK: - Kept with downloads

extension SkipTimes {
    private static let keptKey = "skip-times-kept"

    /// The parts kept for a film or episode (by its watch key, "movie:12"), so a download skips its
    /// intro, recap and credits without internet too.
    static func kept(_ key: String) -> [Part]? {
        guard let all = UserDefaults.standard.dictionary(forKey: keptKey), let rows = all[key] as? [[Double]] else { return nil }
        let parts = rows.compactMap { r -> Part? in
            guard r.count == 3 else { return nil }
            let kind: Kind = r[0] == 0 ? .intro : (r[0] == 1 ? .recap : .credits)
            return Part(kind: kind, start: r[1], end: r[2] < 0 ? .infinity : r[2])
        }
        return parts.isEmpty ? nil : parts
    }

    static func keep(_ parts: [Part], for key: String) {
        guard !parts.isEmpty else { return }
        var all = UserDefaults.standard.dictionary(forKey: keptKey) ?? [:]
        all[key] = parts.map { [$0.kind == .intro ? 0 : ($0.kind == .recap ? 1 : 2), $0.start, $0.end.isFinite ? $0.end : -1] }
        UserDefaults.standard.set(all, forKey: keptKey)
    }

    static func forget(_ key: String) {
        guard var all = UserDefaults.standard.dictionary(forKey: keptKey), all[key] != nil else { return }
        all[key] = nil
        UserDefaults.standard.set(all, forKey: keptKey)
    }

    /// Looks a download's parts up now, while there's internet, and keeps them.
    @MainActor
    static func keepForDownload(kind: WatchKind, streamId: String, seriesName: String?, season: Int, episode: Int) {
        let key = WatchEntry.key(kind, streamId)
        guard kept(key) == nil else { return }
        Task { @MainActor in
            var found: [Part] = []
            if kind == .movie, let api = Session.shared.api, let tmdb = try? await api.vodInfo(streamId).tmdbId {
                found = await lookUp(tmdbId: tmdb)
            } else if kind == .episode, let name = seriesName, season > 0 {
                found = await lookUpEpisode(seriesName: name, season: season, episode: episode)
            }
            keep(found, for: key)
        }
    }
}
