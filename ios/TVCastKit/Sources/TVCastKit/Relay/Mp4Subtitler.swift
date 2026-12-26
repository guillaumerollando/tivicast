import Foundation

/// Ajoute une piste de sous-titres (tx3g, le format texte standard du MP4) à un MP4 **sans le recopier** (comme
/// `Mp4Subtitler` d'Android) : on lit une seule fois l'index (« moov »), on le réécrit avec une piste de plus et des
/// repères décalés, et l'on décrit un fichier « virtuel » fait de morceaux de l'original et de morceaux en mémoire.
/// Aucune image n'est décodée ni réencodée. Pour les télés DLNA qui ignorent les sous-titres séparés.
///
/// Fonctionne pour les MP4 « classiques » (moov au début ou à la fin). Les MP4 fragmentés sont refusés.
public enum Mp4Subtitler {
    public struct Failure: Error { public let reason: String }

    /// Le MP4 avec ses sous-titres, à inscrire au relais (`registerProvider`) ; nil si c'est impossible (MP4 fragmenté,
    /// source sans plages d'octets…) : on envoie alors la vidéo telle quelle.
    /// [path] : fichier du téléphone ; sinon [url] et ses en-têtes. [srt] : sous-titres déjà décalés. [language] : trois
    /// lettres (« fra »), « und » si on ne sait pas.
    public static func provider(url: String, headers: [String: String] = [:], path: String? = nil, srt: Data,
                                language: String = "und") async -> ByteProvider? {
        let cues = Subtitles.cues(srt).filter { !$0.text.isEmpty && $0.end > $0.start }.sorted { $0.start < $1.start }
        guard !cues.isEmpty else { return nil }
        var source: ByteProvider?
        if let path { source = localSource(path) } else { source = await remoteSource(url, headers) }
        guard let source, let plan = try? await build(source, cues: cues, language: language) else { return nil }
        return ByteProvider(size: plan.total) { off, len in try await plan.read(off, len, from: source) }
    }

    // MARK: Lecture de l'original

    static func localSource(_ path: String) -> ByteProvider? {
        guard let a = try? FileManager.default.attributesOfItem(atPath: path), let size = (a[.size] as? NSNumber)?.intValue, size > 0 else { return nil }
        return ByteProvider(size: size) { off, len in
            let h = try FileHandle(forReadingFrom: URL(fileURLWithPath: path))
            defer { try? h.close() }
            try h.seek(toOffset: UInt64(off))
            return try h.read(upToCount: len) ?? Data()
        }
    }

    static func remoteSource(_ url: String, _ headers: [String: String]) async -> ByteProvider? {
        var probe = headers
        probe["Range"] = "bytes=0-15"
        guard let r = try? await Http.request(url, headers: probe, timeout: 15), r.code == 206,
              let total = r.header("Content-Range")?.split(separator: "/").last.flatMap({ Int($0) }), total > 0 else { return nil }
        return ByteProvider(size: total) { off, len in
            var h = headers
            h["Range"] = "bytes=\(off)-\(off + len - 1)"
            let part = try await Http.request(url, headers: h, timeout: 60)
            // Une réponse entière (200) donnerait des octets faux : on arrête là.
            guard part.code == 206 else { throw HttpError.status(part.code) }
            return part.body
        }
    }

    // MARK: Le fichier virtuel

    enum Segment: Sendable {
        /// Octets de l'original, à partir de [from].
        case source(from: Int, length: Int)
        /// Octets produits en mémoire (index réécrit, sous-titres).
        case memory(Data)
        var length: Int {
            switch self {
            case .source(_, let n): return n
            case .memory(let d): return d.count
            }
        }
    }

    struct Plan: Sendable {
        let segments: [Segment]
        var total: Int { segments.reduce(0) { $0 + $1.length } }

