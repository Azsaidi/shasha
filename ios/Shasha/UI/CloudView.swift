import SwiftUI

/// Sign in to a Shasha account, create one, or choose a new password.
struct CloudView: View {
    private enum Mode { case signIn, signUp, forgot, code, change }
    private enum Field: Hashable { case email, code, current, password }

    /// The signed-in account gets a new password.
    private let changing: Bool

    @State private var mode: Mode
    @State private var email: String
    @State private var current = ""
    @State private var password = ""
    @State private var code = ""
    @State private var showPassword = false
    @State private var note: String?
    @State private var error: String?
    @State private var busy = false
    @FocusState private var focus: Field?
    @Environment(\.dismiss) private var dismiss

    init(signUp: Bool, changing: Bool = false) {
        self.changing = changing
        _mode = State(initialValue: changing ? .change : signUp ? .signUp : .signIn)
        _email = State(initialValue: Cloud.shared.email ?? "")
    }

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 10) {
                    AppLogo(size: 72)
                    Text(L(changing ? "cloud_change_password" : "cloud_account")).font(.app(.largeTitle, .bold))
                    Text(note ?? L(introKey))
                        .font(.app(.subheadline))
                        .foregroundStyle(.secondary)
                }
                .padding(.vertical, 8)
                .listRowBackground(Color.clear)
            }
            Section {
                TextField(L("cloud_email"), text: $email)
                    .keyboardType(.emailAddress)
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .environment(\.layoutDirection, .leftToRight)
                    .focused($focus, equals: .email)
                    .submitLabel(mode == .forgot ? .go : .next)
                    .onSubmit { if mode == .forgot { submit() } else { focus = .password } }
                    .disabled(mode == .code || changing)
                    .foregroundStyle(mode == .code || changing ? .secondary : .primary)
                if mode == .code {
                    TextField(L("cloud_code"), text: $code)
                        .keyboardType(.numberPad)
                        .textContentType(.oneTimeCode)
                        .focused($focus, equals: .code)
                }
                if mode == .change {
                    passwordField(L("cloud_current_password"), $current, .password, .current)
                }
                if mode != .forgot {
                    passwordField(
                        L(mode == .signIn ? "password" : "cloud_new_password"), $password,
                        mode == .signIn ? .password : .newPassword, .password)
                }
            } footer: {
                if mode == .signUp { Text(L("cloud_privacy")) }
            }
            if let error {
                Section {
                    Label(error, systemImage: "exclamationmark.triangle.fill").foregroundStyle(.orange)
                }
            }
            Section {
                Button { submit() } label: {
                    HStack {
                        Spacer()
                        if busy { ProgressView().padding(.trailing, 6) }
                        Text(L(buttonKey)).bold()
                        Spacer()
                    }
                }
                .disabled(busy)
            }
            if mode == .change {
                Section { Button(L("cloud_forgot")) { show(.forgot) } }
            } else if !changing {
                Section {
                    if mode == .signIn {
                        Button(L("cloud_sign_up")) { show(.signUp) }
                        Button(L("cloud_forgot")) { show(.forgot) }
                    } else {
                        Button(L("cloud_have_account")) { show(.signIn) }
                    }
                }
            }
        }
        .scrollContentBackground(.hidden)
        .scrollDismissesKeyboard(.interactively)
        .screenBackground()
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .confirmationAction) {
                if focus != nil { Button(L("done")) { focus = nil }.bold() }
            }
        }
    }

    private var introKey: String {
        switch mode {
        case .forgot: return "cloud_forgot_body"
        case .change: return "cloud_change_body"
        default: return "cloud_intro"
        }
    }

    private var buttonKey: String {
        switch mode {
        case .signIn: return "cloud_sign_in"
        case .signUp: return "cloud_sign_up"
        case .forgot: return "cloud_send_code"
        case .code, .change: return "cloud_set_password"
        }
    }

    private func passwordField(_ label: String, _ text: Binding<String>, _ type: UITextContentType, _ field: Field) -> some View {
        HStack {
            Group {
                if showPassword { TextField(label, text: text) } else { SecureField(label, text: text) }
            }
            .textContentType(type)
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .focused($focus, equals: field)
            .submitLabel(field == .current ? .next : .go)
            .onSubmit { if field == .current { focus = .password } else { submit() } }
            Button { showPassword.toggle() } label: {
                Image(systemName: showPassword ? "eye.slash" : "eye").foregroundStyle(.secondary)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(showPassword ? L("hide_password") : L("show_password"))
        }
    }

    private func show(_ next: Mode, _ message: String? = nil) {
        mode = next
        note = message
        error = nil
    }

    /// What's wrong with the form, if anything.
    private func problem(_ address: String) -> String? {
        if !address.contains("@") { return L(mode == .forgot ? "cloud_err_email" : "cloud_err_fill") }
        if mode == .forgot { return nil }
        if mode == .code && code.trimmingCharacters(in: .whitespaces).isEmpty { return L("cloud_err_code") }
        if mode == .change && current.isEmpty { return L("cloud_err_current") }
        if password.isEmpty && !changing { return L("cloud_err_fill") }
        if mode != .signIn && password.count < 8 { return L("cloud_err_weak") }
        if mode == .change && password == current { return L("cloud_err_same") }
        return nil
    }

    private func submit() {
        guard !busy else { return }
        focus = nil
        let address = email.trimmingCharacters(in: .whitespaces)
        error = problem(address)
        guard error == nil else { return }
        busy = true
        Task {
            defer { busy = false }
            do {
                switch mode {
                case .signIn:
                    try await Cloud.shared.signIn(email: address, password: password)
                case .signUp:
                    if try await !Cloud.shared.signUp(email: address, password: password) {
                        show(.signIn, L("cloud_confirm_mail"))
                        return
                    }
                case .forgot:
                    try await Cloud.shared.sendResetCode(email: address)
                    password = ""
                    show(.code, L("cloud_code_sent", address))
                    return
                case .code:
                    try await Cloud.shared.resetPassword(
                        email: address, code: code.trimmingCharacters(in: .whitespaces), password: password)
                case .change:
                    try await Cloud.shared.changePassword(current: current, password: password)
                }
                Toast.shared.show(L(changing ? "cloud_password_changed" : "cloud_signed_in"))
                dismiss()
            } catch {
                self.error = Cloud.friendly(error)
            }
        }
    }
}

