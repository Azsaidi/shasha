import Foundation

/// One person on a film or series page: an actor (with the character they play) or the director.
struct Person: Identifiable, Hashable {
    let name: String
    /// The character, or "Director".
    let role: String?
    let image: String?
    var id: String { name + "|" + (role ?? "") }
}

/// Photos and character names for the cast, from free databases (no key needed):
/// films from Wikidata (found by their TMDB number), series from TVmaze.
enum People {
    @MainActor private static var cache: [String: [Person]] = [:]

    /// A film: the provider's cast and director (in its order), with photos and characters where
    /// Wikidata has them. Directors come first, with "Director" as their role.
    @MainActor
    static func film(tmdbId: String?, cast: String?, director: String?, directorRole: String) async -> [Person] {
        let key = "film|\(tmdbId ?? "")|\(cast ?? "")|\(director ?? "")"
        if let done = cache[key] { return done }
        var found: Found? = nil
        if let tmdbId { found = await wikidata(tmdbId: tmdbId) }
        var out: [Person] = []
        let directors = names(director)
        let actors = names(cast)
        let known = found ?? Found(cast: [], directors: [])
        for d in directors {
            let match = known.directors.first { same($0.name, d) }
            out.append(Person(name: d, role: directorRole, image: match?.image))
        }
        if directors.isEmpty {
            out += known.directors.map { Person(name: $0.name, role: directorRole, image: $0.image) }
        }
        if actors.isEmpty {
            out += known.cast
        } else {
            for a in actors {
                let match = known.cast.first { same($0.name, a) }
                out.append(Person(name: a, role: match?.role, image: match?.image))
            }
        }
        out = unique(out)
        if found != nil || tmdbId == nil { cache[key] = out }
        return out
    }

    /// A series: its cast from TVmaze, found by name (photos and characters).
    @MainActor
    static func series(name: String) async -> [Person] {
        let clean = SkipTimes.cleanName(name)
        guard clean.count >= 2 else { return [] }
        let key = "series|" + clean.lowercased()
        if let done = cache[key] { return done }
        var comps = URLComponents(string: "https://api.tvmaze.com/singlesearch/shows")!
        comps.queryItems = [URLQueryItem(name: "q", value: clean), URLQueryItem(name: "embed", value: "cast")]
        guard let url = comps.url, let result = try? await URLSession.shared.data(from: url) else { return [] }
        let (data, response) = result
        var out: [Person] = []
        if (response as? HTTPURLResponse)?.statusCode == 200,
           let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
           let cast = (json["_embedded"] as? [String: Any])?["cast"] as? [[String: Any]] {
            for c in cast.prefix(20) {
                let person = c["person"] as? [String: Any]
                guard let name = person?["name"] as? String else { continue }
                let image = ((person?["image"] as? [String: Any])?["medium"] as? String)
                let role = (c["character"] as? [String: Any])?["name"] as? String
                out.append(Person(name: name, role: role, image: image))
            }
        }
        out = unique(out)
        cache[key] = out
        return out
    }

    // MARK: Wikidata

    private struct Found {
        var cast: [Person]
        var directors: [Person]
    }

    private static func wikidata(tmdbId: String) async -> Found? {
        guard Int64(tmdbId) != nil else { return nil }
        // English names, to match the provider's list (names are translated on screen when titles are).
        let lang = "en"
        let query = """
        SELECT ?p ?pLabel ?roleLabel ?img ?kind WHERE {
          ?f wdt:P4947 "\(tmdbId)".
          { ?f p:P161 ?st. ?st ps:P161 ?p. OPTIONAL { ?st pq:P453 ?role. } BIND("cast" AS ?kind) }
          UNION { ?f wdt:P57 ?p. BIND("director" AS ?kind) }
          OPTIONAL { ?p wdt:P18 ?img. }
          SERVICE wikibase:label { bd:serviceParam wikibase:language "\(lang)". }
        } LIMIT 80
        """
        var comps = URLComponents(string: "https://query.wikidata.org/sparql")!
        comps.queryItems = [URLQueryItem(name: "query", value: query)]
        guard let url = comps.url else { return nil }
        var request = URLRequest(url: url, timeoutInterval: 12)
        request.setValue("application/sparql-results+json", forHTTPHeaderField: "Accept")
        request.setValue("Shasha/1.1 (IPTV player app)", forHTTPHeaderField: "User-Agent")
        guard let result = try? await URLSession.shared.data(for: request) else { return nil }
        let (data, response) = result
        guard (response as? HTTPURLResponse)?.statusCode == 200,
              let json = (try? JSONSerialization.jsonObject(with: data)) as? [String: Any],
              let rows = (json["results"] as? [String: Any])?["bindings"] as? [[String: Any]]
        else { return nil }
        func value(_ row: [String: Any], _ key: String) -> String? { (row[key] as? [String: Any])?["value"] as? String }
        var found = Found(cast: [], directors: [])
        for row in rows {
            guard let name = value(row, "pLabel"), !isEntityId(name) else { continue }
            // A smaller picture than the original upload.
            let image = value(row, "img").map { $0.replacingOccurrences(of: "http://", with: "https://") + "?width=240" }
            var role = value(row, "roleLabel")
            if let r = role, isEntityId(r) { role = nil }
            if value(row, "kind") == "director" {
                found.directors.append(Person(name: name, role: nil, image: image))
            } else {
                found.cast.append(Person(name: name, role: role, image: image))
            }
        }
        return found
    }

    /// "Q12345": Wikidata had no name in this language.
    private static func isEntityId(_ s: String) -> Bool {
        s.range(of: "^Q[0-9]+$", options: .regularExpression) != nil
    }

    // MARK: Names

    private static func names(_ list: String?) -> [String] {
        (list ?? "").split(whereSeparator: { $0 == "," || $0 == "،" })
            .map { $0.trimmingCharacters(in: .whitespacesAndNewlines) }
            .filter { !$0.isEmpty }
    }

    private static func fold(_ s: String) -> String {
        s.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            .filter { $0.isLetter }
    }

    private static func same(_ a: String, _ b: String) -> Bool { fold(a) == fold(b) }

    /// Once per person and role; a person listed twice keeps the entry with a photo.
    private static func unique(_ list: [Person]) -> [Person] {
        var out: [Person] = []
        for p in list {
            if let i = out.firstIndex(where: { same($0.name, p.name) && $0.role == p.role }) {
                if out[i].image == nil, p.image != nil { out[i] = p }
                continue
            }
            if let i = out.firstIndex(where: { same($0.name, p.name) && $0.role == nil }), p.role != nil {
                out[i] = Person(name: p.name, role: p.role, image: p.image ?? out[i].image)
                continue
            }
            out.append(p)
        }
        return out
    }
}
