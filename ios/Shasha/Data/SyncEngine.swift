import CryptoKit
import Foundation

typealias JSONObject = [String: Any]

/// One thing on this device that syncs. `firstAt` is its change time when a device first joins an
/// account: 0 = now (keeping the order), 1 = the account's copy wins.
struct SyncItem {
    let id: String
    let data: JSONObject
    let firstAt: Int64
}

/// One row as the server has it.
struct CloudRow {
    let id: String
    let data: JSONObject?
    let deleted: Bool
    let changedAt: Int64
    let serverAt: String
}

/// One change to send.
struct CloudChange {
    let id: String
    let data: JSONObject?
    let deleted: Bool
    let changedAt: Int64
}

/// `hash` is a fingerprint of the data, to notice changes; `at` is when it changed (Unix ms).
struct SyncRow: Codable {
    var hash: String
    var at: Int64
}

/// What this device knows about the account, kept between runs.
final class SyncState: Codable {
    /// Playlist id on this device → its id in the account.
    var profiles: [String: String] = [:]
    var rows: [String: SyncRow] = [:]
    /// Changed here, not sent yet.
    var dirty: Set<String> = []
    /// Deleted here, not sent yet (id → when).
    var gone: [String: Int64] = [:]
    /// The server time everything has been read up to; nil until the first sync.
    var cursor: String?
    /// A playlist was added here: rows of it that were skipped before (it may be one that comes back) are wanted now.
    var readAll = false
    /// The `SyncEngine.format` of the app that last used this (nil: from before there was one).
    var format: Int?
}

/// The device's own data, as the engine needs it.
@MainActor
protocol SyncLocal: AnyObject {
    /// The playlists on this device, or nil when they can't be read right now.
    func accounts(_ state: SyncState) -> [Account]?
    /// Everything that syncs, or nil when something can't be read right now.
    func snapshot(_ state: SyncState) -> [SyncItem]?
    /// Puts changes from the account into the app's data.
    func apply(_ rows: [CloudRow], _ state: SyncState)
    /// The playlist that's open: the one to keep when two turn out to be the same.
    var openAccount: String? { get }
    /// `other` is the same login as `keep`: takes over its things named in `take`, drops keep's own things
    /// named in `take` or `drop`, and removes `other`. Row ids are `rid`'s; `state` already has everything
    /// under it. `keep` comes with the details it should have from now on.
    func merge(_ keep: Account, _ other: Account, rid: String, take: Set<String>, drop: Set<String>, _ state: SyncState)
}

@MainActor
protocol SyncServer: AnyObject {
    func pull(since: String?, limit: Int) async throws -> [CloudRow]
    /// Sends changes; returns the rows the server took (it skips ones older than its own).
    func push(_ changes: [CloudChange]) async throws -> [CloudRow]
}

/// Keeps the device and the account the same: finds what changed here by comparing with what was
/// last synced, and the newest change of each row wins. Same rules in the Windows and Android apps
/// (supabase/SYNC.md).
@MainActor
final class SyncEngine {
    private static let pageSize = 1000
    private static let pushSize = 200
    /// Goes up when the app learns a new kind of row. Rows an older version had no use for are gone from its
    /// notes, so after an update everything is read once more. 2: "hide:" and "setting:homeHidden". 3: "setting:autoTrailers".
    private static let format = 3

    let state: SyncState
    private unowned let local: SyncLocal
    private unowned let server: SyncServer
    private let now: () -> Int64
    private let save: () -> Void
    /// Rows already handled, by server time: reading overlaps a little, so they come again.
    private var seen: [String: String] = [:]

    init(state: SyncState, local: SyncLocal, server: SyncServer, now: @escaping () -> Int64, save: @escaping () -> Void) {
        self.state = state
        self.local = local
        self.server = server
        self.now = now
        self.save = save
        if (state.format ?? 0) < Self.format {
            state.readAll = true
            state.format = Self.format
        }
    }

