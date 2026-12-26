import Foundation
import AVFoundation
import TVCastKit

/// « Ma musique » pour l'ambiance (comme `MyMusic` d'Android) : des morceaux choisis dans l'appli Fichiers, lus dans le
/// désordre et en boucle. Ils sont copiés dans l'appli (iOS ne garantit pas l'accès au fichier d'origine au lancement
/// suivant), dans un dossier à part : ni dans la sauvegarde de l'appli, ni dans celle d'iCloud.
@MainActor
final class MyMusic: ObservableObject {
    static let shared = MyMusic()

    struct Track: Codable, Hashable, Identifiable, Sendable {
        /// Nom du fichier copié (le dossier de l'appli change de place à chaque mise à jour).
        let file: String
        /// « Artiste - Titre » d'après les balises, sinon le nom du fichier.
        let name: String
        /// Nom d'origine et taille : le même morceau n'est ajouté qu'une fois.
        let origin: String
        var id: String { file }
    }

    static let max = 300
    private static let key = "amb_music"

    @Published private(set) var tracks: [Track] = []
    /// Copie en cours des morceaux choisis.
    @Published private(set) var importing = false

    nonisolated static var folder: URL {
        FileManager.default.urls(for: .libraryDirectory, in: .userDomainMask)[0].appendingPathComponent("MaMusique", isDirectory: true)
    }

    init() {
        guard let data = UserDefaults.standard.data(forKey: Self.key),
              let list = try? JSONDecoder().decode([Track].self, from: data) else { return }
        // Réglages repris d'une sauvegarde (autre iPhone) : les morceaux n'y sont pas.
        tracks = list.filter { FileManager.default.fileExists(atPath: Self.folder.appendingPathComponent($0.file).path) }
    }

    private func save(_ list: [Track]) {
        tracks = list
        if let data = try? JSONEncoder().encode(list) { UserDefaults.standard.set(data, forKey: Self.key) }
    }

    /// Ajoute les morceaux choisis (300 au plus).
    func add(_ urls: [URL]) async {
        guard !urls.isEmpty, !importing else { return }
        importing = true
        defer { importing = false }
        var known = Set(tracks.map(\.origin))
        for u in urls where tracks.count < Self.max {
            guard let t = await Self.copy(u, known: known) else { continue }
            known.insert(t.origin)
            save(tracks + [t])
        }
    }

    func clear() {
        save([])
        try? FileManager.default.removeItem(at: Self.folder)
    }

    /// Le son de la musique choisie, à brancher comme une radio ; nil si aucun morceau n'est lisible.
    func feed() async -> MusicFeed? {
        let list = tracks
        return await Task.detached(priority: .userInitiated) { MusicFeed.open(list) }.value
    }

    private nonisolated static func copy(_ u: URL, known: Set<String>) async -> Track? {
        let scoped = u.startAccessingSecurityScopedResource()
        defer { if scoped { u.stopAccessingSecurityScopedResource() } }
        let fm = FileManager.default
        let size = (try? u.resourceValues(forKeys: [.fileSizeKey]))?.fileSize ?? 0
        let origin = "\(u.lastPathComponent)|\(size)"
        guard !known.contains(origin) else { return nil }
        // Format qu'iOS ne lit pas, ou morceau protégé : laissé de côté.
        guard let probe = try? AVAudioFile(forReading: u), probe.length > 0 else { return nil }
        try? fm.createDirectory(at: folder, withIntermediateDirectories: true)
        var dir = folder
        var values = URLResourceValues()
        values.isExcludedFromBackup = true
        try? dir.setResourceValues(values)
        let ext = u.pathExtension.isEmpty ? "m4a" : u.pathExtension.lowercased()
        let file = UUID().uuidString + "." + ext
        let dest = folder.appendingPathComponent(file)
        do { try fm.copyItem(at: u, to: dest) } catch { return nil }
        let title = await label(dest)
        return Track(file: file, name: title ?? u.deletingPathExtension().lastPathComponent, origin: origin)
    }

    private nonisolated static func label(_ u: URL) async -> String? {
        guard let items = try? await AVURLAsset(url: u).load(.commonMetadata) else { return nil }
        let title = await text(items, .commonIdentifierTitle)
        let artist = await text(items, .commonIdentifierArtist)
        if title.isEmpty { return nil }
        return artist.isEmpty ? title : artist + " - " + title
    }

