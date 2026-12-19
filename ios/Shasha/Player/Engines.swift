import AVFoundation
import AVKit
import UIKit
#if canImport(VLCKit)
import VLCKit
#endif

enum EngineState: Equatable {
    case loading
    case playing
    case paused
    case ended
    case failed(String)
}

enum VideoGravity: Int, CaseIterable {
    case fit, fill, stretch

    var labelKey: String {
        switch self {
        case .fit: return "fit"
        case .fill: return "fill"
        case .stretch: return "stretch"
        }
    }
}

struct MediaTrack: Identifiable, Hashable {
    let id: String
    let name: String
    let selected: Bool
}

/// One video player. Apple's player (HLS/MP4, with picture-in-picture) or VLC (TS, MKV and the rest).
protocol PlaybackEngine: AnyObject {
    var view: UIView { get }
    var onState: ((EngineState) -> Void)? { get set }
    var position: Double { get }
    /// 0 when unknown or live.
    var duration: Double { get }
    var isPlaying: Bool { get }
    var volume: Float { get set }
    var muted: Bool { get set }
    var gravity: VideoGravity { get set }
    var supportsPip: Bool { get }
    /// True once picture-in-picture can actually start (the video is showing).
    var canStartPip: Bool { get }
    var pipActive: Bool { get }
    var onPipChange: ((Bool) -> Void)? { get set }
    /// Played (true) or paused (false) with the picture-in-picture window's own button.
    var onPipPlayPause: ((Bool) -> Void)? { get set }

    func load(_ url: URL, start: Double)
    func play()
    func pause()
    func seek(to seconds: Double)
    func stop()
    func startPip()
    func stopPip()

    /// Only VLC can change the sound (equalizer); Apple's player can't.
    var supportsClarity: Bool { get }
    func setClarity(_ settings: ClaritySettings?)

    var audioTracks: [MediaTrack] { get }
    var subtitleTracks: [MediaTrack] { get }
    func selectAudio(_ id: String)
    /// nil turns subtitles off.
    func selectSubtitle(_ id: String?)
}

/// Which player to use, chosen in Settings.
enum PlayerChoice: String, CaseIterable {
    case auto, apple, vlc

    var labelKey: String {
        switch self {
        case .auto: return "player_auto"
        case .apple: return "player_apple"
        case .vlc: return "player_vlc"
        }
    }

    static var current: PlayerChoice { PlayerChoice(rawValue: Store.shared.player) ?? .auto }
}

enum Engines {
    static var vlcAvailable: Bool {
        #if canImport(VLCKit)
        return true
        #else
        return false
        #endif
    }

    /// Apple's player handles HLS and MP4; VLC everything else (when it's built in).
    static func usesApple(_ url: URL) -> Bool {
        let ext = url.pathExtension.lowercased()
        if ["m3u8", "mp4", "m4v", "mov", "m4a", "mp3"].contains(ext) { return true }
        return !vlcAvailable
    }

    static func make(for url: URL, preferVLC: Bool = false) -> PlaybackEngine {
        switch PlayerChoice.current {
        case .apple:
            // "Clearer sound" needs VLC's equalizer, so that title still plays in VLC.
            #if canImport(VLCKit)
            if preferVLC { return VLCEngine() }
            #endif
            return AVEngine()
        case .vlc:
            #if canImport(VLCKit)
            return VLCEngine()
            #else
            return AVEngine()
            #endif
        case .auto:
            #if canImport(VLCKit)
            if preferVLC || !usesApple(url) { return VLCEngine() }
            #endif
            return AVEngine()
        }
    }
}

// MARK: - Apple's player

final class PlayerLayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }
    var onWindowChange: (() -> Void)?

    override func didMoveToWindow() {
        super.didMoveToWindow()
        onWindowChange?()
    }
}

final class AVEngine: NSObject, PlaybackEngine, AVPictureInPictureControllerDelegate {
    private let player = AVPlayer()
    private let layerView = PlayerLayerView()
    private var pip: AVPictureInPictureController?
    private var statusObserver: NSKeyValueObservation?
    private var itemObserver: NSKeyValueObservation?
    private var endObserver: Any?
    private var failObserver: Any?
    private var jumpObserver: Any?
    private var reported: EngineState?
    private var appObservers: [Any] = []
    private var wasInBackground = false
    /// Skipping in the picture-in-picture window can leave the video paused: a pause this soon
    /// around a skip is part of the skip, so it plays on.
    private var pausedAt = Date.distantPast
    private var skipUntil = Date.distantPast

    var view: UIView { layerView }
    var onState: ((EngineState) -> Void)?
    var onPipChange: ((Bool) -> Void)?
    var onPipPlayPause: ((Bool) -> Void)?

