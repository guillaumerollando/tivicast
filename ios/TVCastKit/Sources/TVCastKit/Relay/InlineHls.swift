import Foundation
import Crypto
import _CryptoExtras

/// Listes HLS fabriquées dans la page (même logique que `buildInline` de `VideoSniffer.kt`, retour du 22/12, pervtube.net) :
/// le lecteur intégré (xtremestream…) monte sa liste maîtresse dans un Blob (blob:), ses variantes sont des adresses
/// `data:`, et il chiffre lui-même ses morceaux (AES-128-CBC, vecteur = numéro du morceau, comme en HLS) sans
/// « #EXT-X-KEY » dans la liste ; la clé est donnée au navigateur (crypto.subtle.importKey). Rien ne passe sur le réseau.
///
/// L'appli en fait une liste HLS ordinaire servie par le relais : adresses des morceaux absolues, et, si les morceaux sont
/// chiffrés, la clé (servie elle aussi par le relais) ajoutée avant le premier « #EXTINF », après vérification sur le
/// début du premier morceau. Les listes du relais se citent entre elles par un chemin sans hôte (« /x/x3/index.m3u8 ») :
/// elles restent justes si l'adresse du téléphone sur le Wi-Fi change.
public enum InlineHls {
    public struct Result: Sendable, Equatable {
        /// Chemin de la liste à lire, sur le relais (à préfixer par `RelayServer.baseUrl()`).
        public let path: String
        /// Durée totale (0 si inconnue ou direct).
        public let duration: Double
        /// Morceaux chiffrés par la page : la clé a été ajoutée.
        public let keyed: Bool
    }

    /// Fabrique la liste à servir. [referer] : adresse du cadre qui a fait la liste (base des adresses relatives) ;
    /// [fetchHead] : début du morceau (≈ 4 Ko), nil s'il est illisible ; [put] : inscrit des octets sur le relais
    /// (contenu, type, nom) et renvoie leur chemin. Nil : rien à proposer (pas de morceaux, chiffrés sans clé valide…).
    public static func build(text: String, referer: String, key: Data?,
                             fetchHead: (String) async -> Data?,
                             put: (Data, String, String) -> String) async -> Result? {
        var keyPath: String?
        var duration = 0.0

        func media(_ t: String) async -> String? {
            guard t.contains("#EXTINF") else { return nil }
            let lines = absolute(t, base: referer)
            if t.contains("#EXT-X-KEY") { return lines.joined(separator: "\n") }
            let seq = mediaSequence(lines)
            guard let first = lines.first(where: { $0.hasPrefix("http") }), let head = await fetchHead(first) else { return nil }
            if looksLikeMedia(head) { return lines.joined(separator: "\n") }
            // Illisibles tels quels : chiffrés par la page. Sans sa clé (pas encore là), ou si elle ne va pas : rien.
            guard let key, decryptsTo(head, key: key, seq: seq) else { return nil }
            let k = keyPath ?? put(key, "application/octet-stream", "key.bin")
            keyPath = k
            return insertKey(lines, uri: k).joined(separator: "\n")
        }
        func noteDuration(_ m: String) {
            if duration == 0, m.contains("#EXT-X-ENDLIST") { duration = Hls.parseMedia(m, base: referer, splitAudio: false).duration }
        }

        let path: String
        if text.contains("#EXT-X-STREAM-INF") {
            var n = 0
            var out: [String] = []
            for l in splitLines(text) {
                let t = l.trimmingCharacters(in: .whitespaces)
                if t.hasPrefix("data:") {
                    guard let variant = decodeDataUrl(t), let m = await media(variant) else { out.append(l); continue }
                    noteDuration(m)
                    n += 1
                    out.append(put(Data(m.utf8), "application/vnd.apple.mpegurl", "index.m3u8"))
                } else if !t.isEmpty && !t.hasPrefix("#") {
                    out.append(Http.resolve(referer, t))
                } else {
                    out.append(l)
                }
            }
            guard n > 0 else { return nil }
            path = put(Data(out.joined(separator: "\n").utf8), "application/vnd.apple.mpegurl", "master.m3u8")
        } else {
            guard let m = await media(text) else { return nil }
            noteDuration(m)
            path = put(Data(m.utf8), "application/vnd.apple.mpegurl", "master.m3u8")
        }
        return Result(path: path, duration: duration, keyed: keyPath != nil)
    }

