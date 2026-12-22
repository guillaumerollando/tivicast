import Foundation
import Crypto
import _CryptoExtras

/// Lecture des listes de lecture HLS (.m3u8). Même logique que `proxy/Hls.kt`.
public enum Hls {
    public struct Key: Sendable, Hashable {
        public let method: String
        public let uri: String?
        public let iv: [UInt8]?
    }

    /// Un morceau de la vidéo ; [range] : plage d'octets dans un fichier commun (EXT-X-BYTERANGE).
    public struct Seg: Sendable {
        public let url: String
        public let duration: Double
        public let seq: Int
        public let key: Key?
        public let map: String?
        public let range: String?
        public let mapRange: String?
        public let discontinuity: Bool
        var mapId: String? { map.map { $0 + (mapRange.map { "#" + $0 } ?? "") } }
    }

    public struct Plan: Sendable {
        public let url: String
        public let segs: [Seg]
        public let endList: Bool
        public let targetDuration: Double
        public let fmp4: Bool
        /// Le son est dans une piste à part (le flux continu n'aurait pas de son sans recollage).
        public let splitAudio: Bool
        public let encryptedSample: Bool
        public var duration: Double { segs.reduce(0) { $0 + $1.duration } }
    }

    public static func attrs(_ s: String) -> [String: String] {
        var out: [String: String] = [:]
        var i = s.startIndex
        while i < s.endIndex {
            guard let eq = s[i...].firstIndex(of: "=") else { break }
            let name = s[i..<eq].trimmingCharacters(in: CharacterSet(charactersIn: ", "))
            var j = s.index(after: eq)
            var value: Substring
            if j < s.endIndex && s[j] == "\"" {
                let start = s.index(after: j)
                let end = s[start...].firstIndex(of: "\"") ?? s.endIndex
                value = s[start..<end]
                j = end < s.endIndex ? s.index(after: end) : end
            } else {
                let end = s[j...].firstIndex(of: ",") ?? s.endIndex
                value = s[j..<end]
                j = end
            }
            out[name] = value.trimmingCharacters(in: .whitespaces)
            i = j < s.endIndex ? s.index(after: j) : j
        }
        return out
    }

    /// Une piste son d'une liste maîtresse (#EXT-X-MEDIA TYPE=AUDIO) : « VF », « VO », « Audiodescription »…
    public struct Track: Hashable, Sendable {
        public let name: String
        public let lang: String?
        public let uri: String
        public let isDefault: Bool
    }

    /// Les pistes son d'une liste maîtresse (`Hls.tracks` d'Android) ; un nom répété est numéroté (« VO 2 »).
    public static func audioTracks(master text: String, base: String) -> [Track] {
        guard text.contains("#EXT-X-STREAM-INF") else { return [] }
        var out: [Track] = []
        var seen: [String: Int] = [:]
        for line in text.split(whereSeparator: \.isNewline) {
            let l = line.trimmingCharacters(in: .whitespaces)
            guard l.hasPrefix("#EXT-X-MEDIA:") else { continue }
            let a = attrs(String(l.dropFirst("#EXT-X-MEDIA:".count)))
            guard a["TYPE"] == "AUDIO", let u = a["URI"], !u.trimmingCharacters(in: .whitespaces).isEmpty else { continue }
            let uri = Http.resolve(base, u)
            guard !out.contains(where: { $0.uri == uri }) else { continue }
            let n = a["NAME"] ?? a["LANGUAGE"] ?? "?"
            let k = (seen[n] ?? 0) + 1
            seen[n] = k
            out.append(Track(name: k > 1 ? "\(n) \(k)" : n, lang: a["LANGUAGE"], uri: uri, isDefault: a["DEFAULT"] == "YES"))
        }
        return out
    }

