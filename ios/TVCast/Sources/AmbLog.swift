import Foundation

/// Petit journal de l'Ambiance, gardé par l'appli (comme `AmbLog` d'Android) : départ, radio, télé partie, arrêt. Il ne
/// quitte le téléphone que dans le mail « Signaler un problème », que la personne relit et envoie elle-même.
/// Fichier : Caches/ambiance-journal.txt, 256 Ko au plus (l'ancien gardé à côté).
enum AmbLog {
    private static let lock = NSLock()
    private static let limit = 256 * 1024
    private static let time: DateFormatter = {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "MM-dd HH:mm:ss"
        return f
    }()

    private static var folder: URL { FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask)[0] }
    private static var file: URL { folder.appendingPathComponent("ambiance-journal.txt") }

    /// Ajoute une ligne ; une adresse y perd ses paramètres et ses identifiants.
    static func add(_ message: String) {
        lock.lock(); defer { lock.unlock() }
        let clean = ProblemReport.scrub(message).replacingOccurrences(of: "\n", with: " ")
        let line = Data((time.string(from: Date()) + "  " + clean + "\n").utf8)
        let fm = FileManager.default
        let size = (try? fm.attributesOfItem(atPath: file.path))?[.size] as? Int ?? 0
        if size > limit {
            let old = folder.appendingPathComponent("ambiance-journal-ancien.txt")
            try? fm.removeItem(at: old)
            try? fm.moveItem(at: file, to: old)
        }
        guard let h = try? FileHandle(forWritingTo: file) else {
            try? line.write(to: file)
            return
        }
        _ = try? h.seekToEnd()
        try? h.write(contentsOf: line)
        try? h.close()
    }

    /// Les [n] dernières lignes (pour le mail « Signaler un problème »).
    static func tail(_ n: Int) -> String {
        lock.lock(); defer { lock.unlock() }
        guard let text = try? String(contentsOf: file, encoding: .utf8) else { return "" }
        return text.split(separator: "\n").suffix(n).joined(separator: "\n")
    }
}
