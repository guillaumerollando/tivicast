import XCTest
@testable import TVCastKit

/// Enregistrement du direct : ce qu'on peut remonter, le point de départ, les morceaux perdus, l'horloge recalée.
final class LiveBufferTests: XCTestCase {
    private func plan(_ range: ClosedRange<Int>) -> Hls.Plan {
        var t = "#EXTM3U\n#EXT-X-TARGETDURATION:2\n#EXT-X-MEDIA-SEQUENCE:\(range.lowerBound)\n"
        for i in range { t += "#EXTINF:2,\ns\(i).ts\n" }
        return Hls.parseMedia(t, base: "http://127.0.0.1:9/live.m3u8", splitAudio: false)
    }

    private func buffer(_ range: ClosedRange<Int>, lost: Set<Int> = []) -> LiveBuffer {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        return LiveBuffer(headers: [:], first: plan(range), dir: dir) { s in
            lost.contains(s.seq) ? nil : Data("m\(s.seq)".utf8)
        }
    }

    func testStartAndWindow() {
        let b = buffer(10...19)
        defer { b.close() }
        XCTAssertEqual(b.startFor(0), 17)
        XCTAssertEqual(b.window, 14, accuracy: 0.01)
        XCTAssertEqual(b.startFor(6), 14)
        XCTAssertEqual(b.startFor(500), 10)
    }

    /// La chaîne n'a plus les premiers morceaux : ils restent lisibles, puisqu'ils sont enregistrés.
    func testKeepsWhatTheChannelDropped() async throws {
        let b = buffer(1...6, lost: [3])
        b.start()
        defer { b.close() }
        var seq = b.startFor(500)
        XCTAssertEqual(seq, 1)
        var got: [Int] = []
        while got.count < 5, let e = await b.next(seq) { got.append(e.seg.seq); seq = e.seg.seq + 1 }
        XCTAssertEqual(got, [1, 2, 4, 5, 6])
        b.append(plan(20...25))
        XCTAssertEqual(b.startFor(500), 1)
        let first = await b.next(1)
        let data = try Data(contentsOf: XCTUnwrap(first?.file))
        XCTAssertEqual(String(decoding: data, as: UTF8.self), "m1")
    }

    /// Le relais fermé par iOS se rouvre au même port ; ouvert, on n'y touche pas.
    func testRelayRevives() throws {
        let r = RelayServer()
        try r.start()
        let p = r.port
        r.revive()
        XCTAssertEqual(r.port, p)
        r.breakForTest()
        XCTAssertFalse(LocalNet.portOpen("127.0.0.1", p, timeoutMs: 500))
        r.revive()
        XCTAssertTrue(LocalNet.portOpen("127.0.0.1", r.port, timeoutMs: 1000))
        r.stop()
    }

    /// Serveur qui ignore la plage demandée : on ne garde que le début.
    func testProbeStopsEarly() async throws {
        let r = RelayServer()
        try r.start()
        defer { r.stop() }
        let u = "http://127.0.0.1:\(r.port)" + r.registerBytes(Data(repeating: 7, count: 3_000_000), mime: "video/mp4", ext: "mp4")
        let got = try await Http.probe(u, bytes: 1024, timeout: 5)
        XCTAssertEqual(got.body, Data(repeating: 7, count: 1024))
    }

    /// Un paquet TS avec un PTS (et un PCR), pour contrôler le recalage.
    private func packet(pts t: Int64) -> [UInt8] {
        var p = [UInt8](repeating: 0xFF, count: 188)
        p[0] = 0x47; p[1] = 0x41; p[2] = 0; p[3] = 0x30
        p[4] = 7; p[5] = 0x10
        p[6] = UInt8(truncatingIfNeeded: t >> 25)
        p[7] = UInt8(truncatingIfNeeded: t >> 17)
        p[8] = UInt8(truncatingIfNeeded: t >> 9)
        p[9] = UInt8(truncatingIfNeeded: t >> 1)
        p[10] = UInt8(truncatingIfNeeded: (t & 1) << 7) | 0x7E
        p[11] = 0
        let q = 12
        p[q] = 0; p[q + 1] = 0; p[q + 2] = 1; p[q + 3] = 0xE0
        p[q + 6] = 0x80; p[q + 7] = 0x80; p[q + 8] = 5
        let top = UInt8(truncatingIfNeeded: (t >> 30) & 7) << 1
        p[q + 9] = 0x21 | top
        p[q + 10] = UInt8(truncatingIfNeeded: t >> 22)
        p[q + 11] = (UInt8(truncatingIfNeeded: (t >> 15) & 0x7F) << 1) | 1
        p[q + 12] = UInt8(truncatingIfNeeded: t >> 7)
        p[q + 13] = (UInt8(truncatingIfNeeded: t & 0x7F) << 1) | 1
        return p
    }

    func testClockIsContinuousAfterACut() {
        let c = TsClock()
        let a = packet(pts: 5_000_000_000) + packet(pts: 5_000_003_600)
        XCTAssertEqual(c.process(Data(a), discontinuity: false), Data(a))
        let out = [UInt8](c.process(Data(packet(pts: 900) + packet(pts: 4500)), discontinuity: true))
        XCTAssertEqual(TsClock.pts(out, 0), 5_000_007_200)
        XCTAssertEqual(TsClock.pts(out, 188), 5_000_010_800)
        XCTAssertEqual(out, packet(pts: 5_000_007_200) + packet(pts: 5_000_010_800))
    }
}