    var hasChanges: Bool { !state.dirty.isEmpty || !state.gone.isEmpty }

    /// All that's waiting is how far something was watched.
    var onlyWatching: Bool { state.gone.isEmpty && state.dirty.allSatisfy { $0.hasPrefix("hist:") } }

    /// Whether a row missing from this device means it was deleted here.
    private func owned(_ id: String) -> Bool {
        guard let rid = Self.profile(of: id) else { return id.hasPrefix("search:") }
        return state.profiles.values.contains(rid)
    }

    /// Notes what changed on this device since last time. False when the data couldn't be read.
    @discardableResult
    func scan() -> Bool { state.cursor != nil && scan(first: false) }

    private func scan(first: Bool) -> Bool {
        guard let accounts = local.accounts(state) else { return false }
        for acc in accounts where state.profiles[acc.id] == nil {
            let base = Self.profileId(server: acc.server, username: acc.username)
            var rid = base
            var n = 2
            while state.profiles.values.contains(rid) {
                rid = "\(base)-\(n)"
                n += 1
            }
            state.profiles[acc.id] = rid
            if !first { state.readAll = true }
        }
        guard let items = local.snapshot(state) else { return false }
        // This device's data turned out to be missing: start over from the account's copy.
        if !first && state.cursor == nil { return true }

        let time = now()
        var here = Set<String>()
        var index: Int64 = 0
        for item in items {
            if item.id.utf16.count > 300 || !here.insert(item.id).inserted { continue }
            let json = Self.json(item.data)
            if json.count > 15_000 { continue }
            let hash = Self.fingerprint(json)
            if var row = state.rows[item.id] {
                if row.hash == hash { continue }
                row.hash = hash
                row.at = max(time, row.at + 1)
                state.rows[item.id] = row
            } else {
                // One ms apart, so lists ordered by time keep the order they have here.
                var at = time - index
                if first && item.firstAt > 0 { at = min(item.firstAt, time) } else { index += 1 }
                if let gone = state.gone.removeValue(forKey: item.id) { at = max(at, gone + 1) }
                state.rows[item.id] = SyncRow(hash: hash, at: at)
            }
            state.dirty.insert(item.id)
        }
        for (id, row) in state.rows where !here.contains(id) && owned(id) {
            state.gone[id] = max(time, row.at + 1)
            state.rows[id] = nil
            state.dirty.remove(id)
        }
        // Playlists removed here: their rows are marked as deleted above, so the link can go.
        let ids = Set(accounts.map(\.id))
        state.profiles = state.profiles.filter { ids.contains($0.key) }
        save()
        return true
    }

    /// Reads what's new in the account, then sends what's new here. False when local data couldn't be read.
    func sync() async throws -> Bool {
        // Changes made here get their time now, not after a slow download.
        if state.cursor != nil && !scan(first: false) { return false }
        // (The scan may have found this device's data missing and started over.)
        let first = state.cursor == nil

        var (rows, cursor) = try await read(all: first || state.readAll)
        if !first && !state.readAll && rows.contains(where: isNewProfile) { (rows, cursor) = try await read(all: true) }

        // No waiting from here until the changes are in, so nothing can change in between.
        state.readAll = false
        match(rows)
        if !scan(first: first) { return false }
        if !first && state.cursor == nil { return try await sync() }
        let moved = followMerged(rows)
        accept(rows)
        if !first && state.cursor == nil { return try await sync() }
        let merged = mergeSame() || moved
        state.cursor = cursor ?? CloudTime.format(now() - 60_000)
        save()

        while hasChanges {
            let batch = Array(changes().prefix(Self.pushSize))
            if batch.isEmpty { break }
            sent(batch, try await server.push(batch))
            save()
        }
        // Things from the other copy may have been deleted in this one long ago: the account knows.
        if merged {
            state.readAll = true
            return try await sync()
        }
        return true
    }

