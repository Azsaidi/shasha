import SwiftUI

struct DetailView: View {
    let item: StreamItem

    var body: some View {
        switch item.type {
        case .series: SeriesDetailView(item: item)
        default: MovieDetailView(item: item)
        }
    }
}

/// The poster beside the title, shared by films and series, with the poster's colours behind both.
private struct DetailHeader: View {
    let title: String
    let image: String?
    let facts: [String]
    /// Which parts the player can skip: under the title and its facts.
    var skips: [SkipTimes.Part] = []
    @ObservedObject var trailer: TrailerState
    @Environment(\.horizontalSizeClass) private var width

    var body: some View {
        VStack(spacing: 0) {
            // Above the poster on iPhone, beside the title on iPad.
            if width != .regular, trailer.playing {
                TrailerVideo(state: trailer).padding(.horizontal, 16).padding(.top, 8)
            }
            HStack(alignment: .top, spacing: 16) {
                CachedImage(url: image, placeholder: "film")
                    .frame(width: 120, height: 180)
                    .background(Theme.card)
                    .clipShape(RoundedRectangle(cornerRadius: 12))
                    .shadow(radius: 12)
                VStack(alignment: .leading, spacing: 6) {
                    Text(title).font(.app(.title2, .bold)).lineLimit(3)
                    if !facts.isEmpty {
                        Text(facts.joined(separator: " · "))
                            .font(.app(.subheadline))
                            .foregroundStyle(.secondary)
                            .lineLimit(2)
                    }
                    SkipsBadge(parts: skips).padding(.top, 4)
                }
                .padding(.top, 8)
                Spacer(minLength: 0)
                if width == .regular { TrailerVideo(state: trailer).frame(width: 340) }
            }
            .padding(16)
        }
        .background {
            ZStack {
                CachedImage(url: image, placeholder: "film").blur(radius: 24).opacity(0.5)
                LinearGradient(colors: [.clear, Theme.background], startPoint: .top, endPoint: .bottom)
            }
            .clipped()
            // Up to the top of the screen, behind the Back button, and a little more for pulling down.
            .padding(.top, -240)
            .allowsHitTesting(false)
        }
    }
}

// MARK: - Film

struct MovieDetailView: View {
    let item: StreamItem
    @ObservedObject private var session = Session.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var info: VodInfo?
    @StateObject private var trailer = TrailerState()
    @State private var loading = true
    @ObservedObject private var tr = AutoTranslate.shared
    @State private var original = false
    @State private var people: [Person] = []
    @State private var skips: [SkipTimes.Part] = []

    /// In the app's language when it's written in the other one, unless "Show original" was tapped.
    private func shown(_ text: String) -> String { original ? text : tr.translation(text) ?? text }
    private func shownName(_ text: String) -> String { original ? text : tr.title(text) ?? text }
    private var translatedAny: Bool {
        tr.title(info?.name ?? item.name) != nil || tr.translation(info?.plot) != nil || tr.translation(info?.genre) != nil
    }

    private var entry: WatchEntry? { session.historyEntry(.movie, item.id) }
    private var ext: String? { info?.ext ?? item.ext }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                DetailHeader(title: shownName(info?.name ?? item.name), image: info?.cover ?? item.icon, facts: facts, skips: skips, trailer: trailer)

