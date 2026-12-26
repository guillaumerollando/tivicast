import SwiftUI
import TVCastKit

/// Le catalogue du mode Ambiance (repris d'Android, `Ambiance.kt` et `AmbianceIdeas.kt`) : thèmes de photos, styles
/// de musique avec leurs radios choisies, et les idées toutes faites (gratuites).
enum AmbTheme: String, CaseIterable, Codable {
    case mine, landscapes, mountains, lakes, forests, cities, space, textures, museum, mix, visualizer

    /// Catégories de Wikimedia Commons (séparées par « | » ; « /* » : avec les sous-catégories).
    var category: String? {
        switch self {
        case .landscapes: "Featured pictures of landscapes"
        case .mountains: "Featured pictures of mountains"
        case .lakes: "Featured pictures of lakes"
        case .forests: "Featured pictures of forests"
        case .cities: "Featured pictures of cityscapes"
        case .space: "Featured pictures of astronomy|Featured pictures of galaxies|Featured pictures of aurora|Featured pictures of the Milky Way|Featured pictures of the Moon"
        case .textures: ["Marble", "Granite", "Onyx", "Travertine", "Terrazzo", "Concrete", "Brick", "Painted bricks", "Painted plaster", "Plaster",
                         "Rock", "Moss", "Bark", "Wood", "Planks", "Leather", "Fabric", "Glazed terracotta", "Lava", "Ice", "Paving stone", "Rust",
                         "Paint", "Wicker", "Bamboo", "Roofing tiles", "Thatched roof", "Painted wood", "Metal"]
                .map { "\($0) textures by ambientCG" }.joined(separator: "|") + "|Tiles by ambientCG"
        case .museum: "Featured pictures of paintings/*|Featured pictures from the Google Art Project|Featured pictures from the Cleveland Museum of Art|" +
            "Featured pictures of sculptures|Featured pictures of statues|Featured pictures of reliefs|Featured pictures of stained glass|" +
            "Featured pictures of mosaics|Featured pictures of ceramics|Featured abstract photos|Featured pictures of light painting|" +
            "Featured minimalist photos|Featured still-life photographs|Featured pictures with multiple exposure|" +
            "Featured pictures with intentional camera movement|Featured pictures of light art|Featured pictures of graffiti"
        default: nil
        }
    }

    var label: String {
        switch self {
        case .mine: tr("amb_theme_mine")
        case .landscapes: tr("amb_theme_landscapes")
        case .mountains: tr("amb_theme_mountains")
        case .lakes: tr("amb_theme_lakes")
        case .forests: tr("amb_theme_forests")
        case .cities: tr("amb_theme_cities")
        case .space: tr("amb_theme_space")
        case .textures: tr("amb_theme_textures")
        case .museum: tr("amb_theme_museum")
        case .mix: tr("amb_theme_mix")
        case .visualizer: tr("amb_theme_visualizer")
        }
    }

    var icon: String {
        switch self {
        case .mine: "photo.on.rectangle"
        case .landscapes: "photo"
        case .mountains: "mountain.2"
        case .lakes: "water.waves"
        case .forests: "tree"
        case .cities: "building.2"
        case .space: "moon.stars"
        case .textures: "square.grid.3x3.fill"
        case .museum: "paintpalette"
        case .mix: "shuffle"
        case .visualizer: "waveform"
        }
    }

    /// Les thèmes où pioche « Aléatoire ».
    static let mixed: [AmbTheme] = [.landscapes, .mountains, .lakes, .forests, .cities, .space, .textures, .museum]
}

private func soma(_ name: String, _ id: String) -> Radio.Station { Radio.Station(name: "SomaFM \(name)", url: "https://ice1.somafm.com/\(id)-128-mp3") }
private func rf(_ name: String, _ id: String) -> Radio.Station { Radio.Station(name: name, url: "https://icecast.radiofrance.fr/\(id)-midfi.mp3") }
private func st(_ name: String, _ url: String) -> Radio.Station { Radio.Station(name: name, url: url) }

/// Style de musique : radios triées sur le volet (sans pub, avec le titre du morceau), essayées dans l'ordre.
enum AmbMood: String, CaseIterable, Codable {
    case none, lounge, jazz, classical, lofi, ambient, piano, hiphop, reggae, electro, myRadio, myMusic

    var label: String {
        switch self {
        case .none: tr("amb_mood_none")
        case .lounge: tr("amb_mood_lounge")
        case .jazz: tr("amb_mood_jazz")
        case .classical: tr("amb_mood_classical")
        case .lofi: tr("amb_mood_lofi")
        case .ambient: tr("amb_mood_ambient")
        case .piano: tr("amb_mood_piano")
        case .hiphop: tr("amb_mood_hiphop")
        case .reggae: tr("amb_mood_reggae")
        case .electro: tr("amb_mood_electro")
        case .myRadio: tr("amb_mood_myradio")
        case .myMusic: tr("amb_mood_mymusic")
        }
    }