    override init() {
        super.init()
        layerView.backgroundColor = .black
        layerView.playerLayer.player = player
        layerView.playerLayer.videoGravity = .resizeAspect
        player.allowsExternalPlayback = true
        // Picture-in-picture is set up once the video is on screen and ready (see setUpPip).
        layerView.onWindowChange = { [weak self] in self?.setUpPip() }
        statusObserver = player.observe(\.timeControlStatus, options: [.new]) { [weak self] _, _ in
            DispatchQueue.main.async { self?.reportStatus() }
        }
        let center = NotificationCenter.default
        appObservers.append(center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
            self?.wasInBackground = true
        })
        appObservers.append(center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
            self?.cameBack()
        })
    }

    deinit {
        appObservers.forEach { NotificationCenter.default.removeObserver($0) }
        stop()
    }

    /// Back from another app (which may have used the video decoder): hand the layer the player
    /// again and redraw the current frame, so the picture isn't left black.
    private func cameBack() {
        guard wasInBackground else { return }
        wasInBackground = false
        guard !pipActive, player.currentItem != nil else { return }
        layerView.playerLayer.player = nil
        layerView.playerLayer.player = player
        if player.rate == 0 {
            player.seek(to: player.currentTime(), toleranceBefore: .zero, toleranceAfter: .zero)
        }
    }

    private func report(_ state: EngineState) {
        guard reported != state else { return }
        reported = state
        onState?(state)
    }

    /// Picture-in-picture needs the layer to be showing a player; (re)create it once the video is ready.
    private func setUpPip() {
        guard AVPictureInPictureController.isPictureInPictureSupported(), layerView.window != nil,
              player.currentItem?.status == .readyToPlay else { return }
        // A controller made too early can stay "not possible" forever; replace it if so.
        if let existing = pip, existing.isPictureInPicturePossible || existing.isPictureInPictureActive { return }
        pip?.delegate = nil
        let controller = AVPictureInPictureController(contentSource: .init(playerLayer: layerView.playerLayer))
        controller.delegate = self
        controller.canStartPictureInPictureAutomaticallyFromInline = Store.shared.autoPip
        pip = controller
    }

    /// False when sound plays but the picture can't be decoded (e.g. 4K HEVC inside a TS stream).
    var showsPicture: Bool {
        let size = player.currentItem?.presentationSize ?? .zero
        return size.width > 0 && size.height > 0
    }

    private func reportStatus() {
        if case .failed = reported { return }
        if reported == .ended { return }
        if pipActive {
            if player.timeControlStatus == .paused {
                if Date() < skipUntil {
                    player.play()
                    return
                }
                pausedAt = Date()
            }
            onPipPlayPause?(player.timeControlStatus != .paused)
        }
        switch player.timeControlStatus {
        case .playing: report(.playing)
        case .paused: report(player.currentItem?.status == .readyToPlay ? .paused : .loading)
        case .waitingToPlayAtSpecifiedRate: report(.loading)
        @unknown default: break
        }
    }

    func load(_ url: URL, start: Double) {
        removeItemObservers()
        reported = nil
        report(.loading)
        let asset = AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": ["User-Agent": Http.userAgent]])
        let item = AVPlayerItem(asset: asset)
        item.preferredForwardBufferDuration = 8
        itemObserver = item.observe(\.status, options: [.new]) { [weak self] item, _ in
            DispatchQueue.main.async {
                guard let self else { return }
                if item.status == .failed {
                    self.report(.failed(AVEngine.describe(item.error)))
                } else {
                    if item.status == .readyToPlay { self.setUpPip() }
                    self.reportStatus()
                }
            }
        }
        endObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemDidPlayToEndTime, object: item, queue: .main) { [weak self] _ in
            self?.report(.ended)
        }
        failObserver = NotificationCenter.default.addObserver(forName: .AVPlayerItemFailedToPlayToEndTime, object: item, queue: .main) { [weak self] note in
            let error = note.userInfo?[AVPlayerItemFailedToPlayToEndTimeErrorKey] as? Error
            self?.report(.failed(AVEngine.describe(error)))
        }
        jumpObserver = NotificationCenter.default.addObserver(forName: AVPlayerItem.timeJumpedNotification, object: item, queue: .main) { [weak self] _ in
            self?.jumped()
        }
        player.replaceCurrentItem(with: item)
        if start > 0 {
            player.seek(to: CMTime(seconds: start, preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
        }
        player.play()
    }

    private func jumped() {
        guard pipActive else { return }
        let paused = player.timeControlStatus == .paused
        guard !paused || Date().timeIntervalSince(pausedAt) < 0.5 else { return }
        skipUntil = Date().addingTimeInterval(1)
        if paused { player.play() }
    }

    private func removeItemObservers() {
        itemObserver = nil
        if let jumpObserver { NotificationCenter.default.removeObserver(jumpObserver) }
        jumpObserver = nil
        if let endObserver { NotificationCenter.default.removeObserver(endObserver) }
        if let failObserver { NotificationCenter.default.removeObserver(failObserver) }
        endObserver = nil
        failObserver = nil
    }

    static func describe(_ error: Error?) -> String {
        guard let ns = error as NSError? else { return L("err_stream_generic", "?") }
        if ns.domain == NSURLErrorDomain {
            return L("err_stream_network")
        }
        let underlying = ns.userInfo[NSUnderlyingErrorKey] as? NSError
        if let code = underlying?.code, [-12938, -12660, -16845].contains(code) || ns.code == -11850 {
            return L("err_stream_refused")
        }
        if ns.code == -11828 || ns.code == -11829 || ns.code == -11821 {
            return L("err_stream_format")
        }
        return L("err_stream_generic", "\(ns.code)")
    }

    var position: Double {
        let t = player.currentTime().seconds
        return t.isFinite ? max(t, 0) : 0
    }

    var duration: Double {
        guard let d = player.currentItem?.duration.seconds, d.isFinite, d > 0 else { return 0 }
        return d
    }

    var isPlaying: Bool { player.timeControlStatus == .playing || player.rate > 0 }

    var volume: Float {
        get { player.volume }
        set { player.volume = newValue }
    }

    var muted: Bool {
        get { player.isMuted }
        set { player.isMuted = newValue }
    }

    var gravity: VideoGravity = .fit {
        didSet {
            switch gravity {
            case .fit: layerView.playerLayer.videoGravity = .resizeAspect
            case .fill: layerView.playerLayer.videoGravity = .resizeAspectFill
            case .stretch: layerView.playerLayer.videoGravity = .resize
            }
        }
    }

    func play() {
        if reported == .ended { seek(to: 0) }
        if case .failed = reported { return }
        player.play()
    }

    func pause() {
        skipUntil = .distantPast
        player.pause()
    }

    func seek(to seconds: Double) {
        if reported == .ended { reported = nil }
        player.seek(to: CMTime(seconds: max(seconds, 0), preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero)
    }

    func stop() {
        pip?.stopPictureInPicture()
        player.pause()
        removeItemObservers()
        player.replaceCurrentItem(with: nil)
    }

    // Picture-in-picture

    var supportsPip: Bool { AVPictureInPictureController.isPictureInPictureSupported() }
    var canStartPip: Bool {
        setUpPip()
        return (pip?.isPictureInPicturePossible ?? false) && showsPicture
    }
    var pipActive: Bool { pip?.isPictureInPictureActive ?? false }

    func startPip() { pip?.startPictureInPicture() }
    func stopPip() { pip?.stopPictureInPicture() }

    func setAutoPip(_ on: Bool) { pip?.canStartPictureInPictureAutomaticallyFromInline = on }

    var supportsClarity: Bool { false }
    func setClarity(_ settings: ClaritySettings?) {}

    /// Why picture-in-picture can't start, for the message shown instead.
    var pipProblem: String? {
        if !AVPictureInPictureController.isPictureInPictureSupported() { return "unsupported" }
        if !showsPicture { return "no-picture" }
        if pip == nil { return "not-ready" }
        return pip?.isPictureInPicturePossible == true ? nil : "not-possible"
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ controller: AVPictureInPictureController) {
        onPipChange?(true)
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ controller: AVPictureInPictureController) {
        onPipChange?(false)
    }

    func pictureInPictureController(_ controller: AVPictureInPictureController,
                                    restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void) {
        completionHandler(true)
    }

    // Tracks

    private func group(_ characteristic: AVMediaCharacteristic) -> AVMediaSelectionGroup? {
        player.currentItem?.asset.mediaSelectionGroup(forMediaCharacteristic: characteristic)
    }

    private func tracks(_ characteristic: AVMediaCharacteristic) -> [MediaTrack] {
        guard let item = player.currentItem, let group = group(characteristic) else { return [] }
        let selected = item.currentMediaSelection.selectedMediaOption(in: group)
        return group.options.enumerated().map { i, option in
            MediaTrack(id: "\(i)", name: option.displayName, selected: option == selected)
        }
    }

    var audioTracks: [MediaTrack] { tracks(.audible) }
    var subtitleTracks: [MediaTrack] { tracks(.legible) }

    func selectAudio(_ id: String) {
        guard let item = player.currentItem, let group = group(.audible), let i = Int(id), i < group.options.count else { return }
        item.select(group.options[i], in: group)
    }

    func selectSubtitle(_ id: String?) {
        guard let item = player.currentItem, let group = group(.legible) else { return }
        if let id, let i = Int(id), i < group.options.count {
            item.select(group.options[i], in: group)
        } else {
            item.select(nil, in: group)
        }
    }
}

// MARK: - VLC

#if canImport(VLCKit)
/// The view VLC draws into. Conforming to VLCPictureInPictureDrawable turns on VLC's
/// picture-in-picture: VLC hands back a controller through `pictureInPictureReady`.
final class VLCVideoView: UIView, VLCPictureInPictureDrawable {
    weak var engine: VLCEngine?

    func mediaController() -> VLCPictureInPictureMediaControlling! {
        engine?.pipControls
    }

    func pictureInPictureReady() -> ((VLCPictureInPictureWindowControlling?) -> Void)! {
        { [weak self] controller in
            DispatchQueue.main.async { self?.engine?.pipReady(controller) }
        }
    }

    /// VLC's own picture view inside keeps the size this view had when the video started: opened
    /// while the player was still turning to landscape (the first film after the app starts), the
    /// picture stayed small in a corner. It follows this view's size instead.
    override func layoutSubviews() {
        super.layoutSubviews()
        Self.fill(self)
        for v in subviews { Self.fill(v) }
    }

    /// Its own views and layers (not those of views) cover `view`.
    private static func fill(_ view: UIView) {
        let box = view.bounds
        for v in view.subviews where v.frame != box { v.frame = box }
        for l in view.layer.sublayers ?? [] where !(l.delegate is UIView) && l.frame != box { l.frame = box }
    }
}

/// Hosts VLC's video and scales it for "fill" and "stretch" (VLC itself always fits).
final class VLCSurface: UIView {
    let video = VLCVideoView()
    var gravity: VideoGravity = .fit { didSet { setNeedsLayout() } }
    var videoSize: CGSize = .zero { didSet { if oldValue != videoSize { setNeedsLayout() } } }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        clipsToBounds = true
        video.backgroundColor = .black
        video.isUserInteractionEnabled = false
        addSubview(video)
    }

    required init?(coder: NSCoder) { fatalError() }

    override func layoutSubviews() {
        super.layoutSubviews()
        video.transform = .identity
        video.frame = bounds
        guard gravity != .fit, videoSize.width > 0, videoSize.height > 0, bounds.width > 0, bounds.height > 0 else { return }
        let scale = min(bounds.width / videoSize.width, bounds.height / videoSize.height)
        let fitW = videoSize.width * scale, fitH = videoSize.height * scale
        let sx = bounds.width / fitW, sy = bounds.height / fitH
        if gravity == .fill {
            let s = max(sx, sy)
            video.transform = CGAffineTransform(scaleX: s, y: s)
        } else {
            video.transform = CGAffineTransform(scaleX: sx, y: sy)
        }
    }
}