                VStack(alignment: .leading, spacing: 12) {
                    if let entry, entry.resumable {
                        Button {
                            Playback.movie(item.id, title: item.name, image: item.icon, ext: ext)
                        } label: {
                            Label(L("resume_from", formatTime(entry.position)), systemImage: "play.fill")
                                .pill(prominent: true)
                        }
                        ProgressBar(value: entry.progress)
                        Button {
                            Playback.movie(item.id, title: item.name, image: item.icon, ext: ext, fromStart: true)
                        } label: {
                            Label(L("start_over"), systemImage: "backward.end.fill").pill()
                        }
                    } else {
                        Button {
                            Playback.movie(item.id, title: item.name, image: item.icon, ext: ext, fromStart: true)
                        } label: {
                            Label(L("play"), systemImage: "play.fill").pill(prominent: true)
                        }
                    }

                    TrailerButton(state: trailer)
                    HStack(spacing: 10) {
                        DownloadButton(kind: .movie, streamId: item.id) {
                            DownloadActions.movie(item.id, title: item.name, image: info?.cover ?? item.icon, ext: ext)
                        }
                        Button {
                            Actions.toggleFavourite(item)
                        } label: {
                            Image(systemName: session.isFavourite(item) ? "star.fill" : "star")
                                .foregroundStyle(session.isFavourite(item) ? Color.yellow : Color.white)
                                .pill(square: true)
                        }
                        .accessibilityLabel(session.isFavourite(item) ? L("remove_favourite") : L("add_favourite"))
                        Menu {
                            Button { MultiView.shared.add(Playback.movieItem(item.id, item.name, item.icon, ext)) } label: {
                                Label(L("add_split"), systemImage: "rectangle.split.2x2")
                            }
                            WatchedButton(entry: entry ?? WatchEntry(kind: .movie, streamId: item.id, title: item.name, image: item.icon, ext: ext))
                            if entry?.resumable == true, let entry {
                                Button(role: .destructive) { session.removeFromHistory(entry) } label: {
                                    Label(L("remove_from_continue"), systemImage: "clock.arrow.circlepath")
                                }
                            }
                        } label: {
                            Image(systemName: "ellipsis").pill(square: true)
                        }
                        .menuStyle(.button)
                    }
                    .buttonStyle(PressableStyle())

                    if entry?.finished == true {
                        Label(L("watched"), systemImage: "checkmark.circle.fill")
                            .font(.app(.subheadline))
                            .foregroundStyle(.green)
                    }

                    if loading {
                        ProgressView().frame(maxWidth: .infinity)
                    }
                    if let plot = info?.plot {
                        Text(shown(plot)).font(.app(.body)).foregroundStyle(.white.opacity(0.9))
                    }
                    if translatedAny { TranslatedNote(original: $original) }
                }
                .padding(.horizontal, 16)
                .buttonStyle(PressableStyle())

                if !people.isEmpty {
                    CastRow(people: people, name: shownName)
                }
            }
            .padding(.bottom, 24)
        }
        .screenBackground()
        .trailer(trailer, link: info?.trailer)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar { TrailerTools(state: trailer) }
        .task {
            guard info == nil, let api = session.api else { return }
            info = try? await api.vodInfo(item.id)
            loading = false
            people = await People.film(tmdbId: info?.tmdbId, cast: info?.cast, director: info?.director, directorRole: L("director_role"))
            if let tmdb = info?.tmdbId { skips = await SkipTimes.lookUp(tmdbId: tmdb) }
        }
    }

    private var facts: [String] {
        var out: [String] = []
        if let y = yearLabel(item.year ?? firstYear(in: info?.releaseDate), title: info?.name ?? item.name) { out.append(y) }
        if let g = info?.genre { out.append(shown(g)) }
        if let d = info?.duration { out.append(d) }
        if let r = info?.rating ?? item.rating, let v = Double(r), v > 0 { out.append("★ \(String(format: "%.1f", v))") }
        return out
    }
}

/// Which parts the player can skip (recap, intro, end credits), known for this title.
struct SkipsBadge: View {
    let parts: [SkipTimes.Part]

    var body: some View {
        let kinds = Set(parts.map(\.kind))
        let order: [(SkipTimes.Kind, String)] = [(.recap, "skips_recap"), (.intro, "skips_intro"), (.credits, "skips_credits")]
        let names = order.filter { kinds.contains($0.0) }.map { L($0.1) }
        if !names.isEmpty {
            Label(names.joined(separator: " · "), systemImage: "forward.fill")
                .font(.app(.footnote, .medium))
                .foregroundStyle(.white.opacity(0.75))
                .padding(.horizontal, 10)
                .padding(.vertical, 5)
                .background(Color.white.opacity(0.08), in: RoundedRectangle(cornerRadius: 8, style: .continuous))
        }
    }
}

/// Download / progress / delete button for a film or episode.
struct DownloadButton: View {
    let kind: WatchKind
    let streamId: String
    let start: () -> Void
    @ObservedObject private var downloads = Downloads.shared

