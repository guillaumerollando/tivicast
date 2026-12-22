import Foundation
import SwiftUI
import TVCastKit
#if canImport(Darwin)
import Darwin
#endif

// Le réseau de la maison (NAS, ordinateurs, serveurs multimédias), comme `lan/Lan.kt` d'Android : les appareils, les
// éléments d'un dossier, et les petites règles communes (type d'un fichier, ordre naturel, adresse tapée).

/// Un appareil du réseau qui partage des vidéos : serveur multimédia (DLNA) ou ordinateur / NAS (dossiers partagés).
struct LanDevice: Codable, Hashable, Identifiable {
    /// `pc` : un ordinateur avec le programme Tivicast (`host` : son identifiant, voir `PcLink`).
    enum Kind: String, Codable { case mediaServer = "MEDIA_SERVER", share = "SHARE", pc = "PC" }

    var kind: Kind
    var name: String
    var host: String
    /// Port SMB ou HTTP ; -1 : port habituel.
    var port: Int = -1
    var model: String?
    /// Serveur multimédia : adresse de sa description (pour le retrouver sans recherche).
    var location: String?
    /// Dossiers partagés : partage donné à la main (« \\PC\Films »), ouvert sans demander la liste des partages.
    var share: String?
    /// Serveur multimédia déjà décrit (adresse de commande connue).
    var server: MediaServer?

    var key: String { "\(kind.rawValue):\(host):\(port)" }
    var id: String { key }
    /// « 192.168.1.40 » ou « 192.168.1.40:4450 » (port non habituel).
    var address: String { kind == .share && port > 0 && port != 445 ? "\(host):\(port)" : host }

    /// Un serveur multimédia trouvé par le moteur.
    static func of(_ s: MediaServer) -> LanDevice {
        let u = URL(string: s.location)
        return LanDevice(kind: .mediaServer, name: s.name, host: u?.host ?? Http.host(s.controlUrl), port: u?.port ?? -1,
                         model: s.model, location: s.location, share: nil, server: s)
    }
}

/// Un élément d'un dossier : sous-dossier, vidéo, musique ou photo.
struct LanFile: Hashable, Identifiable {
    enum Kind: String, Hashable { case video, audio, photo, other }

    var name: String
    var folder: Bool
    /// Dossier DLNA : son identifiant ; fichier DLNA : son adresse http ; SMB : son chemin depuis le partage ;
    /// PC : « <dossier partagé>/<sous-dossiers> », ou « <identifiant de la vidéo>/<nom> ».
    var ref: String
    var kind: Kind = .other
    var mime: String?
    var size: Int64?
    var duration: Double?
    var thumb: String?
    var device: LanDevice?
    /// Date de modification, pour « ajoutés récemment ».
    var date: Date?

    var id: String { (folder ? "d:" : "f:") + ref }
    var base: String { Lan.base(name) }
}

/// Une vidéo prête à lancer, avec ce qu'Android garde dans `Media` (saison, épisode, suivant, reprise).
struct LanMedia: Hashable {
    var url: String
    var title: String
    var mime: String?
    var fileName: String?
    var poster: String?
    var backdrop: String?
    var logo: String?
    var season: Int?
    var episode: Int?
    var nextUrl: String?
    var startSec: Double = 0

    /// Ce que lit le contrôleur. Une image prise sur un partage (smb://) ne passe pas : la télé ne saurait pas la lire.
    var item: MediaItem {
        // L'image large d'abord, comme Android : l'écran Lecture et « Reprendre » sont des cadres 16:9.
        let img = [backdrop, poster].compactMap { $0 }.first { $0.hasPrefix("http") }
        return MediaItem(url: url, title: title, image: img, logo: logo?.hasPrefix("http") == true ? logo : nil,
                         season: season, episode: episode, mime: mime, startAt: startSec)
    }
}

