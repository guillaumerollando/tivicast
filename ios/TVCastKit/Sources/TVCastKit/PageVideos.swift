import Foundation

/// Les vidéos d'une page, une seule fois chacune (mêmes règles que `VideoSniffer.kt`) : un site propose souvent le même
/// film en plusieurs qualités et formats (Wikimedia : 7 adresses pour un film) ; l'appli n'en montre qu'une, la meilleure
/// pour la télé.
public enum PageVideos {
    public struct Item: Equatable {
        public let url: String
        public var duration: Double
        public let hls: Bool
        public init(url: String, duration: Double, hls: Bool) { self.url = url; self.duration = duration; self.hls = hls }
    }

    /// La liste après la découverte de [new].
    public static func adding(_ new: Item, to list: [Item], page: String = "") -> [Item] {
        // Le « #… » final n'est jamais envoyé au serveur : même adresse sans lui.
        let url = new.url.split(separator: "#", maxSplits: 1).first.map(String.init) ?? new.url
        if url == page.split(separator: "#", maxSplits: 1).first.map(String.init) { return list }
        // Abandonnés, ou illisibles par les télés et l'iPhone : le site en propose presque toujours une autre version.
        if ["ism", "f4m", "ogv", "ogg"].contains(ext(url)) || url.rx("/\\d{14}(!|%21)") { return list }
        let item = Item(url: url, duration: new.duration, hls: new.hls)
        var out = list
        if let i = out.firstIndex(where: { $0.url == url }) {
            out[i].duration = max(out[i].duration, item.duration)
            return out
        }
        // La même vidéo est déjà là : la meilleure des deux reste, à la même place, avec la durée connue.
        let twins = out.indices.filter { same(out[$0], item) }
        if let first = twins.first {
            var best = item
            for i in twins where partOf(best, out[i]) || !partOf(out[i], best) && score(out[i]) >= score(best) { best = out[i] }
            best.duration = max(item.duration, twins.map { out[$0].duration }.max() ?? 0)
            out[first] = best
            for i in twins.dropFirst().reversed() { out.remove(at: i) }
            return out
        }
        return out.count >= 15 ? out : out + [item]
    }

    static func same(_ a: Item, _ b: Item) -> Bool {
        let sa = stem(a.url), sb = stem(b.url)
        if a.hls && b.hls && sameStream(a.url, b.url) { return true }
        if partOf(a, b) || partOf(b, a) { return true }
        // Morceaux d'une liste servis en un seul fichier (PeerTube : « …-720-fragmented.mp4 »).
        if a.hls != b.hls, path(a.hls ? b.url : a.url).lowercased().hasSuffix("-fragmented.mp4") { return true }
        guard !sa.isEmpty, sa == sb, host(a.url) == host(b.url) else { return false }
        // Les listes s'appellent souvent toutes « master » ou « index » : même dossier exigé.
        return !a.hls && !b.hls || folder(a.url) == folder(b.url)
    }

    /// Piste ou variante d'une liste (« 130430-001-A_aud_VF » de « 130430-001-A.m3u8 »).
    private static func partOf(_ part: Item, _ list: Item) -> Bool {
        list.hls && host(part.url) == host(list.url) && base(part.url).hasPrefix(base(list.url) + "_")
    }

    /// Préférence : une liste (toutes les qualités) d'abord, sauf en VP9 ou AV1, que les télés lisent mal en flux ; puis la
    /// plus haute qualité jusqu'à 1080 (au-delà, trop lourd pour le Wi-Fi), MP4 de préférence.
    static func score(_ i: Item) -> Int {
        let name = file(i.url).lowercased()
        if i.hls {
            let web = name.rx("(^|[._-])(vp8|vp9|av1)([._-]|$)")
            return (web ? 1 : 10_000) + (ext(i.url) == "mpd" ? 0 : 10)
        }
        let h = name.all("(?<![0-9])(2160|1440|1080|720|576|480|360|240|144)p?(?![0-9])").last.flatMap { Int($0.filter(\.isNumber)) }
            ?? (name.rx("(?<![a-z0-9])4k(?![a-z0-9])") ? 2160 : 700)
        return (h <= 1080 ? h : 1080 - (h - 1080) / 4) + (["mp4", "m4v"].contains(ext(i.url)) ? 100 : 0)
    }

    /// Nom de la vidéo sans ses repères de qualité ni de format : deux qualités d'une même vidéo ont le même.
    static func stem(_ url: String) -> String {
        let quality = "^((\\d+x)?(144|240|360|400|480|540|576|720|1080|1440|2160)p?|\\d{3,5}k|[248]k|uhd|fhd|hd|sd|low|lo|high|hi|medium|mid|vp8|vp9|av1|h264|h265|hevc|x264|x265|mpeg4|fragmented|webm|ogv|ogg|mp4|fmp4|m4v|mov|mkv|m3u8|mpd)$"
        return file(url).lowercased().components(separatedBy: CharacterSet(charactersIn: "._- "))
            .filter { !$0.isEmpty && !$0.rx(quality) }.joined(separator: " ")
    }

    /// Même chemin sur le même site, quels que soient le serveur et les paramètres (Dailymotion).
    static func sameStream(_ a: String, _ b: String) -> Bool {
        func site(_ u: String) -> String { host(u).split(separator: ".").suffix(2).joined(separator: ".") }
        return path(a) == path(b) && site(a) == site(b)
    }

    private static func bare(_ u: String) -> String { u.split(separator: "?", maxSplits: 1).first.map(String.init) ?? u }
    private static func path(_ u: String) -> String { URL(string: bare(u))?.path ?? bare(u) }
    private static func folder(_ u: String) -> String { bare(u).split(separator: "/", omittingEmptySubsequences: false).dropLast().joined(separator: "/") }
    private static func host(_ u: String) -> String {
        let h = URL(string: bare(u))?.host?.lowercased() ?? ""
        return h.hasPrefix("www.") ? String(h.dropFirst(4)) : h
    }
    private static func file(_ u: String) -> String {
        let f = bare(u).split(separator: "/").last.map(String.init) ?? ""
        return f.removingPercentEncoding ?? f
    }
    private static func ext(_ u: String) -> String { file(u).split(separator: ".").last.map { $0.lowercased() } ?? "" }
    private static func base(_ u: String) -> String { file(u).split(separator: ".").dropLast().joined(separator: ".") }
}

private extension String {
    func rx(_ p: String) -> Bool { range(of: p, options: .regularExpression) != nil }
    func all(_ p: String) -> [String] {
        guard let r = try? NSRegularExpression(pattern: p) else { return [] }
        return r.matches(in: self, range: NSRange(startIndex..., in: self)).compactMap { Range($0.range, in: self).map { String(self[$0]) } }
    }
}