/// What the picture-in-picture window's buttons do.
final class VLCPipControls: NSObject, VLCPictureInPictureMediaControlling {
    weak var engine: VLCEngine?

    func play() { engine?.pipPlay() }
    func pause() { engine?.pipPause() }
    func seek(by offset: Int64, completion: @escaping () -> Void) {
        if let engine { engine.pipSkip(by: offset, completion: completion) } else { completion() }
    }
    func mediaLength() -> Int64 { Int64((engine?.duration ?? 0) * 1000) }
    func mediaTime() -> Int64 { Int64((engine?.position ?? 0) * 1000) }
    func isMediaSeekable() -> Bool { engine?.seekable ?? false }
    func isMediaPlaying() -> Bool { engine?.shouldPlay ?? false }
}

final class VLCEngine: NSObject, PlaybackEngine {
    private let player = VLCMediaPlayer()
    private let surface = VLCSurface()
    private var timer: Timer?
    private var reported: EngineState?
    private var hadPlayback = false
    private var stoppedByUs = false
    private var storedVolume: Float = 1
    private var isMuted = false
    private var lastPollTime: Double = -1
    /// Where to resume. Applied by seeking once playback starts: VLC's ":start-time" option makes
    /// it count time from that point, which broke the time bar and saved progress.
    private var pendingStart: Double = 0
    /// The resume spot, until VLC's clock agrees with it. After that jump VLC sometimes goes on
    /// counting from where it started (0:00) while the picture is at the right place; a pause and
    /// play puts its clock right. If that doesn't, the jump didn't happen and is made again.
    private var startTarget: Double = 0
    /// VLC's clock just before the jump: a clock that keeps counting from there is wrong by
    /// `startTarget - startBase`, which `clockOffset` then adds back.
    private var startBase: Double = 0
    private var clockOffset: Double = 0
    private var lastRawTime: Double = 0
    private var startFixes = 0
    private var startCheckAt = Date.distantFuture
    /// Our own pause and play to make VLC re-read its clock: `settle()` keeps out of it meanwhile.
    private var clockFixPausedAt: Date?
    private var clockFixing = false
    private var clockFixStartedAt = Date.distantPast
    /// Resuming: the picture is hidden and the sound off (the spinner shows) until VLC is at the
    /// saved spot, so neither the first second of the start nor the freeze after the jump is seen. The jump waits until VLC's
    /// clock is running: jumping the moment it starts playing left the clock counting from 0:00.
    private var startHold = false
    private var startHoldSince: Date?
    private var startJumpAt: Date?
    private var startPrevRaw: Double = -1
    /// VLC can say the right time just after the jump, drop back to 0:00 for a second, then come
    /// right: it's only trusted once it has stayed right for a while. Meanwhile the last right
    /// time is shown.
    private var startGoodSince: Date?
    private var startShown: Double = 0
    private var pipController: VLCPictureInPictureWindowControlling?
    private var pipOn = false
    private var appObservers: [Any] = []
    private var pipRequested = false
    /// Back from the background: the video decoder may have been taken by another app, so the
    /// picture is restarted (now if playing, otherwise on the next play).
    private var needsVideoRefresh = false
    /// The video track turned off while the app plays sound in the background.
    private var hiddenVideoTrack: String?
    private var inBackground = false
    private var currentURL: URL?
    /// Our own sound path for "Clearer sound" (VLC's equalizer can't bring back lost treble).
    private var clarityOutput: ClarityOutput?
    private var usedEqualizer = false
    /// Whether it's meant to be playing: the last thing asked for. VLC itself lags behind (it says
    /// "playing" for a moment after a pause, and "not playing" while it buffers after a skip), so
    /// the picture-in-picture window goes by this.
    fileprivate private(set) var shouldPlay = false
    /// Until then, VLC is brought in line with `shouldPlay` (it ignores "play" while still pausing).
    private var settleUntil = Date.distantPast
    /// iOS presses "pause" by itself with every skip in the picture-in-picture window: just before
    /// it, and often once more just after. VLC then often missed the "play" that followed and
    /// stayed paused. So a pause waits a moment, and is dropped when a skip comes with it.
    private var pipPauseWaiting = false
    private var pipPauseCount = 0
    private var pipSkipUntil = Date.distantPast
    fileprivate let pipControls = VLCPipControls()

