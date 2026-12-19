import SwiftUI
import UIKit
import WebKit

/// The YouTube trailers some providers list with their films and series.
@MainActor
enum Trailers {
    private static var known: [String: Bool] = [:]

    /// The video's id. Providers send the id by itself or any kind of YouTube link.
    static func id(of text: String?) -> String? {
        guard let t = text?.trimmingCharacters(in: .whitespacesAndNewlines), !t.isEmpty else { return nil }
        if t.range(of: "^[A-Za-z0-9_-]{11}$", options: .regularExpression) != nil { return t }
        let link = "(?:[?&]v=|youtu\\.be/|/embed/|/shorts/|/v/|/live/)[A-Za-z0-9_-]{11}(?![A-Za-z0-9_-])"
        return t.range(of: link, options: .regularExpression).map { String(t[$0].suffix(11)) }
    }

    /// Asks YouTube whether the video still exists and may be shown inside other apps.
    static func playable(_ id: String) async -> Bool {
        if let answer = known[id] { return answer }
        guard let url = URL(string: "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D\(id)"),
              let (_, response) = try? await URLSession.shared.data(from: url),
              let code = (response as? HTTPURLResponse)?.statusCode else { return false }
        // Anything but a clear answer (too many requests, a server error) is asked again next time.
        if code == 200 || (400...404).contains(code) { known[id] = code == 200 }
        return code == 200
    }

    /// YouTube's player refused this one after all.
    static func refused(_ id: String) { known[id] = false }
}

/// The trailer on a film or series page. `id` stays nil, and nothing shows, until one is known to play.
@MainActor
final class TrailerState: ObservableObject {
    @Published private(set) var id: String?
    /// Playing on the page (not full screen).
    @Published private(set) var playing = false
    @Published var muted = true
    /// The picture is moving (until then its still is shown).
    @Published private(set) var started = false
    @Published var fullScreen = false
    private(set) var seconds = 0
    private var visible = false

    /// Looks up the trailer in `link` and starts it by itself, without sound.
    func find(_ link: String?) async {
        guard id == nil, let found = Trailers.id(of: link), await Trailers.playable(found) else { return }
        withAnimation(.easeOut(duration: 0.25)) { id = found }
        // iOS doesn't start videos by themselves in Low Power Mode or with "Auto-Play Video Previews" off.
        guard Store.shared.autoTrailers, UIAccessibility.isVideoAutoplayEnabled,
              !ProcessInfo.processInfo.isLowPowerModeEnabled else { return }
        try? await Task.sleep(nanoseconds: 600_000_000)
        let presenter = PlayerPresenter.shared
        guard !Task.isCancelled, visible, !fullScreen, presenter.player == nil, !presenter.multiView,
              UIApplication.shared.applicationState == .active else { return }
        withAnimation(.easeOut(duration: 0.25)) { playing = true }
    }

    func appeared() { visible = true }

    func left() {
        visible = false
        stop()
    }

    func stop() {
        guard playing else { return }
        playing = false
        started = false
        muted = true
    }

    /// `fromStart`: the Trailer button. Otherwise it goes on from where it is on the page.
    func openFullScreen(fromStart: Bool = false) {
        if fromStart { seconds = 0 }
        var t = Transaction()
        t.disablesAnimations = true
        withTransaction(t) { fullScreen = true }
        stop()
    }

    func handle(_ event: String, _ value: Int) {
        switch event {
        case "playing": started = true
        case "time": if playing { seconds = value }
        case "ended": withAnimation { stop() }
        case "failed": refused()
        default: break
        }
    }

    func refused() {
        if let id { Trailers.refused(id) }
        withAnimation {
            stop()
            id = nil
        }
    }
}

extension View {
    /// Everything a page with a trailer needs: finding it, stopping it in time, and full screen.
    func trailer(_ state: TrailerState, link: String?) -> some View { modifier(TrailerPage(state: state, link: link)) }
}

private struct TrailerPage: ViewModifier {
    @ObservedObject var state: TrailerState
    let link: String?
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content
            .onAppear { state.appeared() }
            .onDisappear { state.left() }
            .task(id: link) { await state.find(link) }
            // A film or split screen starting, or the app being left: it stops, and the Trailer
            // button takes its place.
            .onReceive(PlayerPresenter.shared.$player) { if $0 != nil { state.stop() } }
            .onReceive(PlayerPresenter.shared.$multiView) { if $0 { state.stop() } }
            .onChange(of: phase) { if $0 == .background { state.stop() } }
            .fullScreenCover(isPresented: $state.fullScreen) {
                if let id = state.id { TrailerScreen(state: state, id: id, start: state.seconds).appLanguage() }
            }
    }
}

/// The video, while it plays on the page. Its buttons are `TrailerTools`.
struct TrailerVideo: View {
    @ObservedObject var state: TrailerState

