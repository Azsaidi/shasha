import Foundation
import Network

/// The live channel kept on the phone as it plays, for pausing, the 30 s instant replay and recording.
///
/// The channel is received into a file (one connection: plans often allow only one), and VLC plays that
/// file through a small server on the phone, from wherever it's told to: near the end is live, further
/// back is a replay. VLC can pause because the channel goes on into the file meanwhile. A recording is
/// the part of the file between pressing Record and Stop.
final class LiveRelay: NSObject, URLSessionDataDelegate {
    static let shared = LiveRelay()

    /// Kept to this size (about an hour of HD) unless recording; then it starts over.
    private static let maxBytes: Int64 = 2_000 << 20

    private let queue = DispatchQueue(label: "live-relay")
    private let serveQueue = DispatchQueue(label: "live-relay-serve", attributes: .concurrent)
    private let fileURL = FileManager.default.temporaryDirectory.appendingPathComponent("live-buffer.ts")
    private var listener: NWListener?
    private var port: UInt16 = 0
    /// Changes with each channel (and each start-over), so old connections end.
    private var generation = 0
    private var output: FileHandle?
    private var channelKey: String?
    private var source: URL?
    private var written: Int64 = 0
    private var servingAt: Int64 = 0
    private var gaveUp = false
    private var everReceived = false
    private var receivedMs: Double = 0
    private var receivingSince: Date?
    private var recordFrom: Int64 = -1
    private var failures = 0
    private var task: URLSessionDataTask?
    private lazy var session: URLSession = {
        let config = URLSessionConfiguration.default
        // Between pieces of data: a channel that stalls this long counts as dropped.
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 7 * 24 * 3600
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        config.urlCache = nil
        let delegateQueue = OperationQueue()
        delegateQueue.maxConcurrentOperationCount = 1
        delegateQueue.underlyingQueue = queue
        return URLSession(configuration: config, delegate: self, delegateQueue: delegateQueue)
    }()

    var channel: String? { queue.sync { channelKey } }
    var recording: Bool { queue.sync { recordFrom >= 0 } }

    /// Kept and still coming in for this channel.
    func isKeeping(_ key: String) -> Bool { queue.sync { channelKey == key && !gaveUp } }

    /// Bytes per second of the channel, once a few seconds are in.
    private var byteRateLocked: Double {
        let ms = receivedMs + (receivingSince.map { Date().timeIntervalSince($0) * 1000 } ?? 0)
        return ms < 3000 || written <= 0 ? 0 : Double(written) * 1000 / ms
    }

    var byteRate: Double { queue.sync { rateLocked } }

    // MARK: The channel's own clock

    /// (byte, second) about every half second of picture, from the clock the channel carries in it
    /// (its PCR): where in the file each moment is, whatever speed it was downloaded at (providers
    /// send the first seconds in a burst, so bytes per second of downloading can't tell).
    private var marks: [(offset: Int64, time: Double)] = []
    private var carry = Data()
    private var carryAt: Int64 = 0
    private var clockPid = -1
    private var lastPcr: Double = -1
    private var clock: Double = 0

    private func resetClockLocked() {
        marks.removeAll()
        carry = Data()
        carryAt = written
        clockPid = -1
        lastPcr = -1
        clock = 0
    }

    /// Reads the clock in the packets (188 bytes each, starting 0x47) that just arrived at `offset`.
    private func readClock(_ data: Data, at offset: Int64) {
        if carry.isEmpty { carryAt = offset }
        carry.append(data)
        var used = 0
        carry.withUnsafeBytes { (raw: UnsafeRawBufferPointer) in
            let b = raw.bindMemory(to: UInt8.self)
            var p = 0
            while p + 188 <= b.count {
                guard b[p] == 0x47 else { p += 1; continue }
                let pid = (Int(b[p + 1]) & 0x1F) << 8 | Int(b[p + 2])
                // An adaptation field with a PCR in it (on the one stream that carries the clock).
                if b[p + 3] & 0x20 != 0, b[p + 4] >= 7, b[p + 5] & 0x10 != 0, clockPid < 0 || pid == clockPid {
                    let base = UInt64(b[p + 6]) << 25 | UInt64(b[p + 7]) << 17 | UInt64(b[p + 8]) << 9
                        | UInt64(b[p + 9]) << 1 | UInt64(b[p + 10]) >> 7
                    clockPid = pid
                    tick(Double(base) / 90000, at: carryAt + Int64(p))
                }
                p += 188
            }
            used = p
        }
        carry = used >= carry.count ? Data() : Data(carry.dropFirst(used))
        carryAt += Int64(used)
    }

