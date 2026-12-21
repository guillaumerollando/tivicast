import Foundation

/// Convertit des sous-titres WebVTT, ASS/SSA ou SRT en SRT UTF-8 (le format que les télés lisent le mieux).
/// Même logique que `proxy/Subtitles.kt` (TTML pas encore repris).
public enum Subtitles {
    public static func toSrt(_ data: Data) -> Data {
        var text = decode(data)
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        text = text.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        let head = text.drop { $0.isWhitespace }
        if head.hasPrefix("WEBVTT") { text = fromVtt(text) }
        else if head.hasPrefix("[Script Info]") || text.contains("\n[Events]") { text = fromAss(text) }
        return Data(("\u{FEFF}" + text.trimmingCharacters(in: .whitespacesAndNewlines) + "\n").utf8)
    }

    /// SRT → WebVTT, le format des sous-titres de Google Cast.
    public static func srtToVtt(_ srt: Data) -> Data {
        var text = String(decoding: srt, as: UTF8.self)
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        let body = lines(text).map { $0.contains("-->") ? $0.replacingOccurrences(of: ",", with: ".") : $0 }.joined(separator: "\n")
        return Data(("WEBVTT\n\n" + body.trimmingCharacters(in: .whitespacesAndNewlines) + "\n").utf8)
    }

    /// Décale tous les sous-titres d'un SRT de [ms] millisecondes (positif = plus tard) ; ceux d'avant le début sont retirés.
    public static func shift(_ srt: Data, ms: Int) -> Data {
        guard ms != 0 else { return srt }
        var text = String(decoding: srt, as: UTF8.self)
        if text.hasPrefix("\u{FEFF}") { text.removeFirst() }
        var out = ""
        var n = 1
        for block in blocks(text) {
            let ls = lines(block)
            guard let t = ls.firstIndex(where: { $0.contains("-->") }) else { continue }
            let parts = ls[t].components(separatedBy: "-->")
            guard parts.count == 2, let a = srtMs(parts[0]), let b = srtMs(parts[1]) else { continue }
            if b + ms <= 0 { continue }
            out += "\(n)\n\(srtTime(max(0, a + ms))) --> \(srtTime(b + ms))\n\(ls[(t + 1)...].joined(separator: "\n"))\n\n"
            n += 1
        }
        return Data(("\u{FEFF}" + out.trimmingCharacters(in: .whitespacesAndNewlines) + "\n").utf8)
    }

    /// Un sous-titre à l'écran, de [start] à [end] (millisecondes).
    public struct Cue: Equatable, Sendable {
        public let start: Int, end: Int, text: String
    }

    /// Les sous-titres d'un SRT, pour les afficher sur la vidéo du téléphone (sans balises).
    public static func cues(_ srt: Data) -> [Cue] {
        blocks(String(decoding: srt, as: UTF8.self)).compactMap { b in
            let ls = lines(b)
            guard let t = ls.firstIndex(where: { $0.contains("-->") }) else { return nil }
            let p = ls[t].components(separatedBy: "-->")
            guard p.count == 2, let s = srtMs(p[0]), let e = srtMs(p[1]) else { return nil }
            let text = ls[(t + 1)...].joined(separator: "\n").replacingOccurrences(of: "<[^>]+>", with: "", options: .regularExpression)
            return Cue(start: s, end: e, text: text)
        }
    }

    // MARK: -

    static func decode(_ d: Data) -> String {
        if let s = String(data: d, encoding: .utf8) { return s }
        return String(data: d, encoding: .windowsCP1252) ?? String(decoding: d, as: UTF8.self)
    }

    static func lines(_ s: String) -> [String] { s.components(separatedBy: "\n") }

    /// Blocs séparés par une ligne vide (ou faite d'espaces).
    static func blocks(_ s: String) -> [String] {
        var out: [String] = []
        var cur: [String] = []
        for l in lines(s) {
            if l.trimmingCharacters(in: .whitespaces).isEmpty {
                if !cur.isEmpty { out.append(cur.joined(separator: "\n")); cur = [] }
            } else { cur.append(l) }
        }
        if !cur.isEmpty { out.append(cur.joined(separator: "\n")) }
        return out
    }