    var body: some View {
        if let id = state.id, state.playing {
            ZStack {
                TrailerWeb(id: id, muted: state.muted, controls: false, start: 0) { state.handle($0, $1) }
                    .allowsHitTesting(false)
                if !state.started {
                    CachedImage(url: "https://i.ytimg.com/vi/\(id)/hqdefault.jpg", placeholder: "film")
                        .allowsHitTesting(false)
                }
            }
            .aspectRatio(16 / 9, contentMode: .fit)
            .background(Color.black)
            .clipShape(RoundedRectangle(cornerRadius: 12))
            .contentShape(Rectangle())
            .onTapGesture { state.openFullScreen() }
            .accessibilityElement(children: .ignore)
            .accessibilityLabel(L("trailer"))
            .accessibilityAddTraits(.isButton)
            .transition(.opacity)
        }
    }
}

/// Sound and full screen for the video, beside the Back button: YouTube doesn't allow them on the picture.
struct TrailerTools: ToolbarContent {
    @ObservedObject var state: TrailerState
    /// Another button comes after these.
    var more = false

    var body: some ToolbarContent {
        if state.playing {
            if #available(iOS 26.0, *) {
                // The spacers give each its own glass circle; side by side they'd share one.
                ToolbarItem(placement: .navigationBarTrailing) { sound }
                ToolbarSpacer(.fixed, placement: .navigationBarTrailing)
                ToolbarItem(placement: .navigationBarTrailing) { fullScreen }
                if more { ToolbarSpacer(.fixed, placement: .navigationBarTrailing) }
            } else {
                ToolbarItemGroup(placement: .navigationBarTrailing) {
                    sound
                    fullScreen
                }
            }
        }
    }

    private var sound: some View {
        Button { state.muted.toggle() } label: {
            Image(systemName: state.muted ? "speaker.slash.fill" : "speaker.wave.2.fill").foregroundStyle(.white)
        }
        .accessibilityLabel(L(state.muted ? "trailer_sound" : "mute"))
    }

    private var fullScreen: some View {
        Button { state.openFullScreen() } label: {
            Image(systemName: "arrow.up.left.and.arrow.down.right").foregroundStyle(.white)
        }
        .accessibilityLabel(L("split_full_screen"))
    }
}

/// Opens the trailer full screen; shown when there is one that isn't already playing on the page.
struct TrailerButton: View {
    @ObservedObject var state: TrailerState

    var body: some View {
        if state.id != nil, !state.playing {
            Button { state.openFullScreen(fromStart: true) } label: {
                Label(L("trailer"), systemImage: "film").pill()
            }
            .buttonStyle(PressableStyle())
        }
    }
}

/// The trailer full screen, with sound and YouTube's own controls.
private struct TrailerScreen: View {
    @ObservedObject var state: TrailerState
    let id: String
    let start: Int
    @State private var closing = false

    var body: some View {
        // The video over the whole screen (it was kept inside the safe area, under a bar for the
        // close button). The button sits in the top corner, in the black beside the 16:9 picture:
        // YouTube doesn't allow anything on top of the video itself.
        ZStack(alignment: .topTrailing) {
            Color.black
            if !closing {
                TrailerWeb(id: id, muted: false, controls: true, start: start) { event, _ in
                    if event == "failed" { state.refused() }
                    if event == "ended" || event == "failed" { close() }
                }
            }
            Button(action: close) {
                Image(systemName: "xmark")
                    .font(.app(.body, .semibold))
                    .foregroundStyle(.white)
                    .frame(width: 44, height: 44)
                    .background(Color.black.opacity(0.55), in: Circle())
                    .contentShape(Circle())
            }
            .accessibilityLabel(L("close"))
            .padding(.top, 8)
            .padding(.trailing, 10)
        }
        .ignoresSafeArea()
        .background(Color.black.ignoresSafeArea())
        .statusBarHidden()
        .persistentSystemOverlays(.hidden)
        .onAppear {
            Orientation.set(Orientation.player)
            UIApplication.shared.isIdleTimerDisabled = true
        }
        .onDisappear { UIApplication.shared.isIdleTimerDisabled = false }
    }

    /// Turns the screen back first, then closes, like the player.
    private func close() {
        guard !closing else { return }
        closing = true
        let turn = AppDelegate.orientationMask != Orientation.appDefault
        if turn { Orientation.set(Orientation.appDefault) }
        Task { @MainActor in
            if turn { try? await Task.sleep(nanoseconds: 450_000_000) }
            var t = Transaction()
            t.disablesAnimations = true
            withTransaction(t) { state.fullScreen = false }
        }
    }
}

/// YouTube's own player in a web view. `onEvent` gets "playing", "time" (seconds), "ended", and
/// "failed" when YouTube won't play the video here or (on the page) nothing has started after a while.
private struct TrailerWeb: UIViewRepresentable {
    let id: String
    let muted: Bool
    let controls: Bool
    let start: Int
    let onEvent: (String, Int) -> Void

    /// YouTube only plays for apps that say who they are, through the page's address.
    static let origin = "https://com.azsaidi.shasha"

    func makeCoordinator() -> Coordinator { Coordinator(muted: muted, onEvent: onEvent) }

