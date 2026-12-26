import Foundation
import NIOHTTP1

/// Réponses du relais aux demandes de la télé.
enum RelayRoutes {
    static func dlna(seekable: Bool) -> [(String, String)] {
        [("transferMode.dlna.org", "Streaming"),
         ("contentFeatures.dlna.org", "DLNA.ORG_OP=\(seekable ? "01" : "00");DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000")]
    }

    static func handle(_ h: HTTPRequestHead, server: RelayServer, out: ResponseWriter) async {
        let comps = URLComponents(string: h.uri)
        let segs = (comps?.path ?? h.uri).split(separator: "/").map(String.init)
        var query: [String: String] = [:]
        for q in comps?.queryItems ?? [] { query[q.name] = q.value ?? "" }
        let range = h.headers.first(name: "range")
        let isHead = h.method == .HEAD

        if h.method == .OPTIONS {
            try? await out.head(.noContent, [("Access-Control-Max-Age", "86400"), ("Content-Length", "0")])
            await out.end()
            return
        }
        guard segs.count >= 2 else { return await out.empty(.notFound) }
        let id = segs[1].split(separator: ".").first.map(String.init) ?? segs[1]
        guard let e = server.entry(id) else { return await out.empty(.notFound) }
        do {
            switch segs[0] {
            case "r": try await serveRemote(e, range: range, isHead: isHead, server: server, out: out)
            case "ts": try await serveHls(e, id: id, start: Double(query["start"] ?? "") ?? 0, isHead: isHead, server: server, out: out)
            case "l": try await serveLocal(e, range: range, isHead: isHead, out: out)
            case "p": try await serveProvider(e, range: range, isHead: isHead, out: out)
            case "live": try await serveLive(e, file: segs.count > 2 ? segs[2] : "stream.ts", isHead: isHead, out: out)
            case "b", "x":
                let data = e.data ?? Data()
                try await out.head(.ok, [("Content-Type", e.mime), ("Content-Length", String(data.count))])
                if !isHead { try await out.body(data) }
                await out.end()
            default: await out.empty(.notFound)
            }
        } catch {
            // Souvent normal : la télé ferme la connexion pour avancer ou s'arrêter.
            await out.end()
        }
    }

    // MARK: - Vidéo en direct du téléphone

    static func serveLive(_ e: RelayServer.Entry, file: String, isHead: Bool, out: ResponseWriter) async throws {
        guard let live = e.live else { return await out.empty(.notFound) }
        if file == "index.m3u8" {
            // Google Cast : la liste attend d'avoir deux segments (le lecteur abandonne sur une liste vide).
            var waited = 0
            while live.segmentCount < 2 && live.running && waited < 80 { try await Task.sleep(nanoseconds: 100_000_000); waited += 1 }
            let body = Data(live.playlist().utf8)
            try await out.head(.ok, [("Content-Type", "application/vnd.apple.mpegurl"), ("Cache-Control", "no-cache"),
                                     ("Content-Length", String(body.count))])
            if !isHead { try await out.body(body) }
            return await out.end()
        }
        if file.hasPrefix("seg"), let n = Int(file.dropFirst(3).dropLast(3)) {
            guard let data = live.segment(n) else { return await out.empty(.notFound) }
            try await out.head(.ok, [("Content-Type", "video/mp2t"), ("Content-Length", String(data.count))])
            if !isHead { try await out.body(data) }
            return await out.end()
        }
        // Flux continu (DLNA) : sans longueur, jusqu'à ce que la télé raccroche ou que le flux s'arrête.
        try await out.head(.ok, [("Content-Type", "video/mp2t"), ("Cache-Control", "no-cache")] + dlna(seekable: false))
        if isHead { return await out.end() }
        let (id, stream) = live.subscribe()
        defer { live.unsubscribe(id) }
        for await chunk in stream { try await out.body(chunk) }
        await out.end()
    }

    // MARK: - Vidéo distante