        /// Les octets à partir de [off] (jusqu'à [len], moins à la fin d'un morceau).
        func read(_ off: Int, _ len: Int, from source: ByteProvider) async throws -> Data {
            var start = 0
            for s in segments {
                let n = s.length
                if off < start + n {
                    let inside = off - start
                    let count = min(len, n - inside)
                    guard inside >= 0, count > 0 else { return Data() }
                    switch s {
                    case .source(let from, _): return try await source.read(from + inside, count)
                    case .memory(let d): return Data(d.dropFirst(inside).prefix(count))
                    }
                }
                start += n
            }
            return Data()
        }
    }

    private struct Box { let type: String; let start: Int; let size: Int; let header: Int }

    static func build(_ source: ByteProvider, cues: [Subtitles.Cue], language: String) async throws -> Plan {
        let boxes = try await topLevel(source)
        guard let moov = boxes.first(where: { $0.type == "moov" }) else { throw Failure(reason: "pas d'index moov") }
        guard !boxes.contains(where: { $0.type == "moof" }) else { throw Failure(reason: "MP4 fragmenté") }
        guard let mdat = boxes.first(where: { $0.type == "mdat" }) else { throw Failure(reason: "pas de mdat") }
        guard moov.size <= 64 * 1024 * 1024 else { throw Failure(reason: "index trop gros") }
        let index = [UInt8](try await readAll(source, moov.start, moov.size))
        guard index.count == moov.size else { throw Failure(reason: "index incomplet") }

        // D'abord avec des repères provisoires (décalage 0), pour connaître la taille du nouvel index.
        let probe = try rewriteMoov(index, header: moov.header, delta: 0, subOffset: 0, cues: cues, language: language)
        let delta = moov.start < mdat.start ? probe.count - moov.size : 0
        // Les sous-titres sont placés tout à la fin du fichier virtuel.
        let tail = moov.start + moov.size
        let subOffset = moov.start + probe.count + (source.size - tail)
        let fresh = try rewriteMoov(index, header: moov.header, delta: delta, subOffset: subOffset, cues: cues, language: language)
        guard fresh.count == probe.count else { throw Failure(reason: "index instable") }
        var segments: [Segment] = []
        if moov.start > 0 { segments.append(.source(from: 0, length: moov.start)) }
        segments.append(.memory(Data(fresh)))
        if source.size > tail { segments.append(.source(from: tail, length: source.size - tail)) }
        segments.append(.memory(Data(sampleData(cues))))
        return Plan(segments: segments)
    }

    private static func readAll(_ source: ByteProvider, _ from: Int, _ length: Int) async throws -> Data {
        var out = Data()
        while out.count < length {
            let part = try await source.read(from + out.count, min(length - out.count, 4 * 1024 * 1024))
            if part.isEmpty { break }
            out.append(part)
        }
        return out
    }

    /// Les boîtes de premier niveau du fichier (ftyp, moov, mdat…).
    private static func topLevel(_ source: ByteProvider) async throws -> [Box] {
        var out: [Box] = []
        var pos = 0
        while pos + 8 <= source.size && out.count <= 64 {
            let h = [UInt8](try await source.read(pos, min(16, source.size - pos)))
            guard h.count >= 8 else { throw Failure(reason: "MP4 invalide") }
            var size = u32(h, 0)
            var header = 8
            if size == 1 {
                guard h.count >= 16 else { throw Failure(reason: "MP4 invalide") }
                size = try u64(h, 8)
                header = 16
            } else if size == 0 { size = source.size - pos }
            guard size >= header, size <= source.size - pos else { throw Failure(reason: "MP4 invalide") }
            out.append(Box(type: name(h, 4), start: pos, size: size, header: header))
            pos += size
        }
        return out
    }

    // MARK: Réécriture de l'index

    private struct Info { var timescale = 1000; var duration = 0; var nextTrack = 1; var width = 0; var height = 0 }
    private static let containers: Set<String> = ["trak", "mdia", "minf", "stbl", "edts", "dinf"]

