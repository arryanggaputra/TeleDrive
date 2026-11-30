import UIKit
import UniformTypeIdentifiers

/// Copies shared items into the app group inbox, one folder per share; TeleDrive offers them for
/// upload the next time it comes forward. Text and links go into shared-text.txt.
/// Folder and file names here must match IosPendingShare in the Kotlin code.
final class ShareViewController: UIViewController {

    private let inboxName = "TeleDriveShareInbox"
    private let textFileName = "shared-text.txt"

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        let spinner = UIActivityIndicatorView(style: .large)
        spinner.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(spinner)
        NSLayoutConstraint.activate([
            spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor),
        ])
        spinner.startAnimating()
        Task { await collect() }
    }

    private func collect() async {
        guard
            let group = Bundle.main.object(forInfoDictionaryKey: "TeleDriveAppGroup") as? String,
            let container = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: group)
        else {
            finish(message: "TeleDrive is not set up for sharing.")
            return
        }
        let share = container
            .appendingPathComponent(inboxName, isDirectory: true)
            .appendingPathComponent(
                "\(Int(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString)",
                isDirectory: true
            )
        try? FileManager.default.createDirectory(at: share, withIntermediateDirectories: true)

        var saved = 0
        var texts: [String] = []
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? [])
            .flatMap { $0.attachments ?? [] }
        for provider in providers {
            if provider.hasItemConformingToTypeIdentifier(UTType.fileURL.identifier) ||
                provider.hasItemConformingToTypeIdentifier(UTType.data.identifier) {
                if await copyFile(from: provider, into: share) { saved += 1 }
            } else if provider.hasItemConformingToTypeIdentifier(UTType.url.identifier),
                      let url = try? await provider.loadItem(forTypeIdentifier: UTType.url.identifier) as? URL {
                texts.append(url.absoluteString)
            } else if provider.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
                      let text = try? await provider.loadItem(forTypeIdentifier: UTType.plainText.identifier) as? String {
                texts.append(text)
            }
        }
        if !texts.isEmpty {
            try? texts.joined(separator: "\n")
                .write(to: share.appendingPathComponent(textFileName), atomically: true, encoding: .utf8)
            saved += 1
        }
        if saved == 0 { try? FileManager.default.removeItem(at: share) }
        finish(message: saved == 0 ? "Nothing to save." : "Saved. Open TeleDrive to upload.")
    }

    private func copyFile(from provider: NSItemProvider, into folder: URL) async -> Bool {
        let type = provider.registeredTypeIdentifiers.first { identifier in
            UTType(identifier)?.conforms(to: .data) == true
        } ?? UTType.data.identifier
        return await withCheckedContinuation { continuation in
            // The provided file is removed when the handler returns, so it is copied inside it.
            _ = provider.loadFileRepresentation(forTypeIdentifier: type) { url, _ in
                guard let url else {
                    continuation.resume(returning: false)
                    return
                }
                var target = folder.appendingPathComponent(url.lastPathComponent)
                var counter = 1
                while FileManager.default.fileExists(atPath: target.path) {
                    let base = url.deletingPathExtension().lastPathComponent
                    let ext = url.pathExtension
                    target = folder.appendingPathComponent(
                        ext.isEmpty ? "\(base) (\(counter))" : "\(base) (\(counter)).\(ext)"
                    )
                    counter += 1
                }
                let copied = (try? FileManager.default.copyItem(at: url, to: target)) != nil
                continuation.resume(returning: copied)
            }
        }
    }

    @MainActor
    private func finish(message: String) {
        let alert = UIAlertController(title: nil, message: message, preferredStyle: .alert)
        present(alert, animated: true)
        DispatchQueue.main.asyncAfter(deadline: .now() + 1.0) { [weak self] in
            self?.extensionContext?.completeRequest(returningItems: nil)
        }
    }
}
