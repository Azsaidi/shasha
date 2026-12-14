import Foundation

// Simulated devices syncing through a server with the rules of supabase/schema.sql.
// Run on a Mac, from ios/:
//   swiftc -parse-as-library Shasha/Data/Models.swift Shasha/Data/SyncEngine.swift Tests/SyncEngineTest.swift -o /tmp/t && /tmp/t

@MainActor var clock: Int64 = 1_800_000_000_000
@MainActor var failures = 0

@MainActor
func check(_ ok: Bool, _ what: String) {
    if !ok { failures += 1 }
    if !ok || !what.hasPrefix("seed") { print(ok ? "ok    \(what)" : "FAILED \(what)") }
}

@MainActor
func same(_ a: String, _ b: String, _ what: String) {
    check(a == b, what)
    if a != b { print("--- one\n\(a)\n--- other\n\(b)") }
}

struct Offline: Error {}

/// The same random changes for the same seed.
struct Seeded: RandomNumberGenerator {
    var state: UInt64
    mutating func next() -> UInt64 {
        state &+= 0x9E37_79B9_7F4A_7C15
        var z = state
        z = (z ^ (z >> 30)) &* 0xBF58_476D_1CE4_E5B9
        z = (z ^ (z >> 27)) &* 0x94D0_49BB_1331_11EB
        return z ^ (z >> 31)
    }
}

@MainActor
final class FakeServer {
    var rows: [String: CloudRow] = [:]
    var pushed = 0
    private var micros: Int64 = 0

    private func stamp() -> String {
        micros = max(micros + 1, clock * 1000)
        return CloudTime.format(micros / 1000).dropLast() + String(format: "%03d", Int(micros % 1000)) + "+00:00"
    }

    private func us(_ text: String) -> Int64 {
        let digits = text.split(separator: ".").last?.prefix { $0.isNumber } ?? ""
        return CloudTime.parse(text) * 1000 + (Int64((digits + "000000").prefix(6).suffix(3)) ?? 0)
    }

    private func copy(_ data: JSONObject?) -> JSONObject? {
        data.flatMap { try? JSONSerialization.jsonObject(with: JSONSerialization.data(withJSONObject: $0)) as? JSONObject }
    }

    func pull(_ since: String?, _ limit: Int) -> [CloudRow] {
        let from = since.map(us) ?? 0
        return rows.values.filter { us($0.serverAt) >= from }.sorted { us($0.serverAt) < us($1.serverAt) }.prefix(limit).map {
            CloudRow(id: $0.id, data: copy($0.data), deleted: $0.deleted, changedAt: $0.changedAt, serverAt: $0.serverAt)
        }
    }

    func push(_ changes: [CloudChange]) -> [CloudRow] {
        changes.compactMap { c in
            pushed += 1
            let at = min(c.changedAt, clock)
            if at < rows[c.id]?.changedAt ?? 0 { return nil }
            let row = CloudRow(id: c.id, data: copy(c.data), deleted: c.deleted, changedAt: at, serverAt: stamp())
            rows[c.id] = row
            return row
        }
    }
}

@MainActor
final class Device: SyncLocal, SyncServer {
    let server: FakeServer
    let skew: Int64
    var online = true
    var unreadable = false
    /// An older app has no use for the "unknown" setting.
    var updated = false
    var accounts: [Account] = []
    var history: [String: [String: JSONObject]] = [:]
    var favourites: [String: [String]] = [:]
    var searches: [String] = []
    var settings: [String: String] = [:]
    var engine: SyncEngine!

    init(_ server: FakeServer, skew: Int64 = 0) {
        self.server = server
        self.skew = skew
        make(SyncState())
    }

    private func make(_ state: SyncState) {
        let skew = self.skew
        engine = SyncEngine(state: state, local: self, server: self, now: { MainActor.assumeIsolated { clock } + skew }, save: {})
    }

