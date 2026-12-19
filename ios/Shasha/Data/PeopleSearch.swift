import Foundation

/// A person found by a search, and what of theirs is in the library.
struct PersonWorks {
    let name: String
    let items: [StreamItem]
}

/// Search by actor or director. Providers' lists have no cast, so the person's films and series come from
/// Wikidata (free, no key) and are matched to the library by title (English or Arabic) and year.
/// (Wikidata's search API, not its query service: that took 30+ seconds or failed.)
actor PeopleSearch {
    static let shared = PeopleSearch()

    private static let api = "https://www.wikidata.org/w/api.php?format=json&"
    private static let maxWorks = 200

    private struct Work {
        let keys: [String]
        let year: Int?
        let isSeries: Bool
    }

    private struct Credits {
        let name: String
        let works: [Work]
    }

    /// Library titles by matching key, and which list they're for.
    private struct Index {
        let sign: String
        let byKey: [String: [StreamItem]]
    }

    private var films = Index(sign: "", byKey: [:])
    private var shows = Index(sign: "", byKey: [:])
    /// Looked-up queries; nil credits when the query names nobody.
    private var lookups: [String: Credits?] = [:]

    /// Whether `find` would look the query up (so the screen can show it's looking).
    nonisolated static func looksUp(_ query: String) -> Bool {
        let q = query.trimmingCharacters(in: .whitespaces)
        return q.count >= 4 && q.contains { $0.isLetter }
    }

    /// The person the query names and what of theirs the library has; nil when it names nobody (or nothing matched).
    func find(_ query: String, movies: [StreamItem], series: [StreamItem]) async -> PersonWorks? {
        let q = query.trimmingCharacters(in: .whitespaces)
            .replacingOccurrences(of: "\\s+", with: " ", options: .regularExpression)
        guard Self.looksUp(q), let credits = await lookUp(q) else { return nil }
        if films.sign != Self.sign(movies) { films = Self.index(movies) }
        if shows.sign != Self.sign(series) { shows = Self.index(series) }
        var out: [StreamItem] = []
        var seen = Set<String>()
        for w in credits.works {
            for idx in (w.isSeries ? [shows, films] : [films, shows]) {
                var hit: [StreamItem] = []
                for k in w.keys {
                    let fits = (idx.byKey[k] ?? []).filter { Self.yearFits(w, $0) }
                    if !fits.isEmpty { hit = fits; break }
                }
                if !hit.isEmpty {
                    for item in hit where seen.insert(item.uid).inserted { out.append(item) }
                    break
                }
            }
        }
        return out.isEmpty ? nil : PersonWorks(name: credits.name, items: out)
    }

    // MARK: - Wikidata

    /// The person, then everything they acted in or directed. Nil on no person or no network.
    private func lookUp(_ q: String) async -> Credits? {
        let cacheKey = q.lowercased()
        if let known = lookups[cacheKey] { return known }
        let arabic = q.unicodeScalars.contains { (0x0600...0x06FF).contains($0.value) }
        let lang = arabic ? "ar" : "en"
        guard let searchText = await Self.get(Self.api + "action=wbsearchentities&type=item&limit=7&language=\(lang)&uselang=\(lang)&search=" + Self.enc(q)),
              let searchJson = try? JSONSerialization.jsonObject(with: searchText) as? [String: Any] else {
            return nil // no network: try again next time
        }
        let hits = searchJson["search"] as? [[String: Any]] ?? []
        // Films, series, episodes and songs share names with people: not those ("actor and film
        // producer" is a person, "1994 film directed by…" is not).
        let personWords = "actor|actress|director|filmmaker|producer|comedian|singer|presenter|writer|rapper|ممثل|مخرج|مغني|كاتب"
        let workWords = "film|series|episode|season|album|song|single|novel|book|video game|band|فيلم|مسلسل|حلقة|ألبوم|أغنية|رواية|كتاب"
        let people = hits.filter { hit in
            let about = hit["description"] as? String ?? ""
            return about.range(of: personWords, options: [.regularExpression, .caseInsensitive]) != nil
                || about.range(of: workWords, options: [.regularExpression, .caseInsensitive]) == nil
        }.prefix(2)
        var found: Credits?
        for person in people {
            guard let id = person["id"] as? String else { continue }
            let ids = await Self.workIds(id)
            guard !ids.isEmpty else { continue }
            var works: [Work] = []
            await withTaskGroup(of: [Work].self) { group in
                let list = Array(ids.prefix(Self.maxWorks))
                for start in stride(from: 0, to: list.count, by: 50) {
                    let chunk = Array(list[start..<min(start + 50, list.count)])
                    group.addTask { await Self.details(chunk) }
                }
                for await part in group { works += part }
            }
            let label = person["label"] as? String ?? ""
            found = Credits(name: label.isEmpty ? q : label, works: works)
            break
        }
        lookups[cacheKey] = .some(found)
        return found
    }

    /// What the person acted in (cast or voice) or directed, most relevant first.
    private static func workIds(_ person: String) async -> [String] {
        guard let text = await get(api + "action=query&list=search&srlimit=\(maxWorks)&srprop=&srsearch="
                                   + enc("haswbstatement:P161=\(person)|P57=\(person)|P725=\(person)")),
              let json = try? JSONSerialization.jsonObject(with: text) as? [String: Any],
              let list = (json["query"] as? [String: Any])?["search"] as? [[String: Any]] else { return [] }
        return list.compactMap { $0["title"] as? String }.filter { $0.hasPrefix("Q") }
    }

    /// Titles (English and Arabic) and year of up to 50 works. Many English titles are now only "mul" (all languages).
    private static func details(_ ids: [String]) async -> [Work] {
        guard let text = await get(api + "action=wbgetentities&props=labels%7Cdescriptions&languages=en%7Cmul%7Car&ids="
                                   + enc(ids.joined(separator: "|"))),
              let json = try? JSONSerialization.jsonObject(with: text) as? [String: Any],
              let entities = json["entities"] as? [String: Any] else { return [] }
        return ids.compactMap { id -> Work? in
            guard let e = entities[id] as? [String: Any] else { return nil }
            let labels = e["labels"] as? [String: Any] ?? [:]
            let titles = ["en", "mul", "ar"].compactMap { (labels[$0] as? [String: Any])?["value"] as? String }
                .filter { !$0.trimmingCharacters(in: .whitespaces).isEmpty }
            guard !titles.isEmpty else { return nil }
            let about = ((e["descriptions"] as? [String: Any])?["en"] as? [String: Any])?["value"] as? String ?? ""
            var year: Int?
            if let r = about.range(of: "\\b(18|19|20)\\d{2}\\b", options: .regularExpression) { year = Int(about[r]) }
            let series = about.range(of: "series|show|sitcom|soap|telenovela|miniseries", options: [.regularExpression, .caseInsensitive]) != nil
            var keys: [String] = []
            for t in titles { let k = key(t); if !k.isEmpty, !keys.contains(k) { keys.append(k) } }
            return Work(keys: keys, year: year, isSeries: series)
        }
    }

    private static func yearFits(_ w: Work, _ item: StreamItem) -> Bool {
        // Very short titles ("Up", "It") only with a matching year.
        guard let a = w.year, let b = item.year else { return w.keys.contains { $0.count > 3 } }
        // A series' year is when it began; the provider may give a later season's.
        return w.isSeries ? b >= a - 1 : abs(a - b) <= 1
    }

    // MARK: - Library titles

    private static func index(_ list: [StreamItem]) -> Index {
        var map: [String: [StreamItem]] = [:]
        map.reserveCapacity(list.count * 2)
        for item in list {
            for k in keysOf(item.name) { map[k, default: []].append(item) }
        }
        return Index(sign: sign(list), byKey: map)
    }

    private static func sign(_ list: [StreamItem]) -> String {
        "\(list.count)|\(list.first?.id ?? "")|\(list.last?.id ?? "")|\(list.isEmpty ? "" : list[list.count / 2].id)"
    }

    /// "Dance of the Wild (2026) رقصة البرية", "025-The Green Mile ( 1999 )", "Toy Story 4 - حكاية لعبة 4 ( 2019 ) مدبلج":
    /// the whole name, each part between dashes, and each language's part on its own.
    private static func keysOf(_ name: String) -> [String] {
        let clean = SkipTimes.cleanName(name)
            .replacingOccurrences(of: "^\\s*\\d{1,4}\\s*[-.)]\\s*", with: "", options: .regularExpression)
            .replacingOccurrences(of: "\\s*(مدبلج|مترجم|dubbed|subbed)\\s*$", with: "", options: [.regularExpression, .caseInsensitive])
        var out: [String] = []
        func add(_ k: String, min: Int = 1) { if k.count >= min, !out.contains(k) { out.append(k) } }
        add(key(clean))
        let parts = clean.components(separatedBy: " - ").flatMap { $0.components(separatedBy: " – ") }.flatMap { $0.components(separatedBy: " | ") }
        if parts.count > 1 { for p in parts { add(key(p), min: 2) } }
        let isArabic: (Unicode.Scalar) -> Bool = { (0x0600...0x06FF).contains($0.value) }
        let latin = String(String.UnicodeScalarView(clean.unicodeScalars.filter { !isArabic($0) }))
        let arabic = String(String.UnicodeScalarView(clean.unicodeScalars.filter { isArabic($0) || $0 == " " }))
        if arabic.contains(where: { $0 != " " }), latin.contains(where: { $0.isLetter }) {
            add(key(latin))
            add(key(arabic))
        }
        return out
    }

    /// Lowercase words with single spaces: no accents or marks (so أ, إ, آ are ا), ة as ه, ى as ي, & as "and",
    /// no leading "the".
    private static func key(_ title: String) -> String {
        let text = title.applyingTransform(.stripDiacritics, reverse: false) ?? title
        var out = ""
        var gap = false
        func word(_ s: String) {
            if gap && !out.isEmpty { out += " " }
            gap = false
            out += s
        }
        for scalar in text.decomposedStringWithCanonicalMapping.unicodeScalars {
            if scalar.properties.generalCategory == .nonspacingMark { continue }
            switch scalar {
            case "ة": word("ه")
            case "ى": word("ي")
            case "&": gap = true; word("and"); gap = true
            default:
                if scalar.properties.isAlphabetic || scalar.properties.numericType != nil {
                    word(String(scalar).lowercased())
                } else {
                    gap = true
                }
            }
        }
        return out.hasPrefix("the ") ? String(out.dropFirst(4)) : out
    }

    private static func enc(_ s: String) -> String {
        var allowed = CharacterSet.alphanumerics
        allowed.insert(charactersIn: "-._~")
        return s.addingPercentEncoding(withAllowedCharacters: allowed) ?? s
    }

    private static func get(_ url: String) async -> Data? {
        guard let u = URL(string: url) else { return nil }
        var request = URLRequest(url: u)
        request.timeoutInterval = 10
        request.setValue("Shasha/1.1 (IPTV player app)", forHTTPHeaderField: "User-Agent")
        guard let reply = try? await URLSession.shared.data(for: request),
              (reply.1 as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return reply.0
    }
}