enum Lan {
    static let videoExt: Set<String> = ["mp4", "m4v", "mkv", "webm", "ts", "m2ts", "mts", "avi", "mov", "wmv", "flv", "mpg", "mpeg", "vob", "3gp", "ogv", "divx"]
    static let audioExt: Set<String> = ["mp3", "m4a", "aac", "flac", "ogg", "opus", "wav", "wma", "alac", "aiff"]
    static let photoExt: Set<String> = ["jpg", "jpeg", "png", "heic", "heif", "webp", "gif", "bmp"]

    /// Extension en minuscules (« mkv »), vide s'il n'y en a pas.
    static func ext(_ name: String) -> String {
        guard let dot = name.lastIndex(of: ".") else { return "" }
        return String(name[name.index(after: dot)...]).lowercased()
    }

    /// Le nom sans l'extension, en minuscules.
    static func base(_ name: String) -> String {
        guard let dot = name.lastIndex(of: ".") else { return name.lowercased() }
        return String(name[..<dot]).lowercased()
    }

    static func kindOf(_ mime: String?, _ name: String) -> LanFile.Kind {
        let m = mime?.lowercased()
        let typed = m.flatMap { $0.contains("/") && $0 != "application/octet-stream" ? $0 : nil }
        if let t = typed {
            if t.hasPrefix("video/") || t.contains("mpegurl") { return .video }
            if t.hasPrefix("audio/") { return .audio }
            if t.hasPrefix("image/") { return .photo }
        }
        let e = ext(name)
        if videoExt.contains(e) { return .video }
        if audioExt.contains(e) { return .audio }
        if photoExt.contains(e) { return .photo }
        return .other
    }

    /// Type d'un fichier d'après son nom (les dossiers partagés ne le donnent pas).
    static func mimeOf(_ name: String) -> String {
        let e = ext(name)
        switch e {
        case "jpg", "jpeg": return "image/jpeg"
        case "png", "webp", "gif", "bmp", "heic", "heif": return "image/\(e)"
        case "wmv": return "video/x-ms-wmv"
        case "flv": return "video/x-flv"
        case "mpg", "mpeg", "vob": return "video/mpeg"
        case "3gp": return "video/3gpp"
        case "m4v": return "video/mp4"
        case "ogv": return "video/ogg"
        case "ogg", "opus": return "audio/ogg"
        case "wav": return "audio/wav"
        default:
            if videoExt.contains(e) || audioExt.contains(e) { return Media.guessMime("x.\(e)") }
            return "application/octet-stream"
        }
    }

    /// Par nom, les nombres dans l'ordre naturel (« Épisode 2 » avant « Épisode 10 »).
    static func natural(_ a: String, _ b: String) -> Bool {
        a.localizedStandardCompare(b) == .orderedAscending
    }

    /// Dossiers d'abord, puis par nom (ordre naturel).
    static func ordered(_ a: LanFile, _ b: LanFile) -> Bool {
        if a.folder != b.folder { return a.folder }
        return natural(a.name, b.name)
    }

    /// Partage indiqué après l'adresse (« \\PC-SALON\Films », « 192.168.1.40/Films ») ; nil s'il n'y en a pas.
    static func parseShare(_ input: String) -> String? {
        var s = input.trimmingCharacters(in: .whitespaces)
        if s.lowercased().hasPrefix("smb://") { s.removeFirst(6) }
        while s.hasPrefix("\\") || s.hasPrefix("/") { s.removeFirst() }
        let parts = s.replacingOccurrences(of: "\\", with: "/").components(separatedBy: "/")
        guard parts.count > 1 else { return nil }
        let share = parts[1].trimmingCharacters(in: .whitespaces)
        return share.isEmpty ? nil : share
    }

    /// « 192.168.1.40:4450 » → (« 192.168.1.40 », 4450) ; « \\PC-SALON\Films » → (« PC-SALON », -1).
    static func parseAddress(_ input: String) -> (host: String, port: Int)? {
        var s = input.trimmingCharacters(in: .whitespaces)
        for p in ["smb://", "http://"] where s.lowercased().hasPrefix(p) { s.removeFirst(p.count) }
        while s.hasPrefix("\\") || s.hasPrefix("/") { s.removeFirst() }
        s = s.components(separatedBy: "/").first ?? ""
        s = s.components(separatedBy: "\\").first ?? ""
        if s.isEmpty || s.contains(" ") { return nil }
        if let colon = s.lastIndex(of: ":"), let port = Int(s[s.index(after: colon)...]) {
            return (String(s[..<colon]), port)
        }
        return (s, -1)
    }