    static func srtTime(_ ms: Int) -> String {
        String(format: "%02d:%02d:%02d,%03d", ms / 3_600_000, ms / 60_000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /// « 00:01:02,345 » ou « 00:01:02.345 » → millisecondes.
    static func srtMs(_ t: String) -> Int? {
        let s = t.trimmingCharacters(in: .whitespaces).split(separator: " ").first.map(String.init) ?? ""
        let main = s.replacingOccurrences(of: ",", with: ".")
        let p = main.split(separator: ":")
        guard p.count == 3 || p.count == 2 else { return nil }
        let h = p.count == 3 ? Int(p[0]) ?? 0 : 0
        let m = Int(p[p.count - 2]) ?? 0
        let secParts = p[p.count - 1].split(separator: ".")
        guard let sec = Int(secParts[0]) else { return nil }
        let frac = secParts.count > 1 ? Int(String(secParts[1]).padding(toLength: 3, withPad: "0", startingAt: 0).prefix(3)) ?? 0 : 0
        return ((h * 60 + m) * 60 + sec) * 1000 + frac
    }

    /// Retire les balises WebVTT sauf <i>, <b>, <u>.
    static func stripTags(_ s: String) -> String {
        var out = ""
        var i = s.startIndex
        while i < s.endIndex {
            if s[i] == "<", let gt = s[i...].firstIndex(of: ">") {
                let inner = s[s.index(after: i)..<gt].lowercased()
                if ["i", "b", "u", "/i", "/b", "/u"].contains(inner) { out += s[i...gt] }
                i = s.index(after: gt)
            } else {
                out.append(s[i])
                i = s.index(after: i)
            }
        }
        return out
    }

    static func fromVtt(_ text: String) -> String {
        var out = ""
        var n = 1
        for block in blocks(text) {
            let ls = lines(block)
            guard let t = ls.firstIndex(where: { $0.contains("-->") }) else { continue }
            let parts = ls[t].components(separatedBy: "-->")
            guard parts.count == 2, let a = srtMs(parts[0]), let b = srtMs(parts[1]) else { continue }
            let body = ls[(t + 1)...].map(stripTags).joined(separator: "\n").trimmingCharacters(in: .whitespacesAndNewlines)
            if body.isEmpty { continue }
            out += "\(n)\n\(srtTime(a)) --> \(srtTime(b))\n\(body)\n\n"
            n += 1
        }
        return out
    }

    static func fromAss(_ text: String) -> String {
        var fields = ["Layer", "Start", "End", "Style", "Name", "MarginL", "MarginR", "MarginV", "Effect", "Text"]
        var inEvents = false
        var cues: [(Int, Int, String)] = []
        for l in lines(text) {
            let line = l.trimmingCharacters(in: .whitespaces)
            if line.hasPrefix("[") { inEvents = line.lowercased() == "[events]"; continue }
            guard inEvents else { continue }
            if line.hasPrefix("Format:") {
                fields = line.dropFirst("Format:".count).split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
            } else if line.hasPrefix("Dialogue:") {
                let parts = line.dropFirst("Dialogue:".count).split(separator: ",", maxSplits: fields.count - 1, omittingEmptySubsequences: false)
                    .map { $0.trimmingCharacters(in: .whitespaces) }
                guard parts.count >= fields.count, let si = fields.firstIndex(of: "Start"), let ei = fields.firstIndex(of: "End"),
                      let ti = fields.firstIndex(of: "Text"), let a = srtMs(parts[si]), let b = srtMs(parts[ei]) else { continue }
                var body = ""
                var depth = 0
                for c in parts[ti] {
                    if c == "{" { depth += 1 } else if c == "}" { depth = max(0, depth - 1) } else if depth == 0 { body.append(c) }
                }
                body = body.replacingOccurrences(of: "\\N", with: "\n").replacingOccurrences(of: "\\n", with: "\n")
                    .replacingOccurrences(of: "\\h", with: " ").trimmingCharacters(in: .whitespaces)
                if !body.isEmpty { cues.append((a, b, body)) }
            }
        }
        return cues.sorted { $0.0 < $1.0 }.enumerated().map { i, c in
            "\(i + 1)\n\(srtTime(c.0)) --> \(srtTime(c.1))\n\(c.2)\n\n"
        }.joined()
    }
}
