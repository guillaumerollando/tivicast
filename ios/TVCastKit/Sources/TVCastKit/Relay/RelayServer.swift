import Foundation
import NIOCore
import NIOPosix
import NIOHTTP1

/// Le relais : un petit serveur HTTP sur le téléphone, que la télé lit. Même rôle que `proxy/ProxyServer.kt` :
/// - `/r/<id>/<nom>` : vidéo distante relayée avec les en-têtes du site (Referer, cookies, User-Agent) et les plages ;
/// - `/ts/<id>/video.ts?start=s` : HLS recollé en un seul flux MPEG-TS (ou MP4 par morceaux), AES-128 déchiffré ;
/// - `/l/<id>/<nom>` : fichier du téléphone, avec plages d'octets ;
/// - `/sub/<id>.srt` : sous-titres préparés pour la télé ;
/// - `/x/<id>/<nom>` : liste HLS ou clé fabriquée dans une page (voir `InlineHls`), gardée après [reset].
public final class RelayServer: @unchecked Sendable {
    public static let shared = RelayServer()

    public enum Kind: Sendable { case remote, hls, local, bytes, live, provider }

    struct Entry: Sendable {
        let kind: Kind
        let url: String
        let headers: [String: String]
        let mime: String
        let data: Data?
        var live: LiveStream? = nil
        var provider: ByteProvider? = nil
    }

    private let lock = NSLock()
    private var entries: [String: Entry] = [:]
    private var group: MultiThreadedEventLoopGroup?
    private var channel: Channel?
    public private(set) var port: Int = 0
    /// Appelé quand le site refuse la vidéo (code HTTP), pour l'afficher à l'utilisateur.
    public var onSourceError: (@Sendable (Int) -> Void)?

    public init() {}

    /// Démarre le serveur (une fois) sur toutes les interfaces ; [preferredPort] 0 = port libre au hasard.
    public func start(preferredPort: Int = 0) throws {
        lock.lock(); defer { lock.unlock() }
        if channel != nil { return }
        let g = MultiThreadedEventLoopGroup(numberOfThreads: 2)
        let bootstrap = ServerBootstrap(group: g)
            .serverChannelOption(ChannelOptions.backlog, value: 64)
            .serverChannelOption(ChannelOptions.socketOption(.so_reuseaddr), value: 1)
            .childChannelOption(ChannelOptions.tcpOption(.tcp_nodelay), value: 1)
            .childChannelInitializer { ch in
                return ch.pipeline.configureHTTPServerPipeline(withErrorHandling: true).flatMap {
                    ch.pipeline.addHandler(RelayHandler(server: self))
                }
            }
        let ch = try bootstrap.bind(host: "0.0.0.0", port: preferredPort).wait()
        group = g
        channel = ch
        port = ch.localAddress?.port ?? preferredPort
    }

    public func stop() {
        lock.lock()
        let ch = channel, g = group
        channel = nil; group = nil
        lock.unlock()
        try? ch?.close().wait()
        try? g?.syncShutdownGracefully()
    }

    /// Essais : ferme le port sans que le relais le sache, comme iOS le fait à une appli endormie.
    func breakForTest() { try? channel?.close().wait() }

    /// Adresse du relais vue depuis la télé (« http://192.168.1.23:38211 »).
    public func baseUrl(host: String? = nil) -> String {
        "http://\(host ?? LocalNet.localIPv4() ?? "127.0.0.1"):\(port)"
    }

    /// Inscrit une vidéo distante ; renvoie le chemin à donner à la télé (à préfixer par [baseUrl]).
    public func register(url: String, headers: [String: String], mime: String, hls: Bool) -> String {
        let id = newId()
        put(id, Entry(kind: hls ? .hls : .remote, url: url, headers: headers, mime: mime, data: nil))
        if hls { return "/ts/\(id)/video.ts" }
        let ext = Media.ext(forMime: mime)
        return "/r/\(id)/video.\(ext)"
    }

    /// Inscrit un fichier du téléphone.
    public func registerFile(path: String, mime: String) -> String {
        let id = newId()
        put(id, Entry(kind: .local, url: path, headers: [:], mime: mime, data: nil))
        let name = (path as NSString).lastPathComponent.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "video"
        return "/l/\(id)/\(name)"
    }

    /// Inscrit un contenu déjà en mémoire (sous-titres, image).
    public func registerBytes(_ data: Data, mime: String, ext: String) -> String {
        let id = newId()
        put(id, Entry(kind: .bytes, url: "", headers: [:], mime: mime, data: data))
        return "/b/\(id).\(ext)"
    }

