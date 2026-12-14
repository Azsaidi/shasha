import SwiftUI
import UIKit

/// Overpass, at the system's text sizes (they follow the text size set on the iPhone). It has no
/// Arabic letters: those come from the system's font by themselves.
enum AppFont {
    static func name(_ weight: Font.Weight) -> String {
        switch weight {
        case .bold, .heavy, .black: return "Overpass-Bold"
        case .semibold: return "Overpass-SemiBold"
        case .medium: return "Overpass-Medium"
        default: return "Overpass-Regular"
        }
    }

    static func size(_ style: Font.TextStyle) -> CGFloat {
        switch style {
        case .largeTitle: return 34
        case .title: return 28
        case .title2: return 22
        case .title3: return 20
        case .callout: return 16
        case .subheadline: return 15
        case .footnote: return 13
        case .caption: return 12
        case .caption2: return 11
        default: return 17
        }
    }

    /// Page titles and the tab bar are UIKit's.
    static func useInBars() {
        if let title = UIFont(name: name(.semibold), size: 17), let large = UIFont(name: name(.bold), size: 34) {
            UINavigationBar.appearance().titleTextAttributes = [.font: title]
            UINavigationBar.appearance().largeTitleTextAttributes = [.font: large]
        }
        if let tab = UIFont(name: name(.medium), size: 10) {
            UITabBarItem.appearance().setTitleTextAttributes([.font: tab], for: .normal)
        }
    }
}

extension Font {
    static func app(_ style: Font.TextStyle, _ weight: Font.Weight? = nil) -> Font {
        .custom(AppFont.name(weight ?? (style == .headline ? .semibold : .regular)), size: AppFont.size(style), relativeTo: style)
    }
}