    var view: UIView { surface }
    var onState: ((EngineState) -> Void)?
    var onPipChange: ((Bool) -> Void)?
    var onPipPlayPause: ((Bool) -> Void)?

    override init() {
        super.init()
        surface.video.engine = self
        pipControls.engine = self
        player.drawable = surface.video
        let center = NotificationCenter.default
        // Leaving the app while playing: carry on in picture-in-picture (if turned on in Settings).
        appObservers.append(center.addObserver(
            forName: Notification.Name("UIApplicationWillResignActiveNotification"), object: nil, queue: .main
        ) { [weak self] _ in
            guard let self, Store.shared.autoPip, self.player.isPlaying, !self.pipOn, self.surface.window != nil,
                  let pip = self.pipController else { return }
            self.pipRequested = true
            pip.startPictureInPicture()
        })
        appObservers.append(center.addObserver(
            forName: Notification.Name("UIApplicationDidEnterBackgroundNotification"), object: nil, queue: .main
        ) { [weak self] _ in
            self?.wentToBackground()
        })
        appObservers.append(center.addObserver(
            forName: Notification.Name("UIApplicationDidBecomeActiveNotification"), object: nil, queue: .main
        ) { [weak self] _ in
            self?.cameBack()
        })
    }

    deinit {
        timer?.invalidate()
        appObservers.forEach { NotificationCenter.default.removeObserver($0) }
        player.stop()
        clarityOutput?.retire()
    }

