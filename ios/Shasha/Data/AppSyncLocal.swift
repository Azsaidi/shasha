import Foundation

/// This device's data as rows of the Shasha account, and back. The row format is in supabase/SYNC.md.
@MainActor
final class AppSyncLocal: SyncLocal {
    private let store = Store.shared

    func accounts(_ state: SyncState) -> [Account]? {
        // Nothing saved at all is normal on a new device, but not once playlists have synced.
        store.readableAccounts ?? (store.hasAccounts || !state.profiles.isEmpty ? nil : [])
    }

    func snapshot(_ state: SyncState) -> [SyncItem]? {
        guard let accounts = accounts(state) else { return nil }
        let session = Session.shared
        var items: [SyncItem] = []
        for acc in accounts {
            guard let rid = state.profiles[acc.id] else { continue }
            items.append(SyncItem(id: "profile:\(rid)", data: fields([
                "name": acc.name, "server": acc.server, "username": acc.username, "password": acc.password,
            ]), firstAt: 1))
            // Lost here but not in the account: fetch it again instead of deleting it there.
            if store.lostData(acc.id), state.rows.keys.contains(where: { id in
                ["fav", "hist", "hide"].contains { id.hasPrefix("\($0):\(rid):") }
            }) {
                SyncEngine.reset(state)
            }
            let open = session.account?.id == acc.id
            let data = open ? AccountData(favourites: session.favourites, history: session.history, hidden: session.hidden) : store.load(acc.id)
            for f in data.favourites { items.append(SyncItem(id: favId(rid, f), data: favData(f), firstAt: 0)) }
            for f in data.hidden ?? [] { items.append(SyncItem(id: hideId(rid, f), data: favData(f), firstAt: 0)) }
            for h in data.history { items.append(SyncItem(id: histId(rid, h), data: histData(h), firstAt: max(2, ms(h.updatedAt)))) }
        }
        for q in session.searches { items.append(SyncItem(id: searchId(q), data: ["text": q], firstAt: 0)) }
        for (key, s) in store.allClarity() { items.append(SyncItem(id: "clarity:\(key)", data: clarityData(s), firstAt: 1)) }

        // One never touched isn't sent, so it can't override a choice made on another device.
        func setting<T: Equatable>(_ name: String, _ value: T, normal: T) {
            let id = "setting:\(name)"
            if value != normal || state.rows[id] != nil { items.append(SyncItem(id: id, data: ["value": value], firstAt: 1)) }
        }
        setting("hideAdult", store.hideAdult, normal: true)
        setting("downloadWhileWatching", store.downloadWhileWatching, normal: true)
        setting("autoRefreshDays", store.autoRefreshDays, normal: 7)
        setting("autoPip", store.autoPip, normal: true)
        setting("autoTrailers", store.autoTrailers, normal: true)
        let layout = HomeLayout.shared
        setting("favouriteSort", layout.favouriteSort.syncName, normal: FavouriteSort.name.syncName)
        setting("homeRows", rowText(layout.rows), normal: rowText(HomeLayout.defaultRows))
        setting("homeHidden", rowText(HomeRow.allCases.filter { layout.hidden.contains($0) }), normal: "")
        return items
    }

    private func rowText(_ rows: [HomeRow]) -> String { rows.map(\.syncName).joined(separator: ",") }
    private func rowList(_ value: Any?) -> [HomeRow] {
        ((value as? String) ?? "").split(separator: ",").compactMap { name in HomeRow.allCases.first { $0.syncName == String(name) } }
    }
    private func favId(_ rid: String, _ f: StreamItem) -> String { "fav:\(rid):\(f.type.rawValue):\(f.id)" }
    private func hideId(_ rid: String, _ f: StreamItem) -> String { "hide:\(rid):\(f.type.rawValue):\(f.id)" }
    private func histId(_ rid: String, _ h: WatchEntry) -> String { "hist:\(rid):\(h.kind.rawValue):\(h.streamId)" }
    private func searchId(_ q: String) -> String { "search:" + q.lowercased() }
    private func ms(_ date: Date) -> Int64 { Int64((date.timeIntervalSince1970 * 1000).rounded()) }

