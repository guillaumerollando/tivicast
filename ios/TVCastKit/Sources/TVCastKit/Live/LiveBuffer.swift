import Foundation

/// Contrôle du direct (`LiveBuffer.kt` d'Android) : le téléphone enregistre le direct au fil de l'eau, morceau par
/// morceau, dans son cache, que la télé lise ou soit en pause. Beaucoup de chaînes ne gardent qu'une minute en ligne :
/// sans cet enregistrement, une pause un peu longue faisait sauter la télé au direct à la reprise.
///
/// Une ligne du temps (secondes) relie les morceaux ; on sait à tout moment jusqu'où on peut remonter.
final class LiveBuffer: @unchecked Sendable {
    struct Entry {
        let seg: Hls.Seg
        let time: Double
        var file: URL?
        var size = 0
        var failed = false
        var end: Double { time + seg.duration }
    }

    typealias Fetch = @Sendable (Hls.Seg) async -> Data?

    private let lock = NSLock()
    private var entries: [Entry] = []
    private var plan: Hls.Plan
    /// Plus ancien morceau qu'un lecteur peut encore demander : on enregistre tout à partir de lui.
    private var fromSeq = Int.max
    private var alive = true
    private var readerEnd = -1.0
    private let headers: [String: String]
    private let dir: URL
    private let fetch: Fetch
    private var job: Task<Void, Never>?
    /// Pas plus de 45 minutes ni d'1 Go enregistrés.
    private let maxSpan = 45.0 * 60
    private let maxBytes = 1_000_000_000

    init(headers: [String: String], first: Hls.Plan, dir: URL, fetch: @escaping Fetch) {
        self.headers = headers
        self.plan = first
        self.dir = dir
        self.fetch = fetch
        try? FileManager.default.removeItem(at: dir)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        append(first)
    }

    /// Commence l'enregistrement (à part de l'init : la tâche garde le tampon en vie jusqu'à [close]).
    func start() {
        locked { if job == nil { job = Task { await self.run() } } }
    }

    private func locked<T>(_ body: () -> T) -> T {
        lock.lock()
        defer { lock.unlock() }
        return body()
    }

    func append(_ p: Hls.Plan) {
        locked {
            plan = p
            let last = entries.last?.seg.seq ?? Int.min
            var t = entries.last?.end ?? 0
            for s in p.segs where s.seq > last {
                entries.append(Entry(seg: s, time: t))
                t += s.duration
            }
        }
    }

    // Les fonctions « In » s'appellent verrou pris.

    /// Ce qu'on peut encore lire : enregistré, ou toujours en ligne chez la chaîne.
    private func availableIn(_ e: Entry) -> Bool {
        if e.file != nil { return true }
        guard let first = plan.segs.first?.seq, let last = plan.segs.last?.seq else { return false }
        return e.seg.seq >= first && e.seg.seq <= last
    }

    /// Le « direct » tel qu'on le sert : 3 morceaux avant le plus récent (la marge habituelle des lecteurs).
    private func livePointIn() -> Double {
        let i = max(0, entries.count - 3)
        return entries.indices.contains(i) ? entries[i].time : 0
    }

    /// Jusqu'où on peut remonter, en secondes avant le direct.
    var window: Double {
        locked {
            guard let first = entries.first(where: { availableIn($0) }) else { return 0 }
            return max(0, livePointIn() - first.time)
        }
    }

    /// Morceau où commencer pour être [behind] secondes avant le direct.
    func startFor(_ behind: Double) -> Int {
        locked {
            guard !entries.isEmpty else { return 0 }
            let target = livePointIn() - behind
            var i = entries.count - 3
            if behind > 0 { i = entries.lastIndex { $0.time <= target + 0.01 } ?? 0 }
            i = min(max(i, 0), entries.count - 1)
            // Pas plus loin que ce qui est encore lisible.
            while i < entries.count - 1 && !availableIn(entries[i]) { i += 1 }
            let seq = entries[i].seg.seq
            if seq < fromSeq { fromSeq = seq }
            return seq
        }
    }

    private enum Look { case ready(Entry), wait, stop }

    private func look(_ seq: Int) -> Look {
        locked {
            guard alive else { return .stop }
            for e in entries where e.seg.seq >= seq {
                if e.file != nil { return .ready(e) }
                // Perdu (téléchargement impossible, ou sorti de la liste de la chaîne) : on passe au suivant.
                if e.failed || !availableIn(e) { continue }
                return .wait
            }
            return .wait
        }
    }

