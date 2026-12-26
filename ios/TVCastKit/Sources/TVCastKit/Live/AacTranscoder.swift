#if canImport(AVFoundation)
import AVFoundation

/// Son d'une radio (MP3 ou AAC) → AAC-LC 48 kHz stéréo en trames ADTS (comme `AacTranscoder` d'Android) : le format des
/// chaînes de télé, lu par toutes les télés, en Google Cast comme en DLNA. Une erreur : tout est refait à la trame
/// suivante. L'heure du flux (90 kHz) traverse le tout.
public final class AacTranscoder: @unchecked Sendable {
    private static let outRate = 48_000.0
    private static let rates = [96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350]
    private let lock = NSLock()
    private var key = ""
    private var dec: AVAudioConverter?
    private var decIn: AVAudioCompressedBuffer?
    private var decOut: AVAudioPCMBuffer?
    private var enc: AVAudioConverter?
    private var encIn: AVAudioPCMBuffer?
    private var encOut: AVAudioCompressedBuffer?
    // Ré-échantillonnage linéaire : position du prochain échantillon de sortie, dernier échantillon d'entrée gardé.
    private var pos = 0.0
    private var prevL: Float = 0, prevR: Float = 0
    private var left = [Float](), right = [Float]()
    /// Instant (90 kHz) du premier échantillon de [left].
    private var pendingPts: Int64 = -1

    public init() {}

    /// Une trame (MP3, ou AAC avec son en-tête ADTS) à l'instant [pts] → trames AAC ADTS prêtes, avec leur instant.
    public func push(_ frame: Data, pts: Int64) -> [(Data, Int64)] {
        lock.lock(); defer { lock.unlock() }
        guard let pcm = decode([UInt8](frame)) else { return [] }
        return encodeAll(pcm, pts: pts)
    }

    /// Du son déjà décodé (« Ma musique » : un fichier lu par iOS), en virgule flottante, une piste par canal → trames AAC
    /// ADTS prêtes, avec leur instant.
    public func push(pcm: AVAudioPCMBuffer, pts: Int64) -> [(Data, Int64)] {
        lock.lock(); defer { lock.unlock() }
        guard pcm.frameLength > 0, pcm.floatChannelData != nil, !pcm.format.isInterleaved else { return [] }
        return encodeAll(pcm, pts: pts)
    }

    private func encodeAll(_ pcm: AVAudioPCMBuffer, pts: Int64) -> [(Data, Int64)] {
        // Recalage sur l'heure de la radio si elle a sauté (reprise après coupure) : le son reste sur l'image.
        let expected = pendingPts + Int64(Double(left.count) * 90_000 / Self.outRate)
        if pendingPts < 0 || abs(pts - expected) > 18_000 {
            left.removeAll(keepingCapacity: true); right.removeAll(keepingCapacity: true)
            pendingPts = pts
        }
        resample(pcm)
        var out: [(Data, Int64)] = []
        while left.count >= 1024 {
            if let raw = encode() { out.append((Self.adts(raw), pendingPts)) }
            left.removeFirst(1024); right.removeFirst(1024)
            pendingPts += 1920 // 1024 échantillons à 48 kHz
        }
        return out
    }

    // MARK: Décodage