    func restart() {
        // swiftlint:disable:next force_try
        make(try! JSONDecoder().decode(SyncState.self, from: JSONEncoder().encode(engine.state)))
    }

    @discardableResult
    func add(_ server: String, _ password: String = "p") -> Account {
        let a = Account(id: UUID().uuidString, name: "tv", server: server, username: "u", password: password)
        accounts.append(a)
        history[a.id] = [:]
        favourites[a.id] = []
        return a
    }

    func remove(_ a: Account) {
        accounts.removeAll { $0.id == a.id }
        history[a.id] = nil
        favourites[a.id] = nil
    }

    func watch(_ a: Account, _ key: String, _ pos: Int) { history[a.id]?[key] = ["title": key, "pos": pos, "at": clock] }

    func accounts(_ state: SyncState) -> [Account]? { unreadable ? nil : accounts }

    func snapshot(_ state: SyncState) -> [SyncItem]? {
        if unreadable { return nil }
        var out: [SyncItem] = []
        for a in accounts {
            guard let rid = state.profiles[a.id] else { continue }
            out.append(SyncItem(id: "profile:\(rid)", data: ["server": a.server, "username": a.username, "password": a.password], firstAt: 1))
            guard let entries = history[a.id] else {
                if state.rows.keys.contains(where: { $0.hasPrefix("hist:\(rid):") }) { SyncEngine.reset(state) }
                continue
            }
            for f in favourites[a.id] ?? [] { out.append(SyncItem(id: "fav:\(rid):\(f)", data: ["name": f], firstAt: 0)) }
            for (k, d) in entries.sorted(by: { $0.key < $1.key }) {
                out.append(SyncItem(id: "hist:\(rid):\(k)", data: d, firstAt: (d["at"] as? NSNumber)?.int64Value ?? 2))
            }
        }
        for s in searches { out.append(SyncItem(id: "search:\(s)", data: ["text": s], firstAt: 0)) }
        for (k, v) in settings.sorted(by: { $0.key < $1.key }) { out.append(SyncItem(id: "setting:\(k)", data: ["value": v], firstAt: 1)) }
        return out
    }

    func apply(_ rows: [CloudRow], _ state: SyncState) {
        for r in rows where r.id.hasPrefix("profile:") {
            let rid = String(r.id.dropFirst(8))
            let id = state.profiles.first { $0.value == rid }?.key
            if r.deleted {
                SyncEngine.dropProfile(state, rid)
                if let a = accounts.first(where: { $0.id == id }) { remove(a) }
                continue
            }
            let old = accounts.first { $0.id == id } ?? add("")
            state.profiles[old.id] = rid
            let i = accounts.firstIndex { $0.id == old.id }!
            accounts[i].server = r.data?["server"] as? String ?? ""
            accounts[i].password = r.data?["password"] as? String ?? ""
        }
        for (id, rid) in state.profiles {
            var h = history[id] ?? [:]
            var f = favourites[id] ?? []
            for r in rows {
                if r.id.hasPrefix("hist:\(rid):") { h[String(r.id.dropFirst("hist:\(rid):".count))] = r.deleted ? nil : r.data }
                if r.id.hasPrefix("fav:\(rid):") {
                    let key = String(r.id.dropFirst("fav:\(rid):".count))
                    f.removeAll { $0 == key }
                    if !r.deleted { f.append(key) }
                }
            }
            history[id] = h
            favourites[id] = f.sorted { (state.rows["fav:\(rid):\($0)"]?.at ?? 0) > (state.rows["fav:\(rid):\($1)"]?.at ?? 0) }
        }
        for r in rows where r.id.hasPrefix("search:") {
            let q = String(r.id.dropFirst(7))
            searches.removeAll { $0 == q }
            if !r.deleted { searches.append(q) }
        }
        searches = Array(searches.sorted { (state.rows["search:\($0)"]?.at ?? 0) > (state.rows["search:\($1)"]?.at ?? 0) }.prefix(10))
        for r in rows where r.id.hasPrefix("setting:") && (updated || r.id != "setting:unknown") { settings[String(r.id.dropFirst(8))] = r.data?["value"] as? String }
    }