    private nonisolated static func text(_ items: [AVMetadataItem], _ id: AVMetadataIdentifier) async -> String {
        guard let item = AVMetadataItem.metadataItems(from: items, filteredByIdentifier: id).first,
              let value = try? await item.load(.stringValue) else { return "" }
        return value.trimmingCharacters(in: .whitespacesAndNewlines)
    }
}

/// Le son de « Ma musique », en continu vers la vidéo en direct : chaque fichier est décodé par iOS, puis converti en AAC
/// 48 kHz stéréo comme une radio, calé sur l'horloge de la vidéo.
final class MusicFeed: @unchecked Sendable {
    /// Fréquence du son envoyé (pour l'analyse des visualiseurs).
    static let rate = 48_000

    var onTitle: (@Sendable (String) -> Void)?
    /// Chaque trame AAC envoyée (pour l'analyse du son des visualiseurs).
    var onFrame: (@Sendable (Data) -> Void)?

    private let tracks: [MyMusic.Track]
    private let lock = NSLock()
    private var ended = false

    private init(tracks: [MyMusic.Track]) { self.tracks = tracks }

    /// nil si aucun morceau ne se laisse lire.
    static func open(_ tracks: [MyMusic.Track]) -> MusicFeed? {
        let readable = tracks.contains { (t: MyMusic.Track) -> Bool in
            guard let f = Self.file(t) else { return false }
            return f.length > 0
        }
        return readable ? MusicFeed(tracks: tracks) : nil
    }

    private static func file(_ t: MyMusic.Track) -> AVAudioFile? {
        try? AVAudioFile(forReading: MyMusic.folder.appendingPathComponent(t.file))
    }

    var stopped: Bool { lock.lock(); defer { lock.unlock() }; return ended }
    func stop() { lock.lock(); ended = true; lock.unlock() }

    /// Lit les morceaux dans le désordre, en boucle, jusqu'à l'arrêt. [clock] : instant présent de la vidéo (90 kHz),
    /// négatif tant qu'elle n'a pas commencé.
    func run(into live: LiveStream, clock: @escaping @Sendable () -> Int64) async {
        while clock() < 0 && !stopped && live.running { try? await Task.sleep(nanoseconds: 40_000_000) }
        let aac = AacTranscoder()
        var at = -1.0
        while !stopped && live.running {
            var sent = false
            for t in tracks.shuffled() {
                if stopped || !live.running { return }
                guard let f = Self.file(t), f.length > 0 else { continue }
                onTitle?(t.name)
                if await play(f, into: live, aac: aac, at: &at, clock: clock) { sent = true }
            }
            // Plus rien de lisible (fichiers effacés) : on ne tourne pas à vide.
            if !sent { return }
        }
    }

    /// Un morceau ; faux si rien n'a pu en être lu. [at] : instant du prochain échantillon (90 kHz).
    private func play(_ f: AVAudioFile, into live: LiveStream, aac: AacTranscoder, at: inout Double,
                      clock: @Sendable () -> Int64) async -> Bool {
        guard let buf = AVAudioPCMBuffer(pcmFormat: f.processingFormat, frameCapacity: 4096) else { return false }
        let hz = f.processingFormat.sampleRate
        var sent = false
        while f.framePosition < f.length && !stopped && live.running {
            do { try f.read(into: buf) } catch { return sent }
            guard buf.frameLength > 0, hz > 0 else { return sent }
            let now = clock()
            if at < Double(now - 27_000) { at = Double(Swift.max(now + 18_000, live.audioEnd)) }
            for (frame, p) in aac.push(pcm: buf, pts: Int64(at)) {
                live.audio(frame, pts: p)
                onFrame?(frame)
            }
            at += Double(buf.frameLength) * 90_000 / hz
            live.audioEnd = Int64(at)
            sent = true
            // Pas plus de 1,5 s d'avance sur l'image.
            let ahead = Int64(at) - clock()
            if ahead > 135_000 { try? await Task.sleep(nanoseconds: UInt64((ahead - 90_000) * 1_000_000 / 90)) }
        }
        return sent
    }
}