    /// Text fields, without the empty ones.
    private func fields(_ values: [String: String?]) -> JSONObject {
        values.compactMapValues { text in
            guard let text, !text.isEmpty else { return nil }
            return text.replacingOccurrences(of: "\0", with: "")
        }
    }

    private func favData(_ f: StreamItem) -> JSONObject {
        var d = fields(["name": f.name, "icon": f.icon, "categoryId": f.categoryId, "ext": f.ext, "rating": f.rating])
        if let added = f.added, added > 0 { d["added"] = added }
        if let year = f.year, year > 0 { d["year"] = year }
        return d
    }

    private func histData(_ h: WatchEntry) -> JSONObject {
        func seconds(_ v: Double) -> Double { v.isFinite ? (v * 1000).rounded() / 1000 : 0 }
        var d = fields([
            "title": h.title, "subtitle": h.subtitle, "image": h.image, "ext": h.ext, "seriesId": h.seriesId, "seriesName": h.seriesName,
        ])
        d["pos"] = seconds(h.position)
        d["dur"] = seconds(h.duration)
        d["finished"] = h.finished
        d["upNext"] = h.upNext
        d["at"] = ms(h.updatedAt)
        return d
    }

    private func clarityData(_ s: ClaritySettings?) -> JSONObject {
        guard let s else { return ["off": true] }
        func round(_ v: Float) -> Double { (Double(v) * 1000).rounded() / 1000 }
        return [
            "dialogue": round(s.dialogue), "air": round(s.air), "treble": round(s.treble), "mud": round(s.mud),
            "focus": round(s.focus), "tame": round(s.tame), "balance": round(s.balance),
        ]
    }

    // MARK: Changes from the account

    func apply(_ rows: [CloudRow], _ state: SyncState) {
        let (edited, added) = applyProfiles(rows, state)
        for (localId, rid) in state.profiles { applyData(localId, rid, rows, state) }
        if let edited { Session.shared.accountEdited(edited, auth: nil) }
        applySearches(rows, state)
        applySettings(rows)
        // Signed in on a device with nothing on it: open the playlist that just arrived.
        if added, Session.shared.account == nil, store.accounts.count == 1 { Session.shared.open(store.accounts[0]) }
        if rows.contains(where: { $0.id.hasPrefix("profile:") }) { Cloud.shared.playlistsChanged() }
    }

    /// Adds, edits and removes playlists. Returns the open one if its details changed, and whether any is new.
    private func applyProfiles(_ rows: [CloudRow], _ state: SyncState) -> (edited: Account?, added: Bool) {
        let session = Session.shared
        var edited: Account?
        var added = false
        for r in rows where r.id.hasPrefix("profile:") {
            let rid = String(r.id.dropFirst(8))
            let localId = state.profiles.first { $0.value == rid }?.key
            if r.deleted {
                SyncEngine.dropProfile(state, rid)
                guard let old = store.accounts.first(where: { $0.id == localId }) else { continue }
                let open = session.account?.id == old.id
                store.remove(old)
                if open {
                    if let next = store.accounts.first { session.open(next) } else { session.close() }
                }
                continue
            }
            guard let data = r.data, let server = text(data, "server"), let username = text(data, "username") else { continue }
            let account = Account(id: localId ?? UUID().uuidString, name: text(data, "name") ?? server, server: server,
                                  username: username, password: text(data, "password") ?? "")
            if localId == nil { added = true }
            state.profiles[account.id] = rid
            store.upsert(account)
            if session.account?.id == account.id { edited = account }
        }
        return (edited, added)
    }

