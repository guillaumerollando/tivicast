import XCTest
import Foundation
import Crypto
import _CryptoExtras
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import TVCastKit

/// Listes HLS fabriquées dans la page (cas xtremestream du 22/12) : liste maîtresse en mémoire, variante en `data:`,
/// morceaux chiffrés par la page sans « #EXT-X-KEY ». Le relais sert à la fois les faux morceaux du site et les listes
/// fabriquées : tout tourne sans réseau ni ffmpeg.
final class InlineHlsTests: XCTestCase {
    static let relay = RelayServer()
    static let key = Data((0..<16).map { UInt8($0 * 11 + 5) })

    override class func setUp() {
        super.setUp()
        try? relay.start()
    }

    override class func tearDown() {
        relay.stop()
        super.tearDown()
    }

    var base: String { Self.relay.baseUrl(host: "127.0.0.1") }

    /// Faux morceau MPEG-TS : paquets de 188 octets commençant par 0x47.
    static func ts(_ n: Int) -> Data {
        var d = Data()
        for p in 0..<30 { d.append(0x47); d.append(contentsOf: (0..<187).map { UInt8(($0 + p + n * 7) & 0xFF) }) }
        return d
    }

    static func encrypt(_ d: Data, seq: Int) throws -> Data {
        var iv = [UInt8](repeating: 0, count: 8)
        withUnsafeBytes(of: UInt64(seq).bigEndian) { iv.append(contentsOf: $0) }
        return try AES._CBC.encrypt(d, using: SymmetricKey(data: key), iv: AES._CBC.IV(ivBytes: iv))
    }

    /// Les morceaux sur le « site » (le relais), chiffrés ou non, et la liste de la variante qui les cite.
    func variant(encrypted: Bool, seq0: Int = 4) throws -> String {
        var lines = ["#EXTM3U", "#EXT-X-VERSION:3", "#EXT-X-TARGETDURATION:4", "#EXT-X-MEDIA-SEQUENCE:\(seq0)"]
        for i in 0..<3 {
            let plain = Self.ts(i)
            let body = encrypted ? try Self.encrypt(plain, seq: seq0 + i) : plain
            let path = Self.relay.registerInline(body, mime: "text/html", name: "seg\(i).html")
            lines += ["#EXTINF:4.000,", base + path]
        }
        lines.append("#EXT-X-ENDLIST")
        return lines.joined(separator: "\n")
    }

    func master(_ variant: String) -> String {
        "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=800000,RESOLUTION=1280x720\ndata:application/vnd.apple.mpegurl;base64,"
            + Data(variant.utf8).base64EncodedString() + "\n"
    }

    func build(_ text: String, key: Data?) async -> InlineHls.Result? {
        await InlineHls.build(text: text, referer: base + "/embed/frame", key: key,
                              fetchHead: { u in (try? await Http.fetch(u, headers: ["Range": "bytes=0-4095"], timeout: 5))?.body.prefix(4096) },
                              put: { Self.relay.registerInline($0, mime: $1, name: $2) })
    }

    func testEncryptedByThePageThenServedAsPlainHls() async throws {
        let text = master(try variant(encrypted: true))
        // Sans la clé : rien à proposer (elle arrive d'habitude juste après).
        let none = await build(text, key: nil)
        XCTAssertNil(none)
        let wrong = await build(text, key: Data(repeating: 1, count: 16))
        XCTAssertNil(wrong)
        let built = await build(text, key: Self.key)
        let r = try XCTUnwrap(built)
        XCTAssertTrue(r.keyed)
        XCTAssertEqual(r.duration, 12, accuracy: 0.01)
        XCTAssertTrue(r.path.hasPrefix("/x/x") && r.path.hasSuffix("/master.m3u8"))

        // Une nouvelle vidéo envoyée ne vide pas les listes fabriquées.
        Self.relay.reset()
        let url = base + r.path
        let m = try await Http.fetch(url).text
        XCTAssertFalse(m.contains("data:"))
        // La liste maîtresse cite sa variante par un chemin du relais ; la variante, la clé.
        let plan = try await Hls.load(url, headers: [:])
        XCTAssertEqual(plan.segs.count, 3)
        XCTAssertEqual(plan.segs.first?.seq, 4)
        let keyUri = try XCTUnwrap(plan.segs.first?.key?.uri)
        XCTAssertTrue(keyUri.hasPrefix(base + "/x/x"))
        let served = try await Http.fetch(keyUri).body
        XCTAssertEqual(served, Self.key)

        // Relayée vers une télé DLNA : un seul flux MPEG-TS, déchiffré.
        let ts = Self.relay.register(url: url, headers: ["Referer": base + "/embed/frame"], mime: "video/mp2t", hls: true)
        let body = try await Http.fetch(base + ts, timeout: 20).body
        XCTAssertEqual(body, (0..<3).reduce(Data()) { $0 + Self.ts($1) })
    }

