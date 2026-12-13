import SwiftUI

struct SettingsView: View {
    @ObservedObject private var session = Session.shared
    @ObservedObject private var l10n = L10n.shared
    @ObservedObject private var cloud = Cloud.shared
    @Environment(\.dismiss) private var dismiss

    @State private var editing = false
    @State private var showPassword = false
    @State private var liveFormat = Store.shared.liveFormat
    @State private var player = PlayerChoice.current
    @State private var autoPip = Store.shared.autoPip
    @State private var autoTrailers = Store.shared.autoTrailers
    @State private var downloadWhileWatching = Store.shared.downloadWhileWatching
    @State private var autoRefresh = Store.shared.autoRefreshDays
    @State private var confirmHistory = false
    @State private var confirmSearches = false
    @State private var confirmRemove = false

    var body: some View {
        NavigationStack {
            Form {
                // The same sections, in the same order, as the Android and Windows apps.
                CloudSettingsSection()

                if let acc = session.account {
                    Section(L("settings_playlists")) {
                        row(L("playlist_name"), acc.name)
                        row(L("server"), acc.server, ltr: true)
                        row(L("username"), acc.username, ltr: true)
                        HStack {
                            Text(L("password"))
                            Spacer()
                            Text(showPassword ? acc.password : String(repeating: "•", count: min(acc.password.count, 10)))
                                .foregroundStyle(.secondary)
                                .textSelection(.enabled)
                                .environment(\.layoutDirection, .leftToRight)
                            Button {
                                showPassword.toggle()
                            } label: {
                                Image(systemName: showPassword ? "eye.slash" : "eye")
                            }
                            .buttonStyle(.borderless)
                            .accessibilityLabel(showPassword ? L("hide_password") : L("show_password"))
                        }
                        if let auth = session.auth {
                            row(L("status"), auth.status ?? "—")
                            row(L("expires"), session.expiryDate.map {
                                $0.formatted(.dateTime.day().month(.wide).year().locale(l10n.locale))
                            } ?? L("never"))
                            row(L("connections"), L("connections_in_use", auth.activeConnections ?? "0", auth.maxConnections ?? "?"))
                        } else {
                            row(L("status"), L("checking"))
                        }
                        Button {
                            editing = true
                        } label: {
                            Label(L("edit_playlist"), systemImage: "pencil")
                        }
                        Button {
                            dismiss()
                            session.close()
                        } label: {
                            Label(L("switch_account"), systemImage: "arrow.left.arrow.right")
                        }
                        Button(role: .destructive) { confirmRemove = true } label: {
                            Label(L("remove_account"), systemImage: "trash").labelStyle(RowLabelStyle(tint: .red))
                        }
                    }
                }

                Section {
                    NavigationLink {
                        HomeRowsView()
                    } label: {
                        Label(L("arrange_home_rows"), systemImage: "rectangle.grid.1x2")
                    }
                    if !session.hidden.isEmpty {
                        NavigationLink {
                            HiddenTitlesView()
                        } label: {
                            Label(L("hidden_titles"), systemImage: "eye.slash").badge(session.hidden.count)
                        }
                    }
                } header: {
                    Text(L("settings_home"))
                } footer: {
                    Text(L("hide_hint"))
                }

                Section {
                    Toggle(isOn: Binding(get: { session.hideAdult }, set: { session.setHideAdult($0) })) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("hide_adult"))
                            Text(L("hide_adult_desc")).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    Picker(L("auto_refresh"), selection: $autoRefresh) {
                        Text(L("refresh_off")).tag(0)
                        Text(L("refresh_3_days")).tag(3)
                        Text(L("refresh_week")).tag(7)
                    }
                    .onChange(of: autoRefresh) { Store.shared.autoRefreshDays = $0 }
                    Button {
                        session.refreshAll()
                        dismiss()
                    } label: {
                        Label(L("refresh_all"), systemImage: "arrow.clockwise")
                    }
                } header: {
                    Text(L("settings_library"))
                } footer: {
                    Text(L("auto_refresh_desc"))
                }

                Section {
                    Picker(L("player"), selection: $player) {
                        ForEach(PlayerChoice.allCases, id: \.self) { choice in
                            Text(L(choice.labelKey)).tag(choice)
                        }
                    }
                    .onChange(of: player) { Store.shared.player = $0.rawValue }
                } header: {
                    Text(L("settings_playback"))
                } footer: {
                    Text(L("player_hint"))
                }

                Section {
                    Picker(L("live_format"), selection: $liveFormat) {
                        Text(L("format_auto")).tag("auto")
                        Text("HLS (m3u8)").tag("m3u8")
                        Text("MPEG-TS").tag("ts")
                    }
                    .onChange(of: liveFormat) { Store.shared.liveFormat = $0 }
                    Toggle(isOn: $autoPip) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("auto_pip"))
                            Text(L("auto_pip_desc")).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .onChange(of: autoPip) { Store.shared.autoPip = $0 }
                    Toggle(isOn: $autoTrailers) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("auto_trailers"))
                            Text(L("auto_trailers_desc")).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .onChange(of: autoTrailers) { Store.shared.autoTrailers = $0 }
                } footer: {
                    Text(L("live_format_hint"))
                }