    private func applyData(_ localId: String, _ rid: String, _ rows: [CloudRow], _ state: SyncState) {
        func changed(_ prefix: String) -> [String: CloudRow] {
            Dictionary(rows.filter { $0.id.hasPrefix(prefix) }.map { ($0.id, $0) }, uniquingKeysWith: { _, b in b })
        }
        let favRows = changed("fav:\(rid):")
        let histRows = changed("hist:\(rid):")
        let hideRows = changed("hide:\(rid):")
        if favRows.isEmpty && histRows.isEmpty && hideRows.isEmpty { return }
        Session.shared.dataSynced(localId) { data in
            if !favRows.isEmpty {
                let list = data.favourites.filter { favRows[self.favId(rid, $0)] == nil } + favRows.values.compactMap { self.title($0, "fav:\(rid):") }
                data.favourites = list.sorted { (state.rows[self.favId(rid, $0)]?.at ?? 0) > (state.rows[self.favId(rid, $1)]?.at ?? 0) }
            }
            if !hideRows.isEmpty {
                let kept = (data.hidden ?? []).filter { hideRows[self.hideId(rid, $0)] == nil }
                let list = kept + hideRows.values.compactMap { self.title($0, "hide:\(rid):") }
                data.hidden = list.sorted { (state.rows[self.hideId(rid, $0)]?.at ?? 0) > (state.rows[self.hideId(rid, $1)]?.at ?? 0) }
            }
            if !histRows.isEmpty {
                let list = data.history.filter { histRows[self.histId(rid, $0)] == nil } + histRows.values.compactMap { self.history($0, rid) }
                data.history = list.sorted { $0.updatedAt > $1.updatedAt }
            }
        }
    }

    var openAccount: String? { Session.shared.account?.id }

    func merge(_ keep: Account, _ other: Account, rid: String, take: Set<String>, drop: Set<String>, _ state: SyncState) {
        let session = Session.shared
        let theirs = store.load(other.id)
        func both<T>(_ mine: [T], _ others: [T], _ id: (T) -> String) -> [T] {
            mine.filter { !take.contains(id($0)) && !drop.contains(id($0)) } + others.filter { take.contains(id($0)) }
        }
        func newest(_ list: [StreamItem], _ id: (StreamItem) -> String) -> [StreamItem] {
            list.sorted { (state.rows[id($0)]?.at ?? 0) > (state.rows[id($1)]?.at ?? 0) }
        }
        session.dataSynced(keep.id) { data in
            data.favourites = newest(both(data.favourites, theirs.favourites) { self.favId(rid, $0) }) { self.favId(rid, $0) }
            data.hidden = newest(both(data.hidden ?? [], theirs.hidden ?? []) { self.hideId(rid, $0) }) { self.hideId(rid, $0) }
            data.history = both(data.history, theirs.history) { self.histId(rid, $0) }.sorted { $0.updatedAt > $1.updatedAt }
        }
        Downloads.shared.accountMerged(from: other.id, to: keep.id)
        store.upsert(keep)
        store.remove(other)
        session.accountEdited(keep, auth: nil)
        Cloud.shared.playlistsChanged()
    }

    /// A favourite or a title hidden from Home.
    private func title(_ r: CloudRow, _ prefix: String) -> StreamItem? {
        guard !r.deleted, let d = r.data, let (kind, id) = split(r.id.dropFirst(prefix.count)),
              let type = ContentType(rawValue: kind) else { return nil }
        return StreamItem(
            id: id, name: text(d, "name") ?? "", icon: text(d, "icon"), categoryId: text(d, "categoryId"), type: type,
            ext: text(d, "ext"), rating: text(d, "rating"),
            added: (d["added"] as? NSNumber)?.int64Value, year: (d["year"] as? NSNumber)?.intValue
        )
    }

    private func history(_ r: CloudRow, _ rid: String) -> WatchEntry? {
        guard !r.deleted, let d = r.data, let (kindName, id) = split(r.id.dropFirst("hist:\(rid):".count)),
              let kind = WatchKind(rawValue: kindName) else { return nil }
        let at = (d["at"] as? NSNumber)?.int64Value ?? r.changedAt
        return WatchEntry(
            kind: kind, streamId: id, title: text(d, "title") ?? "", subtitle: text(d, "subtitle"), image: text(d, "image"),
            ext: text(d, "ext"), seriesId: text(d, "seriesId"), seriesName: text(d, "seriesName"),
            position: (d["pos"] as? NSNumber)?.doubleValue ?? 0, duration: (d["dur"] as? NSNumber)?.doubleValue ?? 0,
            finished: d["finished"] as? Bool ?? false, upNext: d["upNext"] as? Bool ?? false,
            updatedAt: Date(timeIntervalSince1970: Double(at) / 1000)
        )
    }

