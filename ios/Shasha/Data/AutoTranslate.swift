import Foundation
import SwiftUI
import Translation

/// Translates names and descriptions written in the other language (English text with the app in
/// Arabic, Arabic text with the app in English), on the device with Apple's translator (iOS 18+).
/// The first time, iOS asks to download the language.
@MainActor
final class AutoTranslate: ObservableObject {
    static let shared = AutoTranslate()

    @Published private(set) var results: [String: String] = [:]
    @Published var on: Bool = Store.shared.autoTranslate {
        didSet { Store.shared.autoTranslate = on }
    }
    /// Names too (films, series, channels, people), not only descriptions and genres.
    @Published var titles: Bool = Store.shared.translateTitles {
        didSet { Store.shared.translateTitles = titles }
    }
    /// Goes up when there's something new to translate; the hidden helper view watches it.
    @Published private(set) var asked = 0

    private var pending: [String: Set<String>] = [:]
    private var failed: Set<String> = []
    private var kickQueued = false

    var available: Bool {
        if #available(iOS 18.0, *) { return true }
        return false
    }

    /// "ar" or "en", from the app's language.
    var target: String { L10n.shared.code == "ar" ? "ar" : "en" }

    /// True when `text` is in the other language: letters of the other script, almost none of `target`'s.
    nonisolated static func needs(_ text: String, target: String) -> Bool {
        var arabic = 0
        var latin = 0
        for u in text.unicodeScalars {
            switch u.value {
            case 0x0600...0x06FF, 0x0750...0x077F, 0xFB50...0xFDFF, 0xFE70...0xFEFF: arabic += 1
            case 0x41...0x5A, 0x61...0x7A: latin += 1
            default: break
            }
        }
        let own = target == "ar" ? arabic : latin
        let other = target == "ar" ? latin : arabic
        return other >= 3 && own * 10 < other
    }

    /// `text` in the app's language when it's written in the other one, else nil (also while it's being translated).
    func translation(_ text: String?) -> String? {
        guard on, available, let text, !text.isEmpty else { return nil }
        let target = self.target
        guard Self.needs(text, target: target) else { return nil }
        let key = target + "|" + text
        if let done = results[key] { return done }
        if !failed.contains(key), pending[target]?.contains(text) != true {
            pending[target, default: []].insert(text)
            // Not while SwiftUI is drawing: published changes then are refused.
            if !kickQueued {
                kickQueued = true
                DispatchQueue.main.async {
                    self.kickQueued = false
                    self.asked += 1
                }
            }
        }
        return nil
    }

    /// A name (film, series, episode, channel, person): translated only with "Translate titles" on.
    func title(_ text: String?) -> String? { titles ? translation(text) : nil }

    fileprivate func hasPending(_ target: String) -> Bool { !(pending[target]?.isEmpty ?? true) }

    /// Up to 40 waiting texts for `target`.
    fileprivate func take(_ target: String) -> [String] {
        guard var waiting = pending[target], !waiting.isEmpty else { return [] }
        let batch = Array(waiting.prefix(40))
        waiting.subtract(batch)
        pending[target] = waiting
        return batch
    }

    fileprivate func store(_ found: [String: String], target: String, failed missing: [String]) {
        for (text, result) in found { results[target + "|" + text] = result }
        for text in missing { failed.insert(target + "|" + text) }
    }
}

/// Hidden helper that holds Apple's translator: it only comes to views (`translationTask`).
@available(iOS 18.0, *)
struct TranslatorHost: View {
    @ObservedObject private var tr = AutoTranslate.shared
    @State private var config: TranslationSession.Configuration?
    @State private var running = false

    var body: some View {
        Color.clear
            .frame(width: 0, height: 0)
            .translationTask(config) { session in
                await run(session)
            }
            .onChange(of: tr.asked) { _ in kick() }
    }

    private func kick() {
        let target = tr.target
        let source = target == "ar" ? "en" : "ar"
        if config?.target?.minimalIdentifier != target {
            config = TranslationSession.Configuration(source: Locale.Language(identifier: source), target: Locale.Language(identifier: target))
        } else if !running {
            config?.invalidate()
        }
    }

    private func run(_ session: TranslationSession) async {
        guard let target = config?.target?.minimalIdentifier else { return }
        running = true
        defer {
            running = false
            // Asked for more just as this finished.
            if tr.hasPending(target) { config?.invalidate() }
        }
        while true {
            let batch = tr.take(target)
            if batch.isEmpty { break }
            let requests = batch.map { TranslationSession.Request(sourceText: $0, clientIdentifier: $0) }
            do {
                let responses = try await session.translations(from: requests)
                var found: [String: String] = [:]
                for r in responses {
                    if let id = r.clientIdentifier, !r.targetText.isEmpty { found[id] = r.targetText }
                }
                tr.store(found, target: target, failed: batch.filter { found[$0] == nil })
            } catch {
                // Language not downloaded (declined) or no network: leave these as they are.
                tr.store([:], target: target, failed: batch)
                break
            }
        }
    }
}

/// A name in the app's language: for cards and rows, where there's no room for "Show original".
struct AutoText: View {
    let text: String
    @ObservedObject private var tr = AutoTranslate.shared

    init(_ text: String) { self.text = text }

    var body: some View {
        Text(tr.title(text) ?? text)
    }
}

/// "Translated · Show original" under text that was translated. Tap to switch back and forth.
struct TranslatedNote: View {
    @Binding var original: Bool

    var body: some View {
        HStack(spacing: 6) {
            Image(systemName: "translate")
            Text(L("translated"))
            Text("·")
            Button {
                original.toggle()
            } label: {
                Text(L(original ? "show_translation" : "show_original"))
                    .fontWeight(.semibold)
                    .foregroundStyle(Theme.accent)
            }
            .buttonStyle(.plain)
        }
        .font(.app(.footnote))
        .foregroundStyle(.secondary)
    }
}