/// Behind the person button: the account, or signing in to one.
struct ProfileView: View {
    /// Decided when it opens, so signing in doesn't swap the page before it closes.
    @State private var signedIn = Cloud.shared.email != nil
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            if signedIn {
                Form {
                    Section {
                        AppLogo(size: 88)
                            .frame(maxWidth: .infinity)
                            .listRowBackground(Color.clear)
                    }
                    CloudSettingsSection()
                    CloudDevicesSection()
                }
                .labelStyle(RowLabelStyle())
                .scrollContentBackground(.hidden)
                .screenBackground()
                .navigationTitle(L("cloud_account"))
                .navigationBarTitleDisplayMode(.inline)
                .task { await Cloud.shared.loadDevices() }
                .toolbar {
                    ToolbarItem(placement: .confirmationAction) { Button(L("done")) { dismiss() } }
                }
            } else {
                CloudView(signUp: false)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) { Button(L("cancel")) { dismiss() } }
                    }
            }
        }
    }
}

/// The two ways into an account, as rows of a form.
private struct CloudSignInRows: View {
    var body: some View {
        NavigationLink { CloudView(signUp: false) } label: { Label(L("cloud_sign_in"), systemImage: "person.crop.circle") }
        NavigationLink { CloudView(signUp: true) } label: { Label(L("cloud_sign_up"), systemImage: "person.crop.circle.badge.plus") }
    }
}

/// Offers the optional account where there's no playlist open; its playlists open by themselves.
struct CloudIntroSection: View {
    @ObservedObject private var cloud = Cloud.shared

    var body: some View {
        Section {
            if let email = cloud.email, cloud.status != .ended {
                Label(email, systemImage: "checkmark.icloud")
            } else {
                CloudSignInRows()
            }
        } header: {
            Text(L("cloud_account"))
        } footer: {
            if cloud.email == nil { Text(L("cloud_intro")) }
        }
    }
}

/// The Shasha account section in Settings.
struct CloudSettingsSection: View {
    @ObservedObject private var cloud = Cloud.shared
    @ObservedObject private var l10n = L10n.shared
    @State private var signingOut = false
    @State private var deleting = false

    var body: some View {
        Section {
            if let email = cloud.email {
                Label(email, systemImage: "person.crop.circle")
                if cloud.status == .ended {
                    CloudSignInRows()
                } else {
                    Button {
                        Task {
                            do { try await cloud.syncNow() } catch { Toast.shared.show(Cloud.friendly(error)) }
                        }
                    } label: {
                        Label(L("cloud_sync_now"), systemImage: "arrow.triangle.2.circlepath")
                    }
                    NavigationLink { TvScanView() } label: { Label(L("cloud_tv"), systemImage: "qrcode.viewfinder") }
                    NavigationLink { CloudView(signUp: false, changing: true) } label: {
                        Label(L("cloud_change_password"), systemImage: "key")
                    }
                }
                Button { signingOut = true } label: {
                    Label(L("cloud_sign_out"), systemImage: "arrow.forward.circle")
                }
                .confirmationDialog(L("cloud_sign_out"), isPresented: $signingOut, titleVisibility: .visible) {
                    Button(L("cloud_keep_here")) { Task { await cloud.signOut(removeData: false) } }
                    Button(L("cloud_remove_here"), role: .destructive) { Task { await cloud.signOut(removeData: true) } }
                } message: {
                    Text(L("cloud_sign_out_body"))
                }
                if cloud.status != .ended {
                    Button(role: .destructive) { deleting = true } label: {
                        Label(L("cloud_delete"), systemImage: "trash").labelStyle(RowLabelStyle(tint: .red))
                    }
                    .confirmationDialog(L("cloud_delete"), isPresented: $deleting, titleVisibility: .visible) {
                        Button(L("cloud_delete"), role: .destructive) { deleteAccount() }
                    } message: {
                        Text(L("cloud_delete_body"))
                    }
                }
            } else {
                CloudSignInRows()
            }
        } header: {
            Text(L("cloud_account"))
        } footer: {
            Text(line)
        }
    }

