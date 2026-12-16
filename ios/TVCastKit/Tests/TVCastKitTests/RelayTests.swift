import XCTest
import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif
@testable import TVCastKit

/// Le relais contre le faux site de tools/test-tele (Referer exigé), avec des vidéos fabriquées par ffmpeg.
final class RelayTests: XCTestCase {
    static var dir = ""
    static var site: Process?
    static let relay = RelayServer()
    static let referer = ["Referer": "https://site.example/"]

    override class func setUp() {
        super.setUp()
        guard let ffmpeg = which("ffmpeg"), let python = which("python3") else { return }
        dir = NSTemporaryDirectory() + "tvcast-relay-\(UUID().uuidString.prefix(6))"
        try? FileManager.default.createDirectory(atPath: dir, withIntermediateDirectories: true)
        func ff(_ args: [String]) { run(ffmpeg, ["-loglevel", "error", "-y"] + args, cwd: dir) }
        ff(["-f", "lavfi", "-i", "testsrc2=size=320x240:rate=25", "-f", "lavfi", "-i", "sine=frequency=330",
            "-t", "4", "-c:v", "libx264", "-g", "25", "-c:a", "aac", "-shortest", "clip.mp4"])
        ff(["-i", "clip.mp4", "-c", "copy", "-f", "hls", "-hls_time", "1", "-hls_list_size", "0",
            "-hls_segment_filename", "plain%d.ts", "plain.m3u8"])
        FileManager.default.createFile(atPath: dir + "/enc.key", contents: Data((0..<16).map { UInt8($0 * 7 + 3) }))
        try? "enc.key\n\(dir)/enc.key\n".write(toFile: dir + "/keyinfo", atomically: true, encoding: .utf8)
        ff(["-i", "clip.mp4", "-c", "copy", "-f", "hls", "-hls_time", "1", "-hls_list_size", "0",
            "-hls_key_info_file", "keyinfo", "-hls_segment_filename", "enc%d.ts", "enc.m3u8"])
        // Liste maîtresse : une variante HEVC (à éviter) et une H.264.
        try? """
        #EXTM3U
        #EXT-X-STREAM-INF:BANDWIDTH=900000,CODECS="hvc1.1.6.L93.B0,mp4a.40.2"
        nothere.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=500000,CODECS="avc1.64001f,mp4a.40.2"
        plain.m3u8
        """.write(toFile: dir + "/master.m3u8", atomically: true, encoding: .utf8)
        let p = Process()
        p.executableURL = URL(fileURLWithPath: python)
        p.arguments = ["-I", testTele + "/slowsite.py", dir, "0"]
        p.standardOutput = FileHandle.nullDevice
        p.standardError = FileHandle.nullDevice
        try? p.run()
        site = p
        for _ in 0..<200 where !LocalNet.portOpen("127.0.0.1", 8765, timeoutMs: 100) { usleep(100_000) }
        try? relay.start()
    }

    override class func tearDown() {
        site?.terminate()
        relay.stop()
        if !dir.isEmpty { try? FileManager.default.removeItem(atPath: dir) }
        super.tearDown()
    }