    var picks: [Radio.Station] {
        switch self {
        case .lounge: [soma("Groove Salad", "groovesalad"), soma("Secret Agent", "secretagent"), soma("Illinois Street Lounge", "illstreet"),
                       soma("Groove Salad Classic", "gsclassic"), soma("Lush", "lush")]
        case .jazz: [st("Linn Jazz", "http://radio.linn.co.uk:8000/autodj"), soma("Sonic Universe", "sonicuniverse"),
                     st("Jazz24", "https://knkx-live-a.edge.audiocdn.com/6285_128k"), rf("FIP Jazz", "fipjazz"),
                     rf("France Musique La Jazz", "francemusiquelajazz"), st("Radio Swiss Jazz", "https://stream.srg-ssr.ch/m/rsj/mp3_128")]
        case .classical: [st("Linn Classical", "http://radio.linn.co.uk:8004/autodj"), st("Venice Classic Radio", "https://uk2.streamingpulse.com/ssl/vcr1"),
                          st("YourClassical Relax", "https://relax.stream.publicradio.org/relax.mp3"),
                          rf("France Musique Classique Plus", "francemusiqueclassiqueplus"), rf("France Musique Baroque", "francemusiquebaroque"),
                          rf("France Musique Easy Classique", "francemusiqueeasyclassique")]
        case .lofi: [st("NIA Radio Lo-Fi", "https://radio.nia.nc/radio/8020/lofi-hq-stream.aac"), st("Chillofi", "http://streams.dez.ovh:8000/radio.mp3"),
                     st("LoFi Radio", "http://live.lofiradio.ru:8000/lofi_mp3_320"), st("Nightride FM Chillsynth", "https://stream.nightride.fm/chillsynth.mp3")]
        case .ambient: [soma("Drone Zone", "dronezone"), st("Ambient Sleeping Pill", "https://radio.stereoscenic.com/asp-h"),
                        soma("Deep Space One", "deepspaceone"), soma("Synphaera", "synphaera"), st("Ambient Modern", "https://radio.stereoscenic.com/mod-h")]
        case .piano: [st("YourClassical Peaceful Piano", "https://peacefulpiano.stream.publicradio.org/peacefulpiano.mp3"),
                      rf("France Musique Piano Zen", "francemusiquepianozen")]
        case .hiphop: [st("90s90s HipHop & Rap", "http://streams.90s90s.de/hiphop/mp3-192/streams.90s90s.de/"),
                       st("West Coast – G-Funk & Hip-Hop", "https://r.bgp.rodeo/listen/west_coast/radio.mp3"),
                       st("215god's Classic Mixtape", "https://mptserver.online/listen/215godcmh/radio.mp3"), rf("FIP Hip-Hop", "fiphiphop"), soma("Fluid", "fluid")]
        case .reggae: [st("La Grosse Radio Reggae", "https://hd.lagrosseradio.info/lagrosseradio-reggae-192.mp3"), soma("Heavyweight Reggae", "reggae"),
                       st("Alpha Boys School Radio", "https://alphaboys-live.streamguys1.com/alphaboys.mp3"),
                       st("Rastapuls", "http://radio.rastapuls.com:8000/rastapuls"), rf("FIP Reggae", "fipreggae")]
        case .electro: [st("Intense Radio (dance)", "https://secure.live-streams.nl/main"), st("Deep Radio (house)", "http://stream.deep.radio/hd"),
                        st("Techno.FM", "http://stream.techno.fm/radio.mp3"), st("DnBRadio", "https://azura.drmnbss.org/listen/dnbradio/radio.mp3"),
                        st("Jungletrain.net", "http://stream1.jungletrain.net:8000/"), soma("cliqhop idm", "cliqhop"),
                        st("Radio Caprice Dark Techno", "http://79.111.14.76:9139/"), st("PsyStream", "http://radio.psymusic.co.uk:8040/radio1_192k.mp3"),
                        rf("FIP Electro", "fipelectro")]
        default: []
        }
    }

    /// Les styles proposés dans « Radios par style ».
    static let styles: [AmbMood] = [.lounge, .jazz, .classical, .lofi, .ambient, .piano, .hiphop, .reggae, .electro]
}

/// Une idée d'ambiance toute faite (gratuite) : des images, un style de musique, la durée de chaque photo.
struct AmbIdea: Identifiable {
    let theme: AmbTheme
    let mood: AmbMood
    let seconds: Int
    let color: Color
    var viz: [String]?
    var id: String { "\(theme.rawValue)-\(mood.rawValue)" }

    /// Par ordre d'intérêt probable, en alternant visualiseur et photos (choix du 2026-12-03).
    static let all: [AmbIdea] = [
        AmbIdea(theme: .visualizer, mood: .lofi, seconds: 90, color: Color(hex: 0x8E5BD6), viz: ["japan_sea", "cutouts", "lava", "jellyfish"]),
        AmbIdea(theme: .museum, mood: .classical, seconds: 180, color: Color(hex: 0xB8862F)),
        AmbIdea(theme: .visualizer, mood: .hiphop, seconds: 60, color: Color(hex: 0xE0603A), viz: ["bars", "circle", "groovy", "synthwave", "memphis"]),
        AmbIdea(theme: .cities, mood: .jazz, seconds: 120, color: Color(hex: 0x2E5FB8)),
        AmbIdea(theme: .visualizer, mood: .electro, seconds: 60, color: Color(hex: 0xD6338F), viz: ["kaleido", "tunnel", "mandala", "light_heart"]),
        AmbIdea(theme: .landscapes, mood: .reggae, seconds: 90, color: Color(hex: 0x2E9E57)),
        AmbIdea(theme: .lakes, mood: .piano, seconds: 180, color: Color(hex: 0x4F6E8F)),
        AmbIdea(theme: .forests, mood: .ambient, seconds: 180, color: Color(hex: 0x2F8C7A)),
        AmbIdea(theme: .space, mood: .lounge, seconds: 120, color: Color(hex: 0xC25A7C)),
    ]

    var title: String { theme.label + " · " + mood.label }
}