    private static func rewriteMoov(_ b: [UInt8], header: Int, delta: Int, subOffset: Int, cues: [Subtitles.Cue],
                                    language: String) throws -> [UInt8] {
        var info = Info()
        try scan(b, header, b.count, &info)
        var kids: [UInt8] = []
        for c in try children(b, header, b.count) {
            switch c.type {
            case "mvhd": kids += try patchMvhd(Array(b[c.start..<(c.start + c.size)]), next: info.nextTrack + 1)
            case "trak": kids += try rewriteContainer(b, c, delta: delta)
            case "mvex": throw Failure(reason: "MP4 fragmenté")
            default: kids += b[c.start..<(c.start + c.size)]
            }
        }
        kids += textTrack(info, cues: cues, language: language, chunkOffset: subOffset)
        return box("moov", kids)
    }

    /// Recopie une boîte et ses enfants ; les tables d'emplacements (stco, co64) sont décalées et passées en 64 bits.
    private static func rewriteContainer(_ b: [UInt8], _ c: Box, delta: Int) throws -> [UInt8] {
        var out: [UInt8] = []
        for k in try children(b, c.start + c.header, c.start + c.size) {
            if k.type == "stco" || k.type == "co64" { out += try offsets(b, k, delta: delta) }
            else if containers.contains(k.type) { out += try rewriteContainer(b, k, delta: delta) }
            else { out += b[k.start..<(k.start + k.size)] }
        }
        return box(c.type, out)
    }

    private static func offsets(_ b: [UInt8], _ k: Box, delta: Int) throws -> [UInt8] {
        let wide = k.type == "co64"
        let step = wide ? 8 : 4
        let first = k.start + k.header + 8
        guard k.size >= k.header + 8 else { throw Failure(reason: "table coupée") }
        let n = u32(b, first - 4)
        guard n <= (k.start + k.size - first) / step else { throw Failure(reason: "table coupée") }
        var w = Writer()
        w.u32(0)
        w.u32(n)
        for i in 0..<n {
            let old = try wide ? u64(b, first + i * 8) : u32(b, first + i * 4)
            w.u64(old + delta)
        }
        return box("co64", w.bytes)
    }

    /// Place du « prochain numéro de piste » dans mvhd, depuis le contenu de la boîte.
    private static func nextTrackOffset(_ version: UInt8) -> Int {
        let dates = version == 1 ? 28 : 16
        return 4 + dates + 4 + 2 + 10 + 36 + 24
    }

    private static func patchMvhd(_ b: [UInt8], next: Int) throws -> [UInt8] {
        guard b.count > 8 else { throw Failure(reason: "mvhd coupé") }
        let at = 8 + nextTrackOffset(b[8])
        guard b.count >= at + 4 else { throw Failure(reason: "mvhd coupé") }
        var w = Writer()
        w.u32(next)
        var out = b
        out.replaceSubrange(at..<(at + 4), with: w.bytes)
        return out
    }

    /// Relève l'échelle de temps, la durée, le prochain numéro de piste et la taille de la vidéo.
    private static func scan(_ b: [UInt8], _ from: Int, _ to: Int, _ info: inout Info) throws {
        for c in try children(b, from, to) {
            let body = c.start + c.header
            let end = c.start + c.size
            if c.type == "mvhd" {
                guard end > body else { throw Failure(reason: "mvhd coupé") }
                let at = body + nextTrackOffset(b[body])
                guard end >= at + 4 else { throw Failure(reason: "mvhd coupé") }
                let long = b[body] == 1
                info.timescale = max(1, u32(b, body + (long ? 20 : 12)))
                info.duration = try long ? u64(b, body + 24) : u32(b, body + 16)
                info.nextTrack = u32(b, at)
            } else if c.type == "tkhd" {
                guard end - 8 >= body else { continue }
                let w = u32(b, end - 8) >> 16
                if w > info.width { info.width = w; info.height = u32(b, end - 4) >> 16 }
            } else if containers.contains(c.type) {
                try scan(b, body, end, &info)
            }
        }
    }