    static var testTele: String {
        URL(fileURLWithPath: #filePath).deletingLastPathComponent().appendingPathComponent("../../../../tools/test-tele").standardized.path
    }

    static func which(_ name: String) -> String? {
        for d in (ProcessInfo.processInfo.environment["PATH"] ?? "").split(separator: ":") {
            let p = "\(d)/\(name)"
            if FileManager.default.isExecutableFile(atPath: p) { return p }
        }
        return nil
    }

    static func run(_ exe: String, _ args: [String], cwd: String) {
        let p = Process()
        p.executableURL = URL(fileURLWithPath: exe)
        p.arguments = args
        p.currentDirectoryURL = URL(fileURLWithPath: cwd)
        try? p.run()
        p.waitUntilExit()
    }

    func ready() throws {
        try XCTSkipIf(Self.dir.isEmpty || Self.site == nil, "ffmpeg ou python3 absent")
    }

    func get(_ path: String, range: String? = nil, method: String = "GET") async throws -> HttpResult {
        var h: [String: String] = [:]
        if let range { h["Range"] = range }
        return try await Http.request(Self.relay.baseUrl(host: "127.0.0.1") + path, method: method, headers: h, timeout: 30)
    }

    func concat(_ prefix: String) -> Data {
        var d = Data()
        var i = 0
        while let part = FileManager.default.contents(atPath: "\(Self.dir)/\(prefix)\(i).ts") { d.append(part); i += 1 }
        return d
    }

    /// Source injoignable (réseau coupé, adresse morte) : une erreur 502 pour la télé, jamais un plantage de l'appli.
    func testDeadSource() async throws {
        let relay = RelayServer()
        try relay.start()
        defer { relay.stop() }
        for hls in [true, false] {
            let path = relay.register(url: "http://127.0.0.1:1/video.m3u8", headers: [:], mime: "video/mp2t", hls: hls)
            let r = try await Http.request(relay.baseUrl(host: "127.0.0.1") + path, timeout: 20)
            XCTAssertEqual(r.code, 502)
        }
    }

    func testRemoteNeedsReferer() async throws {
        try ready()
        let path = Self.relay.register(url: "http://127.0.0.1:8765/clip.mp4", headers: [:], mime: "video/mp4", hls: false)
        let r = try await get(path)
        XCTAssertEqual(r.code, 403)
    }

    func testRemoteRanges() async throws {
        try ready()
        let file = try XCTUnwrap(FileManager.default.contents(atPath: Self.dir + "/clip.mp4"))
        let path = Self.relay.register(url: "http://127.0.0.1:8765/clip.mp4", headers: Self.referer, mime: "video/mp4", hls: false)
        let all = try await get(path)
        XCTAssertEqual(all.code, 200)
        XCTAssertEqual(all.body, file)
        XCTAssertEqual(all.header("transferMode.dlna.org"), "Streaming")
        let part = try await get(path, range: "bytes=100-199")
        XCTAssertEqual(part.code, 206)
        XCTAssertEqual(part.body, file.subdata(in: 100..<200))
        let head = try await get(path, method: "HEAD")
        XCTAssertEqual(head.header("Content-Length"), String(file.count))
        let headFrom = try await get(path, range: "bytes=1000-", method: "HEAD")
        XCTAssertEqual(headFrom.code, 206)
        XCTAssertEqual(headFrom.header("Content-Range"), "bytes 1000-\(file.count - 1)/\(file.count)")
    }

    func testHlsStitched() async throws {
        try ready()
        let path = Self.relay.register(url: "http://127.0.0.1:8765/plain.m3u8", headers: Self.referer, mime: "video/mp2t", hls: true)
        let r = try await get(path)
        XCTAssertEqual(r.code, 200)
        XCTAssertEqual(r.body, concat("plain"))
        XCTAssertGreaterThan(r.body.count, 10_000)
    }

    func testHlsAes128() async throws {
        try ready()
        let path = Self.relay.register(url: "http://127.0.0.1:8765/enc.m3u8", headers: Self.referer, mime: "video/mp2t", hls: true)
        let r = try await get(path)
        XCTAssertEqual(r.body, concat("plain"))
    }

    func testHlsMasterPicksH264AndSeeks() async throws {
        try ready()
        let plan = try await Hls.load("http://127.0.0.1:8765/master.m3u8", headers: Self.referer)
        XCTAssertTrue(plan.url.hasSuffix("plain.m3u8"))
        XCTAssertTrue(plan.endList)
        XCTAssertEqual(plan.duration, 4, accuracy: 0.6)
        let path = Self.relay.register(url: "http://127.0.0.1:8765/plain.m3u8", headers: Self.referer, mime: "video/mp2t", hls: true)
        let r = try await get(path + "?start=2.5")
        let skipped = (0..<2).reduce(0) { $0 + (FileManager.default.contents(atPath: "\(Self.dir)/plain\($1).ts")?.count ?? 0) }
        XCTAssertEqual(r.body, concat("plain").dropFirst(skipped))
    }

    func testLocalFile() async throws {
        try ready()
        let file = try XCTUnwrap(FileManager.default.contents(atPath: Self.dir + "/clip.mp4"))
        let path = Self.relay.registerFile(path: Self.dir + "/clip.mp4", mime: "video/mp4")
        let r = try await get(path, range: "bytes=-50")
        XCTAssertEqual(r.code, 206)
        XCTAssertEqual(r.body, file.suffix(50))
        let all = try await get(path)
        XCTAssertEqual(all.body, file)
    }

    /// De bout en bout : la fausse télé (python3 faketv.py, ADB=true) lit la vidéo par le relais.
    func testCastToFakeTv() async throws {
        try ready()
        try XCTSkipUnless(LocalNet.portOpen("127.0.0.1", 49152, timeoutMs: 300), "fausse télé absente")
        let found = Found()
        await Discovery.discover(timeout: 1, multicast: false, hosts: ["127.0.0.1"], probePorts: [49152]) { found.add($0) }
        let tv = try XCTUnwrap(found.all.first)
        let path = Self.relay.register(url: "http://127.0.0.1:8765/plain.m3u8", headers: Self.referer, mime: "video/mp2t", hls: true)
        let url = Self.relay.baseUrl(host: "127.0.0.1") + path
        let sinks = try await Dlna.sinkMimes(tv)
        let mime = Dlna.adaptMime("video/mp2t", sinks: sinks)
        XCTAssertEqual(mime, "video/mpeg")
        try await Dlna.setUri(tv, url: url, meta: Dlna.didl(title: "Essai", url: url, mime: mime, seekable: false))
        try await Dlna.play(tv)
        var state: String?
        for _ in 0..<20 {
            state = try await Dlna.transportState(tv)
            if state == "PLAYING" { break }
            try await Task.sleep(nanoseconds: 300_000_000)
        }
        XCTAssertEqual(state, "PLAYING")
        try await Dlna.stop(tv)
    }

    func testParsers() {
        XCTAssertEqual(RelayRoutes.parseRange("bytes=0-99", total: 1000).map { [$0.0, $0.1] }, [0, 99])
        XCTAssertEqual(RelayRoutes.parseRange("bytes=900-", total: 1000).map { [$0.0, $0.1] }, [900, 999])
        XCTAssertNil(RelayRoutes.parseRange("bytes=2000-", total: 1000))
        XCTAssertEqual(RelayRoutes.totalOf("bytes 0-0/123456"), 123456)
        let a = Hls.attrs("BANDWIDTH=500000,CODECS=\"avc1.64001f,mp4a.40.2\",AUDIO=\"aud\"")
        XCTAssertEqual(a["CODECS"], "avc1.64001f,mp4a.40.2")
        XCTAssertEqual(a["AUDIO"], "aud")
        XCTAssertEqual(Hls.byteRange("242492@1394", next: 0)?.0, "bytes=1394-243885")
        XCTAssertEqual(Hls.hex("0x00000000000000000000000000000001")?.last, 1)
    }
}
