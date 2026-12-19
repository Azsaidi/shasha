import SwiftUI
import UIKit

// MARK: - Images

/// Downloaded images kept in memory (and in the URL cache on disk). A download is cancelled when
/// every poster waiting for it has scrolled away, so fast scrolling doesn't fetch everything.
@MainActor
final class ImageCache {
    static let shared = ImageCache()
    private let cache = NSCache<NSString, UIImage>()

    @MainActor
    private final class Job {
        var task: Task<UIImage?, Never>?
        var waiters = 0
    }
    private var running: [String: Job] = [:]

    init() {
        cache.totalCostLimit = 120 << 20
    }

    func cached(_ url: String) -> UIImage? { cache.object(forKey: url as NSString) }

    func load(_ url: String) async -> UIImage? {
        if let image = cached(url) { return image }
        let job = running[url] ?? start(url)
        job.waiters += 1
        guard let task = job.task else { return nil }
        return await withTaskCancellationHandler {
            await task.value
        } onCancel: {
            Task { @MainActor in
                job.waiters -= 1
                if job.waiters <= 0 { job.task?.cancel() }
            }
        }
    }

    private func start(_ url: String) -> Job {
        let job = Job()
        running[url] = job
        job.task = Task {
            let image = await ImageCache.fetch(url)
            if let image {
                let cost = Int(image.size.width * image.size.height * image.scale * image.scale * 4)
                self.cache.setObject(image, forKey: url as NSString, cost: cost)
            }
            if self.running[url] === job { self.running[url] = nil }
            return image
        }
        return job
    }

    /// Runs off the main thread: download, then shrink to poster size and decode.
    nonisolated private static func fetch(_ url: String) async -> UIImage? {
        guard let u = URL(string: url) else { return nil }
        var request = URLRequest(url: u)
        request.cachePolicy = .returnCacheDataElseLoad
        // Wikimedia (film cast photos) turns away unnamed clients: say who's asking.
        request.setValue("Shasha/1.1 (IPTV player app)", forHTTPHeaderField: "User-Agent")
        request.timeoutInterval = 20
        guard let result = try? await Http.session.data(for: request), !Task.isCancelled,
              let image = UIImage(data: result.0) else { return nil }
        let maxSide: CGFloat = 480
        let side = max(image.size.width, image.size.height)
        if side > maxSide {
            let size = CGSize(width: image.size.width * maxSide / side, height: image.size.height * maxSide / side)
            if let small = await image.byPreparingThumbnail(ofSize: size) { return small }
        }
        return await image.byPreparingForDisplay() ?? image
    }
}

/// An image that fills (or fits) exactly the space it's given and never spills outside it.
struct CachedImage: View {
    let url: String?
    var contentMode: ContentMode = .fill
    var placeholder: String = "photo"
    /// Which part stays in view when a filled picture is cropped (.top keeps faces in portraits).
    var alignment: Alignment = .center
    @State private var image: UIImage?

    init(url: String?, contentMode: ContentMode = .fill, placeholder: String = "photo", alignment: Alignment = .center) {
        self.url = url
        self.contentMode = contentMode
        self.placeholder = placeholder
        self.alignment = alignment
        _image = State(initialValue: url.flatMap { ImageCache.shared.cached($0) })
    }

    var body: some View {
        Color.clear
            .overlay(alignment: image == nil ? .center : alignment) {
                if let image {
                    Image(uiImage: image)
                        .resizable()
                        .aspectRatio(contentMode: contentMode)
                } else {
                    Image(systemName: placeholder)
                        .font(.app(.title3))
                        .foregroundStyle(.white.opacity(0.25))
                }
            }
            .clipped()
            .task(id: url) {
                guard let url, !url.isEmpty else {
                    image = nil
                    return
                }
                if let hit = ImageCache.shared.cached(url) {
                    if image !== hit { image = hit }
                    return
                }
                image = nil
                // Posters that only fly past while scrolling aren't downloaded.
                try? await Task.sleep(nanoseconds: 120_000_000)
                guard !Task.isCancelled else { return }
                let loaded = await ImageCache.shared.load(url)
                if !Task.isCancelled { image = loaded }
            }
    }
}

// MARK: - Cards