    static func isIPv4(_ host: String) -> Bool {
        let p = host.split(separator: ".")
        return p.count == 4 && p.allSatisfy { Int($0).map { (0...255).contains($0) } ?? false }
    }

    /// Adresse IPv4 d'un nom (« nas.local », « PC-SALON ») ; l'adresse telle quelle si c'en est déjà une.
    static func resolve(_ host: String) -> String? {
        if isIPv4(host) { return host }
        var hints = addrinfo()
        hints.ai_family = AF_INET
        hints.ai_socktype = SOCK_STREAM
        var res: UnsafeMutablePointer<addrinfo>?
        guard getaddrinfo(host, nil, &hints, &res) == 0, let first = res else { return nil }
        defer { freeaddrinfo(res) }
        var buf = [CChar](repeating: 0, count: Int(NI_MAXHOST))
        guard getnameinfo(first.pointee.ai_addr, first.pointee.ai_addrlen, &buf, socklen_t(buf.count), nil, 0, NI_NUMERICHOST) == 0 else { return nil }
        return String(cString: buf)
    }

    /// Le port répond-il ? (le nom est d'abord traduit en adresse).
    static func portOpen(_ host: String, _ port: Int, timeoutMs: Int32 = 400) -> Bool {
        guard let ip = resolve(host) else { return false }
        return LocalNet.portOpen(ip, port, timeoutMs: timeoutMs)
    }
}

// MARK: - Expressions régulières

/// Une expression régulière (NSRegularExpression) et ses usages courants.
struct LanRx: @unchecked Sendable {
    let re: NSRegularExpression
    init(_ pattern: String, _ options: NSRegularExpression.Options = []) {
        re = try! NSRegularExpression(pattern: pattern, options: options)
    }
    private func all(of s: String) -> NSRange { NSRange(s.startIndex..., in: s) }
    func first(_ s: String) -> NSTextCheckingResult? { re.firstMatch(in: s, range: all(of: s)) }
    func matches(_ s: String) -> [NSTextCheckingResult] { re.matches(in: s, range: all(of: s)) }
    func test(_ s: String) -> Bool { first(s) != nil }
    func replace(_ s: String, _ template: String) -> String {
        re.stringByReplacingMatches(in: s, range: all(of: s), withTemplate: template)
    }
    /// Le groupe [i] d'une correspondance, nil s'il n'a rien pris.
    static func group(_ m: NSTextCheckingResult, _ i: Int, in s: String) -> String? {
        guard i < m.numberOfRanges, let r = Range(m.range(at: i), in: s) else { return nil }
        return String(s[r])
    }
    static func start(_ m: NSTextCheckingResult, in s: String) -> String.Index? { Range(m.range, in: s)?.lowerBound }
}

// MARK: - Ce que dit le nom d'un fichier

/// Titre, année, saison et épisode tirés d'un nom de fichier (`SubtitleFinder.parse` d'Android, mêmes règles).
enum FileName {
    struct Parsed: Hashable {
        var title: String
        var year: Int?
        var season: Int?
        var episode: Int?
        var isSeries: Bool { season != nil && episode != nil }
    }