    func makeUIView(context: Context) -> WKWebView {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.allowsPictureInPictureMediaPlayback = false
        config.userContentController.add(WeakHandler(context.coordinator), name: "shasha")
        let web = WKWebView(frame: .zero, configuration: config)
        web.isOpaque = false
        web.backgroundColor = .black
        web.scrollView.backgroundColor = .black
        web.scrollView.isScrollEnabled = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.navigationDelegate = context.coordinator
        web.uiDelegate = context.coordinator
        web.loadHTMLString(page, baseURL: URL(string: Self.origin))
        // Full screen has its own play button and can simply be closed.
        if !controls { context.coordinator.giveUp(after: 20) }
        return web
    }

    func updateUIView(_ web: WKWebView, context: Context) {
        let c = context.coordinator
        c.onEvent = onEvent
        guard c.muted != muted else { return }
        c.muted = muted
        web.evaluateJavaScript("sound(\(!muted))")
    }

    static func dismantleUIView(_ web: WKWebView, coordinator: Coordinator) {
        coordinator.finished = true
        coordinator.timer?.cancel()
        web.configuration.userContentController.removeScriptMessageHandler(forName: "shasha")
        web.navigationDelegate = nil
        web.uiDelegate = nil
        web.stopLoading()
        // Silences it at once, whenever the view itself is let go.
        web.loadHTMLString("", baseURL: nil)
    }

    /// The web view holds its handler strongly; this keeps that from being a circle.
    private final class WeakHandler: NSObject, WKScriptMessageHandler {
        weak var target: Coordinator?
        init(_ target: Coordinator) { self.target = target }
        func userContentController(_ c: WKUserContentController, didReceive message: WKScriptMessage) {
            target?.received(message)
        }
    }

    @MainActor
    final class Coordinator: NSObject, WKNavigationDelegate, WKUIDelegate {
        var muted: Bool
        var onEvent: (String, Int) -> Void
        var finished = false
        var timer: Task<Void, Never>?

        init(muted: Bool, onEvent: @escaping (String, Int) -> Void) {
            self.muted = muted
            self.onEvent = onEvent
        }

        func giveUp(after seconds: UInt64) {
            timer = Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: seconds * 1_000_000_000)
                if !Task.isCancelled { self?.finish("failed") }
            }
        }

        private func finish(_ event: String) {
            guard !finished else { return }
            finished = true
            timer?.cancel()
            onEvent(event, 0)
        }

        func received(_ message: WKScriptMessage) {
            guard !finished, message.frameInfo.isMainFrame, let body = message.body as? [Any],
                  let name = body.first as? String else { return }
            switch name {
            case "playing":
                timer?.cancel()
                onEvent(name, 0)
            case "time": onEvent(name, (body.last as? NSNumber)?.intValue ?? 0)
            case "ended", "failed": finish(name)
            default: break
            }
        }

        // The YouTube logo and title open YouTube, not a page in here.
        func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                     decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
            if action.navigationType == .linkActivated, action.targetFrame?.isMainFrame != false {
                open(action.request.url)
                decisionHandler(.cancel)
            } else {
                decisionHandler(.allow)
            }
        }

        func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                     for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
            open(action.request.url)
            return nil
        }

        private func open(_ url: URL?) {
            if let url, url.scheme == "https" { UIApplication.shared.open(url) }
        }

        func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { finish("failed") }
    }

    private var page: String {
        """
        <!doctype html><html><head><meta name="viewport" content="width=device-width,initial-scale=1">
        <meta name="referrer" content="strict-origin-when-cross-origin">
        <style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{position:absolute;inset:0;width:100%;height:100%;border:0}</style>
        </head><body><div id="p"></div><script>
        var p, ready = false, wanted = \(!muted);
        function tell(n, v) { webkit.messageHandlers.shasha.postMessage([n, v | 0]) }
        function sound(on) { wanted = on; if (ready) { if (on) { p.unMute(); p.setVolume(100) } else p.mute() } }
        function onYouTubeIframeAPIReady() {
          p = new YT.Player('p', {
            width: '100%', height: '100%', videoId: '\(id)', host: 'https://www.youtube-nocookie.com',
            playerVars: { autoplay: 1, mute: \(muted ? 1 : 0), controls: \(controls ? 1 : 0), playsinline: 1, rel: 0, fs: 0,
              disablekb: 1, iv_load_policy: 3, start: \(start), hl: '\(L10n.shared.locale.identifier.prefix(2))', origin: '\(Self.origin)' },
            events: {
              onReady: function () { ready = true; sound(wanted); p.playVideo() },
              onStateChange: function (e) { if (e.data == 1) tell('playing', 0); if (e.data === 0) tell('ended', 0) },
              onError: function (e) { tell('failed', e.data) }
            }
          });
        }
        setInterval(function () { if (ready && p.getCurrentTime) tell('time', p.getCurrentTime()) }, 500);
        </script><script src="https://www.youtube.com/iframe_api" onerror="tell('failed', 0)"></script></body></html>
        """
    }
}
