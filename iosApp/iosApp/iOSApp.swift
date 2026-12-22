import SwiftUI
import LayaKit

@main
struct iOSApp: App {
    @UIApplicationDelegateAdaptor(QuickActionsAppDelegate.self) private var quickActions
    /// One engine for the app's lifetime; Kotlin drives it.
    static let audioEngine = AVAudioEngineImpl()

    /// Google Cast; created at launch because the SDK wants its context set up early.
    static let castNative = CastNativeImpl()

    private static let customization = CustomizationNative()

    init() {
        TidalHlsServer.shared.start()
        IosNative.shared.host = Self.customization
        IosKaraoke.shared.native = KaraokeNativeImpl()
        IosAutomix.shared.native = AutomixNativeImpl()
        IosLyricsVideo.shared.native = LyricsVideoNativeImpl()
        _ = iOSApp.castNative // statics are lazy
        // Home-screen widgets: what they draw, and where their buttons' intents land. The engine goes along
        // so a widget tap that background-launched the app can play with no UI (iOS refuses to bring one up).
        IosWidgets.shared.host = WidgetHostImpl()
        IosWidgets.shared.engine = iOSApp.audioEngine
        LayaWidgetCommands.handler = { IosWidgets.shared.perform(command: $0) }
        // Settings' Clear cache reaches the stream cache through this, which keeps the files being read.
        IosCacheCleaner.shared.clearStreamCache = { StreamCache.shared.clearIdle() }
        // Music recognition's lock-screen / Dynamic Island status while it listens.
        // A launch never starts mid-listen, so any one still up was left by the last run.
        let liveActivity = RecognitionLiveActivityImpl()
        liveActivity.end()
        RecognitionNotifier.shared.liveActivity = liveActivity
    }

    var body: some Scene {
        WindowGroup {
            ComposeView().ignoresSafeArea()
                .onOpenURL { url in
                    if IosWidgets.shared.handleUrl(url: url.absoluteString) { return }
                    _ = IosPartyKt.handleInviteUrl(url: url.absoluteString)
                }
        }
    }
}

struct ComposeView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        let host = StatusBarHost()
        host.embed(MainViewControllerKt.MainViewController(
            engine: iOSApp.audioEngine, cast: iOSApp.castNative,
            registerTidalHls: { playlist, segments, headers in
                TidalHlsServer.shared.register(playlist: playlist, segments: segments, headers: headers)
            },
            onStatusBarLight: { light in host.light = light.boolValue }
        ))
        return host
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}

/// Owns the status bar style for the Compose screen: light icons over dark content, dark over light.
final class StatusBarHost: UIViewController, UIGestureRecognizerDelegate {
    private weak var content: UIViewController?
    var light = true { didSet { setNeedsStatusBarAppearanceUpdate() } }
    override var preferredStatusBarStyle: UIStatusBarStyle { light ? .lightContent : .darkContent }

    func embed(_ child: UIViewController) {
        // Shows through the (non-opaque) Compose canvas while it resizes on rotation; otherwise systemBackground, white in light mode.
        view.backgroundColor = .black
        addChild(child)
        scrollToTopProbe.frame = view.bounds
        scrollToTopProbe.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        view.addSubview(scrollToTopProbe)
        scrollToTopProbe.addSubview(child.view)
        scrollToTopProbe.layoutContent(child.view)
        child.didMove(toParent: self)
        content = child
        // UIKit sends the system tap to the native container. This also handles taps that the window
        // receives directly in the status area.
        let tap = UITapGestureRecognizer(target: self, action: #selector(statusBarTapped))
        tap.delegate = self
        tap.cancelsTouchesInView = false
        view.addGestureRecognizer(tap)
    }

    private let scrollToTopProbe = ScrollToTopProbe()

    @objc private func statusBarTapped() { ScrollToTopProbe.sendRequest() }

    func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer, shouldReceive touch: UITouch) -> Bool {
        let point = touch.location(in: view)
        guard let window = view.window, let statusBar = window.windowScene?.statusBarManager,
              !statusBar.isStatusBarHidden else { return false }
        let statusFrame = view.convert(statusBar.statusBarFrame, from: window.screen.coordinateSpace)
        if statusFrame.contains(point) { return true }
        return point.y < view.convert(window.safeAreaLayoutGuide.layoutFrame, from: window).minY
    }

    override func viewDidLayoutSubviews() {
        super.viewDidLayoutSubviews()
        guard let content else { return }
        // Keep the Compose viewport clear of Duo's system status column.
        // Use the current window's native safe rectangle on expanded phones;
        // keep the existing edge-to-edge canvas on iPad and compact phones.
        let safeFrame = view.window.map { view.convert($0.safeAreaLayoutGuide.layoutFrame, from: $0) }
            ?? view.safeAreaLayoutGuide.layoutFrame
        // Compose keeps the whole window. On an iPhone it is told the window's safe rectangle (IosExpandedPhone):
        // where that shows the Duo's one-sided status column, folded or open, either way up, the app pads itself
        // to it and puts its tabs in that strip, as BitChord's system tab bar does, instead of leaving it black
        // (#18). It used to shrink the whole view to the rectangle, and only when unfolded.
        let bounds = view.bounds
        let isPhone = traitCollection.userInterfaceIdiom == .phone
        let safe = isPhone && [safeFrame.minX, safeFrame.minY, safeFrame.width, safeFrame.height].allSatisfy({ $0.isFinite })
            ? bounds.intersection(safeFrame) : bounds
        let frame = safe.isNull || safe.isEmpty ? bounds : safe
        IosExpandedPhone.shared.update(left: Double(frame.minX - bounds.minX), top: Double(frame.minY - bounds.minY),
                                       right: Double(bounds.maxX - frame.maxX), bottom: Double(bounds.maxY - frame.maxY),
                                       unfolded: min(bounds.width, bounds.height) >= 600)
        scrollToTopProbe.layoutContent(content.view)
    }

    override func viewSafeAreaInsetsDidChange() {
        super.viewSafeAreaInsetsDidChange()
        view.setNeedsLayout()
    }
}

/// The window's only scrollsToTop scroll view: kept just off its top, so iOS offers it the status bar tap, which it
/// passes on instead of moving.
final class ScrollToTopProbe: UIScrollView, UIScrollViewDelegate {
    init() {
        super.init(frame: .zero)
        backgroundColor = .clear
        contentInsetAdjustmentBehavior = .never
        showsVerticalScrollIndicator = false
        showsHorizontalScrollIndicator = false
        delaysContentTouches = false
        canCancelContentTouches = false
        panGestureRecognizer.isEnabled = false
        pinchGestureRecognizer?.isEnabled = false
        keyboardDismissMode = .none
        scrollsToTop = true
        delegate = self
    }

    required init?(coder: NSCoder) { fatalError("init(coder:) is not used") }

    func layoutContent(_ child: UIView) {
        // Give UIKit a scroll view just off the top and compensate for its offset so Compose
        // keeps its full edge-to-edge viewport. Compose handles all user scrolling itself.
        let size = CGSize(width: bounds.width, height: bounds.height + 2)
        if contentSize != size { contentSize = size }
        let offset = CGPoint(x: 0, y: 1)
        if contentOffset != offset { contentOffset = offset }
        let childFrame = CGRect(origin: offset, size: bounds.size)
        if child.frame != childFrame { child.frame = childFrame }
    }

    func scrollViewShouldScrollToTop(_ scrollView: UIScrollView) -> Bool {
        Self.sendRequest()
        return false
    }

    static func sendRequest() {
        NotificationCenter.default.post(name: Notification.Name("LayaScrollToTop"), object: nil)
    }
}
