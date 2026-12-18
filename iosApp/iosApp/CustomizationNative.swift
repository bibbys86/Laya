import AVFoundation
import LayaKit
import UIKit
import UniformTypeIdentifiers
import WebKit

/// Proxy UI stays native; the same transport core configures Ktor's NSURLSessions and downloads.
final class CustomizationNative: NSObject, IosCustomizationNative {
    private let launchProxySettings = UserDefaults.standard.dictionary(forKey: "LayaWireGuard") ?? [:]
    private var symbolPNGs: [String: String] = [:]
    private var deviceAudioPicker: DeviceAudioPicker?

    func outputSymbol() -> String {
        let name = AVAudioSession.sharedInstance().currentRoute.outputs.first?.portName.lowercased() ?? ""
        var symbol = "headphones"
        if name.contains("airpods") || name.contains("에어팟") {
            if name.contains("max") || name.contains("맥스") { symbol = "airpods.max" }
            else if name.contains("pro") || name.contains("프로") { symbol = "airpods.pro" }
            else if name.contains("4") { symbol = "airpods.gen4" }
            else if name.contains("3") { symbol = "airpods.gen3" }
            else { symbol = "airpods" }
        }
        return UIImage(systemName: symbol) == nil ? "headphones" : symbol
    }
    func outputSymbolPng() -> String? {
        let symbol = outputSymbol()
        if let cached = symbolPNGs[symbol] { return cached }
        let configuration = UIImage.SymbolConfiguration(pointSize: 26, weight: .medium)
        guard let glyph = UIImage(systemName: symbol, withConfiguration: configuration)?
            .withTintColor(.white, renderingMode: .alwaysOriginal) else { return nil }
        let format = UIGraphicsImageRendererFormat()
        format.scale = 3
        format.opaque = false
        let image = UIGraphicsImageRenderer(size: glyph.size, format: format).image { _ in
            glyph.draw(at: .zero)
        }
        guard let encoded = image.pngData()?.base64EncodedString() else { return nil }
        symbolPNGs[symbol] = encoded
        return encoded
    }

    func proxyConfiguredReady() -> Bool { YTMUWGSettingEnabled() && proxyReady() }
    func savedProxyMode() -> IosAppProxyMode {
        guard YTMUWGSettingEnabled() else { return .off }
        return YTMUWGSettingCatalogOnly() ? .listsonly : .alltraffic
    }

    func proxyRoutingDiagnostics() -> String {
        let stored = YTMUWGSettingEnabled() ? (YTMUWGSettingCatalogOnly() ? "lists-only" : "all") : "off"
        let effective = YTMUWGActiveThisLaunch() ? (YTMUWGCatalogOnlyThisLaunch() ? "lists-only" : "all") : "off"
        let state = YTMUWGStateDescription(YTMUWGCurrentState())
        return "App proxy: saved=\(stored) launch=\(effective) state=\(state)"
    }
    func regularYouTubeLibraryDirect() -> Bool {
        !YTMUWGActiveThisLaunch() || YTMUWGCatalogOnlyThisLaunch()
    }

    func nowPlayingDiagnostics() -> String { LayaNowPlayingDiagnostics() }

    private func proxySettingsMatchLaunch() -> Bool {
        let enabled = YTMUWGSettingEnabled()
        guard enabled == YTMUWGActiveThisLaunch() else { return false }
        if !enabled { return true }
        guard YTMUWGSettingCatalogOnly() == YTMUWGCatalogOnlyThisLaunch() else { return false }
        let connectionKeys: (String) -> Bool = { $0 != "enabled" && $0 != "catalogOnly" }
        let current = (UserDefaults.standard.dictionary(forKey: "LayaWireGuard") ?? [:]).filter { connectionKeys($0.key) }
        return NSDictionary(dictionary: current).isEqual(to: launchProxySettings.filter { connectionKeys($0.key) })
    }

