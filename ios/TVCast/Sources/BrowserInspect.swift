import CommonCrypto
import Foundation
import TVCastKit

/// Ce qu'une liste HLS repérée dans une page dit d'elle-même (mêmes règles que `VideoSniffer.inspectHls` d'Android).
struct VideoInfo: Equatable, Sendable {
    /// Durée en secondes (0 : inconnue, ou direct).
    var duration: Double = 0
    /// Liste sans fin : un direct.
    var live = false
    /// Nombre de qualités et la meilleure hauteur d'image (liste maîtresse ; 0 sinon).
    var qualities = 0
    var maxHeight = 0
    /// Image sans le son (le site sert le son à part).
    var silent = false
    /// Son seul : pas une vidéo à proposer.
    var audioOnly = false
    /// Listes de chaque qualité, déjà comprises dans la liste maîtresse : pas proposées en double.
    var variants: Set<String> = []
}

enum HlsInspector {
    static func inspect(_ url: String, headers: [String: String]) async -> VideoInfo? {
        guard let r = try? await Http.fetch(url, headers: headers, timeout: 8), Hls.isPlaylist(r.body) else { return nil }
        let text = r.text
        var info = VideoInfo()
        guard text.contains("#EXT-X-STREAM-INF") else {
            guard text.contains("#EXTINF") else { return nil }
            let plan = Hls.parseMedia(text, base: r.finalUrl, splitAudio: false)
            info.live = !plan.endList
            info.duration = plan.endList ? plan.duration : 0
            let kind = await tracks(of: plan, headers: headers)
            info.silent = kind == .video
            info.audioOnly = kind == .audio
            return info
        }
        let lines: [String] = text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }
        var first: String?
        var inner = Set<String>()
        var count = Set<String>()
        for (i, line) in lines.enumerated() {
            if line.hasPrefix("#EXT-X-MEDIA:") {
                let a = Hls.attrs(String(line.dropFirst("#EXT-X-MEDIA:".count)))
                if let u = a["URI"], !u.isEmpty { inner.insert(clean(Http.resolve(r.finalUrl, u))) }
                continue
            }
            guard line.hasPrefix("#EXT-X-STREAM-INF:") else { continue }
            let a = Hls.attrs(String(line.dropFirst("#EXT-X-STREAM-INF:".count)))
            if let size = a["RESOLUTION"], let h = size.lowercased().split(separator: "x").last, let height = Int(h) {
                info.maxHeight = max(info.maxHeight, height)
            }
            guard let ref = lines[(i + 1)...].first(where: { !$0.isEmpty && !$0.hasPrefix("#") }) else { continue }
            let u = Http.resolve(r.finalUrl, ref)
            if first == nil { first = u }
            inner.insert(clean(u))
            count.insert(clean(u))
        }
        info.qualities = max(1, count.count)
        info.variants = inner
        // Durée : celle de la première qualité.
        if let first, let v = try? await Http.fetch(first, headers: headers, timeout: 8), v.text.contains("#EXTINF") {
            let plan = Hls.parseMedia(v.text, base: v.finalUrl, splitAudio: false)
            info.live = !plan.endList
            info.duration = plan.endList ? plan.duration : 0
        }
        return info
    }

    private static func clean(_ u: String) -> String { u.components(separatedBy: "#").first ?? u }

    // MARK: Image et son, ou l'un des deux seulement (`HlsKind` d'Android)

    enum Kind { case both, video, audio }

    /// Le début du premier morceau (déchiffré s'il est en AES-128) annonce ses pistes. nil : on ne sait pas.
    private static func tracks(of plan: Hls.Plan, headers: [String: String]) async -> Kind? {
        guard !plan.fmp4, !plan.encryptedSample, let seg = plan.segs.first, seg.range == nil else { return nil }
        var h = headers
        h["Range"] = "bytes=0-32767"
        guard let r = try? await Http.fetch(seg.url, headers: h, timeout: 8) else { return nil }
        var bytes = [UInt8](r.body.prefix(32768))
        if let key = seg.key {
            guard key.method == "AES-128", let uri = key.uri,
                  let k = try? await Http.fetch(uri, headers: headers, timeout: 6) else { return nil }
            guard let plain = decrypt(bytes, key: [UInt8](k.body), iv: key.iv ?? counter(seg.seq)) else { return nil }
            bytes = plain
        }
        return fromTs(bytes)
    }

    /// Sans vecteur dans la liste : le numéro du morceau, sur 16 octets.
    private static func counter(_ seq: Int) -> [UInt8] {
        var iv = [UInt8](repeating: 0, count: 16)
        var n = UInt64(max(0, seq))
        for i in 0..<8 {
            iv[15 - i] = UInt8(n & 0xFF)
            n >>= 8
        }
        return iv
    }

    /// AES-128 CBC sans fin de bloc : le morceau est coupé, sa fin manque.
    private static func decrypt(_ data: [UInt8], key: [UInt8], iv: [UInt8]) -> [UInt8]? {
        let n = data.count / 16 * 16
        guard n > 0, key.count == 16, iv.count == 16 else { return nil }
        let room = n + 16
        var out = [UInt8](repeating: 0, count: room)
        var done = 0
        let status = CCCrypt(CCOperation(kCCDecrypt), CCAlgorithm(kCCAlgorithmAES), CCOptions(0),
                             key, 16, iv, data, n, &out, room, &done)
        guard Int(status) == Int(kCCSuccess), done > 0 else { return nil }
        return Array(out.prefix(done))
    }

    /// Types de pistes de la table PMT d'un début de MPEG-TS.
    static func fromTs(_ d: [UInt8]) -> Kind? {
        func at(_ i: Int) -> Int { i >= 0 && i < d.count ? Int(d[i]) : 0 }
        guard let start = (0..<752).first(where: { at($0) == 0x47 && at($0 + 188) == 0x47 }) else { return nil }
        var pmt = -1
        var p = start
        while p + 188 <= d.count {
            let packet = p
            p += 188
            let pid: Int = ((at(packet + 1) & 0x1F) << 8) | at(packet + 2)
            guard at(packet + 1) & 0x40 != 0 else { continue }
            let end = packet + 188
            var q = packet + 4
            let adaptation: Int = (at(packet + 3) >> 4) & 3
            if adaptation >= 2 { q += 1 + at(q) }
            guard q < end else { continue }
            q += 1 + at(q)
            guard q + 12 < end else { continue }
            if pid == 0 && pmt < 0 {
                pmt = ((at(q + 10) & 0x1F) << 8) | at(q + 11)
            } else if pid == pmt && at(q) == 2 {
                let length: Int = ((at(q + 1) & 0x0F) << 8) | at(q + 2)
                let stop = min(q + 3 + length - 4, end)
                let skip: Int = ((at(q + 10) & 0x0F) << 8) | at(q + 11)
                var e = q + 12 + skip
                var video = false, audio = false
                while e + 5 <= stop {
                    let type = at(e)
                    if [0x01, 0x02, 0x10, 0x1B, 0x24, 0x42, 0xEA].contains(type) { video = true }
                    if [0x03, 0x04, 0x0F, 0x11, 0x81, 0x87].contains(type) { audio = true }
                    let more: Int = ((at(e + 3) & 0x0F) << 8) | at(e + 4)
                    e += 5 + more
                }
                if video { return audio ? .both : .video }
                return audio ? .audio : nil
            }
        }
        return nil
    }
}
