import XCTest
import Foundation
@testable import TVCastKit

/// Sous-titres trouvés en ligne, passages à sauter, voix d'une liste HLS (mêmes cas qu'Android).
final class IdentifyTests: XCTestCase {
    func testSimilar() {
        XCTAssertTrue(SubtitleFinder.similar("Big Buck Bunny", "Big Buck Bunny"))
        XCTAssertFalse(SubtitleFinder.similar("Mon Anime", "I Love You, Man"))
        XCTAssertTrue(SubtitleFinder.similar("Amélie", "Amelie"))
        XCTAssertTrue(SubtitleFinder.similar("Blade Runner 2049", "Blade Runner 2049"))
    }

    func testPickYear() {
        let metas: [[String: Any]] = [
            ["id": "tt9999999", "name": "Big Buck Massacre", "releaseInfo": "2026"],
            ["imdb_id": "tt1254207", "name": "Big Buck Bunny", "releaseInfo": "2008"],
        ]
        XCTAssertEqual(SubtitleFinder.pick(ParsedName(title: "Big Buck Bunny", year: 2008), metas)?.id, "tt1254207")
        // Année connue des deux côtés et trop différente : rien plutôt qu'une autre œuvre.
        XCTAssertNil(SubtitleFinder.pick(ParsedName(title: "Big Buck Bunny", year: 1990), metas))
        // Sans année chez l'annuaire, seul un titre identique compte.
        XCTAssertNil(SubtitleFinder.pick(ParsedName(title: "The Big Bunny", year: 2008), [["id": "tt1", "name": "Big Buck Bunny"]]))
    }

    func testSortedAndNorm() {
        XCTAssertEqual(SubtitleFinder.norm("fre"), "fr")
        XCTAssertEqual(SubtitleFinder.norm("pob"), "pt-BR")
        XCTAssertEqual(SubtitleFinder.norm("en"), "en")
        let all = ["eng", "spa", "fre", "eng", "eng", "eng", "ger"].enumerated().map { SubtitleFinder.Found(lang: $1, url: "u\($0)") }
        let s = SubtitleFinder.sorted(all, preferred: ["fr", "en"])
        XCTAssertEqual(s.map(\.lang), ["fre", "eng", "eng", "eng", "ger", "spa"])
        XCTAssertEqual(SubtitleFinder.label("fre", locale: Locale(identifier: "fr_FR")), "Français")
    }

    func testSkipsCurrent() {
        let skips = [Skips.Segment(kind: .intro, start: 60, end: 90), Skips.Segment(kind: .credits, start: 1300, end: nil)]
        XCTAssertNil(Skips.current(skips, position: 30, duration: 1400, live: false, hasNext: false))
        XCTAssertEqual(Skips.current(skips, position: 59.6, duration: 1400, live: false, hasNext: false)?.kind, .intro)
        XCTAssertNil(Skips.current(skips, position: 89, duration: 1400, live: false, hasNext: false))
        XCTAssertNil(Skips.current(skips, position: 70, duration: 1400, live: true, hasNext: false))
        // Générique de fin sans épisode suivant : rien vers quoi passer.
        XCTAssertNil(Skips.current(skips, position: 1310, duration: 1400, live: false, hasNext: false))
        XCTAssertEqual(Skips.current(skips, position: 1310, duration: 1400, live: false, hasNext: true)?.kind, .credits)
    }

    func testParse() {
        let intro = Skips.parseIntroDb(["intro": [["start_ms": 314000, "end_ms": 331000]], "credits": [["start_ms": 2800000, "end_ms": NSNull()]]])
        XCTAssertEqual(intro, [Skips.Segment(kind: .intro, start: 314, end: 331), Skips.Segment(kind: .credits, start: 2800, end: nil)])
        let ani: [String: Any] = ["found": true, "results": [
            ["skipType": "op", "episodeLength": 1420.0, "interval": ["startTime": 90.5, "endTime": 180.5]],
            ["skipType": "ed", "episodeLength": 1300.0, "interval": ["startTime": 1300, "endTime": 1390]],
        ]]
        XCTAssertEqual(Skips.parseAniSkip(ani, duration: 1421), [Skips.Segment(kind: .intro, start: 90.5, end: 180.5)])
    }

    let master = """
    #EXTM3U
    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",LANGUAGE="fr",NAME="VF",DEFAULT=YES,AUTOSELECT=YES,URI="audio_fr.m3u8"
    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",LANGUAGE="de",NAME="VO",DEFAULT=NO,AUTOSELECT=NO,URI="audio_de.m3u8"
    #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="aud",LANGUAGE="fr",NAME="VO",DEFAULT=NO,URI="https://cdn.example/ad.m3u8"
    #EXT-X-MEDIA:TYPE=SUBTITLES,GROUP-ID="sub",LANGUAGE="fr",NAME="Français",URI="subs_fr.m3u8"
    #EXT-X-STREAM-INF:BANDWIDTH=2000000,AUDIO="aud",SUBTITLES="sub"
    v_720.m3u8
    #EXT-X-STREAM-INF:BANDWIDTH=900000,AUDIO="aud"
    https://other.example/v_360.m3u8
    """

    func testAudioTracks() {
        let t = Hls.audioTracks(master: master, base: "https://arte.example/x/master.m3u8")
        XCTAssertEqual(t.map(\.name), ["VF", "VO", "VO 2"])
        XCTAssertEqual(t[1].uri, "https://arte.example/x/audio_de.m3u8")
        XCTAssertEqual(t.map(\.isDefault), [true, false, false])
        XCTAssertEqual(Hls.audioTracks(master: "#EXTM3U\n#EXTINF:4,\na.ts", base: "https://a/b.m3u8"), [])
    }

    func testKeepAudio() {
        let out = Hls.keepAudio(master: master, base: "https://arte.example/x/master.m3u8", uri: "https://arte.example/x/audio_de.m3u8")
        let audio = out.split(separator: "\n").filter { $0.contains("TYPE=AUDIO") }
        XCTAssertEqual(audio.count, 1)
        XCTAssertTrue(audio[0].contains("URI=\"https://arte.example/x/audio_de.m3u8\""))
        XCTAssertTrue(audio[0].contains("DEFAULT=YES") && audio[0].contains("AUTOSELECT=YES"))
        XCTAssertTrue(out.contains("URI=\"https://arte.example/x/subs_fr.m3u8\""))
        XCTAssertTrue(out.contains("\nhttps://arte.example/x/v_720.m3u8"))
        XCTAssertTrue(out.contains("\nhttps://other.example/v_360.m3u8"))
    }

    // MARK: En ligne (ignorés sans réseau)

    func testFindOnline() async throws {
        guard let r = await SubtitleFinder.find(ParsedName(title: "Dune", year: 2021), fileName: "Dune.2021.1080p.WEBRip.x264-YTS.mkv",
                                                preferred: ["fr", "en"]) else { throw XCTSkip("annuaire injoignable") }
        XCTAssertEqual(r.name, "Dune")
        XCTAssertFalse(r.subs.isEmpty)
        XCTAssertEqual(SubtitleFinder.norm(r.subs[0].lang), "fr")
        XCTAssertTrue(r.art?.logo?.contains("tt1160419") == true)
    }

    func testSkipsOnline() async throws {
        let s = await Skips.find(series: "Breaking Bad", season: 1, episode: 2, duration: 0)
        guard let intro = s.first(where: { $0.kind == .intro }) else { throw XCTSkip("TheIntroDB injoignable ou vide") }
        XCTAssertEqual(intro.start, 314, accuracy: 5)
        XCTAssertEqual(intro.end ?? 0, 331, accuracy: 5)
    }
}