    func testClearSegmentsServedAsIs() async throws {
        let v = try variant(encrypted: false)
        let built = await build(v, key: nil)
        let r = try XCTUnwrap(built)
        XCTAssertFalse(r.keyed)
        let m = try await Http.fetch(base + r.path).text
        XCTAssertFalse(m.contains("#EXT-X-KEY"))
        XCTAssertEqual(Hls.parseMedia(m, base: base + r.path, splitAudio: false).segs.count, 3)
    }

    func testNoSegmentsNothing() async {
        let r = await build("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\ndata:application/vnd.apple.mpegurl;base64,I0VYVE0zVQ==\n", key: Self.key)
        XCTAssertNil(r)
    }

    func testPieces() {
        XCTAssertEqual(InlineHls.decodeDataUrl("data:application/vnd.apple.mpegurl,%23EXTM3U%0Aa.ts"), "#EXTM3U\na.ts")
        XCTAssertEqual(InlineHls.decodeDataUrl("data:x;base64,I0VYVE0zVQ"), "#EXTM3U")
        XCTAssertNil(InlineHls.decodeDataUrl("http://a/b"))
        XCTAssertTrue(InlineHls.looksLikeMedia(Self.ts(0)))
        XCTAssertTrue(InlineHls.looksLikeMedia(Data([0, 0, 0, 0x18]) + Data("ftypisom".utf8)))
        XCTAssertTrue(InlineHls.looksLikeMedia(Data("ID3\u{4}".utf8)))
        XCTAssertFalse(InlineHls.looksLikeMedia(Data("<html>".utf8)))
        XCTAssertFalse(InlineHls.looksLikeMedia(Data()))
        XCTAssertEqual(InlineHls.key(hex: "000102030405060708090a0b0c0d0e0f"), Data(0..<16))
        XCTAssertNil(InlineHls.key(hex: "zz"))
        let lines = InlineHls.absolute("#EXTM3U\n#EXT-X-MAP:URI=\"init.mp4\"\n#EXTINF:2,\nseg.ts", base: "https://cdn.example/v/list")
        XCTAssertEqual(lines, ["#EXTM3U", "#EXT-X-MAP:URI=\"https://cdn.example/v/init.mp4\"", "#EXTINF:2,", "https://cdn.example/v/seg.ts"])
        XCTAssertEqual(InlineHls.insertKey(lines, uri: "/x/x1/key.bin")[2], "#EXT-X-KEY:METHOD=AES-128,URI=\"/x/x1/key.bin\"")
    }

    func testRelayKeepsLastSixtyAndRehosts() async throws {
        let r = RelayServer()
        let first = r.registerInline(Data("a".utf8), mime: "text/plain", name: "a.txt")
        for _ in 0..<RelayServer.inlineKept { _ = r.registerInline(Data("b".utf8), mime: "text/plain", name: "b.txt") }
        let id = String(first.split(separator: "/")[1])
        XCTAssertNil(r.entry(id))
        r.reset()
        XCTAssertNotNil(r.entry("x2"))
        let port = Self.relay.port
        XCTAssertEqual(Self.relay.currentUrl("http://127.0.0.1:\(port)/x/x5/master.m3u8"), Self.relay.baseUrl() + "/x/x5/master.m3u8")
        XCTAssertEqual(Self.relay.currentUrl("https://site.example/x/x5/a.m3u8"), "https://site.example/x/x5/a.m3u8")
    }
}