    /// Inscrit une vidéo en direct fabriquée sur le téléphone. Renvoie (flux continu pour le DLNA, liste HLS pour
    /// Google Cast), chemins à préfixer par [baseUrl].
    public func registerLive(_ stream: LiveStream) -> (ts: String, hls: String) {
        let id = newId()
        put(id, Entry(kind: .live, url: "", headers: [:], mime: "video/mp2t", data: nil, live: stream))
        return ("/live/\(id)/stream.ts", "/live/\(id)/index.m3u8")
    }

    /// Inscrit un fichier lu par morceaux ailleurs que sur le téléphone (partage SMB d'un NAS…) : la télé peut y
    /// avancer (plages d'octets). Renvoie le chemin à préfixer par [baseUrl].
    public func registerProvider(_ p: ByteProvider, name: String, mime: String) -> String {
        let id = newId()
        put(id, Entry(kind: .provider, url: "", headers: [:], mime: mime, data: nil, provider: p))
        let safe = name.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? "video"
        return "/p/\(id)/\(safe)"
    }

    /// Listes HLS et clés fabriquées dans une page (`putInline` d'Android) : elles n'ont pas d'adresse sur le réseau, le
    /// relais les sert. Gardées après [reset] (la vidéo repérée reste proposée, et une liste en cite d'autres), les
    /// 60 dernières seulement.
    private var inline: [String: Entry] = [:]
    private var inlineOrder: [String] = []
    private var inlineCount = 0
    static let inlineKept = 60

    /// Inscrit une liste ou une clé fabriquée dans une page ; renvoie son chemin (« /x/x3/index.m3u8 »), à préfixer par
    /// [baseUrl] pour la télé ou le lecteur du téléphone, ou tel quel dans une autre liste du relais.
    public func registerInline(_ data: Data, mime: String, name: String) -> String {
        lock.lock(); defer { lock.unlock() }
        inlineCount += 1
        // « x » + compteur : jamais pris par les autres inscriptions (hexadécimal).
        let id = "x\(inlineCount)"
        inline[id] = Entry(kind: .bytes, url: "", headers: [:], mime: mime, data: data)
        inlineOrder.append(id)
        while inlineOrder.count > Self.inlineKept { inline.removeValue(forKey: inlineOrder.removeFirst()) }
        return "/x/\(id)/\(name)"
    }

    /// Adresse d'une liste fabriquée dans une page ([registerInline]) avec l'adresse actuelle du relais : le téléphone a
    /// pu changer d'adresse (Wi-Fi rejoint) depuis qu'elle a été repérée. Les autres adresses sont rendues telles quelles.
    public func currentUrl(_ url: String) -> String {
        guard let r = url.range(of: "/x/x"), url.hasPrefix("http://"),
              url[..<r.lowerBound].hasSuffix(":\(port)") else { return url }
        return baseUrl() + url[r.lowerBound...]
    }

    /// Oublie tout ce qui a été inscrit (nouvelle vidéo), sauf les listes fabriquées dans une page.
    public func reset() {
        lock.lock()
        entries.removeAll()
        let old = Array(liveBuffers.values)
        liveBuffers.removeAll()
        lock.unlock()
        for b in old { b.close() }
    }

    /// La télé ne lit plus : le téléphone arrête d'enregistrer le direct (sinon il télécharge la chaîne pour rien, et
    /// occupe la seule connexion de certains abonnements). Son adresse n'est plus servie.
    public func stopLive() {
        lock.lock()
        let old = liveBuffers
        liveBuffers.removeAll()
        for id in old.keys { entries.removeValue(forKey: id) }
        lock.unlock()
        for b in old.values { b.close() }
    }

    /// Enregistrements laissés par une appli fermée en plein direct : à appeler au lancement, avant toute lecture.
    public static func cleanLeftovers() {
        let fm = FileManager.default
        let all = (try? fm.contentsOfDirectory(at: fm.temporaryDirectory, includingPropertiesForKeys: nil)) ?? []
        for u in all where u.lastPathComponent.hasPrefix("direct-") { try? fm.removeItem(at: u) }
    }

    /// iOS peut reprendre le port d'une appli endormie : la télé ne joindrait plus le téléphone. On vérifie, et on rouvre
    /// le relais (au même port si possible, les adresses déjà données restent bonnes). Bloquant : hors du fil principal.
    public func revive() {
        lock.lock()
        let started = channel != nil, p = port
        lock.unlock()
        guard started, !LocalNet.portOpen("127.0.0.1", p, timeoutMs: 1500) else { return }
        stop()
        do { try start(preferredPort: p) } catch { try? start() }
    }

    /// Directs enregistrés au fil de l'eau (un par chaîne relayée).
    private var liveBuffers: [String: LiveBuffer] = [:]

    func liveBuffer(_ id: String, make: () -> LiveBuffer) -> LiveBuffer {
        lock.lock(); defer { lock.unlock() }
        if let b = liveBuffers[id] { return b }
        let b = make()
        liveBuffers[id] = b
        b.start()
        return b
    }

