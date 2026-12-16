import Foundation

/// What we keep for each account: favourites, watch history and searches.
struct AccountData: Codable {
    var favourites: [StreamItem] = []
    var history: [WatchEntry] = []
    var searches: [String] = []
    var lastRefresh: Date? = nil
    /// Titles kept off Home. Optional: data saved by older versions doesn't have it.
    var hidden: [StreamItem]? = nil
}

/// Settings and saved data. Settings live in UserDefaults, per-account data in JSON files.
final class Store {
    static let shared = Store()
    /// Posted when an account's favourites or history were saved.
    static let dataChanged = Notification.Name("ShashaDataChanged")
    private let defaults = UserDefaults.standard
    private let dir: URL
    /// What was last read or saved, so reading never gets an older copy than one still being written.
    private var memory: [String: AccountData] = [:]
    /// Accounts whose saved data was there but couldn't be read.
    private var unreadable = Set<String>()
    private let writing = DispatchQueue(label: "com.azsaidi.shasha.store", qos: .utility)

    private init() {
        let support = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        dir = support.appendingPathComponent("accounts", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    // MARK: Accounts

    var accounts: [Account] {
        get { readableAccounts ?? [] }
        set { defaults.set(try? JSONEncoder().encode(newValue), forKey: "accounts") }
    }

    /// The playlists, or nil when there's nothing saved or it can't be read.
    var readableAccounts: [Account]? {
        defaults.data(forKey: "accounts").flatMap { try? JSONDecoder().decode([Account].self, from: $0) }
    }

    var hasAccounts: Bool { defaults.object(forKey: "accounts") != nil }

    var currentAccountId: String? {
        get { defaults.string(forKey: "currentAccount") }
        set { defaults.set(newValue, forKey: "currentAccount") }
    }

    func upsert(_ account: Account) {
        var list = accounts
        if let i = list.firstIndex(where: { $0.id == account.id }) { list[i] = account } else { list.append(account) }
        accounts = list
    }

    func remove(_ account: Account) {
        accounts = accounts.filter { $0.id != account.id }
        if currentAccountId == account.id { currentAccountId = nil }
        memory[account.id] = nil
        unreadable.remove(account.id)
        let url = file(account.id)
        writing.async { try? FileManager.default.removeItem(at: url) }
        CatalogCache.clear(account.id)
    }

    // MARK: Per-account data

    private func file(_ id: String) -> URL { dir.appendingPathComponent("\(id).json") }

    func load(_ accountId: String) -> AccountData {
        if let value = memory[accountId] { return value }
        guard let data = try? Data(contentsOf: file(accountId)),
              let value = try? JSONDecoder().decode(AccountData.self, from: data) else {
            if FileManager.default.fileExists(atPath: file(accountId).path) { unreadable.insert(accountId) }
            return AccountData()
        }
        memory[accountId] = value
        return value
    }

    /// For syncing: data that's missing or couldn't be read mustn't look like the person deleted it.
    func lostData(_ accountId: String) -> Bool {
        unreadable.contains(accountId)
            || (memory[accountId] == nil && !FileManager.default.fileExists(atPath: file(accountId).path))
    }

    func save(_ value: AccountData, for accountId: String) {
        memory[accountId] = value
        unreadable.remove(accountId)
        let url = file(accountId)
        writing.async {
            if let data = try? JSONEncoder().encode(value) { try? data.write(to: url, options: .atomic) }
        }
        NotificationCenter.default.post(name: Store.dataChanged, object: nil)
    }

    // MARK: Settings

    /// "auto", "ts" or "m3u8".
    var liveFormat: String {
        get { defaults.string(forKey: "liveFormat") ?? "auto" }
        set { defaults.set(newValue, forKey: "liveFormat") }
    }

    /// "auto", "apple" or "vlc".
    var player: String {
        get { defaults.string(forKey: "player") ?? "auto" }
        set { defaults.set(newValue, forKey: "player") }
    }

    /// "Clearer sound" for a series, film or channel: 0 normal, 1 clearer, 2 much clearer.
    /// Clearer sound for a series / film / channel (nil = off). Older 1/2 levels become the presets.
    func clarity(_ key: String) -> ClaritySettings? {
        let k = "claritySettings:\(key)"
        if let data = defaults.data(forKey: k) { return try? JSONDecoder().decode(ClaritySettings.self, from: data) }
        if defaults.string(forKey: k) == "off" { return nil }
        switch defaults.integer(forKey: "clarity:\(key)") {
        case 1: return .clearer
        case 2: return .muchClearer
        default: return nil
        }
    }

    func setClarity(_ settings: ClaritySettings?, for key: String) {
        let k = "claritySettings:\(key)"
        if let settings, let data = try? JSONEncoder().encode(settings) {
            defaults.set(data, forKey: k)
        } else {
            defaults.set("off", forKey: k)
        }
    }

    /// Every title with its own sound choice (nil = off).
    func allClarity() -> [(key: String, settings: ClaritySettings?)] {
        let prefix = "claritySettings:"
        return defaults.dictionaryRepresentation().keys.filter { $0.hasPrefix(prefix) }.sorted().map {
            let key = String($0.dropFirst(prefix.count))
            return (key, clarity(key))
        }
    }

    var hideAdult: Bool {
        get { defaults.object(forKey: "hideAdult") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "hideAdult") }
    }

    /// On 1-connection plans: still try to download while something plays.
    var downloadWhileWatching: Bool {
        get { defaults.object(forKey: "downloadWhileWatching") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "downloadWhileWatching") }
    }

