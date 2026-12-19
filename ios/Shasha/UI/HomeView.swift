import SwiftUI

/// Pages the Home tab can open besides films and series.
enum HomeRoute: Hashable {
    case search
}

struct HomeView: View {
    @ObservedObject private var session = Session.shared
    @ObservedObject private var layout = HomeLayout.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var newMovies: [StreamItem] = []
    @State private var newSeries: [StreamItem] = []

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 22) {
                Banners()

                NavigationLink(value: HomeRoute.search) {
                    HStack(spacing: 10) {
                        Image(systemName: "magnifyingglass")
                        Text(L("search_everything"))
                        Spacer()
                    }
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 14)
                    .padding(.vertical, 12)
                    .background(Theme.card, in: RoundedRectangle(cornerRadius: 12))
                }
                .padding(.horizontal, 16)

                ExpiryBanner()

                // In the order chosen in Settings (favourites after Continue watching by default).
                // Downloads come right after Continue watching (or first, with that row hidden).
                let rows = layout.rows.filter { !layout.hidden.contains($0) }
                if !rows.contains(.continueWatching) { downloadsShelf }
                ForEach(rows) { row in
                    rowView(row)
                    if row == .continueWatching { downloadsShelf }
                }
            }
            .padding(.vertical, 8)
        }
        .screenBackground()
        .navigationTitle(L("tab_home"))
        .toolbar {
            ToolbarItem(placement: .navigationBarLeading) {
                Button {
                    session.refreshAll()
                } label: {
                    Image(systemName: "arrow.clockwise")
                }
                .disabled(session.refresh != nil && session.refresh?.done == false)
                .accessibilityLabel(L("refresh_content"))
            }
            ToolbarItemGroup(placement: .navigationBarTrailing) {
                SettingsButton()
                ProfileButton()
            }
        }
        .navigationDestination(for: StreamItem.self) { item in
            DetailView(item: item)
        }
        .navigationDestination(for: HomeRoute.self) { route in
            switch route {
            case .search: SearchView()
            }
        }
        .task(id: session.cacheVersion) { await loadNew() }
        .task(id: session.hideAdult) { await loadNew() }
        .refreshable { session.refreshAll() }
    }

    @ViewBuilder
    private func rowView(_ row: HomeRow) -> some View {
        switch row {
        case .continueWatching:
            let resume = session.continueWatching.filter { !session.isHidden($0) }
            if !resume.isEmpty {
                shelf(L("continue_watching")) {
                    ForEach(resume) { entry in
                        Button { Actions.play(entry) } label: {
                            WideCard(title: entry.title, subtitle: entry.displaySubtitle.map(localizedEpisodeCodes), timeLeft: entry.timeLeft, image: entry.image,
                                     progress: entry.progress, badge: entry.upNext ? L("up_next") : nil)
                                .frame(width: 220)
                        }
                        .buttonStyle(.plain)
                        .contextMenu { HistoryMenu(entry: entry, onOpen: { AppNav.shared.homePath.append(session.item(of: entry)) }) }
                    }
                }
            }
        case .recentChannels:
            let recent = session.recentChannels.filter { !session.isHidden($0) }
            if !recent.isEmpty {
                shelf(L("recent_channels")) {
                    ForEach(Array(recent.enumerated()), id: \.element.id) { i, entry in
                        Button { Playback.recentChannels(recent, index: i) } label: {
                            ChannelCard(title: entry.title, image: entry.image,
                                        favourite: session.favouriteUids.contains("\(ContentType.live.rawValue):\(entry.streamId)"))
                                .frame(width: 130)
                        }
                        .buttonStyle(.plain)
                        .contextMenu { HistoryMenu(entry: entry) }
                    }
                }
            }
        case .favouriteChannels:
            let channels = session.favourites.filter { $0.type == .live && !session.isHidden($0) }.sortedFavourites(layout.favouriteSort)
            if !channels.isEmpty {
                shelf(L("favourite_channels")) {
                    ForEach(channels) { item in
                        Button { Actions.open(item, list: channels) } label: {
                            ChannelCard(title: item.name, image: item.icon).frame(width: 130)
                        }
                        .buttonStyle(.plain)
                        .contextMenu { StreamItemMenu(item: item, list: channels, onHome: true) }
                    }
                }
            }
        case .favouriteVod:
            let vod = session.favourites.filter { $0.type != .live && !session.isHidden($0) }.sortedFavourites(layout.favouriteSort)
            if !vod.isEmpty {
                shelf(L("favourite_vod")) {
                    ForEach(vod) { item in posterLink(item) }
                }
            }
        case .newMovies:
            let items = shown(newMovies)
            if !items.isEmpty {
                shelf(L("new_movies"), seeAll: { AppNav.shared.tab = .movies }) {
                    ForEach(items) { item in posterLink(item) }
                }
            }
        case .newSeries:
            let items = shown(newSeries)
            if !items.isEmpty {
                shelf(L("new_series"), seeAll: { AppNav.shared.tab = .series }) {
                    ForEach(items) { item in posterLink(item) }
                }
            }
        }
    }

    /// What's downloaded or downloading, newest first; only when there is something.
    @ViewBuilder
    private var downloadsShelf: some View {
        let list = downloads.items.sorted { $0.addedAt > $1.addedAt }
        if !list.isEmpty {
            shelf(L("tab_downloads"), seeAll: { AppNav.shared.goToDownloads() }) {
                ForEach(list) { item in
                    let status = downloads.status[item.key]
                    Button {
                        if status?.state == .done { Playback.downloads(item) } else { AppNav.shared.goToDownloads() }
                    } label: {
                        PosterCard(title: item.kind == .episode ? (item.seriesName ?? item.title) : item.title,
                                   image: item.image,
                                   subtitle: downloadCardLine(item, status),
                                   progress: status?.state == .done ? nil : (status?.fraction ?? 0.01),
                                   downloaded: status?.state == .done)
                            .frame(width: 118)
                    }
                    .buttonStyle(.plain)
                    .contextMenu {
                        if status?.state == .done {
                            Button { Playback.downloads(item) } label: { Label(L("play"), systemImage: "play.fill") }
                        }
                        Button { AppNav.shared.goToDownloads() } label: { Label(L("tab_downloads"), systemImage: "arrow.down.circle") }
                    }
                }
            }
        }
    }

    /// The episode ("S1 E2"), or how the download is getting on.
    private func downloadCardLine(_ item: DownloadItem, _ status: DownloadStatus?) -> String? {
        let episode = item.kind == .episode && item.season > 0 ? localizedEpisodeCodes("S\(item.season) E\(item.episode)") : nil
        guard let status, status.state != .done else { return episode }
        let state: String
        switch status.state {
        case .running: state = status.fraction.map { "\(Int($0 * 100))%" } ?? L("downloading")
        case .failed: state = L("download_failed")
        default: state = L("download_queued")
        }
        return [episode, state].compactMap { $0 }.joined(separator: " · ")
    }

    private func posterLink(_ item: StreamItem) -> some View {
        NavigationLink(value: item) {
            PosterCard(title: item.name, image: item.icon, subtitle: yearLabel(item.year, title: item.name),
                       progress: progress(item), favourite: session.isFavourite(item),
                       downloaded: item.type == .movie && Downloads.shared.isDownloaded(.movie, item.id))
                .frame(width: 118)
        }
        .buttonStyle(.plain)
        .contextMenu { StreamItemMenu(item: item, onHome: true) }
    }

    private func shown(_ items: [StreamItem]) -> [StreamItem] {
        Array(items.filter { !session.isHidden($0) }.prefix(20))
    }

    private func progress(_ item: StreamItem) -> Double? {
        guard item.type == .movie, let e = session.historyEntry(.movie, item.id), e.resumable else { return nil }
        return e.progress
    }

    private func shelf<Content: View>(_ title: String, seeAll: (() -> Void)? = nil,
                                      @ViewBuilder content: () -> Content) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            SectionHeader(title: title, action: seeAll)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    content()
                }
                .padding(.horizontal, 16)
            }
        }
    }

    private func loadNew() async {
        async let movies = try? session.load(.movie)
        async let series = try? session.load(.series)
        let m = await movies, s = await series
        newMovies = await recent(m)
        newSeries = await recent(s)
    }

    private func recent(_ lib: Library?) async -> [StreamItem] {
        guard let lib else { return [] }
        let hide = session.hideAdult
        // Enough to fill the row without the hidden ones.
        let count = 20 + session.hidden.count
        return await Task.detached(priority: .utility) {
            let visible = Session.filterAdult(lib, hide: hide).items
            return Array(visible.filter { $0.added != nil }.sorted { ($0.added ?? 0) > ($1.added ?? 0) }.prefix(count))
        }.value
    }
}

/// Warns when the subscription is about to end or has ended.
struct ExpiryBanner: View {
    @ObservedObject private var session = Session.shared

    var body: some View {
        if let days = session.daysLeft, days <= 7, let date = session.expiryDate {
            let text = date.formatted(.dateTime.day().month(.wide).year().locale(L10n.shared.locale))
            HStack(alignment: .top, spacing: 12) {
                Image(systemName: days < 0 ? "exclamationmark.octagon.fill" : "clock.badge.exclamationmark")
                    .font(.app(.title3))
                    .foregroundStyle(days < 0 ? .red : .orange)
                Text(days < 0 ? L("expired", text) : (days < 1 ? L("expires_today", text) : LP("expires_in", days, text)))
                    .font(.app(.subheadline))
                Spacer(minLength: 0)
            }
            .padding(14)
            .background((days < 0 ? Color.red : Color.orange).opacity(0.15), in: RoundedRectangle(cornerRadius: 12))
            .padding(.horizontal, 16)
        }
    }
}