    var openAccount: String?

    func merge(_ keep: Account, _ other: Account, rid: String, take: Set<String>, drop: Set<String>, _ state: SyncState) {
        var h = history[keep.id] ?? [:]
        var f = favourites[keep.id] ?? []
        for id in take.union(drop) {
            h[id.replacingOccurrences(of: "hist:\(rid):", with: "")] = nil
            f.removeAll { id == "fav:\(rid):\($0)" }
        }
        for (k, d) in history[other.id] ?? [:] where take.contains("hist:\(rid):\(k)") { h[k] = d }
        f += (favourites[other.id] ?? []).filter { take.contains("fav:\(rid):\($0)") }
        history[keep.id] = h
        favourites[keep.id] = f.sorted { (state.rows["fav:\(rid):\($0)"]?.at ?? 0) > (state.rows["fav:\(rid):\($1)"]?.at ?? 0) }
        if let i = accounts.firstIndex(where: { $0.id == keep.id }) { accounts[i] = keep }
        remove(other)
    }

    func pull(since: String?, limit: Int) async throws -> [CloudRow] {
        if !online { throw Offline() }
        return server.pull(since, limit)
    }

    func push(_ changes: [CloudChange]) async throws -> [CloudRow] {
        if !online { throw Offline() }
        return server.push(changes)
    }

    func sync() async {
        clock += 1000
        _ = try? await engine.sync()
        clock += 1000
    }

    func change() {
        clock += 1000
        engine.scan()
    }

    /// Everything on the device; `order` = false ignores the order of lists.
    func dump(order: Bool = true) -> String {
        func list(_ l: [String]) -> String { (order ? l : l.sorted()).joined(separator: ",") }
        let playlists = accounts.sorted { $0.server < $1.server }.map { a in
            let h = (history[a.id] ?? [:]).sorted { $0.key < $1.key }.map { "\($0.key)@\($0.value["pos"] ?? "")" }
            return "\(a.server)|\(a.password)\nF \(list(favourites[a.id] ?? []))\nH \(h.joined(separator: ","))"
        }
        let t = settings.sorted { $0.key < $1.key }.map { "\($0.key)=\($0.value)" }.joined(separator: ",")
        return (playlists + ["S \(list(searches))", "T \(t)"]).joined(separator: "\n")
    }
}

@MainActor
func bothWays() async {
    let server = FakeServer()
    let a = Device(server), b = Device(server)
    let pa = a.add("http://x")
    a.favourites[pa.id] = ["MOVIE:3", "LIVE:1", "SERIES:9"]
    for i in 0..<1500 {
        a.watch(pa, "EPISODE:\(i)", i)
        clock += 10
    }
    a.searches = ["b", "a"]
    await a.sync()
    await b.sync()
    same(a.dump(), b.dump(), "a new device gets everything")

    let sent = server.pushed
    for _ in 0..<3 { await a.sync(); await b.sync() }
    a.restart(); b.restart()
    await a.sync(); await b.sync()
    check(sent == server.pushed, "nothing is sent when nothing changed")

    let pb = b.accounts[0]
    b.watch(pb, "EPISODE:7", 777)
    b.change(); await b.sync(); await a.sync()
    same(a.dump(), b.dump(), "a change goes the other way")
    check(server.pushed == sent + 1, "only the change is sent")

    b.history[pb.id] = [:]
    b.change(); await b.sync(); await a.sync()
    check(a.history[pa.id]?.isEmpty == true, "clearing history clears it everywhere")

    a.remove(pa)
    a.change(); await a.sync(); await b.sync()
    check(b.accounts.isEmpty, "removing a playlist removes it everywhere")
}