struct PosterCard: View {
    let title: String
    let image: String?
    var subtitle: String? = nil
    var progress: Double? = nil
    var badge: String? = nil
    var favourite = false
    var downloaded = false

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Theme.card
                .aspectRatio(2 / 3, contentMode: .fit)
                .overlay { CachedImage(url: image, placeholder: "film") }
                .overlay(alignment: .bottom) {
                    if let progress, progress > 0 { ProgressBar(value: progress).padding(6) }
                }
                .overlay(alignment: .topTrailing) {
                    HStack(spacing: 4) {
                        if downloaded { cornerIcon("arrow.down.circle.fill") }
                        if favourite { cornerIcon("star.fill", .yellow) }
                    }
                    .padding(6)
                }
                .overlay(alignment: .topLeading) {
                    if let badge {
                        Text(badge)
                            .font(.app(.caption2, .bold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Theme.accent, in: Capsule())
                            .foregroundStyle(.black)
                            .padding(6)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 10))
            AutoText(title)
                .font(.app(.caption, .semibold))
                .lineLimit(2, reservesSpace: true)
                .foregroundStyle(.white)
                .frame(maxWidth: .infinity, alignment: .leading)
            Text(subtitle ?? " ")
                .font(.app(.caption2))
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
        .contentShape(Rectangle())
    }

    private func cornerIcon(_ name: String, _ color: Color = .white) -> some View {
        Image(systemName: name)
            .font(.app(.caption))
            .foregroundStyle(color)
            .padding(5)
            .background(.black.opacity(0.55), in: Circle())
    }
}

extension WatchEntry {
    /// "46m left"; nil when it hasn't been started or its length isn't known.
    var timeLeft: String? {
        guard !upNext, duration > 0, duration > position else { return nil }
        return L("time_left", formatDuration(duration - position))
    }
}

/// A landscape card with a progress bar, for Continue watching.
struct WideCard: View {
    let title: String
    let subtitle: String?
    var timeLeft: String? = nil
    let image: String?
    var progress: Double = 0
    var badge: String? = nil

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            Theme.card
                .aspectRatio(16 / 9, contentMode: .fit)
                .overlay { CachedImage(url: image, placeholder: "play.rectangle") }
                .overlay {
                    LinearGradient(colors: [.clear, .black.opacity(0.6)], startPoint: .center, endPoint: .bottom)
                }
                .overlay(alignment: .bottom) {
                    if progress > 0 { ProgressBar(value: progress).padding(8) }
                }
                .overlay(alignment: .topLeading) {
                    if let badge {
                        Text(badge)
                            .font(.app(.caption2, .bold))
                            .padding(.horizontal, 6)
                            .padding(.vertical, 3)
                            .background(Theme.accent, in: Capsule())
                            .foregroundStyle(.black)
                            .padding(8)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 10))
            AutoText(title)
                .font(.app(.caption, .semibold))
                .lineLimit(1)
            // A long episode name is cut short, never the time.
            HStack(spacing: 0) {
                Text(subtitle ?? (timeLeft == nil ? " " : ""))
                if let timeLeft {
                    Text(subtitle == nil ? timeLeft : " · " + timeLeft).fixedSize().layoutPriority(1)
                }
            }
            .font(.app(.caption2))
            .foregroundStyle(.secondary)
            .lineLimit(1)
        }
        .contentShape(Rectangle())
    }
}

/// Channel logo tile.
struct ChannelCard: View {
    let title: String
    let image: String?
    var favourite = false

    var body: some View {
        VStack(spacing: 6) {
            Theme.card
                .aspectRatio(16 / 10, contentMode: .fit)
                .overlay { CachedImage(url: image, contentMode: .fit, placeholder: "tv").padding(12) }
                .overlay(alignment: .topTrailing) {
                    if favourite {
                        Image(systemName: "star.fill").font(.app(.caption2)).foregroundStyle(.yellow).padding(6)
                    }
                }
                .clipShape(RoundedRectangle(cornerRadius: 10))
            Text(title)
                .font(.app(.caption, .medium))
                .lineLimit(1)
        }
        .contentShape(Rectangle())
    }
}

/// Buttons that all share one height and shape.
struct PillLabel: ViewModifier {
    var prominent = false
    var square = false
    var compact = false

    func body(content: Content) -> some View {
        let height: CGFloat = compact ? 38 : 50
        content
            .font(compact ? .app(.subheadline, .semibold) : .app(.body, .semibold))
            .lineLimit(1)
            .foregroundStyle(prominent ? Color.black : Color.white)
            .padding(.horizontal, square ? 0 : 16)
            .frame(maxWidth: square ? nil : .infinity)
            .frame(width: square ? height : nil, height: height)
            .background(prominent ? Theme.accent : Theme.cardHigh, in: Capsule())
            .contentShape(Capsule())
    }
}

/// The main button of a card: dark text on the light gray (the system's version writes in white).
struct FilledStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.app(.body, .semibold))
            .foregroundStyle(.black)
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(Theme.accent, in: Capsule())
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

