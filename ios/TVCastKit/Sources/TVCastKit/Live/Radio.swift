import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Radios en ligne de l'ambiance (comme `Radio` d'Android) : leur son est glissé tel quel dans la vidéo en direct
/// ([LiveStream]), sans réencodage : les trames MP3 ou AAC sont découpées et calées sur l'horloge de la vidéo.
public enum Radio {
    /// Une radio : nom, adresse du flux (et, trouvée par recherche, son pays et son logo).
    public struct Station: Codable, Hashable, Sendable {
        public let name: String
        public let url: String
        public var country: String?
        public var logo: String?
        public init(name: String, url: String, country: String? = nil, logo: String? = nil) {
            self.name = name; self.url = url; self.country = country; self.logo = logo
        }
    }

    // MARK: Trames

    /// Découpage des trames MP3 (MPEG audio couche III) et AAC (ADTS).
    public enum Frames {
        public struct Frame: Equatable { public let start: Int; public let length: Int; public let samples: Int; public let rate: Int }
        static let mp3Rates = [[44100, 48000, 32000], [22050, 24000, 16000], [11025, 12000, 8000]]
        static let kbpsV1 = [0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320]
        static let kbpsV2 = [0, 8, 16, 24, 32, 40, 48, 56, 64, 80, 96, 112, 128, 144, 160]
        static let aacRates = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]

        /// MP3 (0x03) ou AAC ADTS (0x0F) : trois trames d'affilée bien formées ; nil sinon.
        public static func detect(_ b: [UInt8], _ n: Int) -> UInt8? {
            for type: UInt8 in [0x03, 0x0F] {
                var off = 0, ok = 0
                while ok < 3 {
                    guard let f = next(b, from: off, to: n, type: type), f.start + f.length <= n else { break }
                    if ok > 0 && f.start != off { ok = 0 } // pas collée à la précédente : faux départ
                    ok += 1
                    off = f.start + f.length
                }
                if ok >= 3 { return type }
            }
            return nil
        }

        /// Prochaine trame à partir de [from] (cherche l'en-tête), ou nil s'il n'y en a pas avant [to].
        public static func next(_ b: [UInt8], from: Int, to: Int, type: UInt8) -> Frame? {
            var i = from
            while i + 7 <= to {
                if b[i] == 0xFF && b[i + 1] & 0xE0 == 0xE0, let f = type == 0x0F ? adts(b, i) : mp3(b, i) { return f }
                i += 1
            }
            return nil
        }

        static func mp3(_ b: [UInt8], _ i: Int) -> Frame? {
            let h1 = Int(b[i + 1]), h2 = Int(b[i + 2])
            let ver = (h1 >> 3) & 3, layer = (h1 >> 1) & 3
            if ver == 1 || layer != 1 { return nil } // couche III seulement
            let br = (h2 >> 4) & 15, sr = (h2 >> 2) & 3, pad = (h2 >> 1) & 1
            if br == 0 || br == 15 || sr == 3 { return nil }
            let v1 = ver == 3
            let rate = mp3Rates[v1 ? 0 : ver == 2 ? 1 : 2][sr]
            let kbps = (v1 ? kbpsV1 : kbpsV2)[br]
            let len = (v1 ? 144 : 72) * kbps * 1000 / rate + pad
            return len < 24 ? nil : Frame(start: i, length: len, samples: v1 ? 1152 : 576, rate: rate)
        }

