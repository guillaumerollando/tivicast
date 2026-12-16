import UIKit
import UniformTypeIdentifiers

/// « Partager → Tivicast » depuis une autre appli (Safari, une appli vidéo, Photos, Fichiers) : comme « Caster sur la
/// télé » d'Android. Le lien (ou la vidéo, copiée dans le dossier commun) est confié à l'appli, qui s'ouvre et le lance.
final class ShareViewController: UIViewController {
    static let group = "group.com.rollandostudio.universaltvcast"

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = UIColor(red: 0x0F / 255, green: 0x11 / 255, blue: 0x15 / 255, alpha: 1)
        let spinner = UIActivityIndicatorView(style: .large)
        spinner.color = UIColor(red: 1, green: 0xB8 / 255, blue: 0x6B / 255, alpha: 1)
        spinner.translatesAutoresizingMaskIntoConstraints = false
        view.addSubview(spinner)
        NSLayoutConstraint.activate([spinner.centerXAnchor.constraint(equalTo: view.centerXAnchor),
                                     spinner.centerYAnchor.constraint(equalTo: view.centerYAnchor)])
        spinner.startAnimating()
        Task { await handle() }
    }

    private func handle() async {
        let providers = (extensionContext?.inputItems as? [NSExtensionItem] ?? []).flatMap { $0.attachments ?? [] }
        var payload: [String: String] = [:]
        for p in providers {
            if p.hasItemConformingToTypeIdentifier(UTType.movie.identifier), let url = await copyMovie(p) {
                payload = ["file": url.path, "title": url.deletingPathExtension().lastPathComponent]
                break
            }
            if p.hasItemConformingToTypeIdentifier(UTType.url.identifier),
               let u = try? await p.loadItem(forTypeIdentifier: UTType.url.identifier) as? URL, u.scheme?.hasPrefix("http") == true {
                payload = ["url": u.absoluteString]
                break
            }
            if p.hasItemConformingToTypeIdentifier(UTType.plainText.identifier),
               let t = try? await p.loadItem(forTypeIdentifier: UTType.plainText.identifier) as? String,
               let r = t.range(of: #"https?://\S+"#, options: .regularExpression) {
                payload = ["url": String(t[r])]
                break
            }
        }
        if !payload.isEmpty, let d = UserDefaults(suiteName: Self.group) {
            d.set(payload, forKey: "pending_share")
            d.synchronize()
        }
        openApp(URL(string: "universaltvcast://share")!)
        extensionContext?.completeRequest(returningItems: nil)
    }

    /// La vidéo partagée, copiée dans le dossier commun (l'extension n'y aura plus accès ensuite).
    private func copyMovie(_ p: NSItemProvider) async -> URL? {
        await withCheckedContinuation { cont in
            p.loadFileRepresentation(forTypeIdentifier: UTType.movie.identifier) { url, _ in
                guard let url, let dir = FileManager.default.containerURL(forSecurityApplicationGroupIdentifier: Self.group)?
                    .appendingPathComponent("partage", isDirectory: true) else { cont.resume(returning: nil); return }
                try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
                let dest = dir.appendingPathComponent(String(UUID().uuidString.prefix(8)) + "-" + url.lastPathComponent)
                cont.resume(returning: (try? FileManager.default.copyItem(at: url, to: dest)) != nil ? dest : nil)
            }
        }
    }

    /// Ouvre l'appli (une extension de partage n'a pas d'accès direct : on remonte la chaîne des répondeurs).
    private func openApp(_ url: URL) {
        var r: UIResponder? = self
        while let cur = r {
            if let app = cur as? UIApplication {
                app.open(url, options: [:], completionHandler: nil)
                return
            }
            r = cur.next
        }
    }
}
