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

    /// How often to look for changes: with the live connection only to be sure, without it in its place.
    private static let whenLive: TimeInterval = 60
    private static let whenNot: TimeInterval = 15
    private static let afterChange: TimeInterval = 0.3
    /// While watching, the place is sent this often. Pausing or leaving sends it at once.
    private static let between: TimeInterval = 15
    private static let noteEvery: TimeInterval = 30 * 60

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
    /// Everywhere the account is signed in, this device first; nil until `loadDevices` got them.
    @Published private(set) var devices: [CloudDevice]?
    /// Bumped when playlists came, changed or went because of the account.
    @Published private(set) var playlistsVersion = 0

    private let api = CloudAPI()
    private let local = AppSyncLocal()
    private var data: Saved?
    private var engine: SyncEngine?
    private lazy var live = CloudLive(
        api: api,
        news: { [weak self] in self?.catchUp() },
        check: { [weak self] in self?.checkSoon() }
    )
    private var running: Task<Void, Error>?
    private var runs = 0
    private var notice: Task<Void, Never>?
    private var soon: Task<Void, Never>?
    private var soonDue = Date.distantPast
    private var poll: Task<Void, Never>?
    private var catchingUp = false
    private var shown = false
    /// Another device changed something that hasn't been read yet, or may have.
    private var behind = true
    private var lastOk = Date.distantPast
    private var loaded = false
    private var lastTry = Date.distantPast
    private var lastSent = Date.distantPast
    private var lastNoted = Date.distantPast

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
        behind = true
        live.stop()
        if shown, !d.ended { live.start() }
    }

    private func save() {
        guard let data, let content = try? JSONEncoder().encode(data) else { return }
        try? content.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
    }

    func playlistsChanged() { playlistsVersion += 1 }

    /// Something was saved on this device: if it's something that syncs, send it soon.
    private func localChange() {
        guard let engine, notice == nil else { return }
        notice = Task {
            try? await Task.sleep(nanoseconds: UInt64(Self.afterChange * 1_000_000_000))
            if Task.isCancelled { return }
            notice = nil
            // The change gets its time now, even if it can only be sent later.
            guard engine === self.engine, engine.scan(), engine.hasChanges else { return }
            let now = Date()
            let due = engine.onlyWatching ? max(now, lastSent.addingTimeInterval(Self.between)) : now
            if soon != nil, soonDue <= due { return }
            soon?.cancel()
            soonDue = due
            soon = Task {
                try? await Task.sleep(nanoseconds: UInt64(due.timeIntervalSince(now) * 1_000_000_000))
                if Task.isCancelled { return }
                soon = nil
                await send(engine)
            }
        }
    }

    /// Sends what changed here without waiting: a video was paused or left, and may go on elsewhere.
    func sendNow() {
        guard let engine, data?.ended == false else { return }
        notice?.cancel()
        notice = nil
        soon?.cancel()
        soon = nil
        // The app may be on its way out: ask for the few seconds this needs.
        let app = UIApplication.shared
        var id = UIBackgroundTaskIdentifier.invalid
        func finish() {
            guard id != .invalid else { return }
            app.endBackgroundTask(id)
            id = .invalid
        }
        id = app.beginBackgroundTask(withName: "Shasha sync") { finish() }
        Task {
            await send(engine)
            finish()
        }
    }

    private func send(_ engine: SyncEngine) async {
        guard engine === self.engine, engine.scan(), engine.hasChanges else { return }
        // A sync that's under way may have passed the point of sending this.
        if let running { _ = try? await running.value }
        guard engine === self.engine, engine.hasChanges else { return }
        lastSent = Date()
        try? await syncNow()
    }

    /// Another device changed something, or may have: read it now.
    private func catchUp() {
        behind = true
        guard !catchingUp else { return }
        catchingUp = true
        Task {
            defer { catchingUp = false }
            while behind, data?.ended == false {
                // (One that's under way may have read before the change.)
                if let running { _ = try? await running.value }
                if behind { try? await syncNow() }
                if status == .offline { return }
            }
        }
    }

    /// Whether the newest stop positions are here, or can't be had right now.
    var fresh: Bool {
        guard engine != nil, data?.ended == false else { return true }
        if running != nil { return false }
        return (live.on && !behind) || Date().timeIntervalSince(lastOk) < 5
            || (status == .offline && Date().timeIntervalSince(lastTry) < 30)
    }

    /// Waits until the newest stop position is here, before playing something. Usually it already is;
    /// a slow or missing connection doesn't hold up the video for long.
    func ready() async {
        guard !fresh else { return }
        let limit = Date().addingTimeInterval(1.5)
        if running == nil { Task { try? await syncNow() } }
        repeat {
            try? await Task.sleep(nanoseconds: 30_000_000)
        } while running != nil && Date() < limit
    }

    /// The app is on screen: catch up with the other devices, and keep doing so.
    func appShown() {
        shown = true
        loadSaved()
        if engine != nil, data?.ended == false { live.start() }
        if data?.ended == true || Date().timeIntervalSince(lastNoted) > Self.noteEvery { checkSoon() }
        poll?.cancel()
        poll = Task {
            if Date().timeIntervalSince(lastTry) > 3 { try? await syncNow() }
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: UInt64(Self.whenNot * 1_000_000_000))
                if Task.isCancelled { return }
                let every = live.on ? Self.whenLive : Self.whenNot
                if Date().timeIntervalSince(lastTry) > every - 1 { try? await syncNow() }
            }
        }
    }

    /// The app was left: send what was just watched.
    func appHidden() {
        shown = false
        live.stop()
        // Nothing is heard from here on.
        behind = true
        lastOk = .distantPast
        poll?.cancel()
        poll = nil
        sendNow()
    }

    /// Syncs now. Callers at the same time share one run.
    func syncNow() async throws {
        guard let engine, let data, !data.ended else { return }
        if let running { return try await running.value }
        runs += 1
        let number = runs
        let task = Task {
            // (Cleared as it ends, so whoever waits for it can start the next one.)
            defer { if runs == number { running = nil } }
            try await self.run(engine, data)
        }
        running = task
        try await task.value
    }

    private func run(_ engine: SyncEngine, _ d: Saved) async throws {
        lastTry = Date()
        behind = false
        status = .syncing
        do {
            let done = try await engine.sync()
            guard data === d else { return }
            if done {
                lastOk = Date()
                d.lastSync = Date()
            } else {
                behind = true
            }
            lastSync = d.lastSync
            save()
            status = done ? .ok : .offline
        } catch {
            guard data === d else { return }
            behind = true
            let e = error as? CloudError
            if e?.code == "session_ended" {
                hasEnded(d)
            } else {
                // The server takes nothing from a device that was signed out.
                if e?.status == 403 { checkSoon() }
                save()
                status = .offline
            }
            throw error
        }
    }

    /// The sign-in stopped working: the password was changed, or this device was signed out from another one.
    private func hasEnded(_ d: Saved) {
        d.ended = true
        behind = true
        live.stop()
        save()
        status = .ended
        checkSoon()
    }

    // MARK: Devices

    private func checkSoon() {
        Task { await checkDevice() }
    }

    /// Puts this device in the account's list. If it was signed out from another one, the account's
    /// playlists and history are removed from it, as if that was chosen here.
    private func checkDevice() async {
        guard let d = data else { return }
        do {
            if !d.ended {
                lastNoted = Date()
                let phone = UIDevice.current
                let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
                let kind = phone.userInterfaceIdiom == .pad ? "tablet" : "phone"
                let token = d.login.refreshToken
                let known = try await api.noteDevice(name: phone.name, kind: kind, version: version)
                // (The password may have been changed here meanwhile: that was about the old sign-in.)
                if known || data !== d || d.login.refreshToken != token { return }
                hasEnded(d)
            } else if try await api.signedOutElsewhere(d.login), data === d, d.ended {
                forget(removeData: true)
                Toast.shared.show(L("cloud_was_signed_out"))
            }
        } catch {
            if data === d, !d.ended, (error as? CloudError)?.code == "session_ended" { hasEnded(d) }
        }
    }

    /// Gets the list of devices; it stays as it was when that isn't possible.
    func loadDevices() async {
        guard let d = data else { return }
        await checkDevice()
        guard data === d, !d.ended, let list = try? await api.devices(), data === d else { return }
        devices = list.isEmpty ? nil : list
    }

    /// Signs out one of the other devices, or all of them (nil).
    func signOutDevice(_ id: String?) async throws {
        try await api.signOutDevice(id)
        await loadDevices()
    }

    /// Signs that TV in to this account.
    func signInTv(_ tv: TvSignIn.Tv) async throws {
        try await TvSignIn.send(tv, ticket: try await api.tvTicket())
        await loadDevices()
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

    /// This device stays signed in, the others have to sign in again.
    func changePassword(current: String, password: String) async throws {
        guard let email = data?.login.email else { throw CloudError(code: "signed_out", status: 401) }
        let login = try await api.changePassword(email: email, current: current, password: password)
        // (A sync that's under way may still end with the old sign-in.)
        if let running { _ = try? await running.value }
        await begin(login)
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
        checkSoon()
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
        live.stop()
        notice?.cancel()
        notice = nil
        soon?.cancel()
        soon = nil
        data = nil
        engine = nil
        running = nil
        api.login = nil
        try? FileManager.default.removeItem(at: file)
        email = nil
        devices = nil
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
        if let e = error as? TvSignIn.Problem { return e.text ?? L(e.key) }
        if error is URLError { return L("cloud_err_network") }
        guard let e = error as? CloudError else { return L("err_generic") }
        switch e.code {
        case "invalid_credentials", "invalid_grant": return L("cloud_err_credentials")
        case "user_already_exists", "email_exists": return L("cloud_err_exists")
        case "wrong_current", "current_password_mismatch": return L("cloud_err_current")
        case "same_password": return L("cloud_err_same")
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