    /// La liste maîtresse avec une seule piste son, [uri] (la voix choisie), et des adresses absolues : servie par le
    /// relais au lecteur Google Cast, qui lit alors cette voix (`audioChoice` du relais d'Android). Les qualités qui
    /// n'utilisent pas le groupe de cette voix sont retirées (sauf s'il n'en restait aucune).
    public static func keepAudio(master text: String, base: String, uri: String) -> String {
        let lines = text.split(omittingEmptySubsequences: false, whereSeparator: \.isNewline).map(String.init)
        var group: String?
        for l in lines where l.hasPrefix("#EXT-X-MEDIA:") {
            let a = attrs(String(l.dropFirst("#EXT-X-MEDIA:".count)))
            if a["TYPE"] == "AUDIO", let u = a["URI"], Http.resolve(base, u) == uri { group = a["GROUP-ID"] }
        }
        let keepAllVariants = group == nil || !lines.contains { l in
            l.hasPrefix("#EXT-X-STREAM-INF:") && attrs(String(l.dropFirst("#EXT-X-STREAM-INF:".count)))["AUDIO"] == group
        }
        func absUris(_ l: String) -> String {
            guard let r = l.range(of: "URI=\"") , let end = l[r.upperBound...].firstIndex(of: "\"") else { return l }
            return l.replacingCharacters(in: r.upperBound..<end, with: Http.resolve(base, String(l[r.upperBound..<end])))
        }
        var out: [String] = []
        var skipNext = false
        for raw in lines {
            let l = raw.trimmingCharacters(in: .whitespaces)
            if skipNext && !l.isEmpty && !l.hasPrefix("#") { skipNext = false; continue }
            if l.hasPrefix("#EXT-X-MEDIA:") {
                let a = attrs(String(l.dropFirst("#EXT-X-MEDIA:".count)))
                if a["TYPE"] == "AUDIO", let u = a["URI"], !u.isEmpty {
                    guard Http.resolve(base, u) == uri else { continue }
                    var t = absUris(l).replacingOccurrences(of: "DEFAULT=NO", with: "DEFAULT=YES")
                    if !t.contains("DEFAULT=") { t += ",DEFAULT=YES" }
                    out.append(t.replacingOccurrences(of: "AUTOSELECT=NO", with: "AUTOSELECT=YES"))
                    continue
                }
                out.append(absUris(l)); continue
            }
            if l.hasPrefix("#EXT-X-STREAM-INF:") && !keepAllVariants {
                let a = attrs(String(l.dropFirst("#EXT-X-STREAM-INF:".count)))
                if a["AUDIO"] != group { skipNext = true; continue }
            }
            if l.hasPrefix("#") { out.append(absUris(l)) } else if l.isEmpty { out.append(raw) } else { out.append(Http.resolve(base, l)) }
        }
        return out.joined(separator: "\n")
    }

    public static func isPlaylist(_ data: Data) -> Bool {
        String(decoding: data.prefix(64), as: UTF8.self)
            .trimmingCharacters(in: CharacterSet(charactersIn: "\u{FEFF} \n\r\t")).hasPrefix("#EXTM3U")
    }

    /// Charge une liste ; si c'est une liste « maître », choisit la meilleure qualité H.264 avec le son.
    public static func load(_ url: String, headers: [String: String]) async throws -> Plan {
        let f = try await Http.fetch(url, headers: headers, timeout: 8)
        let text = f.text
        guard text.contains("#EXT-X-STREAM-INF") else { return parseMedia(text, base: f.finalUrl, splitAudio: false) }
        let lines = text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        let audioGroups = Set(lines.filter { $0.hasPrefix("#EXT-X-MEDIA:") }
            .map { attrs(String($0.dropFirst("#EXT-X-MEDIA:".count))) }
            .filter { $0["TYPE"] == "AUDIO" && !($0["URI"] ?? "").isEmpty }
            .compactMap { $0["GROUP-ID"] })
        struct Variant { let bandwidth: Int; let audio: String?; let uri: String; let hevc: Bool }
        var variants: [Variant] = []
        for (i, line) in lines.enumerated() where line.hasPrefix("#EXT-X-STREAM-INF:") {
            let a = attrs(String(line.dropFirst("#EXT-X-STREAM-INF:".count)))
            guard let uri = lines[(i + 1)...].first(where: { !$0.isEmpty && !$0.hasPrefix("#") }) else { continue }
            let codecs = (a["CODECS"] ?? "").lowercased()
            variants.append(Variant(bandwidth: Int(a["BANDWIDTH"] ?? "") ?? 0, audio: a["AUDIO"], uri: uri,
                                    hevc: codecs.contains("hvc1") || codecs.contains("hev1") || codecs.contains("dvh")))
        }
        guard !variants.isEmpty else { return parseMedia(text, base: f.finalUrl, splitAudio: false) }
        // H.264 d'abord : toutes les télés le lisent ; le HEVC en flux continu en fige certaines.
        let compatible = variants.filter { !$0.hevc }.isEmpty ? variants : variants.filter { !$0.hevc }
        let muxed = compatible.filter { $0.audio == nil || !audioGroups.contains($0.audio!) }
        let chosen = (muxed.isEmpty ? compatible : muxed).max { $0.bandwidth < $1.bandwidth }!
        let v = try await Http.fetch(Http.resolve(f.finalUrl, chosen.uri), headers: headers, timeout: 8)
        return parseMedia(v.text, base: v.finalUrl, splitAudio: muxed.isEmpty)
    }

    public static func reload(_ plan: Plan, headers: [String: String]) async throws -> Plan {
        let f = try await Http.fetch(plan.url, headers: headers, timeout: 8)
        return parseMedia(f.text, base: f.finalUrl, splitAudio: plan.splitAudio)
    }

