import XCTest
@testable import TVCastKit

/// Sous-titres intégrés : le MP4 « virtuel » garde ses images à leur place et reçoit les répliques à la fin.
final class Mp4SubtitlerTests: XCTestCase {
    private func be(_ v: Int, _ n: Int = 4) -> [UInt8] {
        var out: [UInt8] = []
        for i in 0..<n { out.append(UInt8(truncatingIfNeeded: v >> ((n - 1 - i) * 8))) }
        return out
    }
    private func box(_ type: String, _ body: [UInt8]) -> [UInt8] { be(8 + body.count) + Array(type.utf8) + body }

    /// Un MP4 minuscule : une piste, un seul morceau d'image (« IMAGE »).
    private func movie(indexFirst: Bool) -> [UInt8] {
        let ftyp = box("ftyp", Array("isom".utf8) + be(0))
        let image = box("mdat", Array("IMAGE".utf8))
        func index(_ at: Int) -> [UInt8] {
            var head: [UInt8] = be(0) + be(0) + be(0)
            head += be(1000) + be(5000)
            head += [UInt8](repeating: 0, count: 76)
            head += be(2)
            let table = box("stco", be(0) + be(1) + be(at))
            let trak = box("trak", box("mdia", box("minf", box("stbl", table))))
            return box("moov", box("mvhd", head) + trak)
        }
        let size = index(0).count
        if indexFirst { return ftyp + index(ftyp.count + size + 8) + image }
        return ftyp + image + index(ftyp.count + 8)
    }

    private func check(indexFirst: Bool) async throws {
        let bytes = Data(movie(indexFirst: indexFirst))
        let source = ByteProvider(size: bytes.count) { off, len in Data(bytes.dropFirst(off).prefix(len)) }
        let cues = [Subtitles.Cue(start: 1000, end: 2000, text: "Bonjour")]
        let plan = try await Mp4Subtitler.build(source, cues: cues, language: "fra")
        var out = Data()
        while out.count < plan.total {
            let part = try await plan.read(out.count, 7, from: source)
            if part.isEmpty { break }
            out.append(part)
        }
        XCTAssertEqual(out.count, plan.total)
        let all = [UInt8](out)
        // La première table d'emplacements (celle de l'image) montre toujours « IMAGE », la seconde les répliques.
        let spots = chunkOffsets(all)
        XCTAssertEqual(spots.count, 2)
        guard spots.count == 2 else { return }
        XCTAssertEqual(Array(all[spots[0]..<(spots[0] + 5)]), Array("IMAGE".utf8))
        // Un silence (deux octets nuls), puis « Bonjour » précédé de sa longueur.
        XCTAssertEqual(Array(all[spots[1]...]), [0, 0, 0, 7] + Array("Bonjour".utf8))
    }

    private func chunkOffsets(_ b: [UInt8]) -> [Int] {
        let mark = Array("co64".utf8)
        var out: [Int] = []
        var i = 0
        while i + 20 <= b.count {
            if Array(b[i..<(i + 4)]) == mark {
                var v = 0
                for k in 0..<8 { v = (v << 8) | Int(b[i + 12 + k]) }
                out.append(v)
            }
            i += 1
        }
        return out
    }

    func testIndexAtStart() async throws { try await check(indexFirst: true) }
    func testIndexAtEnd() async throws { try await check(indexFirst: false) }
}