    private func wentToBackground() {
        inBackground = true
        guard !pipOn, !pipRequested, player.media != nil else { return }
        needsVideoRefresh = true
        // Playing on with the sound only: turn the picture off (as VLC's own app does). iOS
        // doesn't let background apps draw, and it saves battery.
        if player.isPlaying, let track = player.videoTracks.first(where: { $0.isSelected }) {
            hiddenVideoTrack = track.trackId
            player.deselectAllVideoTracks()
        }
    }

    private func cameBack() {
        pipRequested = false
        inBackground = false
        guard needsVideoRefresh, !pipOn else { return }
        if player.isPlaying { refreshVideo() }
    }

    /// Brings the picture back after another app has used the video hardware (otherwise it can
    /// stay black, sound only):
    /// 1. A picture layer iOS stopped while we were away shows nothing until it's flushed.
    /// 2. The video track restarts (fresh decoder and picture).
    /// 3. A jump to where we are, so decoding starts again from the last key frame straight away,
    ///    instead of waiting seconds for the next one with the sound already playing.
    /// 4. If there's still no picture a few seconds later, the stream reopens at the same spot.
    private func refreshVideo() {
        needsVideoRefresh = false
        flushStoppedLayers(surface.layer)
        let id = hiddenVideoTrack
            ?? player.videoTracks.first(where: { $0.isSelected })?.trackId
            ?? player.videoTracks.first?.trackId
        hiddenVideoTrack = nil
        guard let id else { return }
        player.deselectAllVideoTracks()
        player.videoTracks.first { $0.trackId == id }?.isSelectedExclusively = true
        if player.isSeekable, duration > 0 {
            let at = position
            player.time = VLCTime(int: Int32(max(at, 0) * 1000))
        }
        watchPicture()
    }

    /// A few seconds after something that restarts VLC's picture: if it's playing with no picture,
    /// reopen the stream at the same spot.
    private func watchPicture() {
        refreshToken += 1
        let token = refreshToken
        DispatchQueue.main.asyncAfter(deadline: .now() + 3) { [weak self] in
            guard let self, token == self.refreshToken, !self.inBackground, !self.pipOn,
                  self.player.isPlaying, !self.player.hasVideoOut, let url = self.currentURL else { return }
            self.load(url, start: self.duration > 0 ? self.position : 0)
        }
    }

