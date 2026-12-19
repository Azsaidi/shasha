import AVFoundation
import SwiftUI
import UIKit

/// Drives the full-screen player: the queue, the engine, history, the up-next countdown, sleep timer and TV guide.
@MainActor
final class PlayerModel: ObservableObject, Identifiable {
    nonisolated let id = UUID()

    static let upNextSeconds: Double = 15
    static let sleepOptions = [0, 15, 30, 60, 90, 120]

    @Published private(set) var items: [PlayItem]
    @Published private(set) var index: Int
    @Published private(set) var engine: PlaybackEngine?
    @Published private(set) var state: EngineState = .loading
    @Published private(set) var position: Double = 0
    @Published private(set) var duration: Double = 0
    @Published var controlsVisible = true
    @Published private(set) var epgLines: [String] = []
    /// Seconds left before the next episode starts, while the countdown shows.
    @Published private(set) var upNextRemaining: Double?
    /// The card came up at the end credits: its second button is "Watch credits".
    @Published private(set) var upNextAtCredits = false
    /// The box at the end of a film ("Back to home", no countdown) rather than the next episode.
    @Published private(set) var endOfFilm = false
    private var endDismissedFor = -1
    /// The intro or recap you're in, for the "Skip intro" / "Skip recap" button.
    @Published private(set) var skipOffer: SkipTimes.Part?
    /// Where the intro right after the recap ends: the main button then skips both.
    @Published private(set) var skipBothTo: Double?
    private var skipParts: [SkipTimes.Part] = []
    /// Parts skipped on their own ("Skip intros and recaps" on), by start: each only once, so going back into one plays it.
    private var autoSkipped: Set<Double> = []
    @Published private(set) var announce: PlayItem?
    @Published private(set) var sleepMinutes = 0
    @Published var gravity: VideoGravity = .fit { didSet { engine?.gravity = gravity } }
    @Published private(set) var pipActive = false
    /// "Clearer sound" level for what's playing (0 normal, 1 clearer, 2 much clearer).
    @Published private(set) var clarity: ClaritySettings?
    @Published var showSound = false
    @Published var scrubbing: Double?
    /// Bumped when the engine changes so the video view is replaced.
    @Published private(set) var engineVersion = 0
    /// What the person asked for (play or pause); drives the play/pause button.
    @Published private(set) var wantsPlay = true {
        didSet {
            guard oldValue, !wantsPlay else { return }
            pausedAt = Date()
            saveAndSend()
        }
    }
    /// True while the player turns upright before closing (controls hidden, picture kept).
    @Published private(set) var hiding = false

    private let fromStart: Bool
    private var started = false
    private var closed = false
    private var timer: Timer?
    private var sleepEnd: Date?
    private var upNextCancelledFor: Int?
    /// "Watch credits" pressed: the card comes back only for the last seconds.
    private var creditsWatchedFor: Int?
    private var retried = Set<Int>()
    /// A live channel that failed or dropped: reconnecting quietly for about half a minute
    /// (providers' channels often drop and come back), HLS and TS in turn.
    @Published private(set) var reconnecting = false
    /// Live TV kept on the phone (see LiveRelay): back and forward 10 s, recording, and catching up with live.
    @Published private(set) var canReplay = false
    @Published private(set) var recording = false
    @Published private(set) var behindLive = false
    /// Where in the kept channel the picture on screen is: the byte VLC started at, plus the
    /// seconds it has played since.
    fileprivate var liveFrom: Int64 = 0
    fileprivate var livePlayed: Double = 0
    private var lastLiveTick: Date?
    private var recordingTitle = ""
    /// How far the newest data was ahead of the picture when recording started: the recording
    /// ends that far back from the newest data, so it is as long as the time it ran.
    fileprivate var recordGap: Int64 = 0
    fileprivate var recordingSince = Date()
    /// How long the recording has run.
    var recordingSeconds: Double { Date().timeIntervalSince(recordingSince) }
    private var recordingImage: String?
    private var recordingAccount = ""
    private var liveRetries = 0
    private var liveRetryIndex = -1
    private var liveRetryTask: Task<Void, Never>?
    private static let liveRetryDelays: [Double] = [1.5, 2.5, 4, 6, 8, 10]
    private var lastSaved = Date()
    private var epgTask: Task<Void, Never>?
    private var hideTask: Task<Void, Never>?
    private var announceTask: Task<Void, Never>?
    private var trackedIndex = -1
    private var lastPosition: Double = 0
    private var lastDuration: Double = 0
    /// The place last saved. While paused nothing moves, and saving it again would beat a newer one from another device.
    private var savedPlace: Double = 0
    /// When this item was last saved here (or had been when it was opened).
    private var savedAt: Date?
    private var pausedAt: Date?
    private var leaving: NSObjectProtocol?
    private var playingSince: Date?
    private var lastTickPosition: Double = -1
    /// Resume point not yet reached by the player; progress isn't recorded until it is, so an
    /// early "0:00" can't overwrite where you were.
    private var resumeTarget: Double = 0
    private var resumeSetAt = Date()
    private var noPictureRetried = Set<Int>()

