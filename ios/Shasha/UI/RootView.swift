import SwiftUI

struct RootView: View {
    @ObservedObject private var session = Session.shared
    @ObservedObject private var presenter = PlayerPresenter.shared
    @ObservedObject private var nav = AppNav.shared
    @ObservedObject private var opening = Opening.shared
    @Environment(\.scenePhase) private var scenePhase

    var body: some View {
        ZStack {
            if session.account == nil {
                AccountsFlow()
            } else {
                MainTabs()
                    .fullScreenCover(isPresented: Binding(
                        get: { presenter.multiView },
                        set: { if !$0 { presenter.closeMultiView() } }
                    )) {
                        MultiViewScreen().appLanguage()
                    }
            }
            if opening.busy {
                // Looking up the series before the player opens: show it's working, block more taps.
                ZStack {
                    Color.black.opacity(0.45).ignoresSafeArea()
                    ProgressView()
                        .progressViewStyle(.circular)
                        .tint(.white)
                        .scaleEffect(1.5)
                }
                .transition(.opacity)
            }
            ToastOverlay()
            if #available(iOS 18.0, *) { TranslatorHost() }
        }
        .fullScreenCover(item: Binding(
            get: { presenter.player },
            set: { if $0 == nil { presenter.dismissPlayer() } }
        )) { model in
            PlayerScreen(model: model).appLanguage()
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                Downloads.shared.kick()
                Cloud.shared.appShown()
            }
            if phase == .background { Cloud.shared.appHidden() }
        }
        .onAppear { if scenePhase == .active { Cloud.shared.appShown() } }
    }
}

struct MainTabs: View {
    @ObservedObject private var nav = AppNav.shared

    var body: some View {
        TabView(selection: $nav.tab) {
            NavigationStack(path: $nav.homePath) { HomeView() }
                .tabItem { Label(L("tab_home"), systemImage: "house.fill") }
                .tag(AppNav.Tab.home)
            NavigationStack { BrowserView(type: .live) }
                .tabItem { Label(L("tab_live"), systemImage: "tv") }
                .tag(AppNav.Tab.live)
            NavigationStack { BrowserView(type: .movie) }
                .tabItem { Label(L("tab_movies"), systemImage: "film") }
                .tag(AppNav.Tab.movies)
            NavigationStack { BrowserView(type: .series) }
                .tabItem { Label(L("tab_series"), systemImage: "rectangle.stack") }
                .tag(AppNav.Tab.series)
            NavigationStack { LibraryView() }
                .tabItem { Label(L("library"), systemImage: "star.square.on.square") }
                .tag(AppNav.Tab.library)
        }
        .sheet(isPresented: $nav.showSettings) {
            SettingsView().appLanguage()
        }
        .sheet(isPresented: $nav.showProfile) {
            ProfileView().appLanguage()
        }
    }
}

// MARK: - Accounts

struct AccountsFlow: View {
    @State private var accounts = Store.shared.accounts
    @ObservedObject private var cloud = Cloud.shared

    var body: some View {
        NavigationStack {
            if accounts.isEmpty {
                LoginView(existing: nil) { _ in accounts = Store.shared.accounts }
            } else {
                AccountsView(accounts: $accounts)
            }
        }
        // The Shasha account brought or took away playlists.
        .onChange(of: cloud.playlistsVersion) { _ in accounts = Store.shared.accounts }
    }
}

struct AccountsView: View {
    @Binding var accounts: [Account]
    @State private var adding = false
    @State private var editing: Account?
    @State private var removing: Account?

