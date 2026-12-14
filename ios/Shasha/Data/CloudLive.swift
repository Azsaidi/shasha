import Foundation

/// Hears at once that another device changed something in the account (supabase/live.sql). Only says that
/// something changed; a sync then reads it. Keeps trying to connect until stopped.
@MainActor
final class CloudLive {
    private static let beat: TimeInterval = 25
    /// The server answers every beat: this long without a word and the connection is dead.
    private static let silence: TimeInterval = 60

    private let api: CloudAPI
    /// Connected (something may have been missed before), or another device saved something.
    private let news: () -> Void
    /// A device was signed out, maybe this one.
    private let check: () -> Void
    private let session = URLSession(configuration: .ephemeral)
    private var job: Task<Void, Never>?
    private var socket: URLSessionWebSocketTask?
    private var count = 1
    private var heard = Date()

    /// Connected: changes elsewhere are heard at once.
    private(set) var on = false

    init(api: CloudAPI, news: @escaping () -> Void, check: @escaping () -> Void) {
        self.api = api
        self.news = news
        self.check = check
    }

    func start() {
        guard job == nil else { return }
        job = Task { [weak self] in
            var fails = 0
            while !Task.isCancelled {
                guard let joined = await self?.listen(), !Task.isCancelled else { return }
                self?.on = false
                fails = joined ? 0 : fails + 1
                let wait = min(60, 1 << min(fails, 6))
                try? await Task.sleep(nanoseconds: UInt64(wait) * 1_000_000_000)
            }
        }
    }

    func stop() {
        job?.cancel()
        job = nil
        socket?.cancel(with: .goingAway, reason: nil)
        socket = nil
        on = false
    }

    private func send(_ ws: URLSessionWebSocketTask, _ topic: String, _ event: String, _ payload: JSONObject) async throws {
        let message: JSONObject = ["topic": topic, "event": event, "payload": payload, "ref": String(count), "join_ref": "1"]
        count += 1
        let data = try JSONSerialization.data(withJSONObject: message)
        try await ws.send(.string(String(decoding: data, as: UTF8.self)))
    }

    /// One connection, until it ends. True if it got through.
    private func listen() async -> Bool {
        guard let login = api.login, let token = try? await api.accessToken(), !Task.isCancelled,
              let url = URL(string: CloudConfig.url.replacingOccurrences(of: "https://", with: "wss://")
                  + "/realtime/v1/websocket?apikey=\(CloudConfig.key)&vsn=1.0.0") else { return false }
        let topic = "realtime:sync:\(login.userId)"
        let ws = session.webSocketTask(with: url)
        socket = ws
        count = 1
        heard = Date()
        ws.resume()
        defer { ws.cancel(with: .goingAway, reason: nil) }

        var joined = false
        do {
            let config: JSONObject = [
                "broadcast": ["ack": false, "self": false], "presence": ["enabled": false], "private": true,
            ]
            try await send(ws, topic, "phx_join", ["config": config, "access_token": token])
            let beats = Task { [weak self] in await self?.keepAlive(ws, topic, token) }
            defer { beats.cancel() }
            while true {
                let message = try await ws.receive()
                if Task.isCancelled { return joined }
                heard = Date()
                guard case .string(let text) = message,
                      let m = try? JSONSerialization.jsonObject(with: Data(text.utf8)) as? JSONObject,
                      m["topic"] as? String == topic else { continue }
                let payload = m["payload"] as? JSONObject ?? [:]
                switch m["event"] as? String {
                case "phx_reply" where m["ref"] as? String == "1":
                    guard payload["status"] as? String == "ok" else { return false }
                    joined = true
                    on = true
                    news()
                case "broadcast" where payload["event"] as? String == "changed":
                    let about = payload["payload"] as? JSONObject
                    if about?["check"] as? Bool == true {
                        check()
                    } else if about?["from"] as? String != api.device {
                        news()
                    }
                case "phx_close", "phx_error":
                    return joined
                default:
                    break
                }
            }
        } catch {
            return joined
        }
    }

    private func keepAlive(_ ws: URLSessionWebSocketTask, _ topic: String, _ first: String) async {
        var token = first
        while true {
            try? await Task.sleep(nanoseconds: UInt64(Self.beat * 1_000_000_000))
            if Task.isCancelled { return }
            if Date().timeIntervalSince(heard) > Self.silence { break }
            do { try await send(ws, "phoenix", "heartbeat", [:]) } catch { break }
            // The sign-in is renewed every hour: the connection needs the new one too.
            guard let fresh = try? await api.accessToken(), fresh != token, !Task.isCancelled else { continue }
            token = fresh
            try? await send(ws, topic, "access_token", ["access_token": token])
        }
        ws.cancel(with: .goingAway, reason: nil)
    }
}
