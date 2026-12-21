import XCTest
@testable import TVCastKit

final class SubtitlesTests: XCTestCase {
    func srt(_ d: Data) -> String {
        var s = String(decoding: d, as: UTF8.self)
        if s.hasPrefix("\u{FEFF}") { s.removeFirst() }
        return s
    }

    func testVtt() {
        let vtt = "WEBVTT\n\nNOTE x\n\n1\n00:01.500 --> 00:03.000 align:start\n<c.yellow>Bonjour</c> <i>toi</i>\n\n00:00:04.000 --> 00:00:05.250\nLigne\n"
        XCTAssertEqual(srt(Subtitles.toSrt(Data(vtt.utf8))),
                       "1\n00:00:01,500 --> 00:00:03,000\nBonjour <i>toi</i>\n\n2\n00:00:04,000 --> 00:00:05,250\nLigne\n")
    }

    func testCues() {
        let c = Subtitles.cues(Data("\u{FEFF}1\n00:00:01,500 --> 00:00:03,000\nBonjour <i>toi</i>\nÇa va ?\n\n2\n00:00:04,000 --> 00:00:05,250\nLigne\n".utf8))
        XCTAssertEqual(c, [.init(start: 1500, end: 3000, text: "Bonjour toi\nÇa va ?"), .init(start: 4000, end: 5250, text: "Ligne")])
    }

    func testAss() {
        let ass = """
        [Script Info]
        Title: x

        [Events]
        Format: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text
        Dialogue: 0,0:00:05.00,0:00:06.50,Default,,0,0,0,,Deuxième
        Dialogue: 0,0:00:01.20,0:00:02.00,Default,,0,0,0,,{\\an8}Première\\Nligne, avec virgule
        """
        XCTAssertEqual(srt(Subtitles.toSrt(Data(ass.utf8))),
                       "1\n00:00:01,200 --> 00:00:02,000\nPremière\nligne, avec virgule\n\n2\n00:00:05,000 --> 00:00:06,500\nDeuxième\n")
    }

    func testLatin1AndShift() {
        var d = Data("1\r\n00:00:01,000 --> 00:00:02,000\r\nCaf".utf8)
        d.append(0xE9) // « é » en Windows-1252
        let s = Subtitles.toSrt(d)
        XCTAssertTrue(srt(s).contains("Café"))
        XCTAssertEqual(srt(Subtitles.shift(s, ms: 1500)), "1\n00:00:02,500 --> 00:00:03,500\nCafé\n")
        XCTAssertEqual(srt(Subtitles.shift(s, ms: -5000)), "\n")
    }

    func testVttForCast() {
        let v = String(decoding: Subtitles.srtToVtt(Data("1\n00:00:01,000 --> 00:00:02,000\nA, b\n".utf8)), as: UTF8.self)
        XCTAssertEqual(v, "WEBVTT\n\n1\n00:00:01.000 --> 00:00:02.000\nA, b\n")
    }
}