        static func adts(_ b: [UInt8], _ i: Int) -> Frame? {
            if Int(b[i + 1]) & 0xF6 != 0xF0 { return nil } // synchro 0xFFF, couche 00
            let sr = (Int(b[i + 2]) >> 2) & 15
            if sr >= aacRates.count { return nil }
            let len = ((Int(b[i + 3]) & 3) << 11) | (Int(b[i + 4]) << 3) | (Int(b[i + 5]) >> 5)
            let blocks = (Int(b[i + 6]) & 3) + 1
            return len < 7 ? nil : Frame(start: i, length: len, samples: 1024 * blocks, rate: aacRates[sr])
        }
    }

    /// Retire les blocs « ICY » (titre du morceau) glissés dans le son tous les [every] octets ; garde le dernier titre.
    public final class IcyReader {
        let every: Int
        var left: Int
        var metaLeft = -1
        var meta = [UInt8]()
        public private(set) var title: String?
        public var onTitle: ((String) -> Void)?

        public init(every: Int) { self.every = every; left = every }

        /// Le son seul (sans les blocs de titre) d'un morceau reçu.
        public func feed(_ chunk: Data) -> [UInt8] {
            guard every > 0 else { return [UInt8](chunk) }
            var out = [UInt8]()
            out.reserveCapacity(chunk.count)
            var i = chunk.startIndex
            while i < chunk.endIndex {
                if metaLeft > 0 {
                    let n = min(metaLeft, chunk.endIndex - i)
                    meta += chunk[i..<(i + n)]
                    metaLeft -= n
                    i += n
                    if metaLeft == 0 { finishMeta() }
                } else if left == 0 {
                    // Octet de longueur du bloc (× 16).
                    metaLeft = Int(chunk[i]) * 16
                    i += 1
                    if metaLeft == 0 { left = every; metaLeft = -1 }
                } else {
                    let n = min(left, chunk.endIndex - i)
                    out += chunk[i..<(i + n)]
                    left -= n
                    i += n
                }
            }
            return out
        }

        private func finishMeta() {
            let text = String(decoding: meta, as: UTF8.self).trimmingCharacters(in: CharacterSet(charactersIn: "\u{0}"))
            meta = []
            metaLeft = -1
            left = every
            if let r = text.range(of: #"StreamTitle='(.*?)';"#, options: .regularExpression) {
                let t = String(text[r]).dropFirst(13).dropLast(2).trimmingCharacters(in: .whitespaces)
                if !t.isEmpty && t != title { title = t; onTitle?(t) }
            }
        }
    }

    // MARK: Le son d'une radio

    /// Le son d'une radio, en continu vers une vidéo en direct. [open] se connecte et reconnaît le format ;
    /// [run] glisse les trames dans le flux jusqu'à l'arrêt, en se reconnectant seul après une coupure.
    public final class Feed: @unchecked Sendable {
        public let station: Station
        /// 0x03 : MP3, 0x0F : AAC ADTS.
        public let streamType: UInt8
        public let sampleRate: Int
        public var onTitle: (@Sendable (String) -> Void)?
        /// Chaque trame envoyée (pour l'analyse du son des visualiseurs).
        public var onFrame: (@Sendable (Data, Int64) -> Void)?
        /// Conversion du son avant l'envoi (AAC des chaînes de télé) ; nil : les trames passent telles quelles.
        public var transcode: (@Sendable (Data, Int64) -> [(Data, Int64)])?
        private var stream: HttpStream?
        private var icy: IcyReader
        private var pending: [UInt8]
        public private(set) var stopped = false

        init(station: Station, stream: HttpStream, icy: IcyReader, head: [UInt8], type: UInt8, rate: Int) {
            self.station = station; self.stream = stream; self.icy = icy; pending = head; streamType = type; sampleRate = rate
        }

        /// Se connecte et reconnaît le format ; nil si la radio ne répond pas ou n'envoie pas de MP3 / AAC.
        public static func open(_ st: Station) async -> Feed? {
            guard let (s, icy) = try? await connect(st.url) else { return nil }
            var head = [UInt8]()
            while head.count < 8 * 1024, let chunk = try? await s.next() { head += icy.feed(chunk) }
            guard let type = Frames.detect(head, head.count) else { s.cancel(); return nil }
            let rate = Frames.next(head, from: 0, to: head.count, type: type)?.rate ?? 0
            return Feed(station: st, stream: s, icy: icy, head: head, type: type, rate: rate)
        }

        static func connect(_ url: String) async throws -> (HttpStream, IcyReader) {
            let (s, h) = try await HttpStream.open(url, headers: ["Icy-MetaData": "1", "User-Agent": "UniversalTVCast-iOS"], timeout: 15)
            guard (200..<300).contains(h.code) else { s.cancel(); throw HttpError.status(h.code) }
            let every = h.header("icy-metaint").flatMap { Int($0.trimmingCharacters(in: .whitespaces)) } ?? 0
            return (s, IcyReader(every: every))
        }

        public func stop() { stopped = true; stream?.cancel() }

        /// Lit les trames et les envoie au flux, calées sur son horloge (un peu d'avance, jamais trop).
        /// [clock] : instant présent de la vidéo (90 kHz), négatif tant qu'elle n'a pas commencé.
        /// Le son ne recule jamais : une radio qui prend la suite d'une autre repart de `live.audioEnd`.
        public func run(into live: LiveStream, clock: @escaping @Sendable () -> Int64) async {
            icy.onTitle = { [weak self] t in self?.onTitle?(t) }
            if let t = icy.title { onTitle?(t) }
            var buf = pending
            pending = []
            var pts: Int64 = -1
            var failures = 0
            while !stopped && live.running {
                var off = 0
                while let f = Frames.next(buf, from: off, to: buf.count, type: streamType), f.start + f.length <= buf.count {
                    let now = clock()
                    if now < 0 { off = f.start + f.length; continue }
                    if pts < 0 || pts < now - 27_000 { pts = max(now + 18_000, live.audioEnd) }
                    let frame = Data(buf[f.start..<(f.start + f.length)])
                    if let transcode { for (f, p) in transcode(frame, pts) { live.audio(f, pts: p) } } else { live.audio(frame, pts: pts) }
                    onFrame?(frame, pts)
                    pts += Int64(f.samples) * 90_000 / Int64(f.rate)
                    live.audioEnd = pts
                    off = f.start + f.length
                    // Pas plus de 1,5 s d'avance (la radio envoie souvent une réserve d'un coup au départ).
                    let ahead = pts - clock()
                    if ahead > 135_000 { try? await Task.sleep(nanoseconds: UInt64((ahead - 90_000) * 1_000_000 / 90)) }
                }
                if off > 0 { buf.removeFirst(off) }
                if buf.count > 256 * 1024 { buf.removeAll() } // pas une seule trame reconnue : on repart de zéro
                do {
                    guard let chunk = try await stream?.next() else { throw HttpError.status(0) }
                    buf += icy.feed(chunk)
                    failures = 0
                } catch {
                    if stopped || !live.running { break }
                    failures += 1
                    if failures > 6 { break }
                    try? await Task.sleep(nanoseconds: UInt64(1_500_000_000 * failures))
                    stream?.cancel()
                    if let (s, i) = try? await Self.connect(station.url) {
                        stream = s
                        i.onTitle = icy.onTitle
                        icy = i
                        buf = []
                    }
                }
            }
            stop()
        }
    }
}