    private var line: String {
        switch cloud.status {
        case .signedOut: return L("cloud_intro")
        case .ended: return L("cloud_ended")
        case .syncing: return L("cloud_syncing")
        case .offline: return L("cloud_offline")
        case .ok:
            return cloud.lastSync.map { L("cloud_synced", $0.formatted(.dateTime.day().month().hour().minute().locale(l10n.locale))) } ?? ""
        }
    }

    private func deleteAccount() {
        Task {
            do {
                try await cloud.deleteAccount()
                Toast.shared.show(L("cloud_deleted"))
            } catch {
                Toast.shared.show(Cloud.friendly(error))
            }
        }
    }
}

/// Everywhere the account is signed in; another device can be signed out from here.
struct CloudDevicesSection: View {
    @ObservedObject private var cloud = Cloud.shared
    @ObservedObject private var l10n = L10n.shared
    @State private var leaving: CloudDevice?
    @State private var leavingAll = false

    var body: some View {
        if cloud.email != nil, cloud.status != .ended {
            Section {
                ForEach(cloud.devices ?? []) { row($0) }
                if (cloud.devices ?? []).filter({ !$0.isThis }).count > 1 {
                    Button(role: .destructive) { leavingAll = true } label: {
                        Label(L("cloud_devices_out"), systemImage: "arrow.forward.circle").labelStyle(RowLabelStyle(tint: .red))
                    }
                    .confirmationDialog(L("cloud_devices_out"), isPresented: $leavingAll, titleVisibility: .visible) {
                        Button(L("cloud_sign_out"), role: .destructive) { signOut(nil) }
                    } message: {
                        Text(L("cloud_devices_out_body"))
                    }
                }
            } header: {
                if cloud.devices != nil { Text(L("cloud_devices")) }
            }
        }
    }

    @ViewBuilder private func row(_ device: CloudDevice) -> some View {
        HStack {
            Label {
                VStack(alignment: .leading, spacing: 2) {
                    Text(name(device))
                    Text(device.isThis ? L("cloud_this_device") : L("cloud_device_seen", seen(device)))
                        .font(.app(.caption))
                        .foregroundStyle(device.isThis ? AnyShapeStyle(.tint) : AnyShapeStyle(.secondary))
                }
            } icon: {
                Image(systemName: symbol(device))
            }
            Spacer()
            if !device.isThis {
                Button(L("cloud_sign_out")) { leaving = device }
                    .buttonStyle(.borderless)
                    .font(.app(.subheadline))
                    .confirmationDialog(
                        L("cloud_device_out", name(device)),
                        isPresented: Binding(get: { leaving == device }, set: { if !$0 { leaving = nil } }),
                        titleVisibility: .visible
                    ) {
                        Button(L("cloud_sign_out"), role: .destructive) { signOut(device.id) }
                    } message: {
                        Text(L(device.version == nil ? "cloud_device_out_old" : "cloud_device_out_body"))
                    }
            }
        }
    }

    private func seen(_ device: CloudDevice) -> String {
        device.seenAt.formatted(.dateTime.day().month().hour().minute().locale(l10n.locale))
    }

    private func symbol(_ device: CloudDevice) -> String {
        switch device.kind {
        case "tv": return "tv"
        case "tablet": return "ipad"
        case "computer": return "desktopcomputer"
        default: return "iphone"
        }
    }

    private func name(_ device: CloudDevice) -> String {
        if let name = device.name { return name }
        switch device.kind {
        case "android": return L("cloud_device_android")
        case "computer": return L("cloud_device_windows")
        default: return L("cloud_device_iphone")
        }
    }

    private func signOut(_ id: String?) {
        Task {
            do {
                try await cloud.signOutDevice(id)
                Toast.shared.show(L("cloud_device_done"))
            } catch {
                Toast.shared.show(Cloud.friendly(error))
            }
        }
    }
}

/// With a Shasha account, removing a playlist removes it on every device.
@MainActor
func removeAccountBody() -> String {
    L(Cloud.shared.email != nil ? "cloud_remove_everywhere" : "remove_account_body")
}