    init(items: [PlayItem], index: Int, fromStart: Bool) {
        self.items = items
        self.index = index
        self.fromStart = fromStart
    }

    var current: PlayItem? { items.indices.contains(index) ? items[index] : nil }
    var isPlaying: Bool { state == .playing }
    var isLoading: Bool { state == .loading }
    var canZap: Bool { items.count > 1 }
    /// Films and episodes (not live channels) can be skipped through.
    var canSkip: Bool { !(current?.isLive ?? true) && duration > 0 }
    var errorMessage: String? {
        if case .failed(let message) = state { return message }
        return nil
    }

    // MARK: Lifecycle

    func start() {
        guard !started else { return }
        started = true
        // Downloads wait while we stream on plans that allow only one connection.
        Downloads.shared.setStreaming(items.contains { $0.isRemote })
        if fromStart || current?.isLive == true || Cloud.shared.fresh {
            load(index, seekToSaved: !fromStart)
        } else {
            // It may have been stopped on another device a moment ago.
            Task {
                await Cloud.shared.ready()
                if !closed, engine == nil { load(index) }
            }
        }
        leaving = NotificationCenter.default.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            Task { @MainActor in self?.saveAndSend() }
        }
        NowPlaying.shared.attach(self)
        timer = Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { [weak self] _ in
            Task { @MainActor in self?.tick() }
        }
        showControls()
    }

    func prepareToClose() {
        hiding = true
        hideTask?.cancel()
        controlsVisible = false
        upNextRemaining = nil
        announce = nil
        track()
        engine?.pause()
        wantsPlay = false
    }

    func close() {
        guard !closed else { return }
        closed = true
        if let leaving { NotificationCenter.default.removeObserver(leaving) }
        saveAndSend()
        timer?.invalidate()
        timer = nil
        epgTask?.cancel()
        hideTask?.cancel()
        engine?.stop()
        engine = nil
        saveRecording()
        LiveRelay.shared.reset()
        NowPlaying.shared.detach(self)
        Downloads.shared.setStreaming(false)
    }

    // MARK: Loading items

    private func savedPosition(_ item: PlayItem) -> Double {
        guard !item.isLive, let entry = Session.shared.historyEntry(item.kind, item.streamId) else { return 0 }
        return !entry.finished && entry.position > 10 ? entry.position : 0
    }

    private func load(_ i: Int, seekToSaved: Bool = true, url override: URL? = nil, start: Double? = nil, preferVLC: Bool = false, keepRetries: Bool = false) {
        guard items.indices.contains(i) else { return }
        if !keepRetries { stopLiveRetry() }
        let item = items[i]
        var url = override ?? item.url
        // Live: kept on the phone as it plays and played from there (pause, replay, recording);
        // reconnecting goes straight to the channel, as before. Not with Apple's player chosen.
        if item.isLive, item.isRemote, override == nil, Engines.vlcAvailable, PlayerChoice.current != .apple {
            if LiveRelay.shared.channel != item.key { saveRecording() }
            if let local = LiveRelay.shared.start(channel: item.key, url: item.url) {
                url = local.url
                liveFrom = local.offset
            }
        } else if !item.isLive, LiveRelay.shared.channel != nil {
            saveRecording()
            LiveRelay.shared.reset()
        }
        canReplay = item.isLive && url.host == "127.0.0.1"
        behindLive = false
        livePlayed = 0
        lastLiveTick = nil
        let startAt = start ?? (seekToSaved ? savedPosition(item) : 0)
        let level = Store.shared.clarity(clarityKey(item))
        clarity = level
        engine?.stop()
        playingSince = nil
        wantsPlay = true
        lastTickPosition = -1
        // A new stream: a download running alongside steps aside until it has started.
        if engineVersion > 0, item.isRemote { Downloads.shared.streamChanged() }
        let e = Engines.make(for: url, preferVLC: preferVLC || (level != nil && Engines.vlcAvailable))
        e.setClarity(level)
        e.gravity = gravity
        e.onState = { [weak self] s in self?.stateChanged(s) }
        e.onPipChange = { [weak self] active in self?.pipActive = active }
        e.onPipPlayPause = { [weak self] playing in
            guard let self, self.wantsPlay != playing else { return }
            self.wantsPlay = playing
            if playing { self.playOn() }
            NowPlaying.shared.update(force: true)
        }
        engine = e
        engineVersion += 1
        index = i
        state = .loading
        loadSkipParts(item, i)
        position = startAt
        duration = 0
        upNextRemaining = nil
        trackedIndex = i
        lastPosition = startAt
        lastDuration = 0
        savedPlace = startAt
        savedAt = Session.shared.historyEntry(item.kind, item.streamId)?.updatedAt
        pausedAt = nil
        resumeTarget = startAt
        resumeSetAt = Date()
        e.load(url, start: startAt)
        if item.isLive {
            record(item, position: 0, duration: 0)
            loadEpg(item)
        } else {
            epgTask?.cancel()
            epgLines = []
        }
    }

    private func stateChanged(_ s: EngineState) {
        state = s
        defer { NowPlaying.shared.update(force: true) }
        if s == .playing {
            reconnecting = false
            if playingSince == nil { playingSince = Date() }
        } else {
            playingSince = nil
        }
        switch s {
        case .ended:
            finishedCurrent()
        case .failed:
            if current?.isLive == true {
                if scheduleLiveRetry() { return }
                liveFailed()
                return
            }
            showControls(autoHide: false)
        default:
            break
        }
    }

    /// The same live channel in the other format (HLS ↔ TS), if this device can play it.
    private func otherLiveFormat(_ url: URL) -> URL? {
        let s = url.absoluteString
        if s.hasSuffix(".m3u8") { return Engines.vlcAvailable ? URL(string: String(s.dropLast(5)) + ".ts") : nil }
        if s.hasSuffix(".ts") { return URL(string: String(s.dropLast(3)) + ".m3u8") }
        return nil
    }

    /// Another try at the live channel after a short wait (spinner and "Reconnecting…" meanwhile);
    /// false once the tries are used up.
    private func scheduleLiveRetry() -> Bool {
        guard let item = current, item.isLive else { return false }
        if liveRetryIndex != index {
            liveRetryIndex = index
            liveRetries = 0
        }
        guard liveRetries < Self.liveRetryDelays.count else {
            reconnecting = false
            return false
        }
        let delay = Self.liveRetryDelays[liveRetries]
        liveRetries += 1
        let attempt = liveRetries
        let at = index
        reconnecting = true
        state = .loading
        liveRetryTask?.cancel()
        liveRetryTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000))
            guard let self, !Task.isCancelled, !self.closed, self.index == at, let item = self.current, item.isLive else { return }
            // Every other try in the other format.
            let url = attempt % 2 == 0 ? (self.otherLiveFormat(item.url) ?? item.url) : item.url
            // Kept on the phone: received again into what was kept, and played on from the picture
            // it stopped at (pause, -10 and a recording carry on).
            if self.canReplay, LiveRelay.shared.resume(channel: item.key, url: url) {
                self.playKept(LiveRelay.shared.place(self.screenOffset))
                return
            }
            self.saveRecording()
            LiveRelay.shared.reset()
            self.load(at, seekToSaved: false, url: url, keepRetries: true)
        }
        return true
    }

    /// Out of tries: says whether the provider refused the channel (HTTP 503) or the connection failed.
    private func liveFailed() {
        reconnecting = false
        showControls(autoHide: false)
        guard let item = current, item.isRemote else { return }
        let at = index
        Task { [weak self] in
            var request = URLRequest(url: item.url, timeoutInterval: 8)
            request.setValue(Http.userAgent, forHTTPHeaderField: "User-Agent")
            guard let result = try? await URLSession.shared.bytes(for: request) else { return }
            let (bytes, response) = result
            bytes.task.cancel()
            let status = (response as? HTTPURLResponse)?.statusCode
            guard let self, !self.closed, self.index == at, self.errorMessage != nil else { return }
            self.state = .failed(status == 503 ? L("err_channel_off") : L("err_stream_network"))
        }
    }

    private func stopLiveRetry() {
        liveRetryTask?.cancel()
        liveRetryTask = nil
        liveRetryIndex = -1
        liveRetries = 0
        reconnecting = false
    }

    func retry() {
        stopLiveRetry()
        retried.remove(index)
        noPictureRetried.remove(index)
        load(index, seekToSaved: true)
    }

    /// Apple's player sometimes plays the sound but can't show the picture (4K HEVC inside TS
    /// segments, unusual codecs). Hand the stream to VLC instead.
    private func checkPicture() {
        guard Engines.vlcAvailable, PlayerChoice.current == .auto, let since = playingSince, Date().timeIntervalSince(since) > 4,
              let av = engine as? AVEngine, !av.showsPicture, !noPictureRetried.contains(index),
              let item = current else { return }
        noPictureRetried.insert(index)
        var url = item.url
        if item.isLive, url.absoluteString.hasSuffix(".m3u8"),
           let ts = URL(string: String(url.absoluteString.dropLast(5)) + ".ts") {
            url = ts
            items[index].url = ts
        }
        let at = item.isLive ? 0 : av.position
        load(index, url: url, start: at, preferVLC: true)
    }

    // MARK: Controls

    /// For the lock screen's separate play and pause buttons.
    func setPlaying(_ on: Bool) {
        if on != wantsPlay { togglePlay() }
    }

    func togglePlay() {
        guard let engine else { return }
        if wantsPlay {
            engine.pause()
            wantsPlay = false
        } else {
            if errorMessage != nil {
                retry()
                return
            }
            wantsPlay = true
            playOn()
        }
        NowPlaying.shared.update(force: true)
        showControls()
    }

    /// `reveal: false` for double-taps on the picture: the controls stay as they are, so the
    /// next taps can't land on a button (like "previous episode") that just appeared.
    func skip(_ seconds: Double, reveal: Bool = true) {
        guard let engine, duration > 0 else { return }
        resumeTarget = 0
        let target = min(max(engine.position + seconds, 0), duration - 1)
        engine.seek(to: target)
        position = target
        if reveal || controlsVisible { showControls() }
    }

    func seek(to seconds: Double) {
        resumeTarget = 0
        engine?.seek(to: seconds)
        position = seconds
        showControls()
    }

    // MARK: Skip intro / recap

    /// Where this film's or episode's intro and recap are, from TheIntroDB.
    private func loadSkipParts(_ item: PlayItem, _ i: Int) {
        skipParts = []
        skipOffer = nil
        autoSkipped = []
        guard !item.isLive else { return }
        // Kept with a download: works without internet, and straight away.
        let key = WatchEntry.key(item.kind, item.streamId)
        if let kept = SkipTimes.kept(key) { skipParts = kept }
        let downloaded = Downloads.shared.find(item.kind, item.streamId) != nil
        if item.kind == .episode, item.seriesId != nil {
            let name = item.seriesName ?? item.title.components(separatedBy: " · ").first ?? item.title
            if let numbers = episodeNumbers(item) {
                Task {
                    let found = await SkipTimes.lookUpEpisode(seriesName: name, season: numbers.0, episode: numbers.1)
                    if !found.isEmpty, index == i, current?.streamId == item.streamId { skipParts = found }
                    if downloaded { SkipTimes.keep(found, for: key) }
                }
            }
        }
        guard item.kind == .movie, let api = Session.shared.api else { return }
        Task {
            guard let tmdb = try? await api.vodInfo(item.streamId).tmdbId else { return }
            let found = await SkipTimes.lookUp(tmdbId: tmdb)
            if !found.isEmpty, index == i, current?.streamId == item.streamId { skipParts = found }
            if downloaded { SkipTimes.keep(found, for: key) }
        }
    }

    /// Season and episode: from the item, or read back from its "S1 E2" title (Continue watching, downloads).
    private func episodeNumbers(_ item: PlayItem) -> (Int, Int)? {
        if let s = item.season, let e = item.episode { return (s, e) }
        let code = item.title.components(separatedBy: " · ").dropFirst().last ?? item.subtitle ?? ""
        var digits = ""
        for c in code.unicodeScalars {
            if (0x0660...0x0669).contains(c.value) { digits.append(String(c.value - 0x0660)) }
            else if CharacterSet.decimalDigits.contains(c) && c.isASCII { digits.unicodeScalars.append(c) }
            else { digits.append(" ") }
        }
        let n = digits.split(separator: " ").compactMap { Int($0) }
        return n.count >= 2 ? (n[0], n[1]) : nil
    }

    private func updateSkip() {
        let p = position
        let part = pipActive || duration <= 0 ? nil : skipParts.first {
            // Times past the end belong to a different cut of the episode: not these.
            $0.kind != .credits && $0.end < duration && p >= $0.start && p < $0.end - 2
        }
        if part != skipOffer {
            skipOffer = part
            skipBothTo = part.flatMap { recap in
                guard recap.kind == .recap else { return nil }
                return skipParts.first {
                    $0.kind == .intro && $0.end < duration && $0.start >= recap.end - 5 && $0.start - recap.end <= 30
                }?.end
            }
            if let part, Store.shared.autoSkip, !autoSkipped.contains(part.start) {
                autoSkipped.insert(part.start)
                skipPart()
            }
        }
    }

    /// The "Skip intro" / "Skip recap" button; `recapOnly` for "Skip recap" beside "Skip recap and intro".
    func skipPart(recapOnly: Bool = false) {
        guard let part = skipOffer, let engine else { return }
        resumeTarget = 0
        let target = min(recapOnly ? part.end : skipBothTo ?? part.end, max(duration - 1, 0))
        engine.seek(to: target)
        position = target
        skipOffer = nil
        skipBothTo = nil
    }

    func change(_ step: Int) {
        guard items.count > 1 else { return }
        saveAndSend()
        let count = items.count
        load(((index + step) % count + count) % count)
        showControls()
    }

    func playIndex(_ i: Int) {
        guard items.indices.contains(i), i != index else { return }
        saveAndSend()
        load(i)
        showControls()
    }

    /// Every episode of a series shares a setting; films and channels have their own.
    private func clarityKey(_ item: PlayItem) -> String {
        switch item.kind {
        case .episode: return "series:\(item.seriesId ?? item.streamId)"
        case .movie: return "movie:\(item.streamId)"
        case .live: return "live:\(item.streamId)"
        }
    }

    static func clarityLabel(_ settings: ClaritySettings?) -> String {
        L(settings?.labelKey ?? "clarity_0")
    }

    /// While a slider moves: change the sound only (nothing saved or redrawn, so it stays smooth).
    func previewClarity(_ settings: ClaritySettings) {
        guard clarity != nil, let engine, engine.supportsClarity else { return }
        engine.setClarity(settings)
    }

    /// From the Sound panel: applies straight away and is saved for this series / film / channel.
    func setClarity(_ settings: ClaritySettings?) {
        guard let item = current, let engine else { return }
        let wasOn = clarity != nil
        Store.shared.setClarity(settings, for: clarityKey(item))
        clarity = settings
        if settings != nil && !wasOn && !engine.supportsClarity && Engines.vlcAvailable {
            // Apple's player can't change the sound: continue in VLC from the same spot.
            let at = item.isLive ? 0 : engine.position
            track()
            load(index, start: at, preferVLC: true)
        } else {
            engine.setClarity(settings)
        }
    }

    func cycleSleep() {
        let options = PlayerModel.sleepOptions
        let next = options[((options.firstIndex(of: sleepMinutes) ?? 0) + 1) % options.count]
        sleepMinutes = next
        if next == 0 {
            sleepEnd = nil
            Toast.shared.show(L("sleep_off"))
        } else {
            sleepEnd = Date().addingTimeInterval(Double(next) * 60)
            Toast.shared.show(L("sleep_set", next))
        }
        showControls()
    }

    func cycleGravity() {
        gravity = VideoGravity(rawValue: (gravity.rawValue + 1) % VideoGravity.allCases.count) ?? .fit
        Toast.shared.show(L(gravity.labelKey))
        showControls()
    }

    func togglePip() {
        guard let engine else { return }
        if engine.pipActive {
            engine.stopPip()
        } else if engine.canStartPip {
            engine.startPip()
        } else {
            var reason = (engine as? AVEngine)?.pipProblem
            #if canImport(VLCKit)
            if let vlc = engine as? VLCEngine { reason = vlc.pipProblem }
            #endif
            Toast.shared.show(L("pip_unavailable") + (reason.map { " (\($0))" } ?? ""))
        }
    }

    func showControls(autoHide: Bool = true) {
        withAnimation(.easeOut(duration: 0.2)) { controlsVisible = true }
        hideTask?.cancel()
        guard autoHide else { return }
        hideTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 4_000_000_000)
            guard let self, !Task.isCancelled, self.wantsPlay, self.errorMessage == nil, self.scrubbing == nil else { return }
            withAnimation(.easeIn(duration: 0.3)) { self.controlsVisible = false }
        }
    }

    func toggleControls() {
        if controlsVisible {
            hideTask?.cancel()
            withAnimation(.easeIn(duration: 0.25)) { controlsVisible = false }
        } else {
            showControls()
        }
    }

    /// Keeps the controls up while the person interacts with them.
    func touched() { showControls() }

    // MARK: Up next

    private func nextEpisodeIndex(_ i: Int) -> Int? {
        guard items.indices.contains(i), items.indices.contains(i + 1) else { return nil }
        let item = items[i], next = items[i + 1]
        return item.kind == .episode && next.kind == .episode && next.seriesId == item.seriesId ? i + 1 : nil
    }

    var upNextItem: PlayItem? { endOfFilm ? current : nextEpisodeIndex(index).map { items[$0] } }

    func playNextNow() {
        guard let next = nextEpisodeIndex(index) else { return }
        markFinished(index, duration: duration)
        trackedIndex = -1
        Cloud.shared.sendNow()
        load(next, seekToSaved: false)
        announceEpisode()
    }

    /// "Cancel", or at the credits "Watch credits" (the countdown comes back for the last seconds).
    func cancelUpNext() {
        if endOfFilm { endDismissedFor = index } else if upNextAtCredits { creditsWatchedFor = index } else { upNextCancelledFor = index }
        withAnimation(.easeIn(duration: 0.25)) { upNextRemaining = nil }
    }

    /// Where this episode's end credits start, if TheIntroDB knows and the times fit this cut.
    private func creditsStart() -> Double? {
        skipParts.lazy
            .filter { $0.kind == .credits }
            // Times from a longer cut (an extended edition): the credits end past this copy's end,
            // so slide them back to end where it ends.
            .map { $0.end.isFinite && $0.end > self.duration + 5 ? $0.start - ($0.end - self.duration) : $0.start }
            .first { $0 > self.duration / 2 && $0 < self.duration - PlayerModel.upNextSeconds }
    }

    private func updateUpNext() {
        // A film (nothing comes next): the same box, with "Back to home" and no countdown.
        let isEnd = nextEpisodeIndex(index) == nil && current?.kind == .movie && endDismissedFor != index
        if endOfFilm != isEnd { endOfFilm = isEnd }
        guard !pipActive, nextEpisodeIndex(index) != nil || isEnd, duration >= 60, upNextCancelledFor != index else {
            if upNextRemaining != nil { withAnimation(.easeIn(duration: 0.25)) { upNextRemaining = nil } }
            return
        }
        // From the end credits when TheIntroDB knows them, else the last seconds of the episode.
        let credits = creditsWatchedFor == index ? nil : creditsStart()
        let from = credits ?? duration - PlayerModel.upNextSeconds
        let remaining = duration - position
        if position < from || remaining < 0 {
            if upNextRemaining != nil { withAnimation(.easeIn(duration: 0.25)) { upNextRemaining = nil } }
            return
        }
        // The countdown runs with the video (it stops when paused): from the credits, it moves on
        // by itself once it reaches zero, before the episode has ended.
        let left = min(from + PlayerModel.upNextSeconds, duration) - position
        if upNextAtCredits != (credits != nil) { upNextAtCredits = credits != nil }
        if upNextRemaining == nil {
            withAnimation(.spring(response: 0.45, dampingFraction: 0.85)) { upNextRemaining = left }
        } else {
            upNextRemaining = left
        }
        if !isEnd, credits != nil, left <= 0, from + PlayerModel.upNextSeconds < duration - 1, state == .playing {
            playNextNow()
        }
    }

    /// Fades the new episode in and shows its title for a moment.
    private func announceEpisode() {
        guard !pipActive, let item = current else { return }
        announceTask?.cancel()
        withAnimation(.easeOut(duration: 0.35).delay(0.15)) { announce = item }
        announceTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 2_800_000_000)
            guard !Task.isCancelled else { return }
            withAnimation(.easeIn(duration: 0.5)) { self?.announce = nil }
        }
    }

    private func finishedCurrent() {
        // The kept channel started over (it got very long): on from live, quietly.
        if let item = current, item.isLive, canReplay, LiveRelay.shared.isKeeping(item.key) {
            playKept(LiveRelay.shared.live())
            return
        }
        guard let item = current, !item.isLive else {
            // A live stream that "ended" dropped: reconnect.
            if current?.isLive == true, !scheduleLiveRetry() {
                state = .failed(L("err_stream_network"))
                liveFailed()
            }
            return
        }
        markFinished(index, duration: duration)
        trackedIndex = -1
        Cloud.shared.sendNow()
        if let next = nextEpisodeIndex(index), upNextCancelledFor != index {
            load(next, seekToSaved: false)
            announceEpisode()
        } else {
            wantsPlay = false
            showControls(autoHide: false)
        }
    }

    // MARK: Ticking

    private func tick() {
        guard let engine, !closed else { return }
        let p = engine.position
        if scrubbing == nil, resumeTarget == 0 || p >= resumeTarget - 15, p > 0 || state == .playing { position = p }
        // Some streams never say "playing" even though the picture is moving: if time is
        // advancing, it's playing (hides a stuck loading spinner).
        if state == .loading, wantsPlay, lastTickPosition >= 0, p > lastTickPosition + 0.1 {
            stateChanged(.playing)
        }
        lastTickPosition = p
        // A live channel playing steadily for a while: the next drop gets the full set of tries again.
        if liveRetries > 0, !reconnecting, let since = playingSince, Date().timeIntervalSince(since) > 20 { liveRetries = 0 }
        let d = engine.duration
        if d != duration { duration = d }
        // Paused or replaying: the way back to live.
        if canReplay {
            let now = Date()
            if state == .playing, wantsPlay, let last = lastLiveTick { livePlayed += min(now.timeIntervalSince(last), 1) }
            lastLiveTick = now
            let behind = current.map { LiveRelay.shared.isKeeping($0.key) } == true && liveSecondsBehind > 12
            if behind != behindLive { behindLive = behind }
        }
        track()
        if Date().timeIntervalSince(lastSaved) > 15 {
            lastSaved = Date()
            saveCurrent()
        }
        updateUpNext()
        updateSkip()
        checkPicture()
        NowPlaying.shared.update()
        if let end = sleepEnd, Date() >= end {
            sleepEnd = nil
            sleepMinutes = 0
            engine.pause()
            wantsPlay = false
            Toast.shared.show(L("sleep_done"))
            showControls(autoHide: false)
        }
    }

    // MARK: History

    private func track() {
        guard let engine, trackedIndex == index else { return }
        let p = engine.position
        if resumeTarget > 0 {
            // Wait until the player has actually jumped to the saved spot (or give up after 20 s).
            if p >= resumeTarget - 15 || Date().timeIntervalSince(resumeSetAt) > 20 {
                resumeTarget = 0
            } else {
                return
            }
        }
        if p > 0 { lastPosition = p }
        let d = engine.duration
        if d > 0 { lastDuration = d }
    }

    private func saveCurrent() {
        guard trackedIndex >= 0, items.indices.contains(trackedIndex) else { return }
        let item = items[trackedIndex]
        guard !item.isLive, lastPosition > 0, abs(lastPosition - savedPlace) >= 1 else { return }
        savedPlace = lastPosition
        // In the end credits (when TheIntroDB knows where they start) counts as the end too: a film
        // stopped during ten minutes of credits leaves Continue watching.
        let inCredits = trackedIndex == index && (creditsStart().map { lastPosition >= $0 } ?? false)
        let nearEnd = lastDuration > 0 && (inCredits || lastPosition >= lastDuration - 60 || lastPosition >= lastDuration * 0.95)
        if nearEnd {
            markFinished(trackedIndex, duration: lastDuration)
        } else {
            record(item, position: lastPosition, duration: lastDuration)
        }
        savedAt = Session.shared.historyEntry(item.kind, item.streamId)?.updatedAt
    }

    /// Paused or left: the other devices should go on from here at once.
    private func saveAndSend() {
        track()
        saveCurrent()
        Cloud.shared.sendNow()
    }

    /// Plays on after a pause, from where another device got to if it was watched there meanwhile.
    private func playOn() {
        // Live paused for a while: on from the paused picture over a fresh connection (VLC's
        // own one may have been dropped while it waited).
        if let item = current, item.isLive, canReplay, LiveRelay.shared.isKeeping(item.key),
           let since = pausedAt, Date().timeIntervalSince(since) > 30 {
            pausedAt = nil
            playKept(LiveRelay.shared.place(screenOffset))
            return
        }
        guard let item = current, !item.isLive, let since = pausedAt, Date().timeIntervalSince(since) > 10 else {
            engine?.play()
            return
        }
        pausedAt = nil
        if Cloud.shared.fresh {
            goWherePlayedElsewhere(item)
            engine?.play()
            return
        }
        let at = index
        Task {
            await Cloud.shared.ready()
            guard !closed, index == at, wantsPlay else { return }
            goWherePlayedElsewhere(item)
            engine?.play()
        }
    }

    private func goWherePlayedElsewhere(_ item: PlayItem) {
        guard let engine, trackedIndex == index, let savedAt,
              let entry = Session.shared.historyEntry(item.kind, item.streamId),
              abs(entry.updatedAt.timeIntervalSince(savedAt)) > 0.002,
              !entry.finished, entry.position > 10, abs(entry.position - engine.position) > 5 else { return }
        resumeTarget = 0
        engine.seek(to: entry.position)
        position = entry.position
        lastPosition = entry.position
        savedPlace = entry.position
        self.savedAt = entry.updatedAt
    }

    private func markFinished(_ i: Int, duration: Double) {
        guard items.indices.contains(i) else { return }
        let item = items[i]
        guard !item.isLive else { return }
        let known = duration > 0 ? duration : (Session.shared.historyEntry(item.kind, item.streamId)?.duration ?? 0)
        record(item, position: 0, duration: known, finished: true)
        // Put the following episode in "Continue watching" as up next.
        if item.kind == .episode, items.indices.contains(i + 1), items[i + 1].seriesId == item.seriesId {
            Self.recordUpNext(items[i + 1])
        } else if item.kind == .episode {
            // Last episode the player had (end of a season): find what follows in the series.
            Playback.nextAcrossSeasons(after: item) { Self.recordUpNext($0) }
        }
    }

    /// Marks an episode "up next" in Continue watching, unless it's already part-watched.
    private static func recordUpNext(_ next: PlayItem) {
        let existing = Session.shared.historyEntry(next.kind, next.streamId)
        if existing == nil || existing!.finished || existing!.position <= 10 {
            record(next, position: 0, duration: 0, upNext: true, at: Date().addingTimeInterval(1))
        }
    }

    private func record(_ item: PlayItem, position: Double, duration: Double, finished: Bool = false,
                        upNext: Bool = false, at: Date = Date()) {
        Self.record(item, position: position, duration: duration, finished: finished, upNext: upNext, at: at)
    }

    private static func record(_ item: PlayItem, position: Double, duration: Double, finished: Bool = false,
                        upNext: Bool = false, at: Date = Date()) {
        // Recordings are files on this phone only: not in the history other devices get.
        guard !item.streamId.hasPrefix("rec-") else { return }
        let episode = item.kind == .episode
        let code = item.title.components(separatedBy: " · ").dropFirst().joined(separator: " · ")
        let subtitle: String?
        if episode {
            subtitle = (code.isEmpty ? item.title : code) + (item.subtitle.map { " · \($0)" } ?? "")
        } else {
            subtitle = item.subtitle
        }
        Session.shared.record(WatchEntry(
            kind: item.kind, streamId: item.streamId,
            title: episode ? (item.seriesName ?? item.title) : item.title,
            subtitle: subtitle, image: item.image, ext: item.ext,
            seriesId: item.seriesId, seriesName: item.seriesName,
            position: position, duration: duration, finished: finished, upNext: upNext, updatedAt: at
        ), accountId: item.accountId)
    }

    // MARK: TV guide

    private func loadEpg(_ item: PlayItem) {
        epgTask?.cancel()
        epgLines = []
        guard let api = Session.shared.api, Session.shared.account?.id == item.accountId else { return }
        epgTask = Task { [weak self] in
            let entries = await api.shortEpg(item.streamId)
            guard let self, !Task.isCancelled else { return }
            self.showEpg(entries)
            let now = Date()
            if let current = entries.first(where: { now >= $0.start && now < $0.end }) {
                let wait = max(current.end.timeIntervalSince(now), 30)
                try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                guard !Task.isCancelled, self.current == item else { return }
                self.loadEpg(item)
            }
        }
    }

    private func showEpg(_ entries: [EpgEntry]) {
        let now = Date()
        let f = DateFormatter()
        f.locale = L10n.shared.locale
        f.timeStyle = .short
        f.dateStyle = .none
        let current = entries.first { now >= $0.start && now < $0.end }
        let next = entries.first { $0.start >= (current?.end ?? now) }
        var lines: [String] = []
        if let current {
            lines.append(L("epg_now", current.title, f.string(from: current.start), f.string(from: current.end)))
        }
        if let next { lines.append(L("epg_next", next.title, f.string(from: next.start))) }
        epgLines = lines
        NowPlaying.shared.update(force: true)
    }

    /// 0…1 through the current programme, for the live progress bar.
    var liveProgress: Double? { nil }
}