    /// "MOVIE:123" → its two parts.
    private func split(_ rest: Substring) -> (String, String)? {
        guard let colon = rest.firstIndex(of: ":") else { return nil }
        let id = rest[rest.index(after: colon)...]
        return colon > rest.startIndex && !id.isEmpty ? (String(rest[..<colon]), String(id)) : nil
    }

    private func text(_ d: JSONObject, _ key: String) -> String? {
        guard let s = d[key] as? String, !s.isEmpty else { return nil }
        return s
    }

    private func applySearches(_ rows: [CloudRow], _ state: SyncState) {
        let changed = Dictionary(rows.filter { $0.id.hasPrefix("search:") }.map { ($0.id, $0) }, uniquingKeysWith: { _, b in b })
        if changed.isEmpty { return }
        let list = Session.shared.searches.filter { changed[searchId($0)] == nil }
            + changed.values.filter { !$0.deleted }.compactMap { $0.data.flatMap { text($0, "text") } }
        let sorted = list.sorted { (state.rows[searchId($0)]?.at ?? 0) > (state.rows[searchId($1)]?.at ?? 0) }
        Session.shared.searchesSynced(Array(sorted.prefix(10)))
    }

    private func applySettings(_ rows: [CloudRow]) {
        for r in rows {
            guard !r.deleted, let d = r.data else { continue }
            if r.id.hasPrefix("clarity:") {
                func f(_ key: String) -> Float { (d[key] as? NSNumber)?.floatValue ?? 0 }
                let off = d["off"] as? Bool ?? false
                store.setClarity(off ? nil : ClaritySettings(
                    dialogue: f("dialogue"), air: f("air"), treble: f("treble"), mud: f("mud"),
                    focus: f("focus"), tame: f("tame"), balance: f("balance")
                ), for: String(r.id.dropFirst("clarity:".count)))
                continue
            }
            let flag = d["value"] as? Bool
            switch r.id {
            case "setting:hideAdult": if let flag { Session.shared.setHideAdult(flag) }
            case "setting:downloadWhileWatching": if let flag { store.downloadWhileWatching = flag }
            case "setting:autoPip": if let flag { store.autoPip = flag }
            case "setting:autoTrailers": if let flag { store.autoTrailers = flag }
            case "setting:autoRefreshDays": if let days = (d["value"] as? NSNumber)?.intValue { store.autoRefreshDays = days }
            case "setting:favouriteSort":
                if let sort = FavouriteSort.allCases.first(where: { $0.syncName == d["value"] as? String }) {
                    HomeLayout.shared.sortFavourites(by: sort)
                }
            case "setting:homeRows":
                let order = rowList(d["value"])
                if !order.isEmpty { HomeLayout.shared.rowsSynced(order) }
            // (Empty when every row shows again.)
            case "setting:homeHidden": HomeLayout.shared.hiddenSynced(Set(rowList(d["value"])))
            default: break
            }
        }
    }
}

private extension HomeRow {
    /// What the row is called in the account.
    var syncName: String {
        switch self {
        case .continueWatching: return "CONTINUE"
        case .downloads: return "DOWNLOADS"
        case .favouriteChannels: return "FAVOURITE_CHANNELS"
        case .favouriteVod: return "FAVOURITE_VOD"
        case .recentChannels: return "RECENT_CHANNELS"
        case .newMovies: return "NEW_MOVIES"
        case .newSeries: return "NEW_SERIES"
        }
    }
}

private extension FavouriteSort {
    var syncName: String {
        switch self {
        case .name: return "NAME"
        case .nameDesc: return "NAME_DESC"
        case .newest: return "NEWEST"
        case .oldest: return "OLDEST"
        }
    }
}