@MainActor
func lostData() async {
    let server = FakeServer()
    let a = Device(server)
    let p = a.add("http://x")
    for i in 0..<20 {
        a.watch(p, "MOVIE:\(i)", i)
        clock += 10
    }
    await a.sync()
    let before = a.dump()
    a.unreadable = true
    a.change(); await a.sync()
    a.unreadable = false
    await a.sync()
    check(!server.rows.values.contains { $0.deleted }, "unreadable data deletes nothing")
    a.history[p.id] = nil
    a.favourites[p.id] = nil
    a.restart(); a.change(); await a.sync()
    check(!server.rows.values.contains { $0.deleted }, "lost data deletes nothing")
    same(before, a.dump(), "lost data comes back")
}

@MainActor
func sameLogin() async {
    let server = FakeServer()
    let a = Device(server), b = Device(server)
    a.add("http://x", "new")
    await a.sync()
    b.watch(b.add("http://x/", "old"), "MOVIE:1", 5)
    await b.sync(); await a.sync()
    check(b.accounts.count == 1 && b.accounts[0].password == "new", "the same login on two devices is one playlist")
    check(a.history[a.accounts[0].id]?["MOVIE:1"] != nil, "its history is merged")
}

/// Typed in two ways, so in the account twice: becomes one playlist with everything in it.
@MainActor
func typedTwoWays(open: String) async {
    let server = FakeServer()
    let phone = Device(server), tv = Device(server), old = Device(server)
    let p80 = phone.add("http://x:80")
    phone.add("http://x/", "other")
    for d in [phone, tv, old] { await d.sync() }
    check(phone.accounts.count == 2, "different passwords stay apart")
    func of(_ d: Device, _ s: String) -> Account { d.accounts.first { $0.server == s || $0.server == s + "/" }! }
    tv.openAccount = of(tv, open).id
    tv.watch(of(tv, "http://x"), "EPISODE:5", 1776)
    tv.watch(of(tv, "http://x"), "EPISODE:4", 462)
    tv.change(); await tv.sync()
    phone.watch(p80, "EPISODE:5", 3000)
    phone.watch(p80, "EPISODE:6", 0)
    phone.change(); await phone.sync()
    old.watch(of(old, "http://x"), "MOVIE:9", 9); old.change()
    for d in [phone, tv, old] {
        for i in d.accounts.indices { d.accounts[i].password = "p" }
        d.change()
    }
    await phone.sync(); await tv.sync(); await phone.sync()
    check(tv.accounts.count == 1 && tv.accounts[0].id == tv.openAccount, "typed two ways, \(open) open: one playlist, still open")
    same(phone.dump(), tv.dump(), "the same on both")
    let h = tv.history[tv.accounts[0].id] ?? [:]
    check((h["EPISODE:5"]?["pos"] as? NSNumber)?.intValue == 3000 && h["EPISODE:4"] != nil && h["EPISODE:6"] != nil, "the newest of each")
    await old.sync(); await phone.sync(); await tv.sync()
    check(phone.history[phone.accounts[0].id]?["MOVIE:9"] != nil, "one that was offline brings what it had")
    same(phone.dump(), old.dump(), "and is the same too")
    let sent = server.pushed
    for d in [phone, tv, old, phone] { d.restart(); await d.sync() }
    check(sent == server.pushed, "then it's quiet")
}