    /// The rows changed since last time, or all of them, and the server time they go up to.
    private func read(all: Bool) async throws -> ([CloudRow], String?) {
        if all { seen = [:] }
        var rows: [CloudRow] = []
        var places: [String: Int] = [:]
        var cursor = state.cursor
        var since = all ? nil : cursor.map { CloudTime.format(CloudTime.parse($0) - 10_000) }
        while true {
            let page = try await server.pull(since: since, limit: Self.pageSize)
            for row in page {
                if let i = places[row.id] {
                    rows[i] = row
                } else {
                    places[row.id] = rows.count
                    rows.append(row)
                }
            }
            if let last = page.last { cursor = last.serverAt }
            if page.count < Self.pageSize { return (rows, cursor) }
            since = cursor
        }
    }

    /// A playlist this device doesn't have.
    private func isNewProfile(_ r: CloudRow) -> Bool {
        !r.deleted && r.id.hasPrefix("profile:") && !state.profiles.values.contains(String(r.id.dropFirst(8)))
    }

    /// Everything waiting to be sent.
    private func changes() -> [CloudChange] {
        var list = state.gone.map { CloudChange(id: $0.key, data: nil, deleted: true, changedAt: $0.value) }
        if !state.dirty.isEmpty {
            for item in local.snapshot(state) ?? [] {
                if state.dirty.contains(item.id), let row = state.rows[item.id] {
                    list.append(CloudChange(id: item.id, data: item.data, deleted: false, changedAt: row.at))
                }
            }
        }
        // Playlists first: the other devices need them for the rest.
        return list.filter { $0.id.hasPrefix("profile:") } + list.filter { !$0.id.hasPrefix("profile:") }
    }

    private func sent(_ batch: [CloudChange], _ taken: [CloudRow]) {
        for r in taken { seen[r.id] = r.serverAt }
        for c in batch {
            // Changed again while it was being sent: it stays on the list.
            if c.deleted {
                if state.gone[c.id] == c.changedAt { state.gone[c.id] = nil }
            } else if state.rows[c.id] == nil || state.rows[c.id]?.at == c.changedAt {
                state.dirty.remove(c.id)
            }
        }
        // The server corrects times from a clock that runs ahead: keep the same time as the other devices.
        for r in taken where !state.dirty.contains(r.id) && r.changedAt > 0 { state.rows[r.id]?.at = r.changedAt }
    }

    /// The same IPTV login on both sides is one playlist.
    private func match(_ rows: [CloudRow]) {
        guard let accounts = local.accounts(state) else { return }
        for r in rows where isNewProfile(r) {
            guard let data = r.data, let same = accounts.first(where: {
                state.profiles[$0.id] == nil && $0.username == data["username"] as? String
                    && Self.place($0.server) == Self.place(data["server"] as? String ?? "")
            }) else { continue }
            state.profiles[same.id] = String(r.id.dropFirst(8))
        }
    }

    /// The same IPTV login can be in the account twice, e.g. typed as "host" on one device and "host:80" on
    /// another. Those are one playlist: everything goes to the one with the lowest id, which every device picks.
    private func mergeSame() -> Bool {
        var merged = false
        while true {
            let accounts = (local.accounts(state) ?? []).filter { state.profiles[$0.id] != nil }
            let groups = Dictionary(grouping: accounts) { Self.login(of: $0) }
            guard let group = groups.values.first(where: { $0.count > 1 }) else { return merged }
            let same = group.sorted { (state.profiles[$0.id] ?? "") < (state.profiles[$1.id] ?? "") }
            merge(same[0], same[1])
            merged = true
        }
    }