    /// Jusqu'où on peut remonter dans le direct relayé à l'adresse [url] (secondes) ; nil : pas d'enregistrement.
    public func liveWindow(_ url: String) -> Double? {
        let parts = (URLComponents(string: url)?.path ?? url).split(separator: "/")
        guard parts.count >= 2, parts[0] == "ts" else { return nil }
        lock.lock()
        let b = liveBuffers[String(parts[1])]
        lock.unlock()
        return b?.window
    }

    private var lastSent = Date()
    func touch() { lock.lock(); lastSent = Date(); lock.unlock() }
    /// Secondes écoulées depuis le dernier octet donné à une télé.
    public var idleFor: TimeInterval { lock.lock(); defer { lock.unlock() }; return Date().timeIntervalSince(lastSent) }

    func entry(_ id: String) -> Entry? { lock.lock(); defer { lock.unlock() }; return entries[id] ?? inline[id] }
    private func put(_ id: String, _ e: Entry) { lock.lock(); entries[id] = e; lock.unlock() }
    private func newId() -> String { String(UUID().uuidString.prefix(8)).lowercased() }
}

/// Un fichier lu par morceaux (taille connue, lecture d'une plage) : partage SMB, etc.
public struct ByteProvider: Sendable {
    public let size: Int
    /// Lit [length] octets à partir de [offset] (moins à la fin du fichier).
    public let read: @Sendable (_ offset: Int, _ length: Int) async throws -> Data
    public init(size: Int, read: @escaping @Sendable (Int, Int) async throws -> Data) { self.size = size; self.read = read }
}

// MARK: - Connexion d'une télé

final class RelayHandler: ChannelInboundHandler, @unchecked Sendable {
    typealias InboundIn = HTTPServerRequestPart
    typealias OutboundOut = HTTPServerResponsePart

    private let server: RelayServer
    private var head: HTTPRequestHead?

    init(server: RelayServer) { self.server = server }

    func channelRead(context: ChannelHandlerContext, data: NIOAny) {
        switch unwrapInboundIn(data) {
        case .head(let h): head = h
        case .body: break
        case .end:
            guard let h = head else { return }
            head = nil
            let writer = ResponseWriter(channel: context.channel, onBody: { [server] in server.touch() })
            Task { await RelayRoutes.handle(h, server: server, out: writer) }
        }
    }

    func errorCaught(context: ChannelHandlerContext, error: Error) { context.close(promise: nil) }
}

/// Écrit la réponse sur la connexion, depuis du code asynchrone (le flux attend que la télé lise : frein naturel).
final class ResponseWriter: @unchecked Sendable {
    let channel: Channel
    // Une réponse est traitée par une seule tâche, du début à la fin.
    private var started = false
    private var ended = false
    /// Prévenu à chaque envoi abouti.
    private let onBody: (() -> Void)?
    init(channel: Channel, onBody: (() -> Void)? = nil) { self.channel = channel; self.onBody = onBody }

    static let common: [(String, String)] = [
        ("Server", "iOS/1.0 UPnP/1.0 DLNADOC/1.50 UniversalTVCast/1.0"),
        // CORS : le lecteur Google Cast (une page web) exige ces en-têtes.
        ("Access-Control-Allow-Origin", "*"),
        ("Access-Control-Allow-Methods", "GET, HEAD, OPTIONS"),
        ("Access-Control-Allow-Headers", "*"),
        ("Access-Control-Expose-Headers", "Content-Length, Content-Range, Accept-Ranges, Content-Type"),
        ("Connection", "close"),
    ]

    func head(_ status: HTTPResponseStatus, _ headers: [(String, String)]) async throws {
        var h = HTTPHeaders()
        for (k, v) in headers + Self.common { h.add(name: k, value: v) }
        started = true
        let part = HTTPServerResponsePart.head(HTTPResponseHead(version: .http1_1, status: status, headers: h))
        try await channel.writeAndFlush(part).get()
    }

    func body(_ data: Data) async throws {
        guard !data.isEmpty else { return }
        var buf = channel.allocator.buffer(capacity: data.count)
        buf.writeBytes(data)
        try await channel.writeAndFlush(HTTPServerResponsePart.body(.byteBuffer(buf))).get()
        onBody?()
    }

    func end() async {
        if ended { return }
        ended = true
        // Rien d'envoyé : la source n'a pas répondu. Finir une réponse jamais commencée ferait planter l'appli (SwiftNIO).
        if !started { try? await head(.badGateway, [("Content-Length", "0")]) }
        _ = try? await channel.writeAndFlush(HTTPServerResponsePart.end(nil)).get()
        _ = try? await channel.close().get()
    }

    func empty(_ status: HTTPResponseStatus) async {
        try? await head(status, [("Content-Length", "0")])
        await end()
    }
}