    func proxyReady() -> Bool {
        guard proxySettingsMatchLaunch() else { return false }
        if !YTMUWGSettingEnabled() { return true }
        let state = YTMUWGCurrentState()
        return state.rawValue == 4 || state.rawValue == 6
    }
    func setYouTubeProxyMode(mode: IosAppProxyMode) -> IosCatalogProxyChange {
        let enabled = mode != .off
        let savedConnection = YTMUWGSettingKind() == YTMUWGKindWireGuard
            ? YTMUWGHasProfile()
            : !(YTMUWGSettingExternalProxy()["host"] as? String ?? "").isEmpty
        let needsSetup = enabled && (!YTMUWGIsSupportedOS() || !savedConnection)
        // Off keeps the saved scope as it was, so turning the proxy back on returns to it.
        YTMUWGSetCatalogProxyMode(enabled && !needsSetup, enabled ? mode == .listsonly : YTMUWGSettingCatalogOnly())
        if needsSetup { return .needssetup }
        return proxySettingsMatchLaunch() ? .unchanged : .restartrequired
    }
    func proxyRestartPending() -> Bool { !proxySettingsMatchLaunch() }

    /// True once after the crash-loop guard switched the proxy off (#71); reading it clears it.
    func takeProxyCrashNotice() -> Bool {
        let defaults = UserDefaults.standard
        guard defaults.bool(forKey: "LayaProxyDisabledAfterCrashes") else { return false }
        defaults.removeObject(forKey: "LayaProxyDisabledAfterCrashes")
        return true
    }

    // MARK: - Connection setup from Laya's own screens (the first-run step)

    func proxyKind() -> String { YTMUWGSettingKind() }

    func wireGuardSummary() -> String? {
        guard let profile = YTMUWGStoredProfileSummary() else { return nil }
        let endpoint = profile["endpoint"] as? String ?? "-"
        let addresses = (profile["addresses"] as? [String])?.joined(separator: ", ") ?? "-"
        return "\(endpoint) · \(addresses)"
    }

    /// Imports a WireGuard profile from the clipboard and selects WireGuard; nil when it worked, else why not.
    func importWireGuardFromClipboard() -> String? {
        guard let text = UIPasteboard.general.string, !text.isEmpty, text.count <= 65536 else {
            return Self.importHint
        }
        return importWireGuard(text, fromPasteboard: true)
    }

    /// Lets the user pick a .conf file and imports it; [done] gets nil when it worked, else why not.
    func pickWireGuardFile(done: @escaping (String?) -> Void) {
        DispatchQueue.main.async {
            let picker = UIDocumentPickerViewController(documentTypes: ["public.data", "public.text", "public.item"], in: .import)
            picker.allowsMultipleSelection = false
            let delegate = WireGuardFilePicker { [weak self] text in
                done(text.map { self?.importWireGuard($0, fromPasteboard: false) ?? nil } ?? Self.importHint)
            }
            WireGuardFilePicker.current = delegate
            picker.delegate = delegate
            var presenter = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
                .flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
            while let next = presenter?.presentedViewController { presenter = next }
            presenter?.present(picker, animated: true)
        }
    }

    func pickDeviceAudioFiles(done: @escaping (String?) -> Void) {
        DispatchQueue.main.async { [weak self] in
            guard let self else { done("pickerUnavailable"); return }
            let picker = UIDocumentPickerViewController(forOpeningContentTypes: [.audio], asCopy: true)
            picker.allowsMultipleSelection = true
            let delegate = DeviceAudioPicker { [weak self] failures in
                self?.deviceAudioPicker = nil
                done(failures > 0 ? "importFailed" : nil)
            }
            self.deviceAudioPicker = delegate
            picker.delegate = delegate
            var presenter = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
                .flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
            while let next = presenter?.presentedViewController { presenter = next }
            guard let presenter else { self.deviceAudioPicker = nil; done("pickerUnavailable"); return }
            presenter.present(picker, animated: true)
        }
    }

    func deviceAudioFilesJson() -> String {
        let files = (try? FileManager.default.contentsOfDirectory(at: DeviceAudioPicker.directory, includingPropertiesForKeys: nil)) ?? []
        let records = files.compactMap { DeviceAudioPicker.read($0) }
        guard let data = try? JSONEncoder().encode(records) else { return "[]" }
        return String(decoding: data, as: UTF8.self)
    }

    func deviceAudioFileUrl(id: String) -> String? {
        guard UUID(uuidString: id) != nil else { return nil }
        return DeviceAudioPicker.read(DeviceAudioPicker.directory.appendingPathComponent(id))?.url
    }

    func removeDeviceAudioFile(id: String) -> Bool {
        guard UUID(uuidString: id) != nil else { return false }
        do {
            try FileManager.default.removeItem(at: DeviceAudioPicker.directory.appendingPathComponent(id))
            return true
        } catch {
            return false
        }
    }
    private static let importHint = "Choose a standard WireGuard .conf (64 KB or smaller). OpenVPN profiles are not supported."