    var body: some View {
        let existing = downloads.find(kind, streamId)
        let status = existing.flatMap { downloads.status[$0.key] }
        Menu {
            DownloadMenuButton(kind: kind, streamId: streamId, start: start)
        } label: {
            HStack(spacing: 8) {
                switch status?.state {
                case .done:
                    Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
                    Text(L("downloaded"))
                case .running:
                    ProgressView(value: status?.fraction ?? 0).frame(width: 40).tint(Theme.accent)
                    Text([status?.fraction.map { "\(Int($0 * 100))%" } ?? L("downloading"),
                          status?.eta.map { formatDuration($0) }].compactMap { $0 }.joined(separator: " · "))
                        .monospacedDigit()
                case .queued, .paused:
                    Image(systemName: "clock")
                    Text(L("download_queued")).lineLimit(1)
                case .failed:
                    Image(systemName: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                    Text(L("download_failed")).lineLimit(1)
                case nil:
                    Image(systemName: "arrow.down.circle")
                    Text(L("download"))
                }
            }
            .pill()
        } primaryAction: {
            // Downloading, waiting or done: to the Downloads page (cancel and delete are in the long-press menu).
            if existing == nil { start() } else if status?.state == .failed, let existing {
                downloads.retry(existing)
            } else {
                AppNav.shared.goToDownloads()
            }
        }
        .menuStyle(.button)
        .buttonStyle(PressableStyle())
    }
}

// MARK: - Series

struct SeriesDetailView: View {
    let item: StreamItem
    @ObservedObject private var session = Session.shared
    @ObservedObject private var downloads = Downloads.shared
    @State private var info: SeriesInfo?
    @StateObject private var trailer = TrailerState()
    @State private var failed = false
    @State private var season: Int?
    @ObservedObject private var tr = AutoTranslate.shared
    @State private var original = false
    @State private var people: [Person] = []
    @State private var skips: [SkipTimes.Part] = []

    /// In the app's language when it's written in the other one, unless "Show original" was tapped.
    private func shown(_ text: String) -> String { original ? text : tr.translation(text) ?? text }
    private func shownName(_ text: String) -> String { original ? text : tr.title(text) ?? text }
    private var translatedAny: Bool {
        tr.title(info?.name ?? item.name) != nil || tr.translation(info?.plot) != nil || tr.translation(info?.genre) != nil
    }

    /// The episode the big button plays: its skippable parts are shown.
    private var actionEpisode: Episode? {
        guard let info, let action = seriesAction(info, latest: session.latestEpisode(item.id)) else { return nil }
        let list = info.seasons[action.season] ?? []
        return list.indices.contains(action.index) ? list[action.index] : nil
    }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                DetailHeader(title: shownName(info?.name ?? item.name), image: info?.cover ?? item.icon, facts: facts, skips: skips, trailer: trailer)

