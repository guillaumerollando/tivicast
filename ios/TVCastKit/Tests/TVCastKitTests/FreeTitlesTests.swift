import XCTest
@testable import TVCastKit

/// Les mêmes cas que `FreeServicesTest.kt` et `PageTitleTest.kt`.
final class FreeTitlesTests: XCTestCase {
    func testPlexAddresses() {
        XCTAssertEqual(FreeTitles.slug("The Man from Earth"), "the-man-from-earth")
        XCTAssertEqual(FreeTitles.slug("Rashōmon"), "rashomon")
        XCTAssertEqual(FreeTitles.slug("Ocean's Eleven"), "oceans-eleven")
        XCTAssertEqual(FreeTitles.slug("21 Jump Street"), "21-jump-street")
    }

    func testShortTitleForArte() {
        XCTAssertEqual(FreeTitles.shortName("Flow, le chat qui n'avait plus peur de l'eau", english: "Flow"), "Flow")
        XCTAssertEqual(FreeTitles.shortName("Le Mépris", english: "Contempt"), "Le Mépris")
        XCTAssertEqual(FreeTitles.shortName("Flowers", english: "Flow"), "Flowers")
    }

    func testPlexSaysIfItIsFree() {
        XCTAssertTrue(FreeTitles.freeOnPlex("Watch Rashomon (1950) Full Movie Free on Plex"))
        XCTAssertFalse(FreeTitles.freeOnPlex("Where to Watch Journey to the Center of the Earth (2008) - Plex"))
        XCTAssertFalse(FreeTitles.freeOnPlex("Where to Watch Free Guy (2021) - Plex"))
        XCTAssertEqual(FreeTitles.htmlTitle("<head><title data-x=\"1\">Watch A (1950) Free on Plex</title>"), "Watch A (1950) Free on Plex")
    }

    /// Un film à louer chez l'un et gratuit chez l'autre : seul le second compte.
    func testOnlyWhereItIsFree() throws {
        let j = #"{"rent":[{"provider_id":35}],"flatrate":[{"provider_id":8}],"free":[{"provider_id":234}],"ads":[{"provider_id":538},{"provider_id":234}]}"#
        let r = try JSONSerialization.jsonObject(with: Data(j.utf8)) as? [String: Any]
        XCTAssertEqual(FreeTitles.freeProviders(r), [234, 538])
        XCTAssertEqual(FreeTitles.freeProviders(nil), [])
    }

    func testPageTitles() {
        func t(_ s: String) -> String { FreeTitles.clean(s, host: "watch.plex.tv") }
        XCTAssertEqual(t("Regardez Rashōmon (1950), film complet, gratuitement sur Plex - Plex"), "Rashōmon (1950)")
        XCTAssertEqual(t("Watch Rashomon (1950) Full Movie Free on Plex"), "Rashomon (1950)")
        XCTAssertEqual(t("Film Rashomon - Das Lustwäldchen (1950) in voller Länge kostenlos auf Plex ansehen - Plex"), "Rashomon - Das Lustwäldchen (1950)")
        XCTAssertEqual(t("Mira la película completa Rashomon (1950) gratis en Plex - Plex"), "Rashomon (1950)")
        XCTAssertTrue(FreeTitles.generic("Live TV, Movies, and TV Shows", host: "watch.plex.tv"))
        XCTAssertFalse(FreeTitles.generic("Accueil", host: "www.arte.tv"))
        XCTAssertEqual(FreeTitles.display("Tatort - Stille Nacht - hier anschauen", host: "www.ardmediathek.de"), "Tatort – Stille Nacht")
        XCTAssertEqual(FreeTitles.display("File:Big Buck Bunny 4K.webm - Wikimedia Commons", host: "commons.wikimedia.org"), "Big Buck Bunny 4K")
        XCTAssertEqual(FreeTitles.clean("Mon Anime – Épisode 12", host: "10.0.2.2"), "Mon Anime – Épisode 12")
    }

    func testPiecesAreNotVideos() {
        XCTAssertTrue(FreeTitles.notAVideo("https://x.tv/a/video_init.mp4?x=1"))
        XCTAssertTrue(FreeTitles.notAVideo("https://x.tv/auto-play-sample.mp4"))
        XCTAssertTrue(FreeTitles.notAVideo("https://x.tv/segment_12.mp4"))
        XCTAssertFalse(FreeTitles.notAVideo("https://x.tv/film.mp4"))
        XCTAssertFalse(FreeTitles.notAVideo("https://x.tv/live/master.m3u8"))
    }
}