    private func importWireGuard(_ text: String, fromPasteboard: Bool) -> String? {
        var reason: NSString?
        guard YTMUWGImportProfile(text, &reason) else { return (reason as String?) ?? Self.importHint }
        // The private key lives in the Keychain only: not left on the clipboard.
        if fromPasteboard { UIPasteboard.general.string = "" }
        var kindReason: NSString?
        _ = YTMUWGSaveConnection(YTMUWGKindWireGuard, nil, nil, nil, nil, &kindReason)
        return nil
    }
    func quitApp() {
        // Closed on purpose: not a launch that failed, so it must not count towards the crash-loop guard.
        UserDefaults.standard.removeObject(forKey: "LayaProxyLaunchGuard")
        exit(0)
    }
    func showProxy(mode: IosAppProxyMode?, openDiagnostics: Bool) {
        DispatchQueue.main.async {
            let controller = YTMUWGSettingsController()
            controller.openDiagnostics = openDiagnostics
            controller.parseServerAddress = { text in
                guard let address = ProxyServerAddress.companion.parse(text: text) else { return nil }
                return [address.scheme, address.host, String(address.port)]
            }
            if let mode {
                controller.requestedCatalogOnly = NSNumber(value: mode == .listsonly)
            }
            controller.didEnableListsOnly = {
                IosCustomization.shared.setPlaybackMode(choice: .regularYoutubeWithAddons)
            }
            // Opened like one of the app's own pages: full screen, a back arrow at the top left and a large title,
            // over the same black page, instead of a sheet with a Done check.
            controller.navigationItem.largeTitleDisplayMode = .always
            controller.navigationItem.leftBarButtonItem = UIBarButtonItem(
                image: UIImage(systemName: "arrow.left"),
                primaryAction: UIAction { [weak controller] _ in
                    controller?.dismiss(animated: true) {
                        NotificationCenter.default.post(name: Notification.Name("LayaProxySettingsClosed"), object: nil)
                    }
                })
            let navigation = UINavigationController(rootViewController: controller)
            navigation.modalPresentationStyle = .fullScreen
            navigation.navigationBar.prefersLargeTitles = true
            navigation.navigationBar.tintColor = .label
            let bar = UINavigationBarAppearance()
            bar.configureWithOpaqueBackground()
            bar.backgroundColor = UIColor { $0.userInterfaceStyle == .dark ? .black : .white }
            bar.shadowColor = .clear
            bar.largeTitleTextAttributes = [.font: UIFont.systemFont(ofSize: 34, weight: .heavy), .foregroundColor: UIColor.label]
            bar.titleTextAttributes = [.font: UIFont.systemFont(ofSize: 17, weight: .semibold), .foregroundColor: UIColor.label]
            navigation.navigationBar.standardAppearance = bar
            navigation.navigationBar.scrollEdgeAppearance = bar
            var presenter = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
                .flatMap(\.windows).first(where: \.isKeyWindow)?.rootViewController
            while let next = presenter?.presentedViewController { presenter = next }
            presenter?.present(navigation, animated: true)
        }
    }

    func configureBrowser(store: WKWebsiteDataStore) -> Bool { YTMUWGConfigureBrowserDataStore(store) }

    func applyLanguage(language: String) {
        guard ["ko", "en"].contains(language) else { return }
        UserDefaults.standard.set(language, forKey: "app_language_override")
        UserDefaults.standard.set([language], forKey: "AppleLanguages")
    }

    func setCarScreenOn(enabled: Bool) {
        CarScreenAwake.shared.enabled = enabled
        CarScreenAwake.shared.update()
    }
}

/// Car audio routes and a connected car screen cover CarPlay without a CarPlay browsing scene.
final class CarScreenAwake {
    static let shared = CarScreenAwake()
    var enabled = false
    private var observers: [NSObjectProtocol] = []
    private init() {
        for name in [AVAudioSession.routeChangeNotification, UIScreen.didConnectNotification,
                     UIScreen.didDisconnectNotification, UIApplication.didBecomeActiveNotification,
                     UIApplication.willResignActiveNotification, UIApplication.didEnterBackgroundNotification] {
            observers.append(NotificationCenter.default.addObserver(forName: name, object: nil, queue: .main) { [weak self] _ in self?.update() })
        }
    }
    func update() {
        let car = AVAudioSession.sharedInstance().currentRoute.outputs.contains { $0.portType == .carAudio }
            || UIScreen.screens.contains { $0.traitCollection.userInterfaceIdiom == .carPlay }
        IosScreenAwake.shared.car(keep: enabled && car && UIApplication.shared.applicationState == .active)
    }
}