                VStack(alignment: .leading, spacing: 12) {
                    if let info {
                        content(info)
                    } else if failed {
                        EmptyState(icon: "exclamationmark.triangle", title: L("couldnt_load_series"),
                                   action: (L("try_again"), { Task { await load() } }))
                            .frame(height: 220)
                    } else {
                        VStack(spacing: 10) {
                            ProgressView()
                            Text(L("loading_episodes")).font(.app(.subheadline)).foregroundStyle(.secondary)
                        }
                        .frame(maxWidth: .infinity)
                        .padding(.top, 30)
                    }
                }
                .padding(.horizontal, 16)
            }
            .padding(.bottom, 24)
        }
        .screenBackground()
        .trailer(trailer, link: info?.trailer)
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            TrailerTools(state: trailer, more: true)
            ToolbarItem(placement: .navigationBarTrailing) {
                Button {
                    Actions.toggleFavourite(item)
                } label: {
                    Image(systemName: session.isFavourite(item) ? "star.fill" : "star")
                        .foregroundStyle(session.isFavourite(item) ? .yellow : .primary)
                }
                .accessibilityLabel(session.isFavourite(item) ? L("remove_favourite") : L("add_favourite"))
            }
        }
        .task {
            if info == nil { await load() }
        }
        .task {
            people = await People.series(name: item.name)
        }
        .task(id: actionEpisode.map { "\($0.season)-\($0.number)" }) {
            guard let ep = actionEpisode else { return }
            skips = await SkipTimes.lookUpEpisode(seriesName: item.name, season: ep.season, episode: ep.number)
        }
    }

    private func load() async {
        failed = false
        guard let api = session.api else { return }
        do {
            let result = try await api.seriesInfo(item.id)
            info = result
            if season == nil {
                // Open on the season of the last episode watched.
                let latest = session.latestEpisode(item.id)
                season = result.seasonNumbers.first { s in result.seasons[s]?.contains { $0.id == latest?.streamId } == true }
                    ?? result.seasonNumbers.first
            }
        } catch {
            failed = true
        }
    }

    private var facts: [String] {
        var out: [String] = []
        if let y = yearLabel(item.year ?? firstYear(in: info?.releaseDate), title: info?.name ?? item.name) { out.append(y) }
        if let n = info?.seasonNumbers.count, n > 0 { out.append(LP("seasons", n)) }
        if let g = info?.genre { out.append(shown(g)) }
        if let r = info?.rating ?? item.rating, let v = Double(r), v > 0 { out.append("★ \(String(format: "%.1f", v))") }
        return out
    }

    @ViewBuilder
    private func content(_ info: SeriesInfo) -> some View {
        let name = info.name ?? item.name
        let cover = info.cover ?? item.icon
        if let action = seriesAction(info, latest: session.latestEpisode(item.id)) {
            Button {
                Playback.episodes(seriesId: item.id, seriesName: name, cover: cover,
                                  episodes: info.seasons[action.season] ?? [], index: action.index, fromStart: action.fromStart)
            } label: {
                Label(action.label, systemImage: "play.fill").pill(prominent: true)
            }
            .buttonStyle(PressableStyle())
        }

        TrailerButton(state: trailer)

        if let plot = info.plot {
            Text(shown(plot)).font(.app(.body)).foregroundStyle(.white.opacity(0.9)).lineLimit(6)
        }
        if translatedAny { TranslatedNote(original: $original) }
        if !people.isEmpty {
            CastRow(people: people, name: shownName).padding(.horizontal, -16)
        }

        if info.seasonNumbers.isEmpty {
            Text(L("no_episodes")).foregroundStyle(.secondary).padding(.top, 20)
        } else {
            let current = season ?? info.seasonNumbers[0]
            let episodes = info.seasons[current] ?? []
            HStack {
                if info.seasonNumbers.count > 1 {
                    Menu {
                        Picker(L("season_n", current), selection: Binding(get: { current }, set: { season = $0 })) {
                            ForEach(info.seasonNumbers, id: \.self) { n in
                                Text(L("season_n", n)).tag(n)
                            }
                        }
                    } label: {
                        HStack(spacing: 6) {
                            Text(L("season_n", current)).font(.app(.headline))
                            Image(systemName: "chevron.down").font(.app(.caption, .bold))
                        }
                    }
                } else {
                    Text(L("season_n", current)).font(.app(.headline))
                }
                Spacer()
                Button {
                    DownloadActions.episodes(seriesId: item.id, seriesName: name, cover: cover, episodes)
                } label: {
                    Label(L("download_season", current), systemImage: "arrow.down.circle")
                        .fixedSize()
                        .pill(compact: true)
                        .fixedSize()
                }
                .buttonStyle(PressableStyle())
            }
            .padding(.top, 8)

            LazyVStack(spacing: 10) {
                ForEach(Array(episodes.enumerated()), id: \.element.id) { i, ep in
                    EpisodeRow(episode: ep, seriesName: name, cover: cover, original: original) {
                        DownloadActions.episodes(seriesId: item.id, seriesName: name, cover: cover, [ep])
                    }
                        .contentShape(Rectangle())
                        .onTapGesture {
                            Playback.episodes(seriesId: item.id, seriesName: name, cover: cover, episodes: episodes, index: i)
                        }
                        .contextMenu {
                            Button {
                                Playback.episodes(seriesId: item.id, seriesName: name, cover: cover, episodes: episodes, index: i)
                            } label: { Label(L("play"), systemImage: "play.fill") }
                            if session.historyEntry(.episode, ep.id)?.resumable == true {
                                Button {
                                    Playback.episodes(seriesId: item.id, seriesName: name, cover: cover, episodes: episodes, index: i, fromStart: true)
                                } label: { Label(L("start_over"), systemImage: "backward.end.fill") }
                            }
                            Button {
                                MultiView.shared.add(Playback.episodeItem(seriesId: item.id, seriesName: name, cover: cover, ep))
                            } label: { Label(L("add_split"), systemImage: "rectangle.split.2x2") }
                            DownloadMenuButton(kind: .episode, streamId: ep.id) {
                                DownloadActions.episodes(seriesId: item.id, seriesName: name, cover: cover, [ep])
                            }
                            WatchedButton(entry: session.historyEntry(.episode, ep.id) ?? WatchEntry(
                                kind: .episode, streamId: ep.id, title: name,
                                subtitle: [L("episode_code", ep.season, ep.number), tidyEpisodeTitle(ep.title, seriesName: name)]
                                    .compactMap { $0 }.joined(separator: " · "),
                                image: ep.image ?? cover, ext: ep.ext, seriesId: item.id, seriesName: name
                            ))
                        }
                }
            }
        }
    }
}

private struct EpisodeRow: View {
    let episode: Episode
    let seriesName: String
    let cover: String?
    var original = false
    let onDownload: () -> Void
    @ObservedObject private var tr = AutoTranslate.shared
    @ObservedObject private var session = Session.shared
    @ObservedObject private var downloads = Downloads.shared