    static func serveRemote(_ e: RelayServer.Entry, range: String?, isHead: Bool, server: RelayServer, out: ResponseWriter) async throws {
        var headers = e.headers
        // HEAD : beaucoup de sites refusent HEAD ; on demande le premier octet pour connaître la taille.
        headers["Range"] = isHead ? (range ?? "bytes=0-0") : range
        if headers["Range"] == nil { headers.removeValue(forKey: "Range") }
        let (stream, up) = try await HttpStream.open(e.url, headers: headers, timeout: 120)
        if up.code >= 400 {
            stream.cancel()
            server.onSourceError?(up.code)
            return await out.empty(HTTPResponseStatus(statusCode: up.code))
        }
        let ct = up.header("Content-Type")?.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) }
        let type = ct.flatMap { Media.isMediaType($0) ? $0 : nil } ?? e.mime
        var h: [(String, String)] = [("Content-Type", type), ("Accept-Ranges", "bytes")]
        if isHead {
            stream.cancel()
            let total = up.header("Content-Range").flatMap(totalOf) ?? up.header("Content-Length").flatMap { Int($0) }
            if let r = range, let total, let start = rangeStart(r), start < total {
                h += [("Content-Range", "bytes \(start)-\(total - 1)/\(total)"), ("Content-Length", String(total - start))]
                try await out.head(.partialContent, h + dlna(seekable: true))
            } else {
                if let total { h.append(("Content-Length", String(total))) }
                try await out.head(.ok, h + dlna(seekable: up.code == 206))
            }
            return await out.end()
        }
        if let l = up.header("Content-Length") { h.append(("Content-Length", l)) }
        if let r = up.header("Content-Range") { h.append(("Content-Range", r)) }
        try await out.head(up.code == 206 ? .partialContent : .ok, h + dlna(seekable: true))
        defer { stream.cancel() }
        while let chunk = try await stream.next() { try await out.body(chunk) }
        await out.end()
    }

    // MARK: - HLS recollé

    static func serveHls(_ e: RelayServer.Entry, id: String, start: Double, isHead: Bool, server: RelayServer, out: ResponseWriter) async throws {
        // Taille inconnue d'avance : envoi « par blocs » (chunked). Sans cela, certaines télés attendent indéfiniment.
        if isHead {
            try await out.head(.ok, [("Content-Type", e.mime), ("Cache-Control", "no-cache")] + dlna(seekable: false))
            return await out.end()
        }
        let plan: Hls.Plan
        do { plan = try await Hls.load(e.url, headers: e.headers) } catch HttpError.status(let c) {
            server.onSourceError?(c)
            return await out.empty(HTTPResponseStatus(statusCode: c))
        }
        let type = plan.fmp4 ? "video/mp4" : e.mime
        try await out.head(.ok, [("Content-Type", type), ("Cache-Control", "no-cache")] + dlna(seekable: false))

        guard plan.endList else { return try await serveRecorded(e, id: id, plan: plan, behind: start, server: server, out: out) }

        var idx = 0
        var acc = 0.0
        while idx < plan.segs.count - 1 && acc + plan.segs[idx].duration <= start { acc += plan.segs[idx].duration; idx += 1 }
        let keys = KeyCache()
        var queue: [(Hls.Seg, Task<Data?, Never>)] = []
        var currentMap: String?
        var failures = 0
        defer { queue.forEach { $0.1.cancel() } }
        while true {
            while queue.count < 3 && idx < plan.segs.count {
                let s = plan.segs[idx]
                idx += 1
                let fmp4 = plan.fmp4, headers = e.headers
                queue.append((s, Task { await fetchSegment(s, headers: headers, keys: keys, ts: !fmp4) }))
            }
            if queue.isEmpty { break }
            let (seg, task) = queue.removeFirst()
            guard let data = await task.value else {
                failures += 1
                if failures > 8 { break }
                continue
            }
            failures = 0
            if let map = seg.map, seg.mapId != currentMap {
                var h = e.headers
                if let r = seg.mapRange { h["Range"] = r }
                try await out.body(try await Http.fetch(map, headers: h).body)
                currentMap = seg.mapId
            }
            try await out.body(data)
        }
        await out.end()
    }

    /// Direct : servi depuis l'enregistrement du téléphone, [behind] secondes avant le direct.
    static func serveRecorded(_ e: RelayServer.Entry, id: String, plan: Hls.Plan, behind: Double, server: RelayServer,
                              out: ResponseWriter) async throws {
        let headers = e.headers
        let ts = !plan.fmp4
        let buf = server.liveBuffer(id) {
            let keys = KeyCache()
            let dir = FileManager.default.temporaryDirectory.appendingPathComponent("direct-\(id)")
            return LiveBuffer(headers: headers, first: plan, dir: dir) { s in
                await fetchSegment(s, headers: headers, keys: keys, ts: ts)
            }
        }
        var seq = buf.startFor(behind)
        var currentMap: String?
        while let piece = await buf.next(seq) {
            seq = piece.seg.seq + 1
            guard let f = piece.file, let data = try? Data(contentsOf: f) else { continue } // effacé entre-temps : suivant
            if let map = piece.seg.map, piece.seg.mapId != currentMap {
                var h = headers
                if let r = piece.seg.mapRange { h["Range"] = r }
                try await out.body(try await Http.fetch(map, headers: h).body)
                currentMap = piece.seg.mapId
            }
            try await out.body(data)
            buf.sent(piece)
        }
        await out.end()
    }

    static func fetchSegment(_ s: Hls.Seg, headers: [String: String], keys: KeyCache, ts: Bool) async -> Data? {
        var h = headers
        if let r = s.range { h["Range"] = r }
        var data: Data?
        for attempt in 0..<3 {
            if Task.isCancelled { return nil }
            data = try? await Http.fetch(s.url, headers: h, timeout: 30).body
            if data != nil { break }
            try? await Task.sleep(nanoseconds: UInt64(500_000_000 * (attempt + 1)))
        }
        guard var d = data else { return nil }
        if let k = s.key, k.method == "AES-128", let uri = k.uri {
            guard let key = await keys.get(uri, headers: headers), let plain = try? Hls.decrypt(d, key: key, iv: k.iv, seq: s.seq) else { return nil }
            d = plain
        }
        return ts ? Hls.syncTs(d) : d
    }

    // MARK: - Fichier du téléphone

    static func serveLocal(_ e: RelayServer.Entry, range: String?, isHead: Bool, out: ResponseWriter) async throws {
        guard let fh = FileHandle(forReadingAtPath: e.url) else { return await out.empty(.notFound) }
        defer { try? fh.close() }
        let total = Int((try? FileManager.default.attributesOfItem(atPath: e.url)[.size] as? NSNumber)??.int64Value ?? 0)
        var from = 0, to = total - 1
        var status = HTTPResponseStatus.ok
        var h: [(String, String)] = [("Content-Type", e.mime), ("Accept-Ranges", "bytes")]
        if let r = range, let (a, b) = parseRange(r, total: total) {
            from = a; to = b; status = .partialContent
            h.append(("Content-Range", "bytes \(a)-\(b)/\(total)"))
        }
        h.append(("Content-Length", String(max(0, to - from + 1))))
        try await out.head(status, h + dlna(seekable: true))
        if !isHead && total > 0 {
            try fh.seek(toOffset: UInt64(from))
            var left = to - from + 1
            while left > 0 {
                let chunk = fh.readData(ofLength: min(left, 256 * 1024))
                if chunk.isEmpty { break }
                try await out.body(chunk)
                left -= chunk.count
            }
        }
        await out.end()
    }

    static func serveProvider(_ e: RelayServer.Entry, range: String?, isHead: Bool, out: ResponseWriter) async throws {
        guard let p = e.provider else { return await out.empty(.notFound) }
        let total = p.size
        var from = 0, to = total - 1
        var status = HTTPResponseStatus.ok
        var h: [(String, String)] = [("Content-Type", e.mime), ("Accept-Ranges", "bytes")]
        if let r = range, let (a, b) = parseRange(r, total: total) {
            from = a; to = b; status = .partialContent
            h.append(("Content-Range", "bytes \(a)-\(b)/\(total)"))
        }
        h.append(("Content-Length", String(max(0, to - from + 1))))
        try await out.head(status, h + dlna(seekable: true))
        if !isHead && total > 0 {
            var off = from
            while off <= to {
                let chunk = try await p.read(off, min(to - off + 1, 512 * 1024))
                if chunk.isEmpty { break }
                try await out.body(chunk)
                off += chunk.count
            }
        }
        await out.end()
    }

    // MARK: - Plages d'octets

    /// « bytes=100-199 » → (100, 199) ; « bytes=100- » → (100, total-1) ; « bytes=-500 » → les 500 derniers.
    static func parseRange(_ h: String, total: Int) -> (Int, Int)? {
        guard total > 0, let eq = h.firstIndex(of: "=") else { return nil }
        let spec = h[h.index(after: eq)...].split(separator: ",").first.map(String.init) ?? ""
        let p = spec.split(separator: "-", omittingEmptySubsequences: false).map { $0.trimmingCharacters(in: .whitespaces) }
        guard p.count == 2 else { return nil }
        if p[0].isEmpty, let n = Int(p[1]) { return (max(0, total - n), total - 1) }
        guard let a = Int(p[0]), a < total else { return nil }
        let b = Int(p[1]).map { min($0, total - 1) } ?? total - 1
        return a <= b ? (a, b) : nil
    }

    static func rangeStart(_ h: String) -> Int? {
        guard let eq = h.firstIndex(of: "=") else { return nil }
        return Int(h[h.index(after: eq)...].prefix { $0.isNumber })
    }

    /// « bytes 0-0/123456 » → 123456.
    static func totalOf(_ contentRange: String) -> Int? {
        contentRange.split(separator: "/").last.flatMap { Int($0.trimmingCharacters(in: .whitespaces)) }
    }
}

/// Clés AES des morceaux HLS, téléchargées une fois.
actor KeyCache {
    private var keys: [String: Data] = [:]
    func get(_ uri: String, headers: [String: String]) async -> Data? {
        if let k = keys[uri] { return k }
        guard let k = try? await Http.fetch(uri, headers: headers).body else { return nil }
        keys[uri] = k
        return k
    }
}