// MARK: - Live: replay, recording

extension PlayerModel {
    /// The byte of the kept channel the picture on screen comes from.
    var screenOffset: Int64 { liveFrom + Int64(livePlayed * LiveRelay.shared.byteRate) }

    /// Seconds the picture is behind the newest part of the channel.
    var liveSecondsBehind: Double {
        let rate = LiveRelay.shared.byteRate
        return rate > 0 ? Double(max(0, LiveRelay.shared.sizes.written - screenOffset)) / rate : 0
    }

    /// Plays the kept channel from `place`.
    fileprivate func playKept(_ place: LiveRelay.Place) {
        liveFrom = place.offset
        load(index, seekToSaved: false, url: place.url, keepRetries: true)
        livePlayed = 0
    }

    /// Back (or, behind live, forward) `seconds` in the channel; forward past live is live.
    func replay(_ seconds: Double) {
        guard let item = current, item.isLive, canReplay, LiveRelay.shared.isKeeping(item.key), LiveRelay.shared.byteRate > 0 else {
            Toast.shared.show(L("replay_not_yet"))
            return
        }
        if seconds > 0, liveSecondsBehind - seconds < 6 { return backToLive() }
        let rate = LiveRelay.shared.byteRate
        playKept(LiveRelay.shared.place(screenOffset + Int64(seconds * rate)))
        showControls()
    }

