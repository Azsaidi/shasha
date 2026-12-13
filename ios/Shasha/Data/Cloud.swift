import Foundation
import UIKit

enum CloudStatus {
    case signedOut, ok, syncing, offline, ended
}

/// The optional Shasha account: playlists, favourites, watch history, searches and settings on every
/// device. The app works the same without one.
@MainActor
final class Cloud: ObservableObject {
    static let shared = Cloud()

    private static let every: TimeInterval = 60
    private static let afterChange: TimeInterval = 4
    /// Watching saves its place every few seconds: send it at most this often.
    private static let between: TimeInterval = 30

    /// What's kept about the account between runs.
    private final class Saved: Codable {
        var login: CloudLogin
        var sync: SyncState
        var lastSync: Date?
        var ended = false

        init(login: CloudLogin) {
            self.login = login
            sync = SyncState()
        }
    }

    @Published private(set) var status = CloudStatus.signedOut
    @Published private(set) var email: String?
    /// When everything was last the same here and in the account.
    @Published private(set) var lastSync: Date?
    /// Bumped when playlists came, changed or went because of the account.
    @Published private(set) var playlistsVersion = 0

    private let api = CloudAPI()
    private let local = AppSyncLocal()
    private var data: Saved?
    private var engine: SyncEngine?
    private var running: Task<Void, Error>?
    private var soon: Task<Void, Never>?
    private var poll: Task<Void, Never>?
    private var noticed = false
    private var loaded = false
    private var lastTry = Date.distantPast
    private var lastSent = Date.distantPast

    private let file: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("cloud.json")

    private init() {
        api.onLoginChanged = { [weak self] fresh in
            self?.data?.login = fresh
            self?.save()
        }
    }

    /// Reads the saved sign-in. Only once the app is on screen: before the phone's first unlock
    /// nothing can be read, and that would look like being signed out.
    private func loadSaved() {
        guard !loaded else { return }
        loaded = true
        NotificationCenter.default.addObserver(forName: UserDefaults.didChangeNotification, object: nil, queue: nil) { _ in
            Task { @MainActor in Cloud.shared.localChange() }
        }
        NotificationCenter.default.addObserver(forName: Store.dataChanged, object: nil, queue: nil) { _ in
            Task { @MainActor in Cloud.shared.localChange() }
        }
        guard let content = try? Data(contentsOf: file), let saved = try? JSONDecoder().decode(Saved.self, from: content) else { return }
        use(saved)
    }

    private func use(_ d: Saved) {
        data = d
        api.login = d.login
        let api = self.api
        engine = SyncEngine(state: d.sync, local: local, server: api, now: { api.now }, save: { [weak self] in self?.save() })
        email = d.login.email
        lastSync = d.lastSync
        status = d.ended ? .ended : .ok
    }