    private func decode(_ b: [UInt8]) -> AVAudioPCMBuffer? {
        guard b.count > 9, b[0] == 0xFF else { return nil }
        let aac = b[1] & 0xF6 == 0xF0
        var start = 0, rate = 44100, channels = 2, perPacket = 1152, object = 2
        if aac {
            start = b[1] & 1 == 1 ? 7 : 9
            object = Int(b[2] >> 6) + 1
            let i = Int(b[2] >> 2) & 15
            guard i < Self.rates.count else { return nil }
            rate = Self.rates[i]
            channels = (Int(b[2] & 1) << 2) | Int(b[3] >> 6)
            perPacket = 1024
        } else {
            let ver = Int(b[1] >> 3) & 3, i = Int(b[2] >> 2) & 3
            guard (b[1] >> 1) & 3 == 1, ver != 1, i < 3 else { return nil }
            let table: [Int] = ver == 3 ? [44100, 48000, 32000] : ver == 2 ? [22050, 24000, 16000] : [11025, 12000, 8000]
            rate = table[i]
            channels = b[3] >> 6 == 3 ? 1 : 2
            perPacket = ver == 3 ? 1152 : 576
        }
        guard channels == 1 || channels == 2 else { return nil }
        let k = "\(aac)-\(rate)-\(channels)-\(object)"
        if k != key {
            key = ""; pos = 0
            var d = AudioStreamBasicDescription(
                mSampleRate: Double(rate), mFormatID: aac ? kAudioFormatMPEG4AAC : kAudioFormatMPEGLayer3,
                mFormatFlags: aac ? UInt32(object) : 0, mBytesPerPacket: 0, mFramesPerPacket: UInt32(perPacket), mBytesPerFrame: 0,
                mChannelsPerFrame: UInt32(channels), mBitsPerChannel: 0, mReserved: 0)
            guard let inF = AVAudioFormat(streamDescription: &d),
                  let outF = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Double(rate), channels: AVAudioChannelCount(channels), interleaved: false),
                  let c = AVAudioConverter(from: inF, to: outF), let o = AVAudioPCMBuffer(pcmFormat: outF, frameCapacity: 8192) else { return nil }
            dec = c; decOut = o
            decIn = AVAudioCompressedBuffer(format: inF, packetCapacity: 1, maximumPacketSize: 8192)
            key = k
        }
        let n = b.count - start
        guard let dec, let decIn, let decOut, n > 0, n <= decIn.maximumPacketSize else { return nil }
        b.withUnsafeBytes { decIn.data.copyMemory(from: $0.baseAddress!.advanced(by: start), byteCount: n) }
        decIn.byteLength = UInt32(n)
        decIn.packetCount = 1
        decIn.packetDescriptions?[0] = AudioStreamPacketDescription(mStartOffset: 0, mVariableFramesInPacket: 0, mDataByteSize: UInt32(n))
        decOut.frameLength = 0
        if !convert(dec, decIn, to: decOut) { key = ""; return nil }
        return decOut.frameLength > 0 ? decOut : nil
    }

    /// Passe un seul tampon d'entrée au convertisseur ; false s'il bute.
    private func convert(_ c: AVAudioConverter, _ input: AVAudioBuffer, to output: AVAudioBuffer) -> Bool {
        var given = false
        var error: NSError?
        return c.convert(to: output, error: &error) { _, st in
            if given { st.pointee = .noDataNow; return nil }
            given = true
            st.pointee = .haveData
            return input
        } != .error
    }

    private func resample(_ pcm: AVAudioPCMBuffer) {
        guard let ch = pcm.floatChannelData else { return }
        let n = Int(pcm.frameLength), l = ch[0], r = pcm.format.channelCount > 1 ? ch[1] : ch[0]
        let step = pcm.format.sampleRate / Self.outRate
        // Position dans ce tampon, depuis l'échantillon -1 (le dernier du tampon précédent).
        while pos < Double(n - 1) {
            let i = Int(pos.rounded(.down)), f = Float(pos - Double(i))
            let l0 = i < 0 ? prevL : l[i], r0 = i < 0 ? prevR : r[i]
            left.append(l0 + (l[i + 1] - l0) * f)
            right.append(r0 + (r[i + 1] - r0) * f)
            pos += step
        }
        prevL = l[n - 1]; prevR = r[n - 1]
        pos -= Double(n)
    }

    // MARK: Encodage

    private func encode() -> Data? {
        if enc == nil {
            let settings: [String: Any] = [AVFormatIDKey: kAudioFormatMPEG4AAC, AVSampleRateKey: Self.outRate, AVNumberOfChannelsKey: 2]
            guard let pcm = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: Self.outRate, channels: 2, interleaved: false),
                  let aac = AVAudioFormat(settings: settings), let c = AVAudioConverter(from: pcm, to: aac) else { return nil }
            c.bitRate = 192_000
            encIn = AVAudioPCMBuffer(pcmFormat: pcm, frameCapacity: 1024)
            encOut = AVAudioCompressedBuffer(format: aac, packetCapacity: 1, maximumPacketSize: max(c.maximumOutputPacketSize, 2048))
            enc = c
        }
        guard let enc, let encIn, let encOut, let ch = encIn.floatChannelData else { return nil }
        for i in 0..<1024 { ch[0][i] = left[i]; ch[1][i] = right[i] }
        encIn.frameLength = 1024
        encOut.packetCount = 0
        encOut.byteLength = 0
        if !convert(enc, encIn, to: encOut) { self.enc = nil; return nil }
        guard encOut.packetCount > 0 else { return nil } // l'encodeur amorce : rien à sortir pour les toutes premières
        if let d = encOut.packetDescriptions?[0] {
            return Data(bytes: encOut.data.advanced(by: Int(d.mStartOffset)), count: Int(d.mDataByteSize))
        }
        return Data(bytes: encOut.data, count: Int(encOut.byteLength))
    }

    /// En-tête ADTS : AAC-LC, 48 kHz, stéréo, identifiant « MPEG-2 » comme les chaînes de télé.
    private static func adts(_ raw: Data) -> Data {
        let n = raw.count + 7
        let high = UInt8(0x80 | (n >> 11))
        let mid = UInt8((n >> 3) & 0xFF)
        let low = UInt8(((n & 7) << 5) | 0x1F)
        let head: [UInt8] = [0xFF, 0xF9, 0x4C, high, mid, low, 0xFC]
        var out = Data(head)
        out.append(raw)
        return out
    }
}
#endif
