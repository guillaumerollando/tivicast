import Foundation

/// Les listes de chaînes nomment leurs catégories en anglais, à peu près toujours les mêmes : elles s'affichent dans la
/// langue du téléphone (`ui/ChannelGroups.kt`, mêmes règles que le programme pour PC). Une catégorie inconnue garde son nom.
enum ChannelGroups {
    private static let same: [String: String] = [
        "cars": "auto", "classics": "classic", "undefined": "other", "legislative": "politics", "sport": "sports",
        "movie": "movies", "religion": "religious", "shopping": "shop", "outdoors": "outdoor", "children": "kids", "tv": "general",
    ]
    private static let names: [String: String] = [
        "auto": "chan_group_auto", "business": "chan_group_business", "classic": "chan_group_classic",
        "cooking": "chan_group_cooking", "culture": "chan_group_culture", "education": "chan_group_education",
        "entertainment": "chan_group_entertainment", "general": "chan_group_general", "kids": "chan_group_kids",
        "politics": "chan_group_politics", "lifestyle": "chan_group_lifestyle", "movies": "chan_group_movies",
        "news": "chan_group_news", "outdoor": "chan_group_outdoor", "relax": "chan_group_relax",
        "religious": "chan_group_religious", "series": "chan_group_series", "science": "chan_group_science",
        "shop": "chan_group_shop", "sports": "chan_group_sports", "travel": "chan_group_travel",
        "weather": "chan_group_weather", "other": "chan_group_other",
    ]
    private static let genres: Set<String> = [
        "action", "adventure", "animation", "comedy", "crime", "documentary", "drama", "family", "fantasy", "history",
        "horror", "music", "mystery", "romance", "scifi", "thriller", "war", "western",
    ]

    /// « News;Sports » → « Infos », « Sport ».
    static func of(_ raw: String) -> [String] {
        var out: [String] = []
        for part in raw.split(separator: ";") {
            let g = part.trimmingCharacters(in: .whitespaces)
            guard !g.isEmpty else { continue }
            let low = g.lowercased()
            let k = same[low] ?? low
            let name: String
            if let key = names[k] { name = tr(key) } else if genres.contains(k) { name = LanText.genre(k) } else { name = g }
            if !out.contains(name) { out.append(name) }
        }
        return out
    }

    /// Les mêmes, en une seule étiquette (« Infos · Sport »).
    static func label(_ raw: String) -> String {
        let l = of(raw)
        return l.isEmpty ? raw : l.joined(separator: " · ")
    }
}