    /// Show names and descriptions in the app's language when they're written in the other one.
    var autoTranslate: Bool {
        get { defaults.object(forKey: "autoTranslate") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "autoTranslate") }
    }

    /// With translating on: also film, series and channel names (off: only descriptions, genres…).
    var translateTitles: Bool {
        get { defaults.object(forKey: "translateTitles") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "translateTitles") }
    }

    /// Skip intros and recaps without asking (off: a button offers it).
    var autoSkip: Bool {
        get { defaults.bool(forKey: "autoSkip") }
        set { defaults.set(newValue, forKey: "autoSkip") }
    }

    /// Start the trailer, without sound, when a film or series page opens.
    var autoTrailers: Bool {
        get { defaults.object(forKey: "autoTrailers") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "autoTrailers") }
    }

    /// How the player turns on iPhone: "landscape", "portrait" or "auto" (with the phone).
    var playerRotation: String {
        get { defaults.string(forKey: "playerRotation") ?? "landscape" }
        set { defaults.set(newValue, forKey: "playerRotation") }
    }

    var autoPip: Bool {
        get { defaults.object(forKey: "autoPip") as? Bool ?? true }
        set { defaults.set(newValue, forKey: "autoPip") }
    }

    /// 0 = off, 3 or 7 days.
    var autoRefreshDays: Int {
        get { defaults.object(forKey: "autoRefreshDays") as? Int ?? 7 }
        set { defaults.set(newValue, forKey: "autoRefreshDays") }
    }

    func sort(for type: ContentType) -> String {
        defaults.string(forKey: "sort_\(type.rawValue)") ?? "default"
    }

    func setSort(_ value: String, for type: ContentType) {
        defaults.set(value, forKey: "sort_\(type.rawValue)")
    }
}

/// Channel, film and series lists saved on disk so the app opens instantly.
enum CatalogCache {
    private struct Entry: Codable {
        var categories: [Category]
        var items: [StreamItem]
    }

    private static var root: URL {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0].appendingPathComponent("catalog", isDirectory: true)
    }

    private static func file(_ accountId: String, _ type: ContentType) -> URL {
        root.appendingPathComponent(accountId, isDirectory: true).appendingPathComponent("\(type.rawValue.lowercased()).json")
    }

    static func load(_ accountId: String, _ type: ContentType) -> Library? {
        guard let data = try? Data(contentsOf: file(accountId, type)),
              let entry = try? JSONDecoder().decode(Entry.self, from: data) else { return nil }
        return Library(categories: entry.categories, items: entry.items)
    }

    static func save(_ accountId: String, _ type: ContentType, _ library: Library) {
        let url = file(accountId, type)
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        if let data = try? JSONEncoder().encode(Entry(categories: library.categories, items: library.items)) {
            try? data.write(to: url, options: .atomic)
        }
    }

    static func clear(_ accountId: String) {
        try? FileManager.default.removeItem(at: root.appendingPathComponent(accountId, isDirectory: true))
    }
}
