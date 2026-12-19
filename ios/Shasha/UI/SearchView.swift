import SwiftUI

/// Searches channels, films and series at once.
struct SearchView: View {
    @ObservedObject private var session = Session.shared
    @State private var query = ""
    @State private var results: [ContentType: [StreamItem]] = [:]
    @State private var searching = false
    /// Films and series of the actor or director the search names (looked up on Wikidata).
    @State private var person: PersonWorks?
    @State private var lookingForPerson = false
    @FocusState private var fieldFocused: Bool

    var body: some View {
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 20) {
                SearchField(prompt: L("home_search_hint"), text: $query, focus: $fieldFocused) {
                    session.rememberSearch(query)
                }
                .padding(.horizontal, 16)
                if query.trimmingCharacters(in: .whitespaces).count < 2 {
                    recentSearches
                } else if (searching || lookingForPerson) && results.values.allSatisfy({ $0.isEmpty }) && person == nil {
                    HStack(spacing: 10) {
                        ProgressView()
                        Text(lookingForPerson && !searching ? L("looking_for_people", query.trimmingCharacters(in: .whitespaces)) : L("searching"))
                            .foregroundStyle(.secondary)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(.top, 40)
                    .padding(.horizontal, 16)
                } else if results.values.allSatisfy({ $0.isEmpty }) && person == nil {
                    EmptyState(icon: "magnifyingglass", title: L("nothing_found", query))
                } else {
                    personSection
                    if lookingForPerson && person == nil {
                        HStack(spacing: 10) {
                            ProgressView()
                            Text(L("looking_for_people", query.trimmingCharacters(in: .whitespaces)))
                                .font(.app(.subheadline))
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                        }
                        .padding(.horizontal, 16)
                    }
                    resultSections
                }
            }
            .padding(.vertical, 12)
        }
        .scrollDismissesKeyboard(.immediately)
        .screenBackground()
        .navigationTitle(L("search"))
        .navigationBarTitleDisplayMode(.inline)
        .onAppear {
            if query.isEmpty {
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 350_000_000)
                    fieldFocused = true
                }
            }
        }
        .task(id: query) { await search() }
        .task(id: query) { await searchPeople() }
    }

    @ViewBuilder
    private var personSection: some View {
        if let person, !person.items.isEmpty {
            Text(L("with_person", person.name)).font(.app(.title3, .bold)).padding(.horizontal, 16)
            ScrollView(.horizontal, showsIndicators: false) {
                LazyHStack(alignment: .top, spacing: 12) {
                    ForEach(person.items, id: \.uid) { item in
                        NavigationLink(value: item) {
                            PosterCard(title: item.name, image: item.icon, subtitle: yearLabel(item.year, title: item.name),
                                       favourite: session.isFavourite(item))
                                .frame(width: 112)
                        }
                        .buttonStyle(.plain)
                        .simultaneousGesture(TapGesture().onEnded { session.rememberSearch(query) })
                        .contextMenu { StreamItemMenu(item: item) }
                    }
                }
                .padding(.horizontal, 16)
            }
        }
    }

    /// An actor's or director's name: their films and series in the library, from Wikidata.
    private func searchPeople() async {
        person = nil
        lookingForPerson = false
        let q = query.trimmingCharacters(in: .whitespaces)
        guard PeopleSearch.looksUp(q) else { return }
        // Wait for typing to pause (a little longer than the title search: this goes online).
        try? await Task.sleep(nanoseconds: 600_000_000)
        guard !Task.isCancelled else { return }
        lookingForPerson = true
        let hide = session.hideAdult
        let movies = (try? await session.load(.movie)).map { Session.filterAdult($0, hide: hide).items } ?? []
        let series = (try? await session.load(.series)).map { Session.filterAdult($0, hide: hide).items } ?? []
        guard !Task.isCancelled else { return }
        let found = await PeopleSearch.shared.find(q, movies: movies, series: series)
        guard !Task.isCancelled else { return }
        person = found
        lookingForPerson = false
    }

    @ViewBuilder
    private var recentSearches: some View {
        if !session.searches.isEmpty {
            HStack {
                Text(L("recent_searches")).font(.app(.headline))
                Spacer()
                Button(L("clear")) { session.clearSearches() }.font(.app(.subheadline))
            }
            .padding(.horizontal, 16)
            ForEach(session.searches, id: \.self) { s in
                HStack {
                    Button {
                        query = s
                    } label: {
                        Label(s, systemImage: "clock.arrow.circlepath")
                            .foregroundStyle(.primary)
                            .frame(maxWidth: .infinity, alignment: .leading)
                    }
                    Button {
                        session.removeSearch(s)
                    } label: {
                        Image(systemName: "xmark").foregroundStyle(.secondary)
                    }
                    .accessibilityLabel(L("remove_search"))
                }
                .buttonStyle(.plain)
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
            }
        }
    }

    @ViewBuilder
    private var resultSections: some View {
        if let live = results[.live], !live.isEmpty {
            Text(L("tab_live")).font(.app(.title3, .bold)).padding(.horizontal, 16)
            ForEach(Array(live.enumerated()), id: \.element.id) { i, item in
                ChannelRow(item: item, favourite: session.isFavourite(item)) {
                    session.rememberSearch(query)
                    Playback.channels(live, index: i)
                }
                .contextMenu { StreamItemMenu(item: item, list: live) }
                .padding(.horizontal, 16)
            }
        }
        ForEach([ContentType.movie, .series], id: \.self) { type in
            if let items = results[type], !items.isEmpty {
                Text(L(type.titleKey)).font(.app(.title3, .bold)).padding(.horizontal, 16).padding(.top, 8)
                ScrollView(.horizontal, showsIndicators: false) {
                    LazyHStack(alignment: .top, spacing: 12) {
                        ForEach(items) { item in
                            NavigationLink(value: item) {
                                PosterCard(title: item.name, image: item.icon, subtitle: yearLabel(item.year, title: item.name),
                                           favourite: session.isFavourite(item))
                                    .frame(width: 112)
                            }
                            .buttonStyle(.plain)
                            .simultaneousGesture(TapGesture().onEnded { session.rememberSearch(query) })
                            .contextMenu { StreamItemMenu(item: item) }
                        }
                    }
                    .padding(.horizontal, 16)
                }
            }
        }
    }

    private func search() async {
        let q = query.trimmingCharacters(in: .whitespaces)
        guard q.count >= 2 else {
            results = [:]
            return
        }
        // Wait for typing to pause.
        try? await Task.sleep(nanoseconds: 300_000_000)
        guard !Task.isCancelled else { return }
        searching = true
        results = [:]
        var found: [ContentType: [StreamItem]] = [:]
        for type in [ContentType.live, .movie, .series] {
            guard let lib = try? await session.load(type), !Task.isCancelled else { continue }
            let hide = session.hideAdult
            let matches = await Task.detached(priority: .userInitiated) {
                Array(Session.filterAdult(lib, hide: hide).items.searched(q) { $0.name }.prefix(60))
            }.value
            guard !Task.isCancelled else { return }
            found[type] = matches
            results = found
        }
        searching = false
    }
}
