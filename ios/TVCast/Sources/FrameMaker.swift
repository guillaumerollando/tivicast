import Foundation
import CoreImage
import CoreVideo
import VideoToolbox
import UIKit
import TVCastKit

/// La vidéo de l'ambiance, fabriquée sur l'iPhone (comme `SlideStream` d'Android) : 25 images par seconde en 1080p,
/// dessinées par la carte graphique (photo recadrée avec un zoom très lent, fondu doux entre deux photos, calque de
/// l'heure et du morceau), encodées en H.264 par le matériel, puis mises en MPEG-TS dans un [LiveStream].
final class FrameMaker: @unchecked Sendable {
    static let width = 1920
    static let height = 1080
    static let fps = 25

    /// Taille de la vidéo envoyée : 720p vers Google Cast (comme Android), 1080p en DLNA. Tout est dessiné en 1080p puis réduit.
    let outWidth: Int, outHeight: Int
    private var scale: CGFloat { CGFloat(outWidth) / CGFloat(Self.width) }

    let live = LiveStream()
    private let ci = CIContext(options: [.cacheIntermediates: false, .priorityRequestLow: false])
    private var pool: CVPixelBufferPool?
    private var session: VTCompressionSession?
    private let queue = DispatchQueue(label: "ambiance.frames", qos: .userInitiated)
    private var timer: DispatchSourceTimer?
    private let lock = NSLock()
    private var startNs: UInt64 = 0
    private var frameIndex: Int64 = 0

    // Ce qui est dessiné (protégé par lock).
    private var current: CIImage?
    private var previous: CIImage?
    private var currentAt: TimeInterval = 0
    private var previousAt: TimeInterval = 0
    private var overlay: CIImage?
    /// Visualiseur : dessiné à la place des photos.
    var visual: ((CGContext, CGSize, TimeInterval) -> Void)?
    /// Durée du fondu entre deux photos, durée d'une photo (zoom lent).
    var fadeSeconds: TimeInterval = 1.8
    var slideSeconds: TimeInterval = 30

    /// Horodatage vidéo (90 kHz) de l'instant présent ; −1 tant que la première image n'est pas faite.
    var ptsNow: Int64 {
        lock.lock(); defer { lock.unlock() }
        guard startNs > 0 else { return -1 }
        return Int64(DispatchTime.now().uptimeNanoseconds - startNs) * 9 / 100_000 + 90_000
    }