    private func tick(_ pcr: Double, at offset: Int64) {
        if lastPcr >= 0 {
            var d = pcr - lastPcr
            if d < -47_000 { d += 95_443.717 } // the clock went round
            // A jump (a new connection, a new programme): carried on from where it was.
            if d < 0 || d > 5 { d = 0 }
            clock += d
        }
        lastPcr = pcr
        if marks.isEmpty || clock - marks[marks.count - 1].time >= 0.5 { marks.append((offset, clock)) }
    }

    /// Bytes per second of picture.
    private var rateLocked: Double {
        if let f = marks.first, let l = marks.last, l.time - f.time >= 3 { return Double(l.offset - f.offset) / (l.time - f.time) }
        return byteRateLocked
    }

    /// The second of the channel at byte `offset`.
    private func timeLocked(_ offset: Int64) -> Double {
        let rate = rateLocked
        guard marks.count >= 2, rate > 0 else { return rate > 0 ? Double(offset) / rate : 0 }
        let first = marks[0], last = marks[marks.count - 1]
        if offset <= first.offset { return first.time - Double(first.offset - offset) / rate }
        if offset >= last.offset { return last.time + Double(offset - last.offset) / rate }
        var lo = 0, hi = marks.count - 1
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if marks[mid].offset <= offset { lo = mid } else { hi = mid }
        }
        let a = marks[lo], b = marks[hi]
        return a.time + (b.time - a.time) * Double(offset - a.offset) / Double(max(1, b.offset - a.offset))
    }

    /// The byte where second `time` of the channel starts (the start of a packet).
    private func offsetLocked(_ time: Double) -> Int64 {
        let rate = rateLocked
        guard marks.count >= 2, rate > 0 else { return min(max(Int64(time * rate), 0), written) / 188 * 188 }
        if time <= marks[0].time { return marks[0].offset }
        var lo = 0, hi = marks.count - 1
        if time >= marks[hi].time { return marks[hi].offset }
        while hi - lo > 1 {
            let mid = (lo + hi) / 2
            if marks[mid].time <= time { lo = mid } else { hi = mid }
        }
        return marks[lo].offset
    }

    /// Picture times: of a byte, the newest one, and the byte of a time.
    func time(at offset: Int64) -> Double { queue.sync { timeLocked(offset) } }
    var newestTime: Double { queue.sync { timeLocked(written) } }
    func offset(at time: Double) -> Int64 { queue.sync { offsetLocked(time) } }
    /// Far enough in to go back and forth.
    var ready: Bool { queue.sync { rateLocked > 0 } }


    // MARK: Starting and stopping

    /// Starts keeping the channel (a new file for a new channel) and returns the address VLC plays it
    /// from; nil when this can't run (VLC then plays the channel directly).
    func start(channel key: String, url: URL) -> Place? {
        guard ensureListener() else { return nil }
        return queue.sync { () -> Place? in
            if channelKey == key, task != nil, !gaveUp { return liveLocked() }
            resetLocked()
            FileManager.default.createFile(atPath: fileURL.path, contents: nil)
            guard let handle = try? FileHandle(forWritingTo: fileURL) else { return nil }
            output = handle
            channelKey = key
            // The stream itself: an HLS playlist (.m3u8) can't be kept like this, its TS twin can.
            let s = url.absoluteString
            source = s.hasSuffix(".m3u8") ? URL(string: String(s.dropLast(5)) + ".ts") : url
            startTaskLocked()
            return placeLocked(0)
        }
    }

    /// The channel dropped: receive it again into the same file (what was kept, and a recording,
    /// carry on). False when it isn't kept or never came this way (then VLC plays it directly).
    func resume(channel key: String, url: URL) -> Bool {
        queue.sync { () -> Bool in
            guard channelKey == key, output != nil, everReceived else { return false }
            task?.cancel()
            task = nil
            gaveUp = false
            failures = 0
            // What came of a packet before the drop is left behind.
            carry = Data()
            carryAt = written
            let s = url.absoluteString
            source = s.hasSuffix(".m3u8") ? URL(string: String(s.dropLast(5)) + ".ts") : url
            startTaskLocked()
            return true
        }
    }

    /// Stops keeping the channel and deletes the file.
    func reset() { queue.sync { resetLocked() } }

    private func resetLocked() {
        generation += 1
        task?.cancel()
        task = nil
        try? output?.close()
        output = nil
        try? FileManager.default.removeItem(at: fileURL)
        channelKey = nil
        source = nil
        written = 0
        servingAt = 0
        gaveUp = false
        everReceived = false
        receivedMs = 0
        receivingSince = nil
        recordFrom = -1
        failures = 0
        resetClockLocked()
    }

    // MARK: Addresses

    /// Where VLC plays from: the address, and the byte of the file it starts at.
    struct Place {
        let url: URL
        let offset: Int64
    }

    private func placeLocked(_ offset: Int64) -> Place {
        let at = min(max(offset, 0), written)
        return Place(url: URL(string: "http://127.0.0.1:\(port)/\(generation)/\(at).ts")!, offset: at)
    }

    /// Near the end: live (a few seconds back, so the picture starts at once).
    private func liveLocked() -> Place { placeLocked(offsetLocked(timeLocked(written) - 3)) }

    func live() -> Place { queue.sync { liveLocked() } }

    func place(_ offset: Int64) -> Place { queue.sync { placeLocked(offset) } }

    /// Bytes in the file and what VLC has been sent of it.
    var sizes: (written: Int64, serving: Int64) { queue.sync { (written, servingAt) } }

    // MARK: Receiving

    private func startTaskLocked() {
        guard let source else { return }
        var request = URLRequest(url: source)
        request.setValue(Http.userAgent, forHTTPHeaderField: "User-Agent")
        let t = session.dataTask(with: request)
        task = t
        t.resume()
    }

    private func receiving(_ on: Bool) {
        if on {
            if receivingSince == nil { receivingSince = Date() }
        } else if let since = receivingSince {
            receivedMs += Date().timeIntervalSince(since) * 1000
            receivingSince = nil
        }
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        let ok = (response as? HTTPURLResponse).map { (200..<300).contains($0.statusCode) } ?? false
        completionHandler(ok && dataTask === task ? .allow : .cancel)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard dataTask === task, let output else { return }
        receiving(true)
        everReceived = true
        failures = 0
        if written + Int64(data.count) > Self.maxBytes, recordFrom < 0,
           Double(written - servingAt) < rateLocked * 60 {
            // Full: start over (not while recording or playing well behind). VLC's connection ends and
            // the player picks the channel up again.
            generation += 1
            try? output.truncate(atOffset: 0)
            written = 0
            servingAt = 0
            receivedMs = 0
            receivingSince = Date()
            resetClockLocked()
        }
        do {
            try output.write(contentsOf: data)
            readClock(data, at: written)
            written += Int64(data.count)
        } catch {
            // No room: keep playing without it.
        }
    }

    func urlSession(_ session: URLSession, task finished: URLSessionTask, didCompleteWithError error: Error?) {
        guard finished === task else { return }
        receiving(false)
        failures += 1
        // Never came: the provider doesn't offer the channel this way. Else keep trying for a while
        // (the connection VLC just let go may not be closed yet on one-connection plans).
        if failures >= (everReceived ? 8 : 6) {
            task = nil
            gaveUp = true
            return
        }
        let gen = generation
        queue.asyncAfter(deadline: .now() + 1.5) { [weak self] in
            guard let self, gen >= 0, self.channelKey != nil, self.task === finished else { return }
            self.startTaskLocked()
        }
    }

    // MARK: Recording

    /// From the picture on screen (`offset`), not the newest data, which is some seconds ahead of it.
    func startRecording(at offset: Int64) { queue.sync { recordFrom = min(max(offset, 0), written) } }

    /// The recorded part, to copy in the background (opened now: still readable if the channel changes
    /// and the file is deleted meanwhile); nil when nothing was recorded.
    func takeRecording(until screen: Int64) -> ((URL) -> Bool)? {
        let range: (Int64, Int64)? = queue.sync { () -> (Int64, Int64)? in
            let from = recordFrom
            recordFrom = -1
            let until = min(max(screen, 0), written)
            try? output?.synchronize()
            return from >= 0 && until - from >= 188 * 1000 ? (from, until) : nil
        }
        guard let range, let src = try? FileHandle(forReadingFrom: fileURL) else { return nil }
        let from = range.0, until = range.1
        return { dest in
            defer { try? src.close() }
            FileManager.default.createFile(atPath: dest.path, contents: nil)
            guard let dst = try? FileHandle(forWritingTo: dest) else { return false }
            defer { try? dst.close() }
            do {
                try src.seek(toOffset: UInt64(from))
                var left = until - from
                while left > 0 {
                    guard let chunk = try src.read(upToCount: Int(min(1 << 20, left))), !chunk.isEmpty else { break }
                    try dst.write(contentsOf: chunk)
                    left -= Int64(chunk.count)
                }
                return true
            } catch {
                return false
            }
        }
    }

    // MARK: The server VLC plays from

    private func ensureListener() -> Bool {
        if queue.sync(execute: { listener != nil && port != 0 }) { return true }
        let params = NWParameters.tcp
        params.requiredInterfaceType = .loopback
        params.acceptLocalOnly = true
        guard let l = try? NWListener(using: params, on: .any) else { return false }
        let ready = DispatchSemaphore(value: 0)
        l.stateUpdateHandler = { state in
            switch state {
            case .ready, .failed, .cancelled: ready.signal()
            default: break
            }
        }
        l.newConnectionHandler = { [weak self] conn in self?.serve(conn) }
        l.start(queue: serveQueue)
        _ = ready.wait(timeout: .now() + 2)
        guard let p = l.port?.rawValue, p != 0 else {
            l.cancel()
            return false
        }
        l.stateUpdateHandler = nil
        queue.sync {
            listener = l
            port = p
        }
        return true
    }

    private func serve(_ conn: NWConnection) {
        conn.start(queue: serveQueue)
        readRequest(conn, Data())
    }

    /// "GET /<generation>/<byte>.ts HTTP/1.1" and headers, up to the blank line.
    private func readRequest(_ conn: NWConnection, _ soFar: Data) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 8192) { [weak self] data, _, done, error in
            guard let self else { return conn.cancel() }
            var got = soFar
            if let data { got.append(data) }
            guard error == nil, got.count < 16384 else { return conn.cancel() }
            guard let text = String(data: got, encoding: .ascii), text.contains("\r\n\r\n") else {
                if done { conn.cancel() } else { self.readRequest(conn, got) }
                return
            }
            let path = text.split(separator: " ").dropFirst().first.map(String.init) ?? ""
            let parts = path.split(separator: "/").map(String.init)
            let gen = parts.count == 2 ? Int(parts[0]) : nil
            let start = parts.count == 2 ? Int64(parts[1].replacingOccurrences(of: ".ts", with: "")) : nil
            let current = self.queue.sync { self.generation }
            // VLC asking to go on from where it got to (after a long pause): "Range: bytes=N-".
            var skip: Int64 = 0
            for line in text.components(separatedBy: "\r\n") where line.lowercased().hasPrefix("range: bytes=") {
                skip = Int64(line.dropFirst("range: bytes=".count).split(separator: "-").first ?? "") ?? 0
            }
            guard let gen, let start, gen == current, let file = try? FileHandle(forReadingFrom: self.fileURL) else {
                let notFound = "HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                conn.send(content: notFound.data(using: .ascii), completion: .contentProcessed { _ in conn.cancel() })
                return
            }
            let header = skip > 0
                ? "HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp2t\r\nContent-Range: bytes \(skip)-\(skip + 999_999_999_999)/*\r\nConnection: close\r\n\r\n"
                : "HTTP/1.1 200 OK\r\nContent-Type: video/mp2t\r\nCache-Control: no-cache\r\nConnection: close\r\n\r\n"
            let from = start + skip
            conn.send(content: header.data(using: .ascii), completion: .contentProcessed { [weak self] error in
                guard error == nil, let self else { try? file.close(); return conn.cancel() }
                try? file.seek(toOffset: UInt64(from))
                self.pump(conn, file, gen, from, idle: 0)
            })
        }
    }

    /// Sends the file from `position` as it grows; the next piece only once the last one is taken, so a
    /// paused VLC simply stops it.
    private func pump(_ conn: NWConnection, _ file: FileHandle, _ gen: Int, _ position: Int64, idle: Int) {
        let (current, available, stopped) = queue.sync { (generation, written - position, gaveUp) }
        guard gen == current else {
            try? file.close()
            return conn.cancel()
        }
        if available > 0, let chunk = try? file.read(upToCount: Int(min(1 << 16, available))), !chunk.isEmpty {
            conn.send(content: chunk, completion: .contentProcessed { [weak self] error in
                guard error == nil, let self else { try? file.close(); return conn.cancel() }
                let next = position + Int64(chunk.count)
                self.queue.sync { if gen == self.generation { self.servingAt = next } }
                self.pump(conn, file, gen, next, idle: 0)
            })
            return
        }
        // Caught up: wait for more, unless the channel stopped coming.
        if stopped || idle > 30_000 {
            try? file.close()
            return conn.cancel()
        }
        serveQueue.asyncAfter(deadline: .now() + 0.04) { [weak self] in
            self?.pump(conn, file, gen, position, idle: idle + 40)
        }
    }
}
