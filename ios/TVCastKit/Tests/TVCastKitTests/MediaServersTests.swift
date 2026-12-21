import XCTest
import Foundation
@testable import TVCastKit

/// Parcours d'un serveur multimédia : DIDL-Lite, et le faux NAS de tools/test-tele s'il peut tourner.
final class MediaServersTests: XCTestCase {
    func testDidl() {
        let didl = """
        <DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">
        <container id="64$1" parentID="64" restricted="1" childCount="2"><dc:title>Films &amp; séries</dc:title><upnp:class>object.container.storageFolder</upnp:class></container>
        <item id="64$2" parentID="64" restricted="1"><dc:title>Le Film</dc:title><dc:date>2024-05-17T10:00:00</dc:date><upnp:class>object.item.videoItem</upnp:class>
        <res protocolInfo="http-get:*:image/jpeg:*">http://nas:8200/thumb.jpg</res>
        <res protocolInfo="http-get:*:video/x-matroska:DLNA.ORG_OP=01" size="123" duration="1:52:00.000">http://nas:8200/MediaItems/2.mkv?a=1&amp;b=2</res></item>
        <item id="64$3"><dc:title>Rien</dc:title><upnp:class>object.item</upnp:class><res protocolInfo="http-get:*:application/octet-stream:*">http://nas/x.bin</res></item>
        </DIDL-Lite>
        """
        let e = MediaServers.parseDidl(didl)
        XCTAssertEqual(e.count, 2)
        XCTAssertEqual(e[0].kind, .folder)
        XCTAssertEqual(e[0].name, "Films & séries")
        XCTAssertEqual(e[0].ref, "64$1")
        XCTAssertEqual(e[1].kind, .video)
        XCTAssertEqual(e[1].ref, "http://nas:8200/MediaItems/2.mkv?a=1&b=2")
        XCTAssertEqual(e[1].mime, "video/x-matroska")
        XCTAssertEqual(e[1].duration, 6720)
        XCTAssertEqual(e[1].thumb, "http://nas:8200/thumb.jpg")
        let day = Calendar.current.dateComponents([.year, .month, .day], from: e[1].date ?? .distantPast)
        XCTAssertEqual([day.year, day.month, day.day], [2024, 5, 17])
        XCTAssertNil(e[0].date)
    }

    func testFakeNas() async throws {
        guard let python = RelayTests.which("python3"), let ffmpeg = RelayTests.which("ffmpeg") else { throw XCTSkip("python3 ou ffmpeg absent") }
        let dir = NSTemporaryDirectory() + "tvcast-nas-\(UUID().uuidString.prefix(6))"
        try FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(atPath: dir) }
        RelayTests.run(ffmpeg, ["-loglevel", "error", "-y", "-f", "lavfi", "-i", "testsrc2=size=160x120:rate=10", "-t", "1",
                                "-c:v", "libx264", "clip.mp4"], cwd: dir)
        let port = Int.random(in: 20000...29999)
        let p = Process()
        p.executableURL = URL(fileURLWithPath: python)
        p.arguments = ["-I", RelayTests.testTele + "/fakenas.py", dir + "/clip.mp4", String(port)]
        p.standardOutput = FileHandle.nullDevice
        p.standardError = FileHandle.nullDevice
        try p.run()
        // Le faux NAS garde des fils d'annonce ouverts : SIGTERM ne suffit pas.
        defer { kill(p.processIdentifier, SIGKILL) }
        for _ in 0..<50 where !LocalNet.portOpen("127.0.0.1", port, timeoutMs: 100) { usleep(100_000) }
        let server = await MediaServers.probe("127.0.0.1", port: port)
        let s = try XCTUnwrap(server)
        XCTAssertEqual(s.name, "Faux NAS")
        let root = try await MediaServers.browse(s)
        XCTAssertFalse(root.isEmpty)
        XCTAssertTrue(root.contains { $0.kind == .folder })
        // Descend jusqu'à trouver une vidéo.
        var entries = root
        var video: LanEntry?
        for _ in 0..<4 {
            if let v = entries.first(where: { $0.kind == .video }) { video = v; break }
            guard let f = entries.first(where: { $0.kind == .folder }) else { break }
            entries = try await MediaServers.browse(s, objectId: f.ref)
        }
        let v = try XCTUnwrap(video)
        XCTAssertTrue(v.ref.hasPrefix("http"))
        // Le faux NAS (serveur Python) coupe parfois sa première réponse : un second essai.
        var r = try? await Http.request(v.ref, headers: ["Range": "bytes=0-99"], timeout: 5)
        if r == nil { r = try await Http.request(v.ref, headers: ["Range": "bytes=0-99"], timeout: 5) }
        XCTAssertEqual(r?.body.count, 100)
    }
}