    static func splitLines(_ t: String) -> [String] {
        t.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline).map(String.init)
    }

    /// Les lignes de la liste, adresses (morceaux, URI="…" des balises) rendues absolues par rapport à [base].
    static func absolute(_ t: String, base: String) -> [String] {
        splitLines(t).map { l in
            let s = l.trimmingCharacters(in: .whitespaces)
            if s.isEmpty { return l }
            if !s.hasPrefix("#") { return Http.resolve(base, s) }
            guard let r = s.range(of: "URI=\""), let end = s[r.upperBound...].firstIndex(of: "\"") else { return s }
            let uri = String(s[r.upperBound..<end])
            if uri.hasPrefix("data:") { return s }
            return s.replacingCharacters(in: r.upperBound..<end, with: Http.resolve(base, uri))
        }
    }

    static func mediaSequence(_ lines: [String]) -> Int {
        lines.first { $0.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") }
            .flatMap { Int($0.dropFirst("#EXT-X-MEDIA-SEQUENCE:".count).trimmingCharacters(in: .whitespaces)) } ?? 0
    }

    /// « #EXT-X-KEY:METHOD=AES-128,URI="[uri]" » juste avant le premier « #EXTINF ».
    static func insertKey(_ lines: [String], uri: String) -> [String] {
        guard let at = lines.firstIndex(where: { $0.hasPrefix("#EXTINF") }) else { return lines }
        var out = lines
        out.insert("#EXT-X-KEY:METHOD=AES-128,URI=\"\(uri)\"", at: at)
        return out
    }

    /// Contenu d'une adresse `data:` (base64 ou texte encodé « %xx »).
    public static func decodeDataUrl(_ u: String) -> String? {
        guard u.hasPrefix("data:"), let comma = u.firstIndex(of: ",") else { return nil }
        let meta = u[..<comma]
        let data = String(u[u.index(after: comma)...])
        if meta.hasSuffix(";base64") {
            // Base64 sans bourrage final, ou en variante pour adresses (« - » et « _ ») : accepté aussi.
            var b = data.replacingOccurrences(of: "-", with: "+").replacingOccurrences(of: "_", with: "/")
                .filter { !$0.isWhitespace }
            if b.count % 4 != 0 { b += String(repeating: "=", count: 4 - b.count % 4) }
            return Data(base64Encoded: b).map { String(decoding: $0, as: UTF8.self) }
        }
        return data.removingPercentEncoding ?? data
    }

    /// Le début [b] du premier morceau, illisible tel quel, est-il chiffré avec cette clé (AES-128-CBC, vecteur = numéro
    /// du morceau) ? Oui s'il devient une vidéo une fois déchiffré.
    public static func decryptsTo(_ b: Data, key: Data, seq: Int) -> Bool {
        guard b.count >= 32, key.count == 16 else { return false }
        var iv = [UInt8](repeating: 0, count: 8)
        withUnsafeBytes(of: UInt64(seq).bigEndian) { iv.append(contentsOf: $0) }
        let n = b.count / 16 * 16
        guard let civ = try? AES._CBC.IV(ivBytes: iv),
              let plain = try? AES._CBC.decrypt(b.prefix(n), using: SymmetricKey(data: key), iv: civ, noPadding: true) else { return false }
        return looksLikeMedia(plain)
    }

    /// Début d'une vidéo ou d'un son : MPEG-TS (0x47 tous les 188 octets), MP4 (boîte ftyp, styp, moof, sidx, moov),
    /// AAC (ADTS) ou ID3.
    public static func looksLikeMedia(_ d: Data) -> Bool {
        let b = [UInt8](d.prefix(200))
        guard !b.isEmpty else { return false }
        if b[0] == 0x47 && (b.count < 189 || b[188] == 0x47) { return true }
        if b.count >= 8, let box = String(bytes: b[4..<8], encoding: .isoLatin1),
           ["ftyp", "styp", "moof", "sidx", "moov"].contains(box) { return true }
        guard b.count >= 3 else { return false }
        return (b[0] == 0xFF && (b[1] & 0xF0) == 0xF0) || (b[0] == 0x49 && b[1] == 0x44 && b[2] == 0x33)
    }

    /// Clé donnée par la page, en hexadécimal (32 caractères) → 16 octets.
    public static func key(hex: String) -> Data? {
        let h = hex.lowercased()
        guard h.count == 32, h.allSatisfy({ $0.isHexDigit }) else { return nil }
        var out = Data()
        var i = h.startIndex
        while i < h.endIndex {
            let j = h.index(i, offsetBy: 2)
            guard let v = UInt8(h[i..<j], radix: 16) else { return nil }
            out.append(v)
            i = j
        }
        return out
    }
}