    var body: some View {
        List {
            Section {
                ForEach(accounts) { acc in
                    Button {
                        Session.shared.open(acc)
                    } label: {
                        HStack(spacing: 14) {
                            Image(systemName: "play.square.stack")
                                .font(.app(.title2))
                                .frame(width: 34)
                                .foregroundStyle(Theme.accent)
                            VStack(alignment: .leading, spacing: 2) {
                                Text(acc.name).font(.app(.headline)).foregroundStyle(.primary)
                                Text("\(acc.username) · \(URL(string: acc.server)?.host ?? acc.server)")
                                    .font(.app(.caption))
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Image(systemName: "chevron.forward").foregroundStyle(.tertiary)
                        }
                        .padding(.vertical, 4)
                    }
                    .contextMenu {
                        Button { editing = acc } label: { Label(L("edit_playlist"), systemImage: "pencil") }
                        Button(role: .destructive) { removing = acc } label: { Label(L("remove"), systemImage: "trash") }
                    }
                    .swipeActions {
                        Button(role: .destructive) { removing = acc } label: { Label(L("remove"), systemImage: "trash") }
                        Button { editing = acc } label: { Label(L("edit_playlist"), systemImage: "pencil") }
                    }
                }
            }
            Section {
                Button {
                    adding = true
                } label: {
                    Label(L("add_account"), systemImage: "plus.circle.fill")
                }
            }
            CloudIntroSection()
        }
        .labelStyle(RowLabelStyle())
        .navigationTitle(L("accounts"))
        .navigationDestination(isPresented: $adding) {
            LoginView(existing: nil) { _ in accounts = Store.shared.accounts }
        }
        .sheet(item: $editing) { acc in
            NavigationStack {
                LoginView(existing: acc) { _ in
                    accounts = Store.shared.accounts
                    editing = nil
                }
            }
            .appLanguage()
        }
        .confirmationDialog(
            removing.map { L("remove_account_title", $0.name) } ?? "",
            isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }),
            titleVisibility: .visible
        ) {
            Button(L("remove"), role: .destructive) {
                if let acc = removing {
                    Store.shared.remove(acc)
                    accounts = Store.shared.accounts
                }
                removing = nil
            }
        } message: {
            Text(removeAccountBody())
        }
    }
}

struct LoginView: View {
    let existing: Account?
    let onDone: (Account) -> Void

    @State private var name = ""
    @State private var server = ""
    @State private var username = ""
    @State private var password = ""
    @State private var showPassword = false
    @State private var busy = false
    @State private var error: String?
    @FocusState private var focus: Field?
    @Environment(\.dismiss) private var dismiss

    private enum Field: Hashable { case name, server, username, password }