    /// Attend le morceau [seq] enregistré (ou le suivant lisible, s'il a été perdu). Nil : arrêt.
    func next(_ seq: Int) async -> Entry? {
        while !Task.isCancelled {
            switch look(seq) {
            case .ready(let e): return e
            case .stop: return nil
            case .wait: try? await Task.sleep(nanoseconds: 200_000_000)
            }
        }
        return nil
    }

    func sent(_ e: Entry) { locked { readerEnd = e.end } }

    func close() {
        let j: Task<Void, Never>? = locked {
            alive = false
            return job
        }
        j?.cancel()
        try? FileManager.default.removeItem(at: dir)
    }

    // MARK: Enregistrement

    private func toRecord() -> Hls.Seg? {
        locked { entries.first { $0.seg.seq >= fromSeq && $0.file == nil && !$0.failed }?.seg }
    }

    private func store(_ seg: Hls.Seg, _ data: Data?) {
        let f = dir.appendingPathComponent("\(seg.seq).seg")
        let ok = data.map { (try? $0.write(to: f)) != nil } ?? false
        locked {
            guard let i = entries.firstIndex(where: { $0.seg.seq == seg.seq }) else { return }
            if ok {
                entries[i].file = f
                entries[i].size = data?.count ?? 0
            } else {
                entries[i].failed = true
            }
        }
        trim()
    }

    private func isAlive() -> Bool { locked { alive } }
    private func currentPlan() -> Hls.Plan { locked { plan } }

    private func run() async {
        let clock = TsClock()
        var recorded = 0
        var lastReload = Date()
        while isAlive() && !Task.isCancelled {
            let seg = toRecord()
            if let seg {
                var data = await fetch(seg)
                // Coupures (publicités insérées des chaînes gratuites) : horloge recalée à l'enregistrement, pour que
                // tout ce qui est relu forme une seule ligne de temps continue.
                if let d = data, d.count >= 188, d.first == 0x47 {
                    data = clock.process(d, discontinuity: seg.discontinuity && recorded > 0)
                }
                if data != nil { recorded += 1 }
                guard isAlive() else { return }
                store(seg, data)
            }
            // Nouvelle version de la liste environ toutes les demi-durées de morceau.
            let p = currentPlan()
            let every = min(5, max(1, p.targetDuration / 2))
            if seg == nil || Date().timeIntervalSince(lastReload) >= every {
                if seg == nil { try? await Task.sleep(nanoseconds: UInt64(every * 1_000_000_000)) }
                if let fresh = try? await Hls.reload(p, headers: headers) { append(fresh) }
                lastReload = Date()
            }
        }
    }

    /// On oublie le plus ancien, et les morceaux jamais enregistrés sortis de la liste de la chaîne.
    private func trim() {
        var gone: [URL] = []
        locked {
            var total = entries.reduce(0) { $0 + $1.size }
            while entries.count > 3 {
                let oldest = entries[0]
                let span = (entries.last?.end ?? 0) - oldest.time
                if span <= maxSpan && total <= maxBytes { break }
                if readerEnd >= oldest.time && readerEnd <= oldest.end { break } // la télé lit encore celui-ci
                total -= oldest.size
                if let f = oldest.file { gone.append(f) }
                entries.removeFirst()
            }
            if let k = entries.firstIndex(where: { availableIn($0) }), k > 0 { entries.removeFirst(k) }
        }
        for f in gone { try? FileManager.default.removeItem(at: f) }
    }
}

/// Recale l'horloge d'un flux MPEG-TS après une coupure (`TsClock.kt`) : PCR, PTS et DTS décalés d'autant.
final class TsClock {
    private static let wrap: Int64 = 1 << 33
    private var offset: Int64 = 0
    private var lastPts: Int64 = -1
    /// 40 ms : une image à 25 i/s, en attendant de la mesurer.
    private var step: Int64 = 3600

    func process(_ data: Data, discontinuity: Bool) -> Data {
        var d = [UInt8](data)
        if discontinuity && lastPts >= 0, let first = Self.firstPts(d) { offset = lastPts + step - first }
        var p = 0
        var prev: Int64 = -1
        while p + 188 <= d.count {
            if d[p] != 0x47 { p += 1; continue } // resynchronisation
            if offset != 0 { shift(&d, p) }
            if let t = Self.pts(d, p) {
                if prev >= 0 && t > prev && t - prev < 9000 { step = (step * 7 + (t - prev)) / 8 }
                prev = t
                if t > lastPts || lastPts - t > Self.wrap / 2 { lastPts = t }
            }
            p += 188
        }
        return Data(d)
    }