    /// Another device merged two copies, so one of them is deleted in the account. What was only here yet
    /// goes along instead of being deleted with it.
    private func followMerged(_ rows: [CloudRow]) -> Bool {
        let deleted = Set(rows.filter { $0.deleted && $0.id.hasPrefix("profile:") }.map { String($0.id.dropFirst(8)) })
        guard !deleted.isEmpty, let accounts = local.accounts(state) else { return false }
        var moved = false
        for other in accounts {
            guard let rid = state.profiles[other.id], deleted.contains(rid) else { continue }
            let login = Self.login(of: other)
            let here = accounts.first { a in
                guard a.id != other.id, let id = state.profiles[a.id], id != rid, !deleted.contains(id) else { return false }
                return Self.login(of: a) == login
            }
            let there = rows.first { r in
                guard isNewProfile(r), let d = r.data else { return false }
                return Self.login(d["server"] as? String ?? "", d["username"] as? String ?? "", d["password"] as? String ?? "") == login
            }
            if let here {
                merge(here, other)
            } else if let there {
                let to = String(there.id.dropFirst(8))
                rename(rid, to)
                state.profiles[other.id] = to
            } else {
                continue
            }
            moved = true
        }
        return moved
    }

    /// Puts everything of `other` into `into`, the newest of each, and removes it. Call right after a scan.
    private func merge(_ into: Account, _ other: Account) {
        guard let rid = state.profiles[into.id], let otherRid = state.profiles[other.id] else { return }
        // The open one stays open: what's playing or being browsed goes on undisturbed.
        let swap = local.openAccount == other.id
        let stays = swap ? other : into
        let goes = swap ? into : other
        func things(_ of: String) -> Set<String> {
            Set(state.rows.keys.filter { Self.profile(of: $0) == of && !$0.hasPrefix("profile:") })
        }
        let others = Set(things(otherRid).map { Self.moved($0, rid) })
        let news = rename(otherRid, rid)
        let ids = things(rid)
        // What the one that stays has to get from the one that goes, and what it has that was deleted in the other copy since.
        let take = swap ? ids.subtracting(news) : news
        let drop = swap ? others.subtracting(ids) : []
        state.profiles[goes.id] = nil
        state.profiles[stays.id] = rid
        var keep = into
        keep.id = stays.id
        local.merge(keep, goes, rid: rid, take: take, drop: drop, state)
        save()
    }

    /// Moves the rows of playlist `from` to `to`, where they're newer. Returns the new ids of those.
    @discardableResult
    private func rename(_ from: String, _ to: String) -> Set<String> {
        let time = now()
        var news = Set<String>()
        for (id, row) in state.rows where Self.profile(of: id) == from {
            state.rows[id] = nil
            state.dirty.remove(id)
            state.gone[id] = max(time, row.at + 1)
            if id.hasPrefix("profile:") { continue }
            let target = Self.moved(id, to)
            if row.at <= state.rows[target]?.at ?? state.gone[target] ?? -1 { continue }
            state.gone[target] = nil
            state.rows[target] = row
            state.dirty.insert(target)
            news.insert(target)
        }
        return news
    }

    private func accept(_ rows: [CloudRow]) {
        var accepted: [CloudRow] = []
        for r in rows {
            if seen[r.id] == r.serverAt { continue }
            seen[r.id] = r.serverAt
            let mine = state.gone[r.id] ?? state.rows[r.id]?.at ?? -1
            if r.changedAt < mine { continue }
            state.gone[r.id] = nil
            // Deleted there and not here anyway.
            if r.deleted && state.rows[r.id] == nil { continue }
            state.dirty.remove(r.id)
            state.rows[r.id] = r.deleted ? nil : SyncRow(hash: "", at: r.changedAt)
            accepted.append(r)
        }
        if accepted.isEmpty { return }
        local.apply(accepted, state)

        // Remember each row as this device now has it. One it has no use for (an unknown setting, a
        // playlist that's gone) is forgotten; one that fell off a full list counts as deleted at the next scan.
        guard let items = local.snapshot(state) else { return }
        let here = Dictionary(items.map { ($0.id, $0) }, uniquingKeysWith: { a, _ in a })
        for r in accepted where !r.deleted && state.rows[r.id] != nil {
            if let item = here[r.id] {
                state.rows[r.id]?.hash = Self.fingerprint(Self.json(item.data))
            } else if !owned(r.id) {
                state.rows[r.id] = nil
            }
        }
        _ = scan(first: false)
    }