@MainActor
func random(_ seed: Int) async {
    var rnd = Seeded(state: UInt64(seed))
    let server = FakeServer()
    let devices = (0..<3).map { _ in Device(server, skew: Int64.random(in: -3000..<3000, using: &rnd)) }
    for _ in 0..<80 {
        let x = devices[Int.random(in: 0..<3, using: &rnd)]
        clock += Int64.random(in: 1..<5000, using: &rnd)
        let acc = x.accounts.randomElement(using: &rnd)
        switch Int.random(in: 0..<12, using: &rnd) {
        case 0:
            let s = "http://s\(Int.random(in: 0..<3, using: &rnd))" + ["", ":80", "/"].randomElement(using: &rnd)!
            if !x.accounts.contains(where: { $0.server == s }) { x.openAccount = x.add(s).id }
        case 1: if let acc, Int.random(in: 0..<4, using: &rnd) == 0 { x.remove(acc) }
        case 2, 3, 4: if let acc { x.watch(acc, "MOVIE:\(Int.random(in: 0..<6, using: &rnd))", Int.random(in: 0..<1000, using: &rnd)) }
        case 5: if let acc { x.history[acc.id]?["MOVIE:\(Int.random(in: 0..<6, using: &rnd))"] = nil }
        case 6:
            if let acc {
                let f = "LIVE:\(Int.random(in: 0..<5, using: &rnd))"
                var list = x.favourites[acc.id] ?? []
                if let i = list.firstIndex(of: f) { list.remove(at: i) } else { list.insert(f, at: 0) }
                x.favourites[acc.id] = list
            }
        case 7:
            let q = "q\(Int.random(in: 0..<14, using: &rnd))"
            x.searches = Array(([q] + x.searches.filter { $0 != q }).prefix(10))
        case 8: x.online.toggle()
        case 9: x.restart()
        case 10: x.settings["k\(Int.random(in: 0..<2, using: &rnd))"] = "\(Int.random(in: 0..<9, using: &rnd))"
        default: await x.sync()
        }
        x.engine.scan()
    }
    for d in devices { d.online = true }
    for _ in 0..<4 { for d in devices { await d.sync() } }
    same(devices[0].dump(order: false), devices[1].dump(order: false), "seed \(seed) 1=2")
    same(devices[1].dump(order: false), devices[2].dump(order: false), "seed \(seed) 2=3")
}

/// Rows an older app didn't know arrive once it's updated.
@MainActor
func updatedApp() async {
    let server = FakeServer()
    let a = Device(server), b = Device(server)
    a.updated = true
    a.add("http://x"); await a.sync(); await b.sync()
    a.settings["unknown"] = "1"; a.change(); await a.sync(); await b.sync()
    check(b.settings.isEmpty, "an older app leaves a row it doesn't know")
    b.updated = true; b.engine.state.format = nil; b.restart(); b.change(); await b.sync(); await a.sync()
    check(b.settings["unknown"] == "1" && a.settings["unknown"] == "1", "and gets it after updating")
}

@main
struct Tests {
    @MainActor
    static func main() async {
        await bothWays()
        await lostData()
        await sameLogin()
        await updatedApp()
        await typedTwoWays(open: "http://x")
        await typedTwoWays(open: "http://x:80")
        for seed in 0..<1000 where failures < 5 { await random(seed) }
        check(failures == 0, "1000 random runs on three devices end up the same")
        check(SyncEngine.place(" HTTP://Example.com:80/ ") == "example.com" && SyncEngine.place("https://example.com:443/a") == "example.com/a"
            && SyncEngine.place("http://example.com:8080") == "example.com:8080", "the same place, however it's typed")
        // The same values are checked in the Android test.
        check(SyncEngine.profileId(server: "HTTP://Example.com:8080", username: "Joe") == "555782909cce667da825fcff", "playlist ids match the other apps")
        check(CloudTime.parse("2027-01-15T08:00:00.123456+00:00") == 1_800_000_000_123, "server time")
        check(CloudTime.parse("2027-01-15T08:00:00.1+00:00") == 1_800_000_000_100, "server time, one decimal")
        check(CloudTime.parse("2027-01-15T08:00:00+00:00") == 1_800_000_000_000, "server time, whole seconds")
        check(CloudTime.format(1_800_000_000_005) == "2027-01-15T08:00:00.005Z", "time sent")
        exit(failures == 0 ? 0 : 1)
    }
}