/// The same size as [FilledStyle], in the card colour: the second button beside it.
struct QuietPillStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .font(.app(.body, .semibold))
            .foregroundStyle(.white)
            .padding(.horizontal, 16)
            .padding(.vertical, 9)
            .background(Theme.cardHigh, in: Capsule())
            .opacity(configuration.isPressed ? 0.7 : 1)
    }
}

struct PressableStyle: ButtonStyle {
    func makeBody(configuration: Configuration) -> some View {
        configuration.label
            .opacity(configuration.isPressed ? 0.7 : 1)
            .scaleEffect(configuration.isPressed ? 0.97 : 1)
            .animation(.easeOut(duration: 0.12), value: configuration.isPressed)
    }
}

extension View {
    func pill(prominent: Bool = false, square: Bool = false, compact: Bool = false) -> some View {
        modifier(PillLabel(prominent: prominent, square: square, compact: compact))
    }
}

struct ProgressBar: View {
    let value: Double

    var body: some View {
        GeometryReader { geo in
            ZStack(alignment: .leading) {
                Capsule().fill(.white.opacity(0.3))
                Capsule().fill(Theme.accent).frame(width: geo.size.width * min(max(value, 0), 1))
            }
        }
        .frame(height: 4)
        .environment(\.layoutDirection, .leftToRight)
    }
}

struct SectionHeader: View {
    let title: String
    var action: (() -> Void)? = nil

    var body: some View {
        HStack {
            Text(title).font(.app(.title3, .bold))
            Spacer()
            if let action {
                Button(L("see_all"), action: action).font(.app(.subheadline))
            }
        }
        .padding(.horizontal, 16)
    }
}

struct EmptyState: View {
    let icon: String
    let title: String
    var message: String? = nil
    var action: (title: String, run: () -> Void)? = nil

    var body: some View {
        VStack(spacing: 12) {
            Image(systemName: icon).font(.system(size: 44)).foregroundStyle(.secondary)
            Text(title).font(.app(.headline)).multilineTextAlignment(.center)
            if let message {
                Text(message).font(.app(.subheadline)).foregroundStyle(.secondary).multilineTextAlignment(.center)
            }
            if let action {
                Button(action.title, action: action.run).buttonStyle(FilledStyle()).padding(.top, 4)
            }
        }
        .padding(32)
        .frame(maxWidth: .infinity, maxHeight: .infinity)
    }
}

// MARK: - Toasts

struct ToastOverlay: View {
    @ObservedObject private var toast = Toast.shared

    var body: some View {
        VStack {
            Spacer()
            if let message = toast.message {
                Text(message)
                    .font(.app(.subheadline, .medium))
                    .multilineTextAlignment(.center)
                    .foregroundStyle(.white)
                    .padding(.horizontal, 18)
                    .padding(.vertical, 12)
                    .background(.black.opacity(0.85), in: Capsule())
                    .overlay(Capsule().stroke(.white.opacity(0.12)))
                    .padding(.horizontal, 24)
                    .padding(.bottom, 70)
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            }
        }
        .allowsHitTesting(false)
    }
}

// MARK: - Banners

/// Offline, refresh progress, and split-screen banners shown above each tab.
struct Banners: View {
    @ObservedObject private var session = Session.shared
    @ObservedObject private var connectivity = Connectivity.shared
    @ObservedObject private var multi = MultiView.shared
    @ObservedObject private var nav = AppNav.shared

    var body: some View {
        VStack(spacing: 8) {
            if !connectivity.isOnline {
                HStack(spacing: 12) {
                    Image(systemName: "wifi.slash").font(.app(.title3))
                    VStack(alignment: .leading, spacing: 2) {
                        Text(L("offline_title")).font(.app(.subheadline, .bold))
                        Text(L("offline_body")).font(.app(.caption)).foregroundStyle(.secondary)
                    }
                    Spacer()
                    if nav.tab != .library || !nav.libraryShowsDownloads {
                        Button(L("go_downloads")) { nav.goToDownloads() }
                            .font(.app(.caption, .bold))
                            .buttonStyle(FilledStyle())
                    }
                }
                .padding(12)
                .background(Color.orange.opacity(0.18), in: RoundedRectangle(cornerRadius: 12))
            }
            if let r = session.refresh {
                RefreshBanner(state: r, progress: session.progress)
            }
            if !multi.items.isEmpty {
                HStack(spacing: 10) {
                    Image(systemName: "square.grid.2x2.fill").foregroundStyle(Theme.accent)
                    Text(L("split_banner", multi.items.count)).font(.app(.subheadline, .semibold))
                    Spacer()
                    Button(L("clear")) { multi.clear() }.font(.app(.caption))
                    Button(L("watch")) { multi.open() }
                        .font(.app(.caption, .bold))
                        .buttonStyle(FilledStyle())
                }
                .padding(12)
                .background(Theme.cardHigh, in: RoundedRectangle(cornerRadius: 12))
            }
        }
        .padding(.horizontal, 16)
        .padding(.top, 4)
        .animation(.easeInOut(duration: 0.25), value: connectivity.isOnline)
        .animation(.easeInOut(duration: 0.25), value: multi.items.count)
    }
}

