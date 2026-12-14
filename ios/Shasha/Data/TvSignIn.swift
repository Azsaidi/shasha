import Foundation

/// Signing a TV in from a phone that already is. The code on the TV is the address of a small page the TV itself
/// serves on the local network; the app sends a one-time ticket there. (The TV's side is in the Android app.)
enum TvSignIn {
    struct Tv {
        let url: URL
        let name: String
    }

    /// `text` comes from the TV; otherwise it's the text called `key`.
    struct Problem: Error {
        let key: String
        var text: String?
    }

    private static let session: URLSession = {
        let config = URLSessionConfiguration.ephemeral
        // The first time, iOS asks whether Shasha may use the local network: wait for the answer.
        config.waitsForConnectivity = true
        config.timeoutIntervalForRequest = 60
        return URLSession(configuration: config)
    }()

    /// The TV's address if `code` is one: only ever a device on the local network.
    static func address(_ code: String) -> URL? {
        let text = code.trimmingCharacters(in: .whitespacesAndNewlines)
        guard text.range(of: #"^http://\d{1,3}(\.\d{1,3}){3}:\d{2,5}/[a-z0-9]{6}$"#, options: .regularExpression) != nil,
              let url = URL(string: text) else { return nil }
        let ip = (url.host ?? "").split(separator: ".").compactMap { Int($0) }
        guard ip.count == 4, ip.allSatisfy({ $0 <= 255 }) else { return nil }
        let local = ip[0] == 10 || (ip[0] == 172 && (16...31).contains(ip[1])) || (ip[0] == 192 && ip[1] == 168)
        return local ? url : nil
    }

    /// Asks the TV who it is.
    static func find(_ url: URL) async throws -> Tv {
        let (status, page) = try await call(URLRequest(url: url), limit: 15)
        guard status == 200 else { throw Problem(key: "cloud_tv_wrong") }
        let mark = "<meta name=shasha-tv content=\""
        guard let start = page.range(of: mark), let end = page.range(of: "\"", range: start.upperBound..<page.endIndex) else {
            // A TV with an older Shasha doesn't say.
            throw Problem(key: page.contains("Shasha") || page.contains("شاشة") ? "cloud_tv_old" : "cloud_tv_wrong")
        }
        var name = String(page[start.upperBound..<end.lowerBound])
        for (from, to) in [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&#39;", "'"), ("&amp;", "&")] {
            name = name.replacingOccurrences(of: from, with: to)
        }
        return Tv(url: url, name: name)
    }

    static func send(_ tv: Tv, ticket: String) async throws {
        var request = URLRequest(url: tv.url)
        request.httpMethod = "POST"
        request.setValue("application/x-www-form-urlencoded", forHTTPHeaderField: "Content-Type")
        let value = ticket.addingPercentEncoding(withAllowedCharacters: .alphanumerics) ?? ticket
        request.httpBody = Data("ticket=\(value)".utf8)
        // (The TV answers when its first sync is done.)
        let (status, answer) = try await call(request, limit: 60)
        guard status == 200 else { throw Problem(key: "cloud_tv_wrong", text: status == 409 && !answer.isEmpty ? answer : nil) }
    }

    /// The answer, or `cloud_tv_unreachable` when there's none after `limit` seconds.
    private static func call(_ request: URLRequest, limit: UInt64) async throws -> (Int, String) {
        let answer = Task { try await session.data(for: request) }
        let timer = Task {
            try await Task.sleep(nanoseconds: limit * 1_000_000_000)
            answer.cancel()
        }
        defer { timer.cancel() }
        guard let (data, response) = try? await answer.value, let http = response as? HTTPURLResponse else {
            throw Problem(key: "cloud_tv_unreachable")
        }
        return (http.statusCode, String(decoding: data, as: UTF8.self))
    }
}
