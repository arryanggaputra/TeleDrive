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
                    guard url.isFileURL, let copy = copyOpenedFile(url) else { return }
                    TeleDriveIos.shared.openFiles(paths: [copy.path])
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

/**
 * Documents open in place (the Files app lists the app's Documents folder only when they do), so
 * "Open in TeleDrive" hands over the original file, possibly another app's or one in iCloud. It is
 * read under its security scope into a temporary copy, which the importer takes over.
 */
private func copyOpenedFile(_ url: URL) -> URL? {
    let scoped = url.startAccessingSecurityScopedResource()
    defer { if scoped { url.stopAccessingSecurityScopedResource() } }
    let directory = FileManager.default.temporaryDirectory
        .appendingPathComponent("opened-\(UUID().uuidString)", isDirectory: true)
    var copied: URL?
    var coordinationError: NSError?
    NSFileCoordinator().coordinate(readingItemAt: url, options: [], error: &coordinationError) { readable in
        do {
            try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
            let target = directory.appendingPathComponent(url.lastPathComponent)
            try FileManager.default.copyItem(at: readable, to: target)
            copied = target
        } catch {
            NSLog("TeleDrive: could not copy an opened file: \(error.localizedDescription)")
        }
    }
    if let coordinationError {
        NSLog("TeleDrive: could not read an opened file: \(coordinationError.localizedDescription)")
    }
    return copied
}
