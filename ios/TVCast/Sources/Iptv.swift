import Foundation

/// Listes de chaînes IPTV (fichiers M3U « #EXTM3U / #EXTINF », comme celles d'iptv-org ou de Free-TV) :
/// reconnaître une liste, la lire, nettoyer le nom des chaînes. Rien ici ne touche au réseau ni au disque.
/// Port de `data/Iptv.kt` d'Android.
enum Iptv {
    struct Channel: Codable, Hashable, Identifiable, Sendable {
        var name: String
        var url: String
        var logo: String?
        var group: String?
        var headers: [String: String] = [:]
        /// Identifiant de la chaîne dans le guide des programmes (« ARTEFrench.fr »), et son pays (« fr »).
        var tvgId: String?
        var country: String?
        /// Chaîne venue d'un site (favori, chaîne regardée) : sa page.
        var page: String?

        var id: String { url }

        /// De quoi la lancer, la même chose sur le téléphone et la télé.
        var media: MediaItem { Iptv.channelMedia(url: url, name: name, logo: logo, headers: headers, page: page) }
    }

    static let hlsMime = "application/vnd.apple.mpegurl"

    /// Une chaîne à lancer : son logo en affiche, sa page d'origine s'il y en a une. Liste HLS (« .m3u8 ») : dit tout
    /// de suite, la lecture n'a pas à le deviner.
    static func channelMedia(url: String, name: String, logo: String?, headers: [String: String], page: String? = nil) -> MediaItem {
        let path = (url.split(separator: "?", maxSplits: 1).first.map(String.init) ?? url).lowercased()
        return MediaItem(url: url, title: name, headers: headers, image: logo,
                         mime: path.hasSuffix(".m3u8") ? hlsMime : nil, pageUrl: page)
    }

    // MARK: - Reconnaître et lire une liste

    /// Une liste de chaînes, et pas une liste HLS (celle d'une vidéo ou d'un direct) : des #EXTINF, mais aucune
    /// des balises propres au HLS (durée des morceaux, variantes de qualité).
    static func isChannelList(_ text: String) -> Bool {
        let head = text.drop { $0 == "\u{FEFF}" || $0 == " " || $0 == "\n" || $0 == "\r" || $0 == "\t" || $0 == "\r\n" }
        guard head.hasPrefix("#EXTM3U"), head.contains("#EXTINF") else { return false }
        return !head.contains("#EXT-X-TARGETDURATION") && !head.contains("#EXT-X-STREAM-INF") && !head.contains("#EXT-X-MEDIA-SEQUENCE")
    }

    /// Sites qui donnent une page et pas un flux : on ne saurait pas les envoyer à la télé.
    private static let pageHosts = ["youtube.com", "youtu.be", "twitch.tv", "dailymotion.com", "facebook.com", "tiktok.com"]

    /// Adresses qu'on sait lire : HTTP et HTTPS (l'iPhone ne lit ni l'UDP / RTP multicast ni le RTSP des box).
    static func supported(_ url: String) -> Bool {
        let l = url.prefix(8).lowercased()
        return l.hasPrefix("http://") || l.hasPrefix("https://")
    }

    static func parse(_ text: String) -> [Channel] {
        var out: [Channel] = []
        var seen = Set<String>()
        var info: Substring?
        var opts: [String: String] = [:]
        for raw in text.split(omittingEmptySubsequences: true, whereSeparator: { $0.isNewline }) {
            let line = raw.trimmingCharacters(in: .whitespaces)
            if line.isEmpty { continue }
            let upper7 = line.prefix(11).uppercased()
            if upper7.hasPrefix("#EXTINF") {
                info = Substring(line); opts.removeAll()
                continue
            }
            if upper7.hasPrefix("#EXTVLCOPT:") {
                let kv = line.drop { $0 != ":" }.dropFirst()
                let k = (kv.split(separator: "=", maxSplits: 1).first.map(String.init) ?? "").trimmingCharacters(in: .whitespaces).lowercased()
                let v = kv.contains("=") ? String(kv[kv.index(after: kv.firstIndex(of: "=")!)...]).trimmingCharacters(in: .whitespaces) : ""
                opts[k] = v
                continue
            }
            if line.hasPrefix("#") { continue }
            guard let inf = info else { continue }
            info = nil
            let url = line
            if !supported(url) { continue }
            let host = (URL(string: url)?.host ?? "").lowercased()
            if pageHosts.contains(where: { host == $0 || host.hasSuffix("." + $0) }) { continue }
            if !seen.insert(url).inserted { continue }
            let cut = nameStart(inf)
            let attrs = attributes(cut.map { inf[inf.startIndex..<$0] } ?? inf)
            let title = cut.map { String(inf[$0...]).trimmingCharacters(in: .whitespaces) } ?? ""
            let name = cleanName(title.isEmpty ? attrs["tvg-name"] ?? "" : title)
            if name.isEmpty { continue }
            var headers: [String: String] = [:]
            if let ua = nonBlank(attrs["http-user-agent"] ?? opts["http-user-agent"]) { headers["User-Agent"] = ua }
            if let ref = nonBlank(attrs["http-referrer"] ?? attrs["http-referer"] ?? opts["http-referrer"] ?? opts["http-referer"]) {
                headers["Referer"] = ref
            }
            if let origin = nonBlank(opts["http-origin"]) { headers["Origin"] = origin }
            let group = attrs["group-title"]?.split(separator: ";").first.map { $0.trimmingCharacters(in: .whitespaces) }
            let tvgId = attrs["tvg-id"].map { before($0, "@") }
            let countryRaw: String? = attrs["tvg-country"].flatMap { $0.split(whereSeparator: { $0 == ";" || $0 == "," }).first.map(String.init) }
                ?? tvgId.map { id in id.contains(".") ? String(id[id.index(after: id.lastIndex(of: ".")!)...]) : "" }
            let country = countryRaw.map { $0.trimmingCharacters(in: .whitespaces).lowercased() }.flatMap { $0.count == 2 ? $0 : nil }
            out.append(Channel(
                name: name,
                url: url,
                logo: attrs["tvg-logo"].flatMap { $0.lowercased().hasPrefix("http") ? $0 : nil },
                group: group.flatMap { $0.isEmpty || $0.lowercased() == "undefined" ? nil : $0 },
                headers: headers,
                tvgId: tvgId.flatMap { $0.isEmpty ? nil : $0 },
                country: country
            ))
            opts.removeAll()
        }
        return out
    }

