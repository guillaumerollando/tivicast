import Foundation
#if canImport(FoundationNetworking)
import FoundationNetworking
#endif

/// Réponse HTTP lue en entier.
public struct HttpResult: Sendable {
    public let code: Int
    public let body: Data
    public let finalUrl: String
    public let headers: [String: String]

    public var text: String { String(decoding: body, as: UTF8.self) }

    public func header(_ name: String) -> String? {
        headers.first { $0.key.caseInsensitiveCompare(name) == .orderedSame }?.value
    }
}

public enum HttpError: Error, Sendable {
    case badUrl(String)
    case status(Int)
}

/// Requêtes HTTP du moteur (descriptions des télés, commandes SOAP, pages, listes HLS).
public enum Http {
    /// Session sans cache ni cookies partagés : chaque appel porte ses propres en-têtes.
    static let session: URLSession = {
        let c = URLSessionConfiguration.ephemeral
        c.requestCachePolicy = .reloadIgnoringLocalCacheData
        c.urlCache = nil
        c.httpShouldSetCookies = false
        c.httpMaximumConnectionsPerHost = 8
        return URLSession(configuration: c)
    }()

    public static let userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 Mobile/15E148 Safari/604.1"

    public static func request(
        _ url: String, method: String = "GET", headers: [String: String] = [:], body: Data? = nil,
        timeout: TimeInterval = 10
    ) async throws -> HttpResult {
        guard let u = URL(string: url) else { throw HttpError.badUrl(url) }
        var r = URLRequest(url: u, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeout)
        r.httpMethod = method
        r.httpBody = body
        for (k, v) in headers { r.setValue(v, forHTTPHeaderField: k) }
        if r.value(forHTTPHeaderField: "User-Agent") == nil { r.setValue(userAgent, forHTTPHeaderField: "User-Agent") }
        let (data, resp) = try await session.data(for: r)
        let h = resp as? HTTPURLResponse
        var hs: [String: String] = [:]
        for (k, v) in h?.allHeaderFields ?? [:] { hs["\(k)"] = "\(v)" }
        return HttpResult(code: h?.statusCode ?? 0, body: data, finalUrl: resp.url?.absoluteString ?? url, headers: hs)
    }

    /// Les premiers octets seulement. Un serveur qui ignore la plage demandée enverrait le film entier : on coupe après
    /// [bytes], sans rien garder de plus.
    public static func probe(_ url: String, headers: [String: String] = [:], bytes: Int, timeout: TimeInterval) async throws -> HttpResult {
        var h = headers
        h["Range"] = "bytes=0-\(bytes - 1)"
        let (s, head) = try await HttpStream.open(url, headers: h, timeout: timeout)
        defer { s.cancel() }
        var body = Data()
        while body.count < bytes, let d = try await s.next() { body.append(d) }
        return HttpResult(code: head.code, body: Data(body.prefix(bytes)), finalUrl: head.finalUrl, headers: head.headers)
    }

    /// GET qui échoue sur un code d'erreur.
    public static func fetch(_ url: String, headers: [String: String] = [:], timeout: TimeInterval = 10) async throws -> HttpResult {
        let r = try await request(url, headers: headers, timeout: timeout)
        if r.code >= 400 { throw HttpError.status(r.code) }
        return r
    }

    /// Adresse [ref] rendue absolue par rapport à [base].
    public static func resolve(_ base: String, _ ref: String) -> String {
        if ref.hasPrefix("http://") || ref.hasPrefix("https://") { return ref }
        guard let b = URL(string: base), let u = URL(string: ref, relativeTo: b) else { return ref }
        return u.absoluteString
    }

    public static func host(_ url: String) -> String { URL(string: url)?.host ?? "" }
}