    init(existing: Account?, onDone: @escaping (Account) -> Void) {
        self.existing = existing
        self.onDone = onDone
        _name = State(initialValue: existing?.name ?? "")
        _server = State(initialValue: existing?.server ?? "")
        _username = State(initialValue: existing?.username ?? "")
        _password = State(initialValue: existing?.password ?? "")
    }

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    AppLogo(size: 72)
                    Text(existing == nil ? L("app_name") : L("edit_account")).font(.app(.largeTitle, .bold))
                    Text(existing == nil ? L("login_subtitle") : L("edit_tip"))
                        .font(.app(.subheadline))
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 8)
                .listRowBackground(Color.clear)
            }
            Section {
                TextField(L("playlist_name"), text: $name)
                    .textContentType(.name)
                    .focused($focus, equals: .name)
                    .submitLabel(.next)
                    .onSubmit { focus = .server }
                TextField(L("server_field"), text: $server, prompt: Text(L("server_placeholder")))
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .environment(\.layoutDirection, .leftToRight)
                    .focused($focus, equals: .server)
                    .submitLabel(.next)
                    .onSubmit { focus = .username }
                TextField(L("username"), text: $username)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($focus, equals: .username)
                    .submitLabel(.next)
                    .onSubmit { focus = .password }
                HStack {
                    Group {
                        if showPassword {
                            TextField(L("password"), text: $password)
                        } else {
                            SecureField(L("password"), text: $password)
                        }
                    }
                    .textContentType(.password)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($focus, equals: .password)
                    .submitLabel(.go)
                    .onSubmit { submit() }
                    Button {
                        showPassword.toggle()
                    } label: {
                        Image(systemName: showPassword ? "eye.slash" : "eye")
                            .foregroundStyle(.secondary)
                    }
                    .buttonStyle(.plain)
                    .accessibilityLabel(showPassword ? L("hide_password") : L("show_password"))
                }
            } footer: {
                if existing == nil { Text(L("login_tip")) }
            }
            if let error {
                Section {
                    Label(error, systemImage: "exclamationmark.triangle.fill")
                        .foregroundStyle(.orange)
                }
            }
            Section {
                Button {
                    submit()
                } label: {
                    HStack {
                        Spacer()
                        if busy { ProgressView().padding(.trailing, 6) }
                        Text(existing == nil ? L("log_in") : L("save")).bold()
                        Spacer()
                    }
                }
                .disabled(busy)
            }
            // (The list of playlists has its own.)
            if existing == nil && Store.shared.accounts.isEmpty { CloudIntroSection() }
        }
        .labelStyle(RowLabelStyle())
        .scrollContentBackground(.hidden)
        // Drag the form down to put the keyboard away.
        .scrollDismissesKeyboard(.interactively)
        .screenBackground()
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            if existing != nil {
                ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
            } else {
                // Choose the language before signing in. The whole app is rebuilt in it.
                ToolbarItem(placement: .cancellationAction) {
                    Menu {
                        Picker(L("language"), selection: Binding(
                            get: { L10n.shared.language },
                            set: { value in DispatchQueue.main.async { L10n.shared.set(value) } }
                        )) {
                            Text(L("lang_system")).tag(L10n.system)
                            Text(L("lang_en")).tag(L10n.english)
                            Text(L("lang_ar")).tag(L10n.arabic)
                        }
                    } label: {
                        Label(L("language"), systemImage: "globe").labelStyle(.iconOnly)
                    }
                }
            }
            // "Done" in the top bar while typing (a bar above the keyboard covered the form).
            ToolbarItem(placement: .confirmationAction) {
                if focus != nil {
                    Button(L("done")) { focus = nil }.bold()
                }
            }
        }
    }

    private func submit() {
        focus = nil
        error = nil
        var user = username.trimmingCharacters(in: .whitespaces)
        var pass = password
        let raw = server.trimmingCharacters(in: .whitespacesAndNewlines)
        // Accept a full M3U link (get.php?username=...&password=...) and pull the login out of it.
        let parsed = URLComponents(string: raw.contains("://") ? raw : "http://\(raw)")
        if user.isEmpty, let u = parsed?.queryItems?.first(where: { $0.name == "username" })?.value { user = u }
        if pass.isEmpty, let p = parsed?.queryItems?.first(where: { $0.name == "password" })?.value { pass = p }
        guard let normalized = XtreamAPI.normalizeServer(raw) else {
            error = L("err_server")
            return
        }
        guard !user.isEmpty, !pass.isEmpty else {
            error = L("err_credentials")
            return
        }
        let trimmedName = name.trimmingCharacters(in: .whitespaces)
        let accountId = existing?.id ?? UUID().uuidString
        let servers = XtreamAPI.serverCandidates(raw)
        busy = true
        Task {
            // The address as typed first (some servers live under a path), then the bare server.
            var found: (Account, AuthInfo)?
            var lastError: Error = XtreamError.invalidAddress
            for server in servers.isEmpty ? [normalized] : servers {
                let candidate = Account(
                    id: accountId,
                    name: trimmedName.isEmpty ? (parsed?.host ?? L("default_playlist")) : trimmedName,
                    server: server,
                    username: user,
                    password: pass
                )
                do {
                    found = (candidate, try await XtreamAPI(account: candidate).login())
                    break
                } catch {
                    lastError = error
                }
            }
            do {
                guard let pair = found else { throw lastError }
                let (account, auth) = pair
                Store.shared.upsert(account)
                busy = false
                if existing != nil, Session.shared.account?.id == account.id {
                    Session.shared.accountEdited(account, auth: auth)
                    Toast.shared.show(L("saved_changes"))
                    onDone(account)
                    dismiss()
                } else if existing != nil {
                    Toast.shared.show(L("saved_changes"))
                    onDone(account)
                    dismiss()
                } else {
                    onDone(account)
                    Session.shared.open(account, knownAuth: auth)
                    // First sign-in: fetch everything now, with the progress bar showing.
                    Session.shared.refreshAll()
                }
            } catch {
                busy = false
                self.error = friendlyError(error)
            }
        }
    }
}
