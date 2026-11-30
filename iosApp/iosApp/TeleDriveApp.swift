import SwiftUI
import TeleDriveUi

final class AppDelegate: NSObject, UIApplicationDelegate {
    func application(
        _ application: UIApplication,
        didFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil
    ) -> Bool {
        let info = Bundle.main.infoDictionary ?? [:]
        let version = info["CFBundleShortVersionString"] as? String ?? "0"
        #if DEBUG
        let verbose = true
        #else
        let verbose = false
        #endif
        TeleDriveIos.shared.start(
            transport: TdJsonBridge(),
            appVersion: version,
            deviceModel: UIDevice.current.model,
            systemVersion: "iOS \(UIDevice.current.systemVersion)",
            languageCode: Locale.preferredLanguages.first.map { String($0.prefix(2)) } ?? "en",
            verboseLogging: verbose
        )
        // BGTaskScheduler only accepts registrations made before launch finishes.
        TeleDriveIos.shared.registerBackgroundTasks()
        return true
    }
}

@main
struct TeleDriveApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var appDelegate
    @Environment(\.scenePhase) private var scenePhase

    var body: some Scene {
        WindowGroup {
            ComposeRootView()
                .ignoresSafeArea()
                .onOpenURL { url in
                    // "Open in TeleDrive" hands over a copy in the Inbox folder.
                    guard url.isFileURL else { return }
                    TeleDriveIos.shared.openFiles(paths: [url.path])
                }
        }
        .onChange(of: scenePhase) { phase in
            if phase == .active {
                TeleDriveIos.shared.onBecameActive()
            }
        }
    }
}

struct ComposeRootView: UIViewControllerRepresentable {
    func makeUIViewController(context: Context) -> UIViewController {
        TeleDriveIosKt.MainViewController()
    }

    func updateUIViewController(_ uiViewController: UIViewController, context: Context) {}
}