    // MARK: Piste de sous-titres

    private static func textTrack(_ info: Info, cues: [Subtitles.Cue], language: String, chunkOffset: Int) -> [UInt8] {
        let last = cues.map(\.end).max() ?? 0
        // Durée inconnue (tout à 1) : on garde celle des sous-titres.
        let known = info.duration < 0xFFFF_FFFF ? info.duration * 1000 / info.timescale : 0
        let ms = max(last, known)

        var tk = Writer()
        tk.u32(0); tk.u32(0); tk.u32(info.nextTrack); tk.u32(0); tk.u32(ms * info.timescale / 1000)
        tk.u64(0); tk.u64(0)
        for m in [0x10000, 0, 0, 0, 0x10000, 0, 0, 0, 0x4000_0000] { tk.u32(m) }
        tk.u32(info.width << 16); tk.u32(info.height << 16)
        let tkhd = full("tkhd", flags: 3, tk.bytes)

        var md = Writer()
        md.u32(0); md.u32(0); md.u32(1000); md.u32(ms); md.u16(packed(language)); md.u16(0)
        let mdhd = full("mdhd", md.bytes)

        var hd = Writer()
        hd.u32(0); hd.text("sbtl"); hd.u32(0); hd.u32(0); hd.u32(0); hd.text("SubtitleHandler"); hd.u8(0)
        let hdlr = full("hdlr", hd.bytes)

        var dr = Writer()
        dr.u32(1); dr.add(full("url ", flags: 1, []))
        let dinf = box("dinf", full("dref", dr.bytes))

        let minf = box("minf", full("nmhd", []) + dinf + sampleTable(cues, total: ms, chunkOffset: chunkOffset))
        let mdia = box("mdia", mdhd + hdlr + minf)
        return box("trak", tkhd + mdia)
    }

    /// Un échantillon « vide » pour chaque silence, un par réplique : taille et durée (ms).
    private static func samples(_ cues: [Subtitles.Cue], total: Int) -> [(size: Int, duration: Int)] {
        var out: [(size: Int, duration: Int)] = []
        var t = 0
        for c in cues {
            if c.start > t { out.append((size: 2, duration: c.start - t)) }
            let text = clipped(c.text)
            out.append((size: 2 + text.count, duration: max(1, c.end - max(c.start, t))))
            t = max(t, c.end)
        }
        if out.isEmpty { out.append((size: 2, duration: max(1, total))) }
        return out
    }

    private static func sampleTable(_ cues: [Subtitles.Cue], total: Int, chunkOffset: Int) -> [UInt8] {
        let list = samples(cues, total: total)

        var font = Writer()
        font.u16(1); font.u16(1)
        let face = "Sans-Serif"
        font.u8(face.utf8.count); font.text(face)

        var tx = Writer()
        tx.add([UInt8](repeating: 0, count: 6)); tx.u16(1)
        tx.u32(0)
        tx.u8(1); tx.u8(0xFF)
        tx.u32(0)
        tx.u64(0)
        tx.u16(0); tx.u16(0); tx.u16(1); tx.u8(0); tx.u8(18); tx.u32(0xFFFF_FFFF)
        tx.add(box("ftab", font.bytes))

        var sd = Writer()
        sd.u32(1); sd.add(box("tx3g", tx.bytes))

        // Durées identiques à la suite regroupées.
        var runs: [(count: Int, duration: Int)] = []
        for s in list {
            if let l = runs.last, l.duration == s.duration { runs[runs.count - 1].count += 1 }
            else { runs.append((count: 1, duration: s.duration)) }
        }
        var tt = Writer()
        tt.u32(runs.count)
        for r in runs { tt.u32(r.count); tt.u32(r.duration) }

        var sc = Writer()
        sc.u32(1); sc.u32(1); sc.u32(list.count); sc.u32(1)

        var sz = Writer()
        sz.u32(0); sz.u32(list.count)
        for s in list { sz.u32(s.size) }

        var co = Writer()
        co.u32(1); co.u64(chunkOffset)

        var body: [UInt8] = []
        body += full("stsd", sd.bytes)
        body += full("stts", tt.bytes)
        body += full("stsc", sc.bytes)
        body += full("stsz", sz.bytes)
        body += full("co64", co.bytes)
        return box("stbl", body)
    }