    private static func nonBlank(_ s: String?) -> String? {
        guard let s, !s.trimmingCharacters(in: .whitespaces).isEmpty else { return nil }
        return s
    }

    private static func before(_ s: String, _ c: Character) -> String {
        s.firstIndex(of: c).map { String(s[..<$0]) } ?? s
    }

    /// Attributs « clé="valeur" » d'une ligne #EXTINF (clés en minuscules).
    static func attributes<S: StringProtocol>(_ s: S) -> [String: String] {
        var out: [String: String] = [:]
        let chars = Array(s)
        var i = 0
        let n = chars.count
        func isKeyChar(_ c: Character) -> Bool { c.isLetter || c.isNumber || c == "_" || c == "-" }
        while i < n {
            // Un attribut : une clé, « = », puis une valeur entre guillemets.
            if isKeyChar(chars[i]) {
                let ks = i
                while i < n && isKeyChar(chars[i]) { i += 1 }
                if i + 1 < n && chars[i] == "=" && chars[i + 1] == "\"" {
                    let key = String(chars[ks..<i]).lowercased()
                    i += 2
                    let vs = i
                    while i < n && chars[i] != "\"" { i += 1 }
                    out[key] = String(chars[vs..<min(i, n)])
                    i += 1
                }
            } else {
                i += 1
            }
        }
        return out
    }

    /// Début du nom, après la virgule de #EXTINF, en sautant les virgules des attributs entre guillemets ; nil sans virgule.
    private static func nameStart(_ inf: Substring) -> Substring.Index? {
        var quoted = false
        var i = inf.startIndex
        while i < inf.endIndex {
            let ch = inf[i]
            if ch == "\"" { quoted.toggle() } else if ch == "," && !quoted { return inf.index(after: i) }
            i = inf.index(after: i)
        }
        return nil
    }

    /// Guides des programmes déclarés en tête de la liste (« #EXTM3U x-tvg-url="…, …" »).
    static func guideUrls(_ text: String) -> [String] {
        guard let head = text.split(whereSeparator: { $0.isNewline }).first(where: {
            $0.drop { $0 == " " || $0 == "\u{FEFF}" }.hasPrefix("#EXTM3U")
        }) else { return [] }
        let attrs = attributes(head)
        return (attrs["x-tvg-url"] ?? attrs["url-tvg"] ?? "").split(separator: ",")
            .map { $0.trimmingCharacters(in: .whitespaces) }.filter { $0.hasPrefix("http") }
    }

    /// Serveur IPTV « Xtream » : la liste est à « …/get.php?username=…&password=… », son guide toujours à
    /// « …/xmltv.php?username=…&password=… ».
    static func xtreamGuide(_ source: String) -> String? {
        guard let c = URLComponents(string: source), c.path.hasSuffix("/get.php"),
              let q = c.percentEncodedQueryItems,
              let user = q.first(where: { $0.name == "username" })?.value,
              let pass = q.first(where: { $0.name == "password" })?.value,
              let r = source.range(of: "get.php") else { return nil }
        return String(source[..<r.lowerBound]) + "xmltv.php?username=\(user)&password=\(pass)"
    }

