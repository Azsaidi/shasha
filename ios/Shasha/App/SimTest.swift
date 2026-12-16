#if SIM_TEST
// Only in the simulator test build (.github/workflows/ios-sim-test.yml builds with the SIM_TEST
// flag): never in TestFlight or App Store builds.
//
// Launched with SHASHA_SIMTEST=<scenario>, SHASHA_SIMTEST_URL=<video> and SHASHA_SIMTEST_START=<s>,
// it opens the real player on that video as if resuming from Continue watching (PlayerModel.load
// → VLCEngine.load(_:start:)), presses buttons at set moments, and every 0.25 s writes one JSON
// line to Documents/simtest.log with what the engine and the time bar say.
import Foundation
import UIKit

@MainActor
enum SimTest {
    /// The saved spot PlayerModel resumes from (instead of the watch history).
    static var startOverride: Double?

    private static var t0 = Date()
    private static var lines: [String] = []
    private static var logURL: URL {
        FileManager.default.urls(for: .documentDirectory, in: .userDomainMask)[0].appendingPathComponent("simtest.log")
    }

    static func startIfAsked() {
        let env = ProcessInfo.processInfo.environment
        guard let scenario = env["SHASHA_SIMTEST"], let urlText = env["SHASHA_SIMTEST_URL"],
              let url = URL(string: urlText) else { return }
        let start = Double(env["SHASHA_SIMTEST_START"] ?? "") ?? 300
        let seconds = Double(env["SHASHA_SIMTEST_SECONDS"] ?? "") ?? 25
        startOverride = start
        try? FileManager.default.removeItem(at: logURL)
        Task { @MainActor in
            // Let the first screen appear before the player covers it.
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            let item = PlayItem(title: "Sim test", url: url, kind: .episode, streamId: "simtest-\(scenario)", accountId: "simtest")
            t0 = Date()
            mark("open", ["scenario": scenario, "start": start, "url": urlText])
            PlayerPresenter.shared.present([item], index: 0)
            run(scenario, seconds: seconds)
        }
    }

    /// The buttons pressed in each scenario, at seconds after opening.
    private static func actions(_ scenario: String) -> [(Double, String)] {
        switch scenario {
        case "pauseplay": return [(12, "pause"), (15, "play")]
        case "seekbar": return [(12, "scrub:420")]
        case "skip": return [(12, "skip:10"), (15, "skip:-10")]
        // Pressed while the picture is still hidden behind the spinner.
        case "pauseearly": return [(1.5, "pause"), (6, "play")]
        case "skipearly": return [(2, "skip:10")]
        default: return []
        }
    }

    private static func run(_ scenario: String, seconds: Double) {
        var pending = actions(scenario)
        Timer.scheduledTimer(withTimeInterval: 0.25, repeats: true) { timer in
            Task { @MainActor in
                let t = Date().timeIntervalSince(t0)
                while let next = pending.first, t >= next.0 {
                    pending.removeFirst()
                    act(next.1)
                }
                sample()
                if t >= seconds {
                    timer.invalidate()
                    mark("done", [:])
                }
            }
        }
    }

    private static func act(_ action: String) {
        guard let model = PlayerPresenter.shared.player else { return mark("act", ["action": action, "error": "no player"]) }
        mark("act", ["action": action, "before": model.position])
        let parts = action.split(separator: ":")
        let value = parts.count > 1 ? Double(parts[1]) ?? 0 : 0
        switch parts[0] {
        case "pause": if model.wantsPlay { model.togglePlay() }
        case "play": if !model.wantsPlay { model.togglePlay() }
        case "skip": model.skip(value)
        case "scrub":
            // As the time bar does: drag (scrubbing), then let go.
            model.scrubbing = model.position
            model.scrubbing = value
            model.seek(to: value)
            model.scrubbing = nil
        default: break
        }
    }

    private static func sample() {
        guard let model = PlayerPresenter.shared.player else { return mark("tick", ["model": "none"]) }
        var fields: [String: Any] = [
            "model": model.position,
            "duration": model.duration,
            "state": describe(model.state),
            "wants": model.wantsPlay,
        ]
        if let engine = model.engine {
            fields["eng"] = engine.position
            fields["engPlaying"] = engine.isPlaying
            #if canImport(VLCKit)
            if let vlc = engine as? VLCEngine { fields.merge(vlc.simTestProbe) { a, _ in a } }
            #endif
        }
        mark("tick", fields)
    }

    private static func describe(_ s: EngineState) -> String {
        switch s {
        case .loading: return "loading"
        case .playing: return "playing"
        case .paused: return "paused"
        case .ended: return "ended"
        case .failed(let m): return "failed:\(m)"
        }
    }

    private static func mark(_ kind: String, _ fields: [String: Any]) {
        var all = fields
        all["kind"] = kind
        all["t"] = (Date().timeIntervalSince(t0) * 1000).rounded() / 1000
        all["wall"] = Date().timeIntervalSince1970
        guard let data = try? JSONSerialization.data(withJSONObject: all, options: [.sortedKeys]),
              let line = String(data: data, encoding: .utf8) else { return }
        print("SIMTEST " + line)
        lines.append(line)
        try? (lines.joined(separator: "\n") + "\n").write(to: logURL, atomically: true, encoding: .utf8)
    }
}
#endif