    func backToLive() {
        guard let item = current, item.isLive, canReplay, LiveRelay.shared.isKeeping(item.key) else { return }
        behindLive = false
        if !wantsPlay { wantsPlay = true }
        playKept(LiveRelay.shared.live())
    }

    /// Pauses the picture and records from it: watch on later from here, or from Downloads.
    func pauseAndRecord() {
        if !recording { toggleRecording() }
        guard recording else { return }
        if wantsPlay { togglePlay() }
    }

    func toggleRecording() {
        if recording {
            saveRecording()
            return
        }
        guard let item = current, item.isLive, canReplay, LiveRelay.shared.isKeeping(item.key) else { return }
        // From the picture on screen (a second back, so it starts with a whole picture).
        let from = screenOffset - Int64(LiveRelay.shared.byteRate)
        recordGap = max(0, LiveRelay.shared.sizes.written - from)
        LiveRelay.shared.startRecording(at: from)
        recordingTitle = item.title
        recordingSince = Date()
        recordingImage = item.image
        recordingAccount = item.accountId
        recording = true
        Toast.shared.show(L("recording_started"))
    }

    /// The recording so far goes to Downloads (copied in the background).
    func saveRecording() {
        guard recording else { return }
        recording = false
        // As long as it ran, from where it started (also when paused meanwhile).
        let until = LiveRelay.shared.sizes.written - recordGap
        guard let copy = LiveRelay.shared.takeRecording(until: until) else {
            Toast.shared.show(L("recording_failed"))
            return
        }
        let stamp = DateFormatter.localizedString(from: Date(), dateStyle: .medium, timeStyle: .short)
        let title = "\(recordingTitle) — \(stamp)"
        let image = recordingImage
        let account = recordingAccount
        let file = Downloads.shared.recordingFile()
        DispatchQueue.global(qos: .utility).async {
            let ok = copy(file)
            DispatchQueue.main.async {
                if ok { Downloads.shared.addRecording(file, title: title, image: image, accountId: account) }
                else { try? FileManager.default.removeItem(at: file) }
                Toast.shared.show(ok ? L("recording_saved") : L("recording_failed"))
            }
        }
    }
}