    init?(hd720: Bool) {
        outWidth = hd720 ? 1280 : Self.width
        outHeight = hd720 ? 720 : Self.height
        var p: CVPixelBufferPool?
        let attrs: [String: Any] = [
            kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_32BGRA,
            kCVPixelBufferWidthKey as String: outWidth, kCVPixelBufferHeightKey as String: outHeight,
            kCVPixelBufferIOSurfacePropertiesKey as String: [:],
            kCVPixelBufferCGImageCompatibilityKey as String: true, kCVPixelBufferCGBitmapContextCompatibilityKey as String: true,
        ]
        CVPixelBufferPoolCreate(nil, nil, attrs as CFDictionary, &p)
        pool = p
        var s: VTCompressionSession?
        let status = VTCompressionSessionCreate(allocator: nil, width: Int32(outWidth), height: Int32(outHeight), codecType: kCMVideoCodecType_H264,
                                                encoderSpecification: nil, imageBufferAttributes: nil, compressedDataAllocator: nil,
                                                outputCallback: nil, refcon: nil, compressionSessionOut: &s)
        guard status == noErr, let s, pool != nil else { return nil }
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_RealTime, value: kCFBooleanTrue)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AllowFrameReordering, value: kCFBooleanFalse)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ProfileLevel, value: kVTProfileLevel_H264_High_AutoLevel)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_AverageBitRate, value: (hd720 ? 4_000_000 : 6_000_000) as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_MaxKeyFrameInterval, value: Self.fps as CFNumber)
        VTSessionSetProperty(s, key: kVTCompressionPropertyKey_ExpectedFrameRate, value: Self.fps as CFNumber)
        VTCompressionSessionPrepareToEncodeFrames(s)
        session = s
    }

    // MARK: Ce qu'on montre

    /// Affiche cette photo (fondu depuis la précédente), recadrée pour remplir l'écran.
    func show(_ image: UIImage) {
        guard let cg = image.cgImage else { return }
        let img = CIImage(cgImage: cg)
        lock.lock()
        previous = current
        previousAt = currentAt
        current = img
        currentAt = Date.timeIntervalSinceReferenceDate
        lock.unlock()
    }

    /// Calque posé par-dessus chaque image (heure, crédit, morceau), refait par l'appelant quand il change.
    func setOverlay(_ image: UIImage?) {
        let o = image?.cgImage.map { CIImage(cgImage: $0) }
        lock.lock(); overlay = o; lock.unlock()
    }

    // MARK: Boucle

    func start() {
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now(), repeating: .nanoseconds(1_000_000_000 / Self.fps), leeway: .milliseconds(2))
        t.setEventHandler { [weak self] in self?.tick() }
        timer = t
        t.resume()
    }

    func stop() {
        timer?.cancel()
        timer = nil
        live.stop()
        if let s = session {
            VTCompressionSessionCompleteFrames(s, untilPresentationTimeStamp: .invalid)
            VTCompressionSessionInvalidate(s)
        }
        session = nil
    }

    private func tick() {
        guard let pool, let session else { return }
        var pb: CVPixelBuffer?
        CVPixelBufferPoolCreatePixelBuffer(nil, pool, &pb)
        guard let pb else { return }
        let now = Date.timeIntervalSinceReferenceDate
        lock.lock()
        if startNs == 0 { startNs = DispatchTime.now().uptimeNanoseconds }
        let cur = current, prev = previous, curAt = currentAt, prevAt = previousAt, over = overlay, viz = visual
        let pts = Int64(DispatchTime.now().uptimeNanoseconds - startNs) * 9 / 100_000 + 90_000
        lock.unlock()

        let full = CGRect(x: 0, y: 0, width: Self.width, height: Self.height)
        let size = CGSize(width: outWidth, height: outHeight)
        let shrink = CGAffineTransform(scaleX: scale, y: scale)
        if let viz {
            // Visualiseur : dessiné directement dans l'image (Core Graphics).
            CVPixelBufferLockBaseAddress(pb, [])
            if let ctx = CGContext(data: CVPixelBufferGetBaseAddress(pb), width: outWidth, height: outHeight, bitsPerComponent: 8,
                                   bytesPerRow: CVPixelBufferGetBytesPerRow(pb), space: CGColorSpaceCreateDeviceRGB(),
                                   bitmapInfo: CGImageAlphaInfo.premultipliedFirst.rawValue | CGBitmapInfo.byteOrder32Little.rawValue) {
                ctx.setFillColor(UIColor.black.cgColor)
                ctx.fill(CGRect(origin: .zero, size: size))
                // Repère d'UIKit : origine en haut à gauche.
                ctx.translateBy(x: 0, y: size.height)
                ctx.scaleBy(x: 1, y: -1)
                viz(ctx, size, now)
            }
            CVPixelBufferUnlockBaseAddress(pb, [])
            if let over {
                ci.render(over.transformed(by: shrink).composited(over: CIImage(cvPixelBuffer: pb)), to: pb, bounds: CGRect(origin: .zero, size: size), colorSpace: CGColorSpaceCreateDeviceRGB())
            }
        } else {
            var frame = CIImage(color: .black).cropped(to: full)
            let t = min(1, max(0, (now - curAt) / fadeSeconds))
            let e = t * t * (3 - 2 * t) // fondu doux
            if let prev, t < 1 { frame = cover(prev, age: now - prevAt).composited(over: frame) }
            if let cur {
                let img = cover(cur, age: now - curAt)
                frame = (e >= 1 ? img : img.applyingFilter("CIColorMatrix", parameters: ["inputAVector": CIVector(x: 0, y: 0, z: 0, w: e)]))
                    .composited(over: frame)
            }
            if let over { frame = over.composited(over: frame) }
            ci.render(frame.transformed(by: shrink), to: pb, bounds: CGRect(origin: .zero, size: size), colorSpace: CGColorSpaceCreateDeviceRGB())
        }

        let time = CMTime(value: pts, timescale: 90_000)
        frameIndex += 1
        VTCompressionSessionEncodeFrame(session, imageBuffer: pb, presentationTimeStamp: time, duration: CMTime(value: 3600, timescale: 90_000),
                                        frameProperties: nil, infoFlagsOut: nil) { [weak self] status, _, sample in
            guard status == noErr, let sample, let self else { return }
            self.deliver(sample)
        }
    }

    /// Photo en plein écran (recadrée) avec un zoom très lent pendant la durée d'une photo (effet Ken Burns).
    private func cover(_ img: CIImage, age: TimeInterval) -> CIImage {
        let ext = img.extent
        let base = max(CGFloat(Self.width) / ext.width, CGFloat(Self.height) / ext.height)
        let k = base * (1 + 0.06 * CGFloat(min(1, age / max(slideSeconds, 1))))
        let w = ext.width * k, h = ext.height * k
        return img.transformed(by: CGAffineTransform(scaleX: k, y: k)
            .concatenating(CGAffineTransform(translationX: (CGFloat(Self.width) - w) / 2 - ext.minX * k, y: (CGFloat(Self.height) - h) / 2 - ext.minY * k)))
            .cropped(to: CGRect(x: 0, y: 0, width: Self.width, height: Self.height))
    }

    // MARK: H.264 → Annex-B → MPEG-TS

    private func deliver(_ sample: CMSampleBuffer) {
        guard let block = CMSampleBufferGetDataBuffer(sample), let fmt = CMSampleBufferGetFormatDescription(sample) else { return }
        let attachments = CMSampleBufferGetSampleAttachmentsArray(sample, createIfNecessary: false) as? [[CFString: Any]]
        let key = !(attachments?.first?[kCMSampleAttachmentKey_NotSync] as? Bool ?? false)
        var out = Data()
        let start: [UInt8] = [0, 0, 0, 1]
        if key {
            // SPS et PPS devant chaque image clé (une télé peut prendre le flux en route).
            var count = 0
            CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: 0, parameterSetPointerOut: nil,
                                                               parameterSetSizeOut: nil, parameterSetCountOut: &count, nalUnitHeaderLengthOut: nil)
            for i in 0..<count {
                var ptr: UnsafePointer<UInt8>?
                var size = 0
                if CMVideoFormatDescriptionGetH264ParameterSetAtIndex(fmt, parameterSetIndex: i, parameterSetPointerOut: &ptr,
                                                                      parameterSetSizeOut: &size, parameterSetCountOut: nil, nalUnitHeaderLengthOut: nil) == noErr,
                   let ptr {
                    out.append(contentsOf: start)
                    out.append(ptr, count: size)
                }
            }
        }
        var length = 0
        var dataPtr: UnsafeMutablePointer<CChar>?
        guard CMBlockBufferGetDataPointer(block, atOffset: 0, lengthAtOffsetOut: nil, totalLengthOut: &length, dataPointerOut: &dataPtr) == noErr,
              let dataPtr else { return }
        // AVCC (longueur sur 4 octets) → Annex-B (code de départ).
        var off = 0
        while off + 4 <= length {
            var n: UInt32 = 0
            memcpy(&n, dataPtr + off, 4)
            let nal = Int(UInt32(bigEndian: n))
            off += 4
            guard off + nal <= length else { break }
            out.append(contentsOf: start)
            dataPtr.advanced(by: off).withMemoryRebound(to: UInt8.self, capacity: nal) { out.append($0, count: nal) }
            off += nal
        }
        let pts = CMSampleBufferGetPresentationTimeStamp(sample).convertScale(90_000, method: .default).value
        live.frame(out, pts: pts, key: key)
    }
}