    // MARK: Helpers

    private nonisolated static func sha256(_ data: Data) -> String {
        SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
    }

    private nonisolated static func json(_ data: JSONObject) -> Data {
        (try? JSONSerialization.data(withJSONObject: data, options: [.sortedKeys, .withoutEscapingSlashes])) ?? Data()
    }

    private nonisolated static func fingerprint(_ json: Data) -> String { String(sha256(json).prefix(20)) }

    /// A playlist's id in the account, the same on every device.
    nonisolated static func profileId(server: String, username: String) -> String {
        String(sha256(Data("\(server.lowercased())\n\(username)".utf8)).prefix(24))
    }

    /// Where a playlist comes from, however it was typed: "http://Host:80/" and "host" are the same place.
    nonisolated static func place(_ server: String) -> String {
        var s = server.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        while s.hasSuffix("/") { s.removeLast() }
        let port = s.hasPrefix("https://") ? ":443" : ":80"
        if let start = s.range(of: "://") { s = String(s[start.upperBound...]) }
        let host = s.prefix { $0 != "/" }
        let path = s.dropFirst(host.count)
        return (host.hasSuffix(port) ? String(host.dropLast(port.count)) : String(host)) + String(path)
    }

    nonisolated static func login(_ server: String, _ username: String, _ password: String) -> String {
        "\(place(server))\n\(username)\n\(password)"
    }

    nonisolated static func login(of a: Account) -> String { login(a.server, a.username, a.password) }

    private nonisolated static func moved(_ id: String, _ rid: String) -> String {
        let parts = id.split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
        return "\(parts[0]):\(rid):\(parts.count > 2 ? String(parts[2]) : "")"
    }

    /// The playlist part of a row id ("fav:RID:…"), or nil for rows that aren't about a playlist.
    nonisolated static func profile(of id: String) -> String? {
        let parts = id.split(separator: ":", maxSplits: 2, omittingEmptySubsequences: false)
        guard parts.count >= 2, ["profile", "fav", "hist", "hide"].contains(parts[0]) else { return nil }
        return String(parts[1])
    }

    /// Forgets a playlist that was removed from the account on another device.
    static func dropProfile(_ state: SyncState, _ rid: String) {
        state.profiles = state.profiles.filter { $0.value != rid }
        state.rows = state.rows.filter { profile(of: $0.key) != rid }
        state.dirty = state.dirty.filter { profile(of: $0) != rid }
        state.gone = state.gone.filter { profile(of: $0.key) != rid }
    }

    /// Starts over from the account's copy (this device's own data was lost).
    static func reset(_ state: SyncState) {
        state.rows = [:]
        state.dirty = []
        state.gone = [:]
        state.cursor = nil
    }
}

/// The server's times: "2026-12-13T10:00:00.123456+00:00" (always UTC).
enum CloudTime {
    private static let formatter: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = TimeZone(secondsFromGMT: 0)
        f.dateFormat = "yyyy-MM-dd'T'HH:mm:ss"
        return f
    }()

    static func parse(_ text: String) -> Int64 {
        guard let date = formatter.date(from: String(text.prefix(19))) else { return 0 }
        let seconds = Int64(date.timeIntervalSince1970.rounded()) * 1000
        let rest = text.dropFirst(19)
        guard rest.first == "." else { return seconds }
        let digits = rest.dropFirst().prefix { ("0"..."9").contains($0) }
        return seconds + (Int64((digits + "000").prefix(3)) ?? 0)
    }

    static func format(_ ms: Int64) -> String {
        let part = ((ms % 1000) + 1000) % 1000
        let date = Date(timeIntervalSince1970: TimeInterval((ms - part) / 1000))
        return formatter.string(from: date) + "." + String(format: "%03d", Int(part)) + "Z"
    }
}