    /// Les échantillons de texte, dans le même ordre que [samples].
    private static func sampleData(_ cues: [Subtitles.Cue]) -> [UInt8] {
        var w = Writer()
        var t = 0
        for c in cues {
            if c.start > t { w.u16(0) }
            let text = clipped(c.text)
            w.u16(text.count)
            w.add(text)
            t = max(t, c.end)
        }
        if cues.isEmpty { w.u16(0) }
        return w.bytes
    }

    /// Le texte d'une réplique, sans les réglages « {\an8} » ; sa longueur tient sur deux octets.
    private static func clipped(_ s: String) -> [UInt8] {
        let clean = s.replacingOccurrences(of: "\\{[^}]*\\}", with: "", options: .regularExpression)
        return Array(clean.prefix(4000).utf8)
    }

    private static func packed(_ language: String) -> Int {
        var c = Array(language.lowercased().utf8)
        if c.count != 3 || !c.allSatisfy({ $0 >= 97 && $0 <= 122 }) { c = Array("und".utf8) }
        let v: [Int] = c.map { Int($0) - 96 }
        return (v[0] << 10) | (v[1] << 5) | v[2]
    }

    // MARK: Outils

    private static func children(_ b: [UInt8], _ from: Int, _ to: Int) throws -> [Box] {
        var out: [Box] = []
        var p = from
        while p + 8 <= to {
            var size = u32(b, p)
            var header = 8
            if size == 1 {
                guard p + 16 <= to else { throw Failure(reason: "boîte coupée") }
                size = try u64(b, p + 8)
                header = 16
            } else if size == 0 { size = to - p }
            guard size >= header, size <= to - p else { throw Failure(reason: "boîte coupée") }
            out.append(Box(type: name(b, p + 4), start: p, size: size, header: header))
            p += size
        }
        return out
    }

    private static func name(_ b: [UInt8], _ p: Int) -> String { String(decoding: b[p..<(p + 4)], as: UTF8.self) }

    private static func u32(_ b: [UInt8], _ p: Int) -> Int {
        var v = 0
        for i in 0..<4 { v = (v << 8) | Int(b[p + i]) }
        return v
    }

    private static func u64(_ b: [UInt8], _ p: Int) throws -> Int {
        var v: UInt64 = 0
        for i in 0..<8 { v = (v << 8) | UInt64(b[p + i]) }
        guard v < UInt64(1) << 62 else { throw Failure(reason: "taille impossible") }
        return Int(v)
    }

    private static func box(_ type: String, _ payload: [UInt8]) -> [UInt8] {
        var w = Writer()
        w.u32(8 + payload.count); w.text(type); w.add(payload)
        return w.bytes
    }

    private static func full(_ type: String, flags: Int = 0, _ payload: [UInt8]) -> [UInt8] {
        var w = Writer()
        w.u32(flags); w.add(payload)
        return box(type, w.bytes)
    }

    private struct Writer {
        var bytes: [UInt8] = []
        mutating func u8(_ v: Int) { bytes.append(UInt8(truncatingIfNeeded: v)) }
        mutating func u16(_ v: Int) { u8(v >> 8); u8(v) }
        mutating func u32(_ v: Int) { u16(v >> 16); u16(v) }
        mutating func u64(_ v: Int) { u32(v >> 32); u32(v) }
        mutating func text(_ s: String) { bytes.append(contentsOf: Array(s.utf8)) }
        mutating func add(_ b: [UInt8]) { bytes.append(contentsOf: b) }
    }
}