                Section(L("tab_downloads")) {
                    Toggle(isOn: $downloadWhileWatching) {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(L("download_while_watching"))
                            Text(L("download_while_watching_desc")).font(.caption).foregroundStyle(.secondary)
                        }
                    }
                    .onChange(of: downloadWhileWatching) {
                        Store.shared.downloadWhileWatching = $0
                        Downloads.shared.kick()
                    }
                }

                Section(L("history_section")) {
                    Button(role: .destructive) { confirmHistory = true } label: {
                        Label(L("clear_watch_history"), systemImage: "clock.arrow.circlepath").labelStyle(RowLabelStyle(tint: .red))
                    }
                    Button(role: .destructive) { confirmSearches = true } label: {
                        Label(L("clear_search_history"), systemImage: "magnifyingglass").labelStyle(RowLabelStyle(tint: .red))
                    }
                }

                Section(L("language")) {
                    Picker(L("language"), selection: Binding(get: { l10n.language }, set: { l10n.set($0) })) {
                        Text(L("lang_system")).tag(L10n.system)
                        Text(L("lang_en")).tag(L10n.english)
                        Text(L("lang_ar")).tag(L10n.arabic)
                    }
                }

                Section(L("settings_about")) {
                    row(L("app_name"), Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "", ltr: true)
                }
            }
            .labelStyle(RowLabelStyle())
            .scrollContentBackground(.hidden)
            .screenBackground()
            // Changed on another device while this is open.
            .onChange(of: cloud.lastSync) { _ in
                autoPip = Store.shared.autoPip
                autoTrailers = Store.shared.autoTrailers
                downloadWhileWatching = Store.shared.downloadWhileWatching
                autoRefresh = Store.shared.autoRefreshDays
            }
            .navigationTitle(L("tab_settings"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) { Button(L("done")) { dismiss() } }
            }
            .sheet(isPresented: $editing) {
                if let acc = session.account {
                    NavigationStack {
                        LoginView(existing: acc) { _ in editing = false }
                    }
                }
            }
            .confirmationDialog(L("clear_watch_history"), isPresented: $confirmHistory, titleVisibility: .visible) {
                Button(L("clear"), role: .destructive) {
                    session.clearHistory()
                    Toast.shared.show(L("history_cleared"))
                }
            } message: {
                Text(L("clear_watch_history_body"))
            }
            .confirmationDialog(L("clear_search_history"), isPresented: $confirmSearches, titleVisibility: .visible) {
                Button(L("clear"), role: .destructive) {
                    session.clearSearches()
                    Toast.shared.show(L("searches_cleared"))
                }
            } message: {
                Text(L("clear_search_history_body"))
            }
            .confirmationDialog(L("remove_account_title", session.account?.name ?? ""), isPresented: $confirmRemove,
                                titleVisibility: .visible) {
                Button(L("remove"), role: .destructive) {
                    if let acc = session.account {
                        dismiss()
                        session.close()
                        Store.shared.remove(acc)
                    }
                }
            } message: {
                Text(removeAccountBody())
            }
        }
    }

    private func row(_ label: String, _ value: String, ltr: Bool = false) -> some View {
        HStack {
            Text(label)
            Spacer()
            Text(value)
                .foregroundStyle(.secondary)
                .lineLimit(1)
                .truncationMode(.middle)
                .textSelection(.enabled)
                .environment(\.layoutDirection, ltr ? .leftToRight : l10n.layoutDirection)
        }
    }
}

/// Which rows Home shows, and their order.
struct HomeRowsView: View {
    @ObservedObject private var layout = HomeLayout.shared

    var body: some View {
        List {
            Section {
                ForEach(layout.rows) { row in
                    rowButton(row, shown: !layout.hidden.contains(row))
                }
                .onMove { layout.move(from: $0, to: $1) }
            } footer: {
                Text(L("home_rows_hint"))
            }
            Section {
                Button(L("reset_order")) { layout.reset() }.buttonStyle(.borderless)
            }
        }
        .environment(\.editMode, .constant(.active))
        .scrollContentBackground(.hidden)
        .screenBackground()
        .navigationTitle(L("home_rows"))
        .navigationBarTitleDisplayMode(.inline)
    }

    private func rowButton(_ row: HomeRow, shown: Bool) -> some View {
        Button { layout.show(row, !shown) } label: {
            HStack(spacing: 12) {
                Image(systemName: shown ? "checkmark.circle.fill" : "circle")
                    .font(.title3)
                    .foregroundStyle(shown ? Theme.accent : Color.secondary)
                Text(L(row.titleKey)).foregroundStyle(shown ? Color.primary : Color.secondary)
                Spacer(minLength: 0)
            }
            .contentShape(Rectangle())
        }
        // (A normal row button does nothing while the list is being arranged.)
        .buttonStyle(.borderless)
        .accessibilityAddTraits(shown ? [.isSelected] : [])
    }
}

/// Titles kept off Home, each with a button that brings it back.
struct HiddenTitlesView: View {
    @ObservedObject private var session = Session.shared
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        List(session.hidden, id: \.uid) { item in
            HStack {
                Text(item.name).lineLimit(2)
                Spacer()
                Button(L("show_on_home")) {
                    withAnimation { session.setHidden(item, false) }
                    if session.hidden.isEmpty { dismiss() }
                }
                .buttonStyle(.borderless)
            }
        }
        .scrollContentBackground(.hidden)
        .screenBackground()
        .navigationTitle(L("hidden_titles"))
        .navigationBarTitleDisplayMode(.inline)
    }
}
