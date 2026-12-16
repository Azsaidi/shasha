import AVFoundation
import SwiftUI
import UIKit

@main
struct ShashaApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @ObservedObject private var l10n = L10n.shared

    var body: some Scene {
        WindowGroup {
            RootView()
                .environment(\.layoutDirection, l10n.layoutDirection)
                .environment(\.locale, l10n.locale)
                // Rebuild everything when the language changes.
                .id(l10n.language)
                .preferredColorScheme(.dark)
                .tint(Theme.accent)
                .font(.app(.body))
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate {
    static var orientationMask: UIInterfaceOrientationMask = .allButUpsideDown

    func application(_ application: UIApplication,
                     didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        AppDelegate.orientationMask = Orientation.appDefault
        // Keep sound playing with the silent switch on, and allow picture-in-picture.
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        try? AVAudioSession.sharedInstance().setActive(true)
        AppFont.useInBars()
        _ = Connectivity.shared
        _ = Downloads.shared
        #if SIM_TEST
        Task { @MainActor in SimTest.startIfAsked() }
        #endif
        return true
    }

    func application(_ application: UIApplication, supportedInterfaceOrientationsFor window: UIWindow?) -> UIInterfaceOrientationMask {
        AppDelegate.orientationMask
    }

    func application(_ application: UIApplication, handleEventsForBackgroundURLSession identifier: String,
                     completionHandler: @escaping () -> Void) {
        if identifier == Downloads.sessionId {
            Downloads.shared.backgroundCompletion = completionHandler
        } else {
            completionHandler()
        }
    }
}

enum Theme {
    static let accent = Color(red: 0xD5 / 255, green: 0xD8 / 255, blue: 0xDC / 255)
    /// A switch that is on: its white knob has to show.
    static let on = Color(red: 0x8B / 255, green: 0x91 / 255, blue: 0x98 / 255)
    static let background = Color(red: 0x11 / 255, green: 0x12 / 255, blue: 0x14 / 255)
    static let card = Color(red: 0x1A / 255, green: 0x1C / 255, blue: 0x1E / 255)
    static let cardHigh = Color(red: 0x2B / 255, green: 0x2E / 255, blue: 0x32 / 255)
}

/// Which tab is showing, so banners and buttons can switch tabs.
@MainActor
final class AppNav: ObservableObject {
    static let shared = AppNav()
    enum Tab: Hashable { case home, live, movies, series, library }
    @Published var tab: Tab = .home
    @Published var libraryShowsDownloads = false
    @Published var showSettings = false
    /// The Shasha account, behind the person button.
    @Published var showProfile = false
    /// Pages open on the Home tab (search, films, series). Everything is pushed by value so
    /// SwiftUI never opens a page twice.
    @Published var homePath = NavigationPath()

    func goToDownloads() {
        libraryShowsDownloads = true
        tab = .library
    }
}