struct RefreshBanner: View {
    let state: RefreshState
    @ObservedObject var progress: ListProgress
    private var bytes: Int64 { progress.bytes[state.type] ?? 0 }

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            if state.done {
                Label(state.error.map { L("refresh_failed", $0) } ?? L("refresh_done"),
                      systemImage: state.error == nil ? "checkmark.circle.fill" : "exclamationmark.triangle.fill")
                    .font(.app(.subheadline))
                    .foregroundStyle(state.error == nil ? .green : .orange)
            } else {
                HStack {
                    Text(L("refresh_progress", L(state.type.nounKey), state.step, state.total))
                        .font(.app(.subheadline, .semibold))
                    Spacer()
                    if bytes > 0 {
                        Text(L("downloaded_mb", megabytes(bytes))).font(.app(.caption)).foregroundStyle(.secondary)
                    }
                }
                ProgressView(value: Double(state.step - 1) / Double(max(state.total, 1)))
                    .tint(Theme.accent)
            }
        }
        .padding(12)
        .background(Theme.cardHigh, in: RoundedRectangle(cornerRadius: 12))
    }
}

/// Settings gear for the navigation bar.
struct SettingsButton: View {
    var body: some View {
        Button {
            AppNav.shared.showSettings = true
        } label: {
            Image(systemName: "gearshape")
        }
        .accessibilityLabel(L("tab_settings"))
    }
}

/// The Shasha account, next to the gear. Filled in while signed in.
struct ProfileButton: View {
    @ObservedObject private var cloud = Cloud.shared

    var body: some View {
        Button {
            AppNav.shared.showProfile = true
        } label: {
            Image(systemName: cloud.email != nil && cloud.status != .ended ? "person.crop.circle.fill" : "person.crop.circle")
        }
        .accessibilityLabel(L("cloud_account"))
    }
}

/// The app's own icon.
struct AppLogo: View {
    let size: CGFloat

    var body: some View {
        Image("Logo")
            .resizable()
            .frame(width: size, height: size)
            .accessibilityHidden(true)
    }
}

/// Rows of a form: every icon is centred in the same width, so the texts line up whatever the icon's shape.
struct RowLabelStyle: LabelStyle {
    var tint = Theme.accent

    func makeBody(configuration: Configuration) -> some View {
        HStack(spacing: 12) {
            configuration.icon
                .foregroundStyle(tint)
                .frame(width: 26)
            configuration.title
        }
    }
}

extension View {
    /// Dark screen background used everywhere.
    func screenBackground() -> some View {
        background(Theme.background.ignoresSafeArea())
    }
}

/// A search box that lives in the page (the system search bar jumps around between tabs on iOS 26).
struct SearchField: View {
    let prompt: String
    @Binding var text: String
    var focus: FocusState<Bool>.Binding
    var onSubmit: () -> Void = {}

    var body: some View {
        HStack(spacing: 8) {
            Image(systemName: "magnifyingglass").foregroundStyle(.secondary)
            TextField(prompt, text: $text)
                .focused(focus)
                .submitLabel(.search)
                .onSubmit(onSubmit)
                .autocorrectionDisabled()
                .textInputAutocapitalization(.never)
            if !text.isEmpty {
                Button {
                    text = ""
                } label: {
                    Image(systemName: "xmark.circle.fill").foregroundStyle(.secondary)
                }
                .buttonStyle(.plain)
                .accessibilityLabel(L("clear_search"))
            }
        }
        .padding(.horizontal, 14)
        .frame(height: 44)
        .searchGlass()
    }
}

extension View {
    /// Search boxes: Liquid Glass on iOS 26, a plain card before it.
    @ViewBuilder func searchGlass() -> some View {
        if #available(iOS 26.0, *) {
            glassEffect(.regular.interactive(), in: Capsule())
        } else {
            background(Theme.card, in: Capsule())
        }
    }
}

/// Recent searches as tappable chips.
struct RecentSearchChips: View {
    let searches: [String]
    let onPick: (String) -> Void

    var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(searches, id: \.self) { s in
                    Button {
                        onPick(s)
                    } label: {
                        Label(s, systemImage: "clock.arrow.circlepath")
                            .font(.app(.subheadline))
                            .lineLimit(1)
                            .padding(.horizontal, 12)
                            .frame(height: 34)
                            .background(Theme.cardHigh, in: Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, 16)
        }
    }
}