    private static let sep = LanRx("[._]+")
    private static let ep = LanRx("(?i)\\bS(\\d{1,2})[ ._-]?E(\\d{1,3})(?:v\\d)?\\b|\\b(\\d{1,2})x(\\d{2})\\b")
    private static let anime = LanRx("(?i)^(.+?)(?:\\s+(?:S(\\d{1,2})|Season\\s*(\\d{1,2})|(\\d{1,2})(?:st|nd|rd|th)\\s+Season))?" +
                                     "\\s*(?:-\\s*|\\s(?:E|Ep|Episode)\\.?\\s*)(\\d{1,4})(?:v\\d)?(?=\\s|$)")
    private static let year = LanRx("\\b(19[3-9]\\d|20[0-4]\\d)\\b")
    private static let noise = LanRx("(?i)\\b(2160p|1080p|720p|480p|4k|uhd|hdr\\d*|dv|bluray|blu-ray|brrip|bdrip|web[- ]?dl|webrip|web|hdtv|dvdrip|remux|" +
                                     "x26[45]|h\\.?26[45]|hevc|avc|aac\\d?(\\.\\d)?|ac3|eac3|ddp?\\d?(\\.\\d)?|dts(-hd)?|atmos|truehd|10bit|8bit|" +
                                     "multi|vff|vfq|vf|vostfr|french|truefrench|english|subbed|proper|repack|extended|imax|internal|complete)\\b.*$")
    private static let notExt = LanRx("(?i)^s\\d+e\\d+$|^\\d+$")
    private static let yearInBrackets = LanRx("[(\\[]((?:19|20)\\d\\d)[)\\]]")
    private static let brackets = LanRx("\\[[^\\]]*\\]|\\([^)]*\\)")
    private static let oldYearInBrackets = LanRx("[(\\[](1[89]\\d\\d)[)\\]]")
    private static let spaces = LanRx("\\s+")

    static func parse(_ fileName: String) -> Parsed {
        let name0 = fileName.components(separatedBy: "/").last ?? fileName
        let ext: String = name0.lastIndex(of: ".").map { String(name0[name0.index(after: $0)...]) } ?? ""
        let looksExt = (2...4).contains(ext.count) && ext.allSatisfy { $0.isLetter || $0.isNumber } && !notExt.test(ext)
        var base = looksExt ? String(name0[..<name0.lastIndex(of: ".")!]) : name0
        if base.count < 3 { base = fileName }
        var clean = sep.replace(base, " ")
        clean = yearInBrackets.replace(clean, " $1 ")
        clean = brackets.replace(clean, " ")
        clean = spaces.replace(clean, " ").trimmingCharacters(in: .whitespaces)
        var title = clean
        var season: Int?
        var episode: Int?
        if let m = ep.first(clean) {
            season = Int(LanRx.group(m, 1, in: clean) ?? LanRx.group(m, 3, in: clean) ?? "")
            episode = Int(LanRx.group(m, 2, in: clean) ?? LanRx.group(m, 4, in: clean) ?? "")
            if let s = LanRx.start(m, in: clean) { title = String(clean[..<s]) }
        } else if let a = anime.first(clean), let n = Int(LanRx.group(a, 5, in: clean) ?? ""), (1...1899).contains(n) {
            title = LanRx.group(a, 1, in: clean) ?? clean
            season = [2, 3, 4].lazy.compactMap { Int(LanRx.group(a, $0, in: clean) ?? "") }.first ?? 1
            episode = n
        }
        var y: NSTextCheckingResult? = year.matches(title).last
        // Une année entre parenthèses est sûre, même ancienne : « Le Cabinet du docteur Caligari (1919) ».
        if y == nil, let old = oldYearInBrackets.matches(base).last, let py = LanRx.group(old, 1, in: base) {
            y = LanRx("\\b\(py)\\b").matches(title).last
        }
        var yearValue: Int?
        if let m = y {
            yearValue = Int(LanRx.group(m, 0, in: title) ?? "")
            if let s = LanRx.start(m, in: title), s > title.startIndex { title = String(title[..<s]) }
        }
        title = noise.replace(title, "")
        title = spaces.replace(title, " ").trimmingCharacters(in: CharacterSet(charactersIn: " -"))
        return Parsed(title: title.isEmpty ? clean : title, year: yearValue, season: season, episode: episode)
    }
}

// MARK: - Textes et règles communes

enum LanText {
    /// « Amélie » → « amelie » : sans accents, en minuscules (pour chercher et comparer).
    static func fold(_ s: String) -> String {
        s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased()
    }

