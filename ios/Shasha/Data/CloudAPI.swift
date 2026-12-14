import Foundation

/// Where Shasha accounts live. The key is the public one: it only reaches what each person's own sign-in allows.
enum CloudConfig {
    static let url = "https://lrxiwqbwarfczjcimjto.supabase.co"
    static let key = "sb_publishable_E7o7KCRyghQI_yY9cgoquA_m5pbLs9e"
}

/// The signed-in Shasha account.
struct CloudLogin: Codable {
    var userId: String
    var email: String
    var accessToken: String
    var refreshToken: String
    var expiresAt: Date
}

/// A device signed in to the account. One with an older Shasha has no name.
struct CloudDevice: Identifiable, Equatable {
    let id: String
    let name: String?
    /// "tv", "phone", "tablet", "computer" or "android".
    let kind: String
    let version: String?
    let seenAt: Date
    let isThis: Bool
}

/// `code` is the server's error code, e.g. "invalid_credentials".
struct CloudError: Error {
    let code: String
    let status: Int
    var message: String?
}

/// Talks to the account server (Supabase): sign-in and the synced rows.
@MainActor
final class CloudAPI: SyncServer {
    private let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 30
        config.timeoutIntervalForResource = 40
        return URLSession(configuration: config)
    }()

    /// Names this run of the app, so it can tell its own changes from another device's.
    let device = UUID().uuidString

    var login: CloudLogin?
    var onLoginChanged: ((CloudLogin) -> Void)?
    private var refreshing: Task<String, Error>?

    /// How far this device's clock is from the server's (ms), so "newest wins" is fair.
    private var clockOffset: Int64 = 0
    var now: Int64 { Int64(Date().timeIntervalSince1970 * 1000) + clockOffset }

    private static let httpDate: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.timeZone = TimeZone(secondsFromGMT: 0)
        f.dateFormat = "EEE, dd MMM yyyy HH:mm:ss zzz"
        return f
    }()

    /// The answer's JSON: an object, an array, a yes or no, or nil when it's empty.
    @discardableResult
    private func send(_ method: String, _ path: String, _ body: Any? = nil, token: String? = nil, prefer: String? = nil) async throws -> Any? {
        guard let url = URL(string: CloudConfig.url + path) else { throw CloudError(code: "unexpected", status: 0) }
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.setValue(CloudConfig.key, forHTTPHeaderField: "apikey")
        request.setValue(device, forHTTPHeaderField: "x-shasha-device")
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        if let prefer { request.setValue(prefer, forHTTPHeaderField: "Prefer") }
        if let body {
            request.setValue("application/json", forHTTPHeaderField: "Content-Type")
            request.httpBody = try JSONSerialization.data(withJSONObject: body)
        }
        let (data, response) = try await session.data(for: request)
        guard let http = response as? HTTPURLResponse else { throw CloudError(code: "unexpected", status: 0) }
        // The Date header has whole seconds, so small differences mean nothing.
        if let text = http.value(forHTTPHeaderField: "Date"), let date = Self.httpDate.date(from: text) {
            let offset = Int64(date.timeIntervalSinceNow * 1000)
            clockOffset = abs(offset) < 3000 ? 0 : offset
        }
        let json = try? JSONSerialization.jsonObject(with: data, options: .fragmentsAllowed)
        if (200..<300).contains(http.statusCode) { return json }
        let o = json as? JSONObject ?? [:]
        func first(_ keys: [String]) -> String? {
            keys.lazy.compactMap { o[$0] as? String }.first { !$0.isEmpty }
        }
        throw CloudError(code: first(["error_code", "code", "error"]) ?? "", status: http.statusCode,
                         message: first(["msg", "message", "error_description"]))
    }

    private func login(from json: Any?, email: String) -> CloudLogin? {
        guard let o = json as? JSONObject, let access = o["access_token"] as? String, !access.isEmpty,
              let refresh = o["refresh_token"] as? String, !refresh.isEmpty else { return nil }
        let user = o["user"] as? JSONObject
        let seconds = (o["expires_in"] as? NSNumber)?.doubleValue ?? 3600
        return CloudLogin(
            userId: user?["id"] as? String ?? login?.userId ?? "",
            email: user?["email"] as? String ?? email,
            accessToken: access,
            refreshToken: refresh,
            expiresAt: Date().addingTimeInterval(seconds)
        )
    }

    /// Creates an account. Nil means the address has to be confirmed by email first.
    func signUp(email: String, password: String) async throws -> CloudLogin? {
        login(from: try await send("POST", "/auth/v1/signup", ["email": email, "password": password]), email: email)
    }

    func signIn(email: String, password: String) async throws -> CloudLogin {
        let json = try await send("POST", "/auth/v1/token?grant_type=password", ["email": email, "password": password])
        guard let fresh = login(from: json, email: email) else { throw CloudError(code: "unexpected", status: 200) }
        return fresh
    }

    /// Emails a code for choosing a new password.
    func sendResetCode(email: String) async throws {
        try await send("POST", "/auth/v1/recover", ["email": email])
    }

    /// Signs in with the emailed code and sets the new password.
    func resetPassword(email: String, code: String, password: String) async throws -> CloudLogin {
        let json = try await send("POST", "/auth/v1/verify", ["type": "recovery", "email": email, "token": code])
        guard let fresh = login(from: json, email: email) else { throw CloudError(code: "unexpected", status: 200) }
        do {
            try await send("PUT", "/auth/v1/user", ["password": password], token: fresh.accessToken)
        } catch let e as CloudError where e.code == "same_password" {
            // Already the password: fine.
        }
        return fresh
    }

    /// A ticket that signs one TV in to this account, once.
    func tvTicket() async throws -> String {
        let json = try await authorized("POST", "/functions/v1/tv-sign-in", JSONObject())
        guard let ticket = (json as? JSONObject)?["ticket"] as? String, !ticket.isEmpty else { throw CloudError(code: "unexpected", status: 200) }
        return ticket
    }

    /// Checks the current password and sets a new one. The server then ends every other sign-in, this device's
    /// old one too: it goes on with the one returned.
    func changePassword(email: String, current: String, password: String) async throws -> CloudLogin {
        let fresh: CloudLogin
        do {
            fresh = try await signIn(email: email, password: current)
        } catch let e as CloudError where ["invalid_credentials", "invalid_grant"].contains(e.code) {
            throw CloudError(code: "wrong_current", status: e.status, message: e.message)
        }
        do {
            try await send("PUT", "/auth/v1/user", ["password": password, "current_password": current], token: fresh.accessToken)
        } catch {
            _ = try? await send("POST", "/auth/v1/logout?scope=local", token: fresh.accessToken)
            throw error
        }
        return fresh
    }

    func signOut() async throws {
        guard let login else { return }
        try await send("POST", "/auth/v1/logout?scope=local", token: login.accessToken)
    }

    /// Deletes the account and everything in it.
    func deleteAccount() async throws {
        try await authorized("POST", "/rest/v1/rpc/delete_my_account", JSONObject())
    }

    /// Puts this device's name on its sign-in. False when it was signed out from another device.
    func noteDevice(name: String, kind: String, version: String) async throws -> Bool {
        let body: JSONObject = ["p_name": name, "p_kind": kind, "p_version": version]
        return try await authorized("POST", "/rest/v1/rpc/note_device", body) as? Bool ?? true
    }

    /// Everywhere the account is signed in, this device first.
    func devices() async throws -> [CloudDevice] {
        let json = try await authorized("POST", "/rest/v1/rpc/my_devices", JSONObject())
        return (json as? [JSONObject] ?? []).compactMap { o in
            guard let id = o["id"] as? String else { return nil }
            let seen = (o["seen_at"] as? String).map(CloudTime.parse) ?? 0
            return CloudDevice(
                id: id,
                name: o["name"] as? String,
                kind: o["kind"] as? String ?? "",
                version: o["version"] as? String,
                seenAt: Date(timeIntervalSince1970: Double(seen) / 1000),
                isThis: o["this_one"] as? Bool ?? false
            )
        }
    }

    /// Signs out one of the account's other devices, or all of them (nil).
    func signOutDevice(_ id: String?) async throws {
        let body: JSONObject = ["p_id": id ?? NSNull()]
        try await authorized("POST", "/rest/v1/rpc/sign_out_device", body)
    }

    /// Whether this sign-in ended because it was signed out from another device.
    func signedOutElsewhere(_ login: CloudLogin) async throws -> Bool {
        let parts = login.accessToken.split(separator: ".")
        guard parts.count > 1 else { return false }
        var part = parts[1].replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
        part += String(repeating: "=", count: (4 - part.count % 4) % 4)
        guard let content = Data(base64Encoded: part),
              let claims = try? JSONSerialization.jsonObject(with: content) as? JSONObject,
              let id = claims["session_id"] as? String else { return false }
        let body: JSONObject = ["p_session": id]
        return try await send("POST", "/rest/v1/rpc/device_signed_out", body) as? Bool ?? false
    }

    /// Sends a request with a valid sign-in, renewing it when it ran out.
    @discardableResult
    private func authorized(_ method: String, _ path: String, _ body: Any? = nil, prefer: String? = nil) async throws -> Any? {
        let token = try await token(refused: nil)
        do {
            return try await send(method, path, body, token: token, prefer: prefer)
        } catch let e as CloudError where e.status == 401 {
            return try await send(method, path, body, token: try await self.token(refused: token), prefer: prefer)
        }
    }

    /// A sign-in token that's still good, for the live connection.
    func accessToken() async throws -> String { try await token(refused: nil) }

    private func token(refused: String?) async throws -> String {
        guard let current = login else { throw CloudError(code: "signed_out", status: 401) }
        if current.accessToken != refused && current.expiresAt.timeIntervalSinceNow > 60 { return current.accessToken }
        // Requests at the same time share one renewal.
        if let refreshing { return try await refreshing.value }
        let task = Task { try await self.renew(current) }
        refreshing = task
        defer { refreshing = nil }
        return try await task.value
    }

    private func renew(_ current: CloudLogin) async throws -> String {
        let json: Any?
        do {
            json = try await send("POST", "/auth/v1/token?grant_type=refresh_token", ["refresh_token": current.refreshToken])
        } catch let e as CloudError where [400, 401, 403].contains(e.status) {
            // The sign-in itself ended: password changed, account deleted, signed out elsewhere.
            throw CloudError(code: "session_ended", status: e.status, message: e.message)
        }
        guard let fresh = login(from: json, email: current.email) else { throw CloudError(code: "unexpected", status: 200) }
        if login?.refreshToken == current.refreshToken {
            login = fresh
            onLoginChanged?(fresh)
        }
        return fresh.accessToken
    }

    private func rows(_ json: Any?) -> [CloudRow] {
        (json as? [JSONObject] ?? []).compactMap { o in
            guard let id = o["id"] as? String else { return nil }
            return CloudRow(
                id: id,
                data: o["data"] as? JSONObject,
                deleted: o["deleted"] as? Bool ?? false,
                changedAt: (o["changed_at"] as? String).map(CloudTime.parse) ?? 0,
                serverAt: o["server_at"] as? String ?? ""
            )
        }
    }

    func pull(since: String?, limit: Int) async throws -> [CloudRow] {
        var query = "/rest/v1/sync_items?select=id,data,deleted,changed_at,server_at&order=server_at.asc,id.asc&limit=\(limit)"
        if let since {
            // A "+" in a time means a space unless it's escaped.
            query += "&server_at=gte." + (since.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? since)
        }
        return rows(try await authorized("GET", query))
    }

    func push(_ changes: [CloudChange]) async throws -> [CloudRow] {
        let body: [JSONObject] = changes.map {
            ["id": $0.id, "data": $0.data ?? NSNull(), "deleted": $0.deleted, "changed_at": CloudTime.format($0.changedAt)]
        }
        return rows(try await authorized(
            "POST", "/rest/v1/sync_items?on_conflict=user_id,id&select=id,changed_at,server_at", body,
            prefer: "resolution=merge-duplicates,return=representation"
        ))
    }
}