    var body: some View {
        let entry = session.historyEntry(.episode, episode.id)
        let name = tidyEpisodeTitle(episode.title, seriesName: seriesName).map { original ? $0 : tr.title($0) ?? $0 }
        let dl = downloads.find(.episode, episode.id).flatMap { downloads.status[$0.key] }
        HStack(alignment: .top, spacing: 12) {
            ZStack(alignment: .bottom) {
                Theme.card
                CachedImage(url: episode.image ?? cover, placeholder: "play.rectangle")
                if let entry, entry.resumable { ProgressBar(value: entry.progress).padding(6) }
            }
            .frame(width: 130, height: 74)
            .clipShape(RoundedRectangle(cornerRadius: 8))
            .overlay {
                Image(systemName: "play.fill")
                    .font(.app(.caption))
                    .padding(8)
                    .background(.black.opacity(0.5), in: Circle())
            }

            VStack(alignment: .leading, spacing: 4) {
                Text(L("episode_n", episode.number) + (name.map { " · \($0)" } ?? ""))
                    .font(.app(.subheadline, .semibold))
                    .lineLimit(2)
                HStack(spacing: 6) {
                    if let d = episode.duration { Text(d) }
                    if entry?.finished == true {
                        Label(L("watched"), systemImage: "checkmark.circle.fill").foregroundStyle(.green)
                    } else if let entry, entry.resumable, entry.position > 10 {
                        Text(L("stopped_at", formatTime(entry.position)))
                    }
                }
                .font(.app(.caption))
                .foregroundStyle(.secondary)
                if let dl {
                    HStack(spacing: 4) {
                        Image(systemName: dl.state == .done ? "arrow.down.circle.fill" : (dl.state == .failed ? "exclamationmark.triangle" : "arrow.down.circle"))
                        Text(dl.state == .running ? (dl.fraction.map { L("downloading_pct", Int($0 * 100)) } ?? L("downloading"))
                             : (dl.state == .done ? L("downloaded") : (dl.state == .failed ? L("download_failed") : L("download_queued"))))
                    }
                    .font(.app(.caption2))
                    .foregroundStyle(dl.state == .done ? .green : (dl.state == .failed ? .orange : Theme.accent))
                }
                if let plot = episode.plot {
                    Text(original ? plot : tr.translation(plot) ?? plot).font(.app(.caption)).foregroundStyle(.secondary).lineLimit(2)
                }
            }
            Spacer(minLength: 0)
            EpisodeDownloadIcon(kind: .episode, streamId: episode.id, start: onDownload)
        }
        .padding(8)
        .background(Theme.card.opacity(0.6), in: RoundedRectangle(cornerRadius: 12))
    }
}

/// Small download button for an episode: tap to download; once added, tap for cancel / delete / retry.
struct EpisodeDownloadIcon: View {
    let kind: WatchKind
    let streamId: String
    let start: () -> Void
    @ObservedObject private var downloads = Downloads.shared

    var body: some View {
        let existing = downloads.find(kind, streamId)
        let status = existing.flatMap { downloads.status[$0.key] }
        Group {
            if existing == nil {
                Button(action: start) { icon(nil) }
            } else {
                Menu {
                    DownloadMenuButton(kind: kind, streamId: streamId, start: start)
                } label: {
                    icon(status)
                }
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(existing == nil ? L("download") : downloadStatusText(status, item: existing!))
    }

    @ViewBuilder
    private func icon(_ status: DownloadStatus?) -> some View {
        ZStack {
            switch status?.state {
            case .done:
                Image(systemName: "checkmark.circle.fill").foregroundStyle(.green)
            case .failed:
                Image(systemName: "exclamationmark.circle").foregroundStyle(.orange)
            case .running, .queued, .paused:
                Circle().stroke(.white.opacity(0.25), lineWidth: 3)
                Circle()
                    .trim(from: 0, to: status?.fraction ?? 0.02)
                    .stroke(Theme.accent, style: StrokeStyle(lineWidth: 3, lineCap: .round))
                    .rotationEffect(.degrees(-90))
                Image(systemName: "stop.fill").font(.system(size: 8)).foregroundStyle(Theme.accent)
            case nil:
                Image(systemName: "arrow.down.circle").foregroundStyle(.white)
            }
        }
        .font(.system(size: 22))
        .frame(width: 26, height: 26)
        .frame(width: 44, height: 44)
        .contentShape(Rectangle())
    }
}