    /// Nom d'un genre (code de l'annuaire, « Sci-Fi ») dans la langue de l'appli.
    static func genre(_ code: String) -> String {
        let keys: [String: String] = [
            "action": "genre_action", "adventure": "genre_adventure", "animation": "genre_animation",
            "biography": "genre_biography", "comedy": "genre_comedy", "crime": "genre_crime",
            "documentary": "genre_documentary", "drama": "genre_drama", "family": "genre_family",
            "fantasy": "genre_fantasy", "history": "genre_history", "horror": "genre_horror", "music": "genre_music",
            "musical": "genre_musical", "mystery": "genre_mystery", "romance": "genre_romance", "scifi": "genre_scifi",
            "sport": "genre_sport", "thriller": "genre_thriller", "war": "genre_war", "western": "genre_western",
        ]
        let k = code.replacingOccurrences(of: "-", with: "").replacingOccurrences(of: " ", with: "").lowercased()
        return keys[k].map { tr($0) } ?? code
    }

    /// Durée d'un film ou d'un épisode : « 1 h 05 », « 45 min » ; nil sous une minute.
    static func runtime(_ sec: Double?) -> String? {
        guard let sec else { return nil }
        let m = Int(sec / 60)
        if m < 1 { return nil }
        return m >= 60 ? tr("detail_hm", m / 60, m % 60) : tr("detail_m", m)
    }

    /// Note sur 10 (certaines sources la donnent sur 100) ; nil si absente ou nulle.
    static func ratingValue(_ r: Double?) -> Double? {
        guard let r, r > 0 else { return nil }
        return r > 10 ? r / 10 : r
    }

    /// « ★ 7,4 ».
    static func rating(_ r: Double) -> String {
        "★ " + String(format: "%.1f", locale: Locale.current, ratingValue(r) ?? r)
    }

    static func size(_ bytes: Int64) -> String {
        ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
    }
}

/// La règle de reprise commune (`data/Resume.kt`) : 5 s avant l'arrêt ; avant 30 s ou fini : du début.
enum ResumeRule {
    static let back = 5.0
    static let min = 30.0

    static func at(_ pos: Double, _ dur: Double, finished: Bool) -> Double {
        finished || pos < min ? 0 : pos - back
    }

    /// Fini, ou presque (le générique) : 5 minutes avant la fin d'un film, environ 8 % pour un épisode.
    static func finished(_ pos: Double, _ dur: Double, done: Bool) -> Bool {
        done || (dur > 60 && pos >= dur - Swift.min(300, dur * 0.08))
    }
}

/// Une petite file d'attente : au plus [max] demandes à la fois (TMDB, réseau).
actor LanGate {
    private let max: Int
    private var running = 0
    init(_ max: Int) { self.max = max }

    func run<T>(_ body: @Sendable () async throws -> T) async rethrows -> T {
        while running >= max { try? await Task.sleep(nanoseconds: 40_000_000) }
        running += 1
        defer { running -= 1 }
        return try await body()
    }
}

/// Navigation propre au réseau : ouvrir l'écran Réseau directement dans un dossier (favori de l'accueil, série).
@MainActor
final class LanNav: ObservableObject {
    static let shared = LanNav()
    /// Dossier à ouvrir à la prochaine apparition de l'écran Réseau.
    @Published var pendingFolder: LanStore.Folder?
    /// QR code d'un ordinateur lu par l'appareil photo (lien « tivicast://pair?… ») : à relier à l'écran Réseau.
    @Published var pendingInvite: PcInvite?

    /// Lien « tivicast://pair?… » ouvert par l'appareil photo : l'écran Réseau propose de relier ce PC.
    func open(_ url: URL) {
        guard url.scheme == "tivicast", let i = PcInvite.parse(url.absoluteString) else { return }
        pendingInvite = i
        Nav.shared.showNetwork = true
    }

    func open(_ f: LanStore.Folder) {
        pendingFolder = f
        Nav.shared.showNetwork = true
    }
}