    private func save() {
        guard let data, let content = try? JSONEncoder().encode(data) else { return }
        try? content.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func playlistsChanged() { playlistsVersion += 1 }

    /// Something was saved on this device: if it's something that syncs, send it soon.
    private func localChange() {
        guard let engine, soon == nil, !noticed else { return }
        noticed = true
        Task {
            noticed = false
            // The change gets its time now, even if it can only be sent later.
            engine.scan()
            guard engine === self.engine, engine.hasChanges, soon == nil else { return }
            let wait = max(Self.afterChange, lastSent.addingTimeInterval(Self.between).timeIntervalSinceNow)
            soon = Task {
                try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                if Task.isCancelled { return }
                soon = nil
                lastSent = Date()
                try? await syncNow()
            }
        }
    }

    /// The app is on screen: catch up with the other devices, and keep doing so.
    func appShown() {
        loadSaved()
        poll?.cancel()
        poll = Task {
            while !Task.isCancelled {
                if Date().timeIntervalSince(lastTry) > 15 { try? await syncNow() }
                try? await Task.sleep(nanoseconds: UInt64(Self.every * 1_000_000_000))
            }
        }
    }

    /// The app was left: send what was just watched.
    func appHidden() {
        poll?.cancel()
        poll = nil
        guard engine != nil, data?.ended == false else { return }
        soon?.cancel()
        soon = nil
        let app = UIApplication.shared
        var id = UIBackgroundTaskIdentifier.invalid
        func finish() {
            guard id != .invalid else { return }
            app.endBackgroundTask(id)
            id = .invalid
        }
        id = app.beginBackgroundTask(withName: "Shasha sync") { finish() }
        Task {
            try? await syncNow()
            finish()
        }
    }

    /// Syncs now. Callers at the same time share one run.
    func syncNow() async throws {
        guard let engine, let data, !data.ended else { return }
        if let running { return try await running.value }
        let task = Task { try await self.run(engine, data) }
        running = task
        defer { if running == task { running = nil } }
        try await task.value
    }

    private func run(_ engine: SyncEngine, _ d: Saved) async throws {
        lastTry = Date()
        status = .syncing
        do {
            let done = try await engine.sync()
            guard data === d else { return }
            if done { d.lastSync = Date() }
            lastSync = d.lastSync
            save()
            status = done ? .ok : .offline
        } catch {
            guard data === d else { return }
            d.ended = (error as? CloudError)?.code == "session_ended"
            save()
            status = d.ended ? .ended : .offline
            throw error
        }
    }

    // MARK: Signing in and out

    /// Signs in and brings this device's data and the account together.
    func signIn(email: String, password: String) async throws {
        await begin(try await api.signIn(email: email, password: password))
    }

    /// Creates an account and puts this device's data in it. False when the email must be confirmed first.
    func signUp(email: String, password: String) async throws -> Bool {
        guard let login = try await api.signUp(email: email, password: password) else { return false }
        await begin(login)
        return true
    }

    func sendResetCode(email: String) async throws { try await api.sendResetCode(email: email) }

    func resetPassword(email: String, code: String, password: String) async throws {
        await begin(try await api.resetPassword(email: email, code: code, password: password))
    }

    private func begin(_ login: CloudLogin) async {
        loadSaved()
        // The same person again (the sign-in had ended): carry on, with the changes made meanwhile.
        let d = data.flatMap { $0.login.userId == login.userId ? $0 : nil } ?? Saved(login: login)
        d.login = login
        d.ended = false
        running = nil
        use(d)
        save()
        try? await syncNow()
    }

    /// Signs out. What's on this device stays unless `removeData`.
    func signOut(removeData: Bool) async {
        // Whatever isn't sent yet goes first, but don't keep the person waiting without internet.
        let last = Task { try? await syncNow() }
        let limit = Task {
            try? await Task.sleep(nanoseconds: 10_000_000_000)
            if !Task.isCancelled { running?.cancel() }
        }
        await last.value
        limit.cancel()
        try? await api.signOut()
        forget(removeData: removeData)
    }

    /// Deletes the account on the server. What's on this device stays.
    func deleteAccount() async throws {
        try await api.deleteAccount()
        forget(removeData: false)
    }

    private func forget(removeData: Bool) {
        soon?.cancel()
        soon = nil
        data = nil
        engine = nil
        running = nil
        api.login = nil
        try? FileManager.default.removeItem(at: file)
        email = nil
        lastSync = nil
        status = .signedOut
        if removeData {
            Session.shared.close()
            for acc in Store.shared.accounts { Store.shared.remove(acc) }
            Session.shared.clearSearches()
            playlistsChanged()
        }
    }

    /// Plain-language message for an account error.
    static func friendly(_ error: Error) -> String {
        if error is URLError { return L("cloud_err_network") }
        guard let e = error as? CloudError else { return L("err_generic") }
        switch e.code {
        case "invalid_credentials", "invalid_grant": return L("cloud_err_credentials")
        case "user_already_exists", "email_exists": return L("cloud_err_exists")
        case "weak_password": return L("cloud_err_weak")
        case "email_address_invalid", "validation_failed": return L("cloud_err_email")
        case "email_not_confirmed": return L("cloud_err_confirm")
        case "otp_expired": return L("cloud_err_code")
        case "session_ended": return L("cloud_ended")
        case "email_address_not_authorized": return L("cloud_err_no_mail")
        default: return e.status == 429 ? L("cloud_err_busy") : L("cloud_err_server", String(e.status))
        }
    }
}