    /// « France 24 (1080p) [Geo-blocked] Ⓖ » → « France 24 ».
    static func cleanName(_ raw: String) -> String {
        raw.replacingOccurrences(of: #"\s*\((?:\d{3,4}p|\d+k|4k|hd|sd|fhd|uhd)\)"#, with: "", options: [.regularExpression, .caseInsensitive])
            .replacingOccurrences(of: #"\s*\[[^\]]*\]"#, with: "", options: .regularExpression)
            .replacingOccurrences(of: "[Ⓐ-ⓩ①-⓿]", with: "", options: .regularExpression)
            .replacingOccurrences(of: #"\s+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespaces)
    }

    /// Un nom lisible pour la liste, d'après son adresse (« iptv-org · France »…).
    static func nameFor(_ url: String, locale: Locale = .current) -> String {
        let u = URL(string: url)
        var host = u?.host ?? ""
        if host.hasPrefix("www.") { host.removeFirst(4) }
        let parts = (u?.path ?? "").split(separator: "/").map(String.init).filter { !$0.isEmpty }
        let last = parts.last ?? ""
        let file = last.contains(".") ? String(last[..<last.lastIndex(of: ".")!]) : last
        let owner: String
        if host == "raw.githubusercontent.com" || host == "github.com" { owner = parts.first ?? "" }
        else if parts.first == "tivicast-chaines" { owner = "Tivicast" }
        else if host.hasSuffix(".github.io") { owner = String(host.dropLast(".github.io".count)) }
        else {
            let p = host.split(separator: ".")
            owner = p.count >= 2 ? String(p[p.count - 2]) : host
        }
        let dir = parts.count >= 2 ? parts[parts.count - 2] : nil
        let detail: String
        if dir == "countries" && file.count == 2 {
            detail = locale.localizedString(forRegionCode: file.uppercased()) ?? file.uppercased()
        } else if dir == "languages" && (2...3).contains(file.count) {
            detail = (locale.localizedString(forLanguageCode: file) ?? file).capitalized(with: locale)
        } else if dir == "categories" {
            detail = file.prefix(1).uppercased() + file.dropFirst()
        } else if file.isEmpty || ["playlist", "index", "list", "channels", "tv", "get", "iptv"].contains(file.lowercased()) {
            detail = ""
        } else {
            detail = file
        }
        let name = [owner, detail].filter { !$0.isEmpty }.joined(separator: " · ")
        return name.isEmpty ? (host.isEmpty ? url : host) : name
    }

    // MARK: - Texte (util/Text.kt)

    /// Sans accents ni majuscules.
    static func fold(_ s: String) -> String {
        s.folding(options: [.diacriticInsensitive, .caseInsensitive], locale: nil).lowercased()
    }

    /// Clé d'un nom de chaîne : « Canal+ Sport » → « canalplussport » (lettres et chiffres seulement).
    static func key(_ s: String) -> String {
        String(fold(s).replacingOccurrences(of: "+", with: "plus").unicodeScalars
            .filter { ($0 >= "a" && $0 <= "z") || ($0 >= "0" && $0 <= "9") }.map(Character.init))
    }

    /// Nom d'une chaîne réduit à ses lettres et chiffres (« France 2 » = « FRANCE2 »), sans le « + » → « plus ».
    static func channelKey(_ name: String) -> String {
        String(fold(name).filter { $0.isLetter || $0.isNumber })
    }

    /// Les mots d'un nom, sans accents ni ponctuation : « L'Été meurtrier » → [l, ete, meurtrier].
    static func words(_ s: String) -> [String] {
        var out: [String] = []
        var cur = ""
        for u in fold(s).unicodeScalars {
            if (u >= "a" && u <= "z") || (u >= "0" && u <= "9") { cur.unicodeScalars.append(u) }
            else if !cur.isEmpty { out.append(cur); cur = "" }
        }
        if !cur.isEmpty { out.append(cur) }
        return out
    }

    /// String.hashCode() de Java : mêmes couleurs et mêmes clés que sur Android.
    static func javaHash(_ s: String) -> Int32 {
        var h: Int32 = 0
        for u in s.utf16 { h = h &* 31 &+ Int32(u) }
        return h
    }
}

/// Chaînes gratuites du pays du téléphone, proposées pour essayer sans rien chercher : nos listes (dépôt public
/// tivicast-chaines), refaites chaque nuit à partir d'iptv-org et d'annuaires nationaux, sans les chaînes payantes
/// connues. Sans pays connu : par langue. L'appli, elle, ne filtre jamais rien.
var FREE_TV_LIST: String { freeChannelsList() }

func freeChannelsList(locale: Locale = .current) -> String {
    freeList("https://guillaumerollando.github.io/tivicast-chaines", locale)
}

/// Vrai si la liste gratuite est déjà là, ou celle d'iptv-org qu'on proposait avant (gardée telle quelle).
func hasFreeList(_ sources: [String]) -> Bool {
    let known = [FREE_TV_LIST, freeList("https://iptv-org.github.io/iptv", .current)]
    return sources.contains { known.contains($0) }
}

private func freeList(_ base: String, _ locale: Locale) -> String {
    var cc = (locale.region?.identifier ?? "").lowercased()
    if cc == "gb" { cc = "uk" }
    if cc.count == 2 && cc.allSatisfy(\.isLetter) { return "\(base)/countries/\(cc).m3u" }
    let lang = locale.language.languageCode?.identifier(.alpha3) ?? "eng"
    return "\(base)/languages/\(lang.count == 3 ? lang : "eng").m3u"
}