    private var refreshToken = 0

    /// AVSampleBufferDisplayLayer (VLC's picture, used for picture-in-picture) goes into a failed
    /// state when interrupted in the background and stays black until flushed.
    private func flushStoppedLayers(_ layer: CALayer) {
        if let display = layer as? AVSampleBufferDisplayLayer, display.status == .failed {
            display.flush()
        }
        layer.sublayers?.forEach { flushStoppedLayers($0) }
    }

    private func report(_ state: EngineState) {
        guard reported != state else { return }
        reported = state
        switch state {
        case .ended, .failed: shouldPlay = false
        default: break
        }
        onState?(state)
        pipController?.invalidatePlaybackState()
    }

    func load(_ url: URL, start: Double) {
        reported = nil
        hadPlayback = false
        stoppedByUs = false
        lastPollTime = -1
        needsVideoRefresh = false
        hiddenVideoTrack = nil
        refreshToken += 1
        report(.loading)
        guard let media = VLCMedia(url: url) else {
            report(.failed(L("err_stream_generic", "VLC")))
            return
        }
        media.addOption(":http-user-agent=\(Http.userAgent)")
        // Live: a bigger buffer, as some providers send a channel in bursts every few seconds.
        let ext = url.pathExtension.lowercased()
        let live = url.path.contains("/live/") || ext == "ts" || ext == "m3u8"
        media.addOption(live ? ":network-caching=6000" : ":network-caching=1500")
        pendingStart = start
        resetStartClock()
        startHold = start > 0
        startHoldSince = nil
        startJumpAt = nil
        startPrevRaw = -1
        applyHold()
        currentURL = url
        player.media = media
        shouldPlay = true
        player.play()
        timer?.invalidate()
        timer = Timer.scheduledTimer(withTimeInterval: 0.4, repeats: true) { [weak self] _ in self?.poll() }
    }

    private func poll() {
        settle()
        surface.videoSize = player.videoSize
        if pendingStart > 0, player.isPlaying, player.isSeekable, (player.media?.length.intValue ?? 0) > 0 {
            let raw = rawTime
            if startHoldSince == nil { startHoldSince = Date() }
            let running = startPrevRaw >= 0 && raw > startPrevRaw
            startPrevRaw = raw
            if running || Date().timeIntervalSince(startHoldSince!) > 6 {
                startBase = raw
                player.time = VLCTime(int: Int32(pendingStart * 1000))
                startTarget = pendingStart
                startShown = pendingStart
                startGoodSince = nil
                clockOffset = 0
                startFixes = 0
                startCheckAt = Date().addingTimeInterval(8)
                pendingStart = 0
                lastPollTime = -1
                startJumpAt = Date()
            }
        }
        if startHold {
            applyVolume()
            // Picture and sound back once VLC is there and has had a moment to draw it (3 s at most).
            if pendingStart == 0, let at = startJumpAt {
                let waited = Date().timeIntervalSince(at)
                let steady = startGoodSince.map { Date().timeIntervalSince($0) > 1.5 } ?? false
                if (waited > 1 && steady) || waited > 4 || startTarget == 0 {
                    startHold = false
                    applyHold()
                }
            }
        }
        checkStart()
        if startHold {
            switch player.state {
            case .error, .stopped, .stopping: break
            default:
                report(.loading)
                return
            }
        }
        // VLC can stay in "buffering" while it plays; moving time means it's playing.
        let now = position
        defer { lastPollTime = now }
        if player.isPlaying, lastPollTime >= 0, now > lastPollTime {
            hadPlayback = true
            report(.playing)
            return
        }
        switch player.state {
        case .playing:
            hadPlayback = true
            report(player.isPlaying ? .playing : .paused)
        case .paused:
            report(.paused)
        case .opening, .buffering:
            if player.isPlaying && hadPlayback {
                report(.playing)
            } else {
                report(hadPlayback && !shouldPlay ? .paused : .loading)
            }
        case .error:
            report(.failed(hadPlayback ? L("err_stream_network") : L("err_stream_generic", "VLC")))
        case .stopped, .stopping:
            // VLC 4 has no "ended" state: stopping by itself after playing means it reached the end.
            if hadPlayback && !stoppedByUs {
                report(.ended)
            } else if !hadPlayback && reported == .loading && !stoppedByUs && lastPollTime >= 0 {
                report(.failed(L("err_stream_generic", "VLC")))
            }
        @unknown default:
            if player.isPlaying { report(.playing) }
        }
    }

    private var rawTime: Double { Double(player.time.intValue) / 1000 }

    private func resetStartClock() {
        // Ours was the pause: play on.
        if clockFixing, shouldPlay, !stoppedByUs { player.play() }
        startGoodSince = nil
        startTarget = 0
        clockOffset = 0
        startFixes = 0
        startCheckAt = .distantFuture
        clockFixPausedAt = nil
        clockFixing = false
    }