    static func firstPts(_ d: [UInt8]) -> Int64? {
        var p = 0
        var n = 0
        var low: Int64?
        while p + 188 <= d.count && n < 400 {
            if d[p] == 0x47 {
                if let t = pts(d, p) { low = min(low ?? t, t) }
                n += 1
            }
            p += 188
        }
        return low
    }

    /// Début de la charge utile du paquet en [p].
    private static func payload(_ d: [UInt8], _ p: Int) -> Int {
        let adaptation = (d[p + 3] >> 4) & 2
        return adaptation != 0 ? p + 5 + Int(d[p + 4]) : p + 4
    }

    /// L'en-tête PES qui commence dans le paquet en [p], s'il y en a un.
    private static func pes(_ d: [UInt8], _ p: Int) -> Int? {
        guard d[p + 1] & 0x40 != 0, d[p + 3] & 0x10 != 0 else { return nil }
        let q = payload(d, p)
        guard q + 14 <= p + 188 else { return nil }
        guard d[q] == 0, d[q + 1] == 0, d[q + 2] == 1 else { return nil }
        return q
    }

    static func pts(_ d: [UInt8], _ p: Int) -> Int64? {
        guard let q = pes(d, p), d[q + 7] & 0x80 != 0 else { return nil }
        return stamp(d, q + 9)
    }

    /// PTS ou DTS sur 5 octets.
    private static func stamp(_ d: [UInt8], _ b: Int) -> Int64 {
        let a0 = Int64(d[b] & 0x0E) << 29
        let a1 = Int64(d[b + 1]) << 22
        let a2 = Int64(d[b + 2] & 0xFE) << 14
        let a3 = Int64(d[b + 3]) << 7
        let a4 = Int64(d[b + 4] & 0xFE) >> 1
        return a0 | a1 | a2 | a3 | a4
    }

    private func moved(_ t: Int64) -> Int64 {
        let r = (t + offset) % Self.wrap
        return r < 0 ? r + Self.wrap : r
    }

    private func shift(_ d: inout [UInt8], _ p: Int) {
        let hasField = (d[p + 3] >> 4) & 2 != 0
        if hasField && d[p + 4] >= 7 && d[p + 5] & 0x10 != 0 {
            // PCR : 33 bits de base (90 kHz) + 6 réservés + 9 bits d'extension.
            let b = p + 6
            let b0 = Int64(d[b]) << 25
            let b1 = Int64(d[b + 1]) << 17
            let b2 = Int64(d[b + 2]) << 9
            let b3 = Int64(d[b + 3]) << 1
            let b4 = Int64(d[b + 4]) >> 7
            let base = moved(b0 | b1 | b2 | b3 | b4)
            d[b] = UInt8(truncatingIfNeeded: base >> 25)
            d[b + 1] = UInt8(truncatingIfNeeded: base >> 17)
            d[b + 2] = UInt8(truncatingIfNeeded: base >> 9)
            d[b + 3] = UInt8(truncatingIfNeeded: base >> 1)
            let low = UInt8(truncatingIfNeeded: (base & 1) << 7)
            d[b + 4] = (d[b + 4] & 0x7F) | low
        }
        guard let q = Self.pes(d, p) else { return }
        let flags = d[q + 7] >> 6
        if flags & 2 != 0 { rewrite(&d, q + 9) }
        if flags == 3 && q + 19 <= p + 188 { rewrite(&d, q + 14) }
    }

    private func rewrite(_ d: inout [UInt8], _ b: Int) {
        let t = moved(Self.stamp(d, b))
        let top = UInt8(truncatingIfNeeded: (t >> 30) & 7) << 1
        d[b] = (d[b] & 0xF1) | top
        d[b + 1] = UInt8(truncatingIfNeeded: t >> 22)
        d[b + 2] = (UInt8(truncatingIfNeeded: (t >> 15) & 0x7F) << 1) | 1
        d[b + 3] = UInt8(truncatingIfNeeded: t >> 7)
        d[b + 4] = (UInt8(truncatingIfNeeded: t & 0x7F) << 1) | 1
    }
}