    /// « 242492@1394 » (longueur@début) → (« bytes=1394-243885 », octet suivant).
    static func byteRange(_ spec: String, next: Int) -> (String, Int)? {
        let parts = spec.split(separator: "@")
        guard let len = Int(parts[0].trimmingCharacters(in: .whitespaces)) else { return nil }
        let start = parts.count > 1 ? Int(parts[1].trimmingCharacters(in: .whitespaces)) : next
        guard let start else { return nil }
        return ("bytes=\(start)-\(start + len - 1)", start + len)
    }

    public static func parseMedia(_ text: String, base: String, splitAudio: Bool) -> Plan {
        var seq = 0, target = 6.0, dur = 0.0
        var key: Key?, map: String?, mapRange: String?, pendingRange: String?
        var end = false, fmp4 = false, sample = false, cut = false
        var nextByte: [String: Int] = [:]
        var segs: [Seg] = []
        func after(_ l: String) -> String { String(l[l.index(after: l.firstIndex(of: ":")!)...]) }
        for raw in text.split(whereSeparator: \.isNewline) {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty { continue }
            if line.hasPrefix("#EXT-X-MEDIA-SEQUENCE:") { seq = Int(after(line).trimmingCharacters(in: .whitespaces)) ?? 0 }
            else if line.hasPrefix("#EXT-X-TARGETDURATION:") { target = Double(after(line).trimmingCharacters(in: .whitespaces)) ?? 6 }
            else if line.hasPrefix("#EXTINF:") {
                dur = Double(after(line).split(separator: ",", omittingEmptySubsequences: false).first?.trimmingCharacters(in: .whitespaces) ?? "") ?? 0
            } else if line.hasPrefix("#EXT-X-KEY:") {
                let a = attrs(after(line))
                let method = a["METHOD"] ?? "NONE"
                if method.hasPrefix("SAMPLE-AES") { sample = true }
                key = method == "NONE" ? nil : Key(method: method, uri: a["URI"].map { Http.resolve(base, $0) }, iv: a["IV"].flatMap(hex))
            } else if line.hasPrefix("#EXT-X-MAP:") {
                let a = attrs(after(line))
                map = a["URI"].map { Http.resolve(base, $0) }
                mapRange = a["BYTERANGE"].flatMap { byteRange($0, next: 0)?.0 }
                fmp4 = true
            } else if line.hasPrefix("#EXT-X-BYTERANGE:") { pendingRange = after(line).trimmingCharacters(in: .whitespaces) }
            else if line.hasPrefix("#EXT-X-ENDLIST") { end = true }
            else if line == "#EXT-X-DISCONTINUITY" { cut = true }
            else if line.hasPrefix("#") { continue }
            else {
                let u = Http.resolve(base, line)
                var range: String?
                if let spec = pendingRange, let (r, n) = byteRange(spec, next: nextByte[u] ?? 0) { range = r; nextByte[u] = n }
                pendingRange = nil
                segs.append(Seg(url: u, duration: dur, seq: seq, key: key, map: map, range: range, mapRange: mapRange, discontinuity: cut))
                cut = false
                seq += 1
                dur = 0
            }
        }
        return Plan(url: base, segs: segs, endList: end, targetDuration: target, fmp4: fmp4, splitAudio: splitAudio, encryptedSample: sample)
    }

    static func hex(_ s: String) -> [UInt8]? {
        var h = s
        if h.hasPrefix("0x") || h.hasPrefix("0X") { h = String(h.dropFirst(2)) }
        h = String(repeating: "0", count: max(0, 32 - h.count)) + h
        guard h.count == 32 else { return nil }
        var out: [UInt8] = []
        var i = h.startIndex
        while i < h.endIndex {
            let j = h.index(i, offsetBy: 2)
            guard let b = UInt8(h[i..<j], radix: 16) else { return nil }
            out.append(b)
            i = j
        }
        return out
    }

    /// Déchiffre un morceau AES-128 (CBC, bourrage PKCS7). IV par défaut : numéro du morceau.
    public static func decrypt(_ data: Data, key: Data, iv: [UInt8]?, seq: Int) throws -> Data {
        var ivBytes = iv ?? []
        if ivBytes.isEmpty {
            ivBytes = [UInt8](repeating: 0, count: 8)
            withUnsafeBytes(of: UInt64(seq).bigEndian) { ivBytes.append(contentsOf: $0) }
        }
        let k = SymmetricKey(data: key)
        return try AES._CBC.decrypt(data, using: k, iv: AES._CBC.IV(ivBytes: ivBytes))
    }

    /// Certains serveurs ajoutent des octets avant le flux MPEG-TS : on se recale sur l'octet de synchro 0x47.
    public static func syncTs(_ data: Data) -> Data {
        guard let first = data.first, first != 0x47 else { return data }
        let bytes = [UInt8](data.prefix(64 * 1024 + 376))
        var i = 0
        while i + 376 < bytes.count {
            if bytes[i] == 0x47 && bytes[i + 188] == 0x47 && bytes[i + 376] == 0x47 { return Data(data.dropFirst(i)) }
            i += 1
        }
        return data
    }
}