    /// Straight after the resume jump: VLC sometimes goes on counting from 0:00 while the picture
    /// is at the right place (a pause and play puts it right). Until it does, the time shown and
    /// saved is VLC's count plus the jump, so it's right either way.
    private func checkStart() {
        guard startTarget > 0 else { return }
        let raw = rawTime
        defer { lastRawTime = raw }
        if clockOffset == 0 {
            if raw >= startTarget - 15 {
                startShown = raw
                if startGoodSince == nil { startGoodSince = Date() }
                if Date().timeIntervalSince(startGoodSince!) > 4 { resetStartClock() }
                return
            }
            startGoodSince = nil
            guard Date() >= startCheckAt, player.isPlaying, shouldPlay else { return }
            clockOffset = startTarget - startBase
            if clockOffset < 20 { resetStartClock() } else { startClockFix() }
            return
        }
        // VLC put its clock right (it jumped forward by about the offset): stop adding it.
        if raw - lastRawTime > clockOffset - 15 {
            resetStartClock()
            return
        }
        if clockFixing {
            if clockFixPausedAt == nil {
                if !player.isPlaying {
                    clockFixPausedAt = Date()
                } else if Date().timeIntervalSince(clockFixStartedAt) > 3 {
                    clockFixing = false   // VLC didn't pause: leave it playing
                    startCheckAt = Date().addingTimeInterval(3)
                }
            } else if Date().timeIntervalSince(clockFixPausedAt!) > 0.6 {
                clockFixing = false
                clockFixPausedAt = nil
                startCheckAt = Date().addingTimeInterval(3)
                if shouldPlay { player.play() }
            }
        } else if startFixes < 2, Date() >= startCheckAt, player.isPlaying, shouldPlay {
            startClockFix()
        }
    }

    private func startClockFix() {
        startFixes += 1
        clockFixing = true
        clockFixPausedAt = nil
        clockFixStartedAt = Date()
        player.pause()
    }

    private func applyHold() {
        surface.alpha = startHold ? 0 : 1
        applyVolume()
    }

    var position: Double {
        if pendingStart > 0 { return pendingStart }
        if startHold, startTarget > 0 { return startTarget }
        let raw = rawTime
        if clockOffset > 0 {
            let fixed = raw + clockOffset
            return duration > 0 ? min(fixed, duration) : fixed
        }
        // VLC's clock isn't (or is no longer) at the jump: show the last right time.
        if startTarget > 0, raw < startTarget - 15 { return startShown }
        return raw
    }

    var duration: Double {
        guard let media = player.media else { return 0 }
        return max(Double(media.length.intValue) / 1000, 0)
    }

    var isPlaying: Bool { player.isPlaying }

    private func applyVolume() {
        if let audio = player.audio as VLCAudio? {
            audio.volume = Int32(isMuted || startHold ? 0 : storedVolume * 100)
        }
    }

    var volume: Float {
        get { storedVolume }
        set {
            storedVolume = min(max(newValue, 0), 1)
            applyVolume()
        }
    }

    var muted: Bool {
        get { isMuted }
        set {
            isMuted = newValue
            applyVolume()
        }
    }

    var gravity: VideoGravity = .fit { didSet { surface.gravity = gravity } }

    func play() {
        if reported == .ended {
            reported = nil
            hadPlayback = false
            if let media = player.media { player.media = media }
        }
        // Paused, left the app and came back: bring the picture back as it resumes.
        if needsVideoRefresh, !pipOn, !inBackground { refreshVideo() }
        shouldPlay = true
        pipPauseWaiting = false
        clockFixing = false
        clockFixPausedAt = nil
        settleUntil = Date().addingTimeInterval(5)
        player.play()
    }

    func pause() {
        shouldPlay = false
        clockFixing = false
        clockFixPausedAt = nil
        pipPauseWaiting = false
        settleUntil = Date().addingTimeInterval(5)
        pipSkipUntil = .distantPast
        player.pause()
    }

    /// Shortly after a play, pause or skip: VLC may have missed it while doing something else.
    /// (Goes by `isPlaying`: `state` often stays at "buffering" both while playing and paused.)
    private func settle() {
        guard Date() < settleUntil, !stoppedByUs, hadPlayback, !pipPauseWaiting, !clockFixing else { return }
        switch player.state {
        case .stopped, .stopping, .error, .opening: return
        default: break
        }
        if shouldPlay, !player.isPlaying {
            player.play()
        } else if !shouldPlay, player.isPlaying {
            player.pause()
        }
    }

    func seek(to seconds: Double) {
        pendingStart = 0
        resetStartClock()
        if startHold {
            startHold = false
            applyHold()
        }
        player.time = VLCTime(int: Int32(max(seconds, 0) * 1000))
    }

    func stop() {
        stoppedByUs = true
        shouldPlay = false
        timer?.invalidate()
        timer = nil
        pipController?.stopPictureInPicture()
        player.stop()
    }

    // Picture-in-picture

