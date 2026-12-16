import StoreKit
import UIKit

/// Asks for an App Store rating with Apple's own prompt (Apple doesn't allow a home-made one).
/// Only after the third time someone has watched for ten minutes or more, and once per version;
/// iOS itself shows it at most three times a year.
enum RatePrompt {
    static let appStoreId = "6835863607"
    static var reviewURL: URL { URL(string: "https://apps.apple.com/app/id\(appStoreId)?action=write-review")! }
    static let privacyURL = URL(string: "https://azsaidi.github.io/shasha/privacy.html")!
    static let supportURL = URL(string: "mailto:support.shasha@gmail.com?subject=Shasha")!

    private static var openedAt: Date?

    static func playerOpened() {
        if openedAt == nil { openedAt = Date() }
    }

    static func playerClosed() {
        guard let start = openedAt else { return }
        openedAt = nil
        guard Date().timeIntervalSince(start) >= 600 else { return }
        let defaults = UserDefaults.standard
        let count = defaults.integer(forKey: "rateWatches") + 1
        defaults.set(count, forKey: "rateWatches")
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""
        guard count >= 3, defaults.string(forKey: "rateAskedVersion") != version else { return }
        defaults.set(version, forKey: "rateAskedVersion")
        // Once the player has gone and the screen is upright again.
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) {
            guard let scene = UIApplication.shared.connectedScenes
                .first(where: { $0.activationState == .foregroundActive }) as? UIWindowScene else { return }
            Task { @MainActor in AppStore.requestReview(in: scene) }
        }
    }
}
