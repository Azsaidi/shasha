import Foundation
import SwiftUI

/// App language that can be switched inside the app: system, English (UK) or Arabic (right-to-left).
final class L10n: ObservableObject {
    static let shared = L10n()

    static let system = "system"
    static let english = "en"
    static let arabic = "ar"

    @Published private(set) var language: String
    private(set) var bundle: Bundle = .main
    private(set) var code: String = "en"

    var locale: Locale { Locale(identifier: code == "ar" ? "ar@numbers=latn" : "en_GB") }
    var isRTL: Bool { code == "ar" }
    var layoutDirection: LayoutDirection { isRTL ? .rightToLeft : .leftToRight }

    private init() {
        language = UserDefaults.standard.string(forKey: "language") ?? L10n.system
        apply()
    }

    func set(_ value: String) {
        UserDefaults.standard.set(value, forKey: "language")
        language = value
        apply()
    }

    private func apply() {
        if language == L10n.system {
            code = (Locale.preferredLanguages.first ?? "en").hasPrefix("ar") ? "ar" : "en"
        } else {
            code = language
        }
        if let path = Bundle.main.path(forResource: code, ofType: "lproj"), let b = Bundle(path: path) {
            bundle = b
        } else {
            bundle = .main
        }
    }

    func string(_ key: String) -> String {
        bundle.localizedString(forKey: key, value: key, table: nil)
    }
}

extension View {
    /// The app's language and its direction. Sheets and full-screen pages don't always take them
    /// along from the page under them (Settings came out left-to-right in Arabic).
    func appLanguage() -> some View { modifier(AppLanguage()) }
}

private struct AppLanguage: ViewModifier {
    @ObservedObject private var l10n = L10n.shared

    func body(content: Content) -> some View {
        content
            .environment(\.layoutDirection, l10n.layoutDirection)
            .environment(\.locale, l10n.locale)
    }
}

/// "S1 E2" or "م1 ح2" (saved in whichever language the app had then) in the app's language now.
func localizedEpisodeCodes(_ text: String) -> String {
    let pattern = "(?:\\bS\\s*([0-9]+)\\s*E\\s*([0-9]+)\\b|م\\s*([0-9٠-٩]+)\\s*ح\\s*([0-9٠-٩]+))"
    guard let re = try? NSRegularExpression(pattern: pattern) else { return text }
    let ns = text as NSString
    var out = text
    for m in re.matches(in: text, range: NSRange(location: 0, length: ns.length)).reversed() {
        func number(_ i: Int) -> Int? {
            let r = m.range(at: i)
            guard r.location != NSNotFound else { return nil }
            var digits = ""
            for u in ns.substring(with: r).unicodeScalars {
                if (0x0660...0x0669).contains(u.value) { digits += String(u.value - 0x0660) } else { digits.unicodeScalars.append(u) }
            }
            return Int(digits)
        }
        guard let s = number(1) ?? number(3), let e = number(2) ?? number(4) else { continue }
        out = (out as NSString).replacingCharacters(in: m.range, with: L("episode_code", s, e))
    }
    return out
}

/// Localised text for a key.
func L(_ key: String) -> String { L10n.shared.string(key) }

/// Localised text with arguments (%1$@, %2$d …).
func L(_ key: String, _ args: CVarArg...) -> String {
    String(format: L10n.shared.string(key), locale: L10n.shared.locale, arguments: args)
}

/// Plural-aware text; the count must be the first argument.
func LP(_ key: String, _ count: Int, _ args: CVarArg...) -> String {
    let format = L10n.shared.bundle.localizedString(forKey: key, value: key, table: nil)
    return String(format: format, locale: L10n.shared.locale, arguments: [count] + args)
}