    fileprivate func pipReady(_ controller: VLCPictureInPictureWindowControlling?) {
        pipController = controller
        controller?.stateChangeEventHandler = { [weak self] started in
            DispatchQueue.main.async {
                self?.pipOn = started
                self?.onPipChange?(started)
            }
        }
    }

    var supportsPip: Bool { AVPictureInPictureController.isPictureInPictureSupported() }
    var canStartPip: Bool { pipController != nil && player.hasVideoOut }
    var pipActive: Bool { pipOn }
    func startPip() { pipController?.startPictureInPicture() }
    func stopPip() { pipController?.stopPictureInPicture() }

    /// Why picture-in-picture can't start, for the message shown instead.
    var pipProblem: String? {
        if !player.hasVideoOut { return "no-picture" }
        if pipController == nil { return "vlc-not-ready" }
        return nil
    }

    // Clearer sound: less bass, more presence and treble, for dull soundtracks.

    var supportsClarity: Bool { true }

    func setClarity(_ settings: ClaritySettings?) {
        if settings != nil, clarityOutput == nil {
            let output = ClarityOutput()
            if output.attach(to: player) {
                clarityOutput = output
                // VLC picks up the new sound path when it next opens: reopen at the same spot.
                if let url = currentURL, player.media != nil {
                    let at = duration > 0 ? position : 0
                    output.settings = settings
                    load(url, start: at)
                }
            }
        }
        if let clarityOutput {
            clarityOutput.settings = settings
            if usedEqualizer {
                usedEqualizer = false
                player.equalizer = nil
            }
            return
        }
        guard let settings else {
            if usedEqualizer { player.equalizer = nil }
            usedEqualizer = false
            return
        }
        usedEqualizer = true
        let level = settings.dialogue >= 5 ? 2 : 1
        // Fallback when our own sound path isn't available: VLC's equalizer.
        let eq = VLCAudioEqualizer()
        for band in eq.bands {
            let hz = band.frequency
            let gain: Float
            switch hz {
            case ..<120: gain = level == 1 ? -3 : -6
            case ..<400: gain = level == 1 ? -1 : -3
            case ..<1500: gain = level == 1 ? 2 : 3
            case ..<5000: gain = level == 1 ? 6 : 10
            default: gain = level == 1 ? 7 : 12
            }
            band.amplification = gain
        }
        // Leave headroom so the boosted treble doesn't distort.
        eq.preAmplification = level == 1 ? -2 : -4
        player.equalizer = eq
    }

    // The picture-in-picture window's buttons (see VLCPipControls).

    fileprivate var seekable: Bool { player.isSeekable }

    fileprivate func pipPlay() {
        play()
        onPipPlayPause?(true)
    }

    fileprivate func pipPause() {
        if Date() < pipSkipUntil {
            // Part of the skip: play on, and tell the window so.
            DispatchQueue.main.async { [weak self] in self?.pipController?.invalidatePlaybackState() }
            return
        }
        // Already paused (so a skip that follows stays paused).
        guard shouldPlay else { return }
        // The window shows it at once; VLC pauses when no skip follows.
        shouldPlay = false
        pipPauseWaiting = true
        pipPauseCount += 1
        let count = pipPauseCount
        DispatchQueue.main.asyncAfter(deadline: .now() + 0.25) { [weak self] in
            guard let self, self.pipPauseWaiting, count == self.pipPauseCount else { return }
            self.pause()
            self.onPipPlayPause?(false)
        }
    }

    fileprivate func pipSkip(by offset: Int64, completion: @escaping () -> Void) {
        if pipPauseWaiting {
            pipPauseWaiting = false
            shouldPlay = true
        }
        let target = max(position + Double(offset) / 1000, 0)
        if shouldPlay {
            pipSkipUntil = Date().addingTimeInterval(0.6)
            settleUntil = Date().addingTimeInterval(5)
        }
        seek(to: duration > 0 ? min(target, max(duration - 1, 0)) : target)
        // VLC needs a moment to get there: then the window reads the new time.
        for delay in [0.2, 0.6, 1.5, 3.0] {
            DispatchQueue.main.asyncAfter(deadline: .now() + delay) { [weak self] in
                if delay == 0.2 { completion() }
                self?.settle()
                self?.pipController?.invalidatePlaybackState()
            }
        }
    }

    // Tracks

    var audioTracks: [MediaTrack] {
        player.audioTracks.map { MediaTrack(id: $0.trackId, name: $0.trackName, selected: $0.isSelected) }
    }

    var subtitleTracks: [MediaTrack] {
        player.textTracks.map { MediaTrack(id: $0.trackId, name: $0.trackName, selected: $0.isSelected) }
    }

    func selectAudio(_ id: String) {
        player.audioTracks.first { $0.trackId == id }?.isSelectedExclusively = true
    }

    func selectSubtitle(_ id: String?) {
        if let id, let track = player.textTracks.first(where: { $0.trackId == id }) {
            track.isSelectedExclusively = true
        } else {
            player.deselectAllTextTracks()
        }
    }
}
#endif