/// Reads the picked .conf, then removes the picker's copy so the private key exists only in the Keychain.
final class WireGuardFilePicker: NSObject, UIDocumentPickerDelegate {
    static var current: WireGuardFilePicker?
    private let done: (String?) -> Void

    init(done: @escaping (String?) -> Void) { self.done = done }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        defer { Self.current = nil }
        guard let url = urls.first else { return done(nil) }
        let scoped = url.startAccessingSecurityScopedResource()
        let size = (try? url.resourceValues(forKeys: [.fileSizeKey]).fileSize) ?? 0
        let data = size <= 65536 ? try? Data(contentsOf: url) : nil
        if scoped { url.stopAccessingSecurityScopedResource() }
        if url.path.hasPrefix(NSTemporaryDirectory()) || url.path.contains("/tmp/") || url.path.contains("-Inbox/") {
            try? FileManager.default.removeItem(at: url)
        }
        done(data.flatMap { String(data: $0, encoding: .utf8) })
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        Self.current = nil
    }
}

private struct DeviceAudioRecord: Codable {
    let id: String
    let title: String
    let artist: String
    let durationMs: Int64
    var url: String?
}

private final class DeviceAudioPicker: NSObject, UIDocumentPickerDelegate {
    static let directory = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("DeviceAudio", isDirectory: true)
    private let done: (Int32) -> Void

    init(done: @escaping (Int32) -> Void) { self.done = done }

    static func read(_ folder: URL) -> DeviceAudioRecord? {
        let manifest = folder.appendingPathComponent("info.json")
        guard let data = try? Data(contentsOf: manifest),
              var record = try? JSONDecoder().decode(DeviceAudioRecord.self, from: data),
              let files = try? FileManager.default.contentsOfDirectory(at: folder, includingPropertiesForKeys: nil),
              let audio = files.first(where: { $0.deletingPathExtension().lastPathComponent == "audio" })
        else { return nil }
        record.url = audio.absoluteString
        return record
    }

    func documentPicker(_ controller: UIDocumentPickerViewController, didPickDocumentsAt urls: [URL]) {
        Task.detached {
            var failures: Int32 = 0
            for url in urls {
                do {
                    try await Self.importFile(url)
                } catch {
                    failures += 1
                }
            }
            let failureCount = failures
            await MainActor.run { self.done(failureCount) }
        }
    }

    func documentPickerWasCancelled(_ controller: UIDocumentPickerViewController) {
        done(0)
    }

    private static func importFile(_ url: URL) async throws {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let id = UUID().uuidString
        let folder = directory.appendingPathComponent(id, isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let target = folder.appendingPathComponent("audio").appendingPathExtension(url.pathExtension)
        do {
            try FileManager.default.copyItem(at: url, to: target)
            let asset = AVURLAsset(url: target)
            let tracks = try await asset.loadTracks(withMediaType: .audio)
            guard !tracks.isEmpty else {
                throw CocoaError(.fileReadCorruptFile)
            }
            let seconds = try await asset.load(.duration).seconds
            let metadata = (try? await asset.load(.commonMetadata)) ?? []
            let titleItem = metadata.first { $0.commonKey == .commonKeyTitle }
            let artistItem = metadata.first { $0.commonKey == .commonKeyArtist }
            let title = try? await titleItem?.load(.stringValue)
            let artist = try? await artistItem?.load(.stringValue)
            let record = DeviceAudioRecord(
                id: id,
                title: title.flatMap { $0.isEmpty ? nil : $0 } ?? url.deletingPathExtension().lastPathComponent,
                artist: artist ?? "",
                durationMs: seconds.isFinite && seconds > 0 ? Int64(seconds * 1000) : 0,
                url: nil
            )
            try JSONEncoder().encode(record).write(to: folder.appendingPathComponent("info.json"), options: .atomic)
        } catch {
            try? FileManager.default.removeItem(at: folder)
            throw error
        }
    }
}
