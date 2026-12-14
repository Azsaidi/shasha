import AVFoundation
import SwiftUI

/// Signs a TV in to this phone's account by scanning the code on it.
struct TvScanView: View {
    @State private var allowed = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
    @State private var refused = false
    @State private var busy = false
    @State private var found: TvSignIn.Tv?
    @State private var message: String?
    /// The same code isn't tried again and again while the camera still sees it.
    @State private var tried: String?
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        ScrollView {
            VStack(spacing: 18) {
                Text(L(refused ? "cloud_tv_camera" : "cloud_tv_body"))
                    .font(.app(.subheadline))
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                if refused {
                    Button(L("cloud_tv_allow")) {
                        if let url = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(url) }
                    }
                    .buttonStyle(.borderedProminent)
                } else {
                    ZStack {
                        Color.black
                        if allowed { QrCamera { seen($0) } }
                        if busy { ProgressView().controlSize(.large) }
                    }
                    .aspectRatio(3 / 4, contentMode: .fit)
                    .frame(maxWidth: 420)
                    .clipShape(RoundedRectangle(cornerRadius: 24, style: .continuous))
                }
                if let message {
                    Text(message)
                        .font(.app(.subheadline))
                        .foregroundStyle(.orange)
                        .multilineTextAlignment(.center)
                    Button(L("try_again")) {
                        self.message = nil
                        tried = nil
                    }
                    .buttonStyle(.bordered)
                }
            }
            .padding(24)
            .frame(maxWidth: .infinity)
        }
        .screenBackground()
        .navigationTitle(L("cloud_tv"))
        .navigationBarTitleDisplayMode(.inline)
        .task {
            if !allowed { allowed = await AVCaptureDevice.requestAccess(for: .video) }
            refused = !allowed
        }
        .alert(
            L("cloud_tv_confirm", found?.name ?? ""),
            isPresented: Binding(get: { found != nil }, set: { if !$0 { found = nil } }),
            presenting: found
        ) { tv in
            Button(L("cloud_sign_in")) { signIn(tv) }
            Button(L("cancel"), role: .cancel) { dismiss() }
        } message: { _ in
            Text(L("cloud_tv_confirm_body"))
        }
    }

    private func seen(_ code: String) {
        guard !busy, found == nil, code != tried else { return }
        tried = code
        guard let url = TvSignIn.address(code) else {
            message = L("cloud_tv_wrong")
            return
        }
        run { found = try await TvSignIn.find(url) }
    }

    private func signIn(_ tv: TvSignIn.Tv) {
        run {
            try await Cloud.shared.signInTv(tv)
            Toast.shared.show(L("cloud_tv_done", tv.name))
            dismiss()
        }
    }

    private func run(_ action: @escaping @MainActor () async throws -> Void) {
        busy = true
        message = nil
        Task { @MainActor in
            defer { busy = false }
            do { try await action() } catch { message = Cloud.friendly(error) }
        }
    }
}

/// The camera's picture. `onCode` gets the text of the QR codes it sees.
private struct QrCamera: UIViewRepresentable {
    let onCode: (String) -> Void

    func makeUIView(context: Context) -> Preview { Preview() }

    func updateUIView(_ view: Preview, context: Context) { view.onCode = onCode }

    static func dismantleUIView(_ view: Preview, coordinator: ()) { view.stop() }

    final class Preview: UIView, AVCaptureMetadataOutputObjectsDelegate {
        var onCode: ((String) -> Void)?
        private let session = AVCaptureSession()
        /// Starting and stopping the camera takes a moment: not on the main thread.
        private let queue = DispatchQueue(label: "qr-camera")

        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        private var preview: AVCaptureVideoPreviewLayer? { layer as? AVCaptureVideoPreviewLayer }

        init() {
            super.init(frame: .zero)
            preview?.session = session
            preview?.videoGravity = .resizeAspectFill
            guard let camera = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: camera),
                  session.canAddInput(input) else { return }
            session.addInput(input)
            let output = AVCaptureMetadataOutput()
            guard session.canAddOutput(output) else { return }
            session.addOutput(output)
            output.setMetadataObjectsDelegate(self, queue: .main)
            if output.availableMetadataObjectTypes.contains(.qr) { output.metadataObjectTypes = [.qr] }
            let session = self.session
            queue.async { session.startRunning() }
        }

        required init?(coder: NSCoder) { nil }

        func stop() {
            let session = self.session
            queue.async { session.stopRunning() }
        }

        /// Upright however the phone is held.
        override func layoutSubviews() {
            super.layoutSubviews()
            guard let connection = preview?.connection, connection.isVideoOrientationSupported else { return }
            switch window?.windowScene?.interfaceOrientation {
            case .landscapeLeft: connection.videoOrientation = .landscapeLeft
            case .landscapeRight: connection.videoOrientation = .landscapeRight
            case .portraitUpsideDown: connection.videoOrientation = .portraitUpsideDown
            default: connection.videoOrientation = .portrait
            }
        }

        func metadataOutput(_ output: AVCaptureMetadataOutput, didOutput objects: [AVMetadataObject], from connection: AVCaptureConnection) {
            guard let code = (objects.first as? AVMetadataMachineReadableCodeObject)?.stringValue else { return }
            onCode?(code)
        }
    }
}
