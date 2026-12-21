import XCTest
@testable import TVCastKit

final class PageVideosTests: XCTestCase {
    private func list(_ urls: [String], page: String = "") -> [PageVideos.Item] {
        urls.reduce([]) { l, u in PageVideos.adding(.init(url: u, duration: 0, hls: u.contains(".m3u8") || u.contains(".mpd")), to: l, page: page) }
    }

    /// La page de la capture du store : 7 adresses (et l'original), un seul film.
    func testWikimediaIsOneVideo() {
        let c = "https://upload.wikimedia.org/wikipedia/commons/transcoded/c/c0/Big_Buck_Bunny_4K.webm/Big_Buck_Bunny_4K.webm"
        let urls = ["\(c).3x1080p.vp9.fmp4.mpd", "\(c).3x1080p.vp9.mpd", "\(c).3x1080p.vp9.fmp4.m3u8", "\(c).480p.vp9.webm",
                    "\(c).1080p.vp9.webm", "\(c).240p.vp9.webm", "\(c).360p.mpeg4.mov",
                    "https://upload.wikimedia.org/wikipedia/commons/c/c0/Big_Buck_Bunny_4K.webm"]
        XCTAssertEqual(list(urls).map(\.url), ["\(c).1080p.vp9.webm"])
        XCTAssertEqual(list(urls.reversed()).map(\.url), ["\(c).1080p.vp9.webm"])
        XCTAssertEqual(list(urls + urls).count, 1)
    }

    func testDifferentVideosStay() {
        XCTAssertEqual(list(["https://x.org/one-piece-1071.mp4", "https://x.org/one-piece-1072.mp4"]).count, 2)
        XCTAssertEqual(list(["https://x.org/serie-e12-720p.mp4", "https://x.org/serie-e13-720p.mp4"]).count, 2)
        XCTAssertEqual(list(["https://x.org/a/master.m3u8", "https://x.org/b/master.m3u8"]).count, 2)
        XCTAssertEqual(list(["https://x.org/720.mp4", "https://x.org/480.mp4"]).count, 2) // rien pour les rapprocher
        XCTAssertEqual(list(["https://x.org/film.mp4", "https://y.org/film.mp4"]).count, 2)
    }

    func testBestOfTheSame() {
        XCTAssertEqual(list(["https://x.org/a-360.mp4", "https://x.org/a-720.webm", "https://x.org/a-720.mp4"]).map(\.url), ["https://x.org/a-720.mp4"])
        XCTAssertEqual(list(["https://x.org/v/film-720.mp4", "https://x.org/v/film.m3u8"]).map(\.url), ["https://x.org/v/film.m3u8"])
        XCTAssertEqual(list(["https://a.arte.tv/x/130430-001-A_aud_VF.m3u8", "https://a.arte.tv/x/130430-001-A.m3u8"]).map(\.url), ["https://a.arte.tv/x/130430-001-A.m3u8"])
        XCTAssertEqual(list(["https://cdn1.dm.com/v/1.m3u8?t=1", "https://cdn2.dm.com/v/1.m3u8?t=2"]).count, 1)
        XCTAssertEqual(list(["https://p.org/h/abc-master.m3u8", "https://m.org/h/xyz-720-fragmented.mp4"]).count, 1)
    }

    func testDurationAndPage() {
        var l = PageVideos.adding(.init(url: "https://x.org/a-1080.mp4", duration: 0, hls: false), to: [])
        l = PageVideos.adding(.init(url: "https://x.org/a-360.mp4", duration: 600, hls: false), to: l)
        XCTAssertEqual(l, [.init(url: "https://x.org/a-1080.mp4", duration: 600, hls: false)])
        XCTAssertEqual(list(["https://x.org/wiki/Film.webm"], page: "https://x.org/wiki/Film.webm#t").count, 0)
        XCTAssertEqual(list(["https://x.org/film.ogv"]).count, 0)
    }
}
