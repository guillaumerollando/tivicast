package com.rollandostudio.universaltvcast.proxy

import android.content.Context
import android.net.Uri
import android.util.Log
import com.rollandostudio.universaltvcast.cast.SlideStream
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.net.HttpError
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.net.Net
import com.rollandostudio.universaltvcast.net.Probe
import com.rollandostudio.universaltvcast.net.Streams
import com.rollandostudio.universaltvcast.util.Io
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Petit serveur HTTP sur le téléphone, que la télé interroge.
 * Il relaie la vidéo en ajoutant les en-têtes exigés par le site (Referer, cookies…),
 * réécrit les listes HLS, peut assembler un flux HLS en un seul flux continu,
 * sert les fichiers du téléphone et les sous-titres convertis.
 */
class ProxyServer(private val ctx: Context) {
    enum class Kind { MAIN, PLAYLIST, SEGMENT, KEY }
    /** [audio] : liste HLS du son, quand le site le sert à part de l'image (fusionnés à la volée). */
    private class Remote(val url: String, val headers: Map<String, String>, val kind: Kind, val audio: String? = null)
    private class Req(val method: String, val seg: List<String>, val query: Map<String, String>, val headers: Map<String, String>)

    private val server = ServerSocket(0, 50)
    val port: Int get() = server.localPort
    private val pool = Executors.newCachedThreadPool()
    private val remotes = ConcurrentHashMap<String, Remote>()
    private val idsByUrl = ConcurrentHashMap<String, String>()
    private val locals = ConcurrentHashMap<String, Uri>()
    private val counter = AtomicInteger(0)

    /** Taille, type et prise en charge des plages d'une vidéo directe, pour répondre tout de suite à la télé. */
    private class Meta(val total: Long, val type: String?, val ranges: Boolean)
    private val metas = ConcurrentHashMap<String, Meta>()

    @Volatile var subtitle: ByteArray? = null
    /** Piste son choisie dans une liste maîtresse : la télé ne reçoit qu'elle (les autres pistes sont retirées). */
    @Volatile var audioChoice: String? = null
    @Volatile var subtitleUrl: String? = null
    /** Appelé quand le site refuse de redonner la vidéo à la télé (403 / 401). */
    @Volatile var onSourceDenied: ((Int) -> Unit)? = null
    /** La source de la vidéo principale répond par une erreur (403, 404…) quand la télé la demande. */
    @Volatile var onSourceError: ((Int) -> Unit)? = null
    /** Nom du format tel que la télé l'accepte (ex. « video/mpeg » au lieu de « video/mp2t »). */
    @Volatile var mimeOverride: String? = null
    /** Masquer la déclaration Dolby Vision des MKV (télés DLNA qui refusent ces fichiers ; image en HDR10). */
    @Volatile var maskDolbyVision = false
    /** Début de chaque MKV relayé (en-tête), pour le corriger au passage. */
    private val heads = ConcurrentHashMap<String, ByteArray>()

    init {
        // Enregistrements de directs laissés par une session interrompue (appli fermée de force) : jamais réutilisés.
        thread(isDaemon = true, name = "tvcast-cleanup") { runCatching { java.io.File(ctx.cacheDir, "direct").deleteRecursively() } }
        thread(isDaemon = true, name = "tvcast-proxy") {
            while (!server.isClosed) {
                val s = try { server.accept() } catch (_: IOException) { break }
                pool.execute { handle(s) }
            }
        }
    }

    fun baseUrl(): String = "http://${Net.localIp() ?: "127.0.0.1"}:$port"

    fun reset() {
        stopLive()
        remotes.clear(); idsByUrl.clear(); locals.clear(); metas.clear(); embedded.clear(); heads.clear()
        refs.clear(); synchronized(dropped) { dropped.clear() }
        subtitle = null; subtitleUrl = null; mimeOverride = null
    }

    fun register(url: String, headers: Map<String, String>, kind: Kind = Kind.MAIN, audio: String? = null): String =
        idsByUrl.getOrPut("$kind|$url") {
            val id = "r" + counter.incrementAndGet()
            remotes[id] = Remote(url, headers, kind, audio)
            id
        }

    /**
     * Ce que chaque liste HLS a référencé à sa dernière réécriture. Un direct ajoute sans cesse des morceaux : ceux
     * sortis de sa fenêtre (absents de la liste depuis un moment) sont oubliés, sans quoi le relais grossirait sans fin.
     */
    private val refs = ConcurrentHashMap<String, Set<String>>()
    /** Identifiants sortis des listes, gardés encore un temps (une télé en retard peut les demander). */
    private val dropped = ArrayDeque<String>()

    private fun track(listId: String, ids: Set<String>) {
        val old = refs.put(listId, ids) ?: return
        val gone = old - ids
        if (gone.isEmpty()) return
        synchronized(dropped) {
            dropped.addAll(gone)
            while (dropped.size > DROPPED_KEPT) {
                val id = dropped.removeFirst()
                if (refs.values.any { id in it }) continue // revenu dans une liste
                remotes.remove(id)?.let { r -> idsByUrl.remove("${r.kind}|${r.url}", id) }
                refs.remove(id)
            }
        }
    }

    /**
     * Interroge la source une fois (son tout début, partagé avec les autres sondes : [Probe]) pour connaître taille
     * et type. La télé pose ces questions (HEAD) pendant le changement de vidéo et attend la réponse :
     * avec une source lente (torrent via Stremio…), elle restait bloquée.
     */
    fun prefetchMeta(id: String): Boolean {
        val r = remotes[id] ?: return false
        metas[id]?.let { return true }
        val t0 = System.currentTimeMillis()
        val i = runCatching { Probe.info(r.url, r.headers) }.getOrNull() ?: return false
        if (i.code >= 400 || i.type?.contains("mpegurl", true) == true) return false
        metas[id] = Meta(i.total, i.type, i.ranges)
        Log.i(TAG, "meta $id code=${i.code} total=${i.total} type=${i.type} en ${System.currentTimeMillis() - t0} ms")
        return true
    }

    /** Taille de la vidéo si connue (pour la recherche de sous-titres). */
    fun totalOf(id: String): Long? = metas[id]?.total?.takeIf { it > 0 }

    /**
     * Listes HLS et clés fabriquées dans une page (lecteur qui monte sa liste en mémoire et chiffre lui-même ses
     * morceaux) : elles n'ont pas d'adresse sur le réseau, le relais les sert. Gardées après [reset] (la vidéo repérée
     * reste proposée), les 60 dernières seulement.
     */
    private val inline = ConcurrentHashMap<String, Pair<ByteArray, String>>()

    fun putInline(bytes: ByteArray, type: String, name: String): String {
        val id = "x" + counter.incrementAndGet()
        inline[id] = bytes to type
        val old = inline.keys.sortedBy { it.drop(1).toLongOrNull() ?: 0 }
        if (old.size > 60) old.take(old.size - 60).forEach { inline.remove(it) }
        return "${baseUrl()}/x/$id/$name"
    }

    private fun serveInline(req: Req, out: OutputStream) {
        val (bytes, type) = inline[req.seg.getOrNull(1)] ?: return empty(out, 404, "Not Found")
        sendBytes(req, out, bytes, type, emptyList())
    }

    fun registerLocal(uri: Uri): String {
        val id = "l" + counter.incrementAndGet()
        locals[id] = uri
        return id
    }

    // ------------------------------------------------------------------ requêtes

    private fun handle(sock: Socket) {
        sock.use { s ->
            try {
                s.soTimeout = 60_000
                s.tcpNoDelay = true
                val input = BufferedInputStream(s.getInputStream())
                val out = BufferedOutputStream(s.getOutputStream(), 64 * 1024)
                val requestLine = readLine(input) ?: return
                val headers = HashMap<String, String>()
                while (true) {
                    val l = readLine(input) ?: break
                    if (l.isEmpty()) break
                    val i = l.indexOf(':')
                    if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
                }
                val parts = requestLine.split(' ')
                if (parts.size < 2) return
                val target = parts[1]
                val req = Req(
                    method = parts[0].uppercase(),
                    seg = target.substringBefore('?').trim('/').split('/'),
                    query = target.substringAfter('?', "").split('&').filter { '=' in it }
                        .associate { it.substringBefore('=') to Uri.decode(it.substringAfter('=')) },
                    headers = headers,
                )
                if (req.seg.getOrNull(0) != "r" || remotes[req.seg.getOrNull(1)]?.kind == Kind.MAIN) {
                    Log.i(TAG, "télé → ${req.method} ${target.take(80)} range=${headers["range"]}")
                }
                if (req.method == "OPTIONS") {
                    head(out, 204, "No Content", listOf("Access-Control-Max-Age" to "86400", "Content-Length" to "0"))
                    out.flush()
                    return
                }
                // Beaucoup de télés cherchent un fichier de sous-titres du même nom, à côté de la vidéo (video.srt…).
                val ext = Mime.ext(req.seg.lastOrNull() ?: "")
                if (req.seg.getOrNull(0) in setOf("r", "l") && ext in setOf("srt", "smi", "sami", "ass", "ssa", "sub", "vtt", "txt")) {
                    Log.i(TAG, "la télé cherche des sous-titres : ${req.seg.lastOrNull()} → ${if (subtitle != null) "servis" else "aucun"}")
                    serveSubtitle(req, out)
                    out.flush()
                    return
                }
                // Vidéo demandée par la télé (pas une image ni des sous-titres) : elle lit encore.
                val media = req.seg.getOrNull(0) in setOf("r", "ts", "l", "v", "s")
                if (media) { readers.incrementAndGet(); lastRead = System.currentTimeMillis() }
                try { when (req.seg.getOrNull(0)) {
                    "r" -> serveRemote(req, out)
                    "ts" -> serveContinuous(req, out)
                    "l" -> serveLocal(req, out)
                    "img" -> serveImage(req, out)
                    "v" -> serveEmbedded(req, out)
                    "sub" -> serveSubtitle(req, out)
                    "s" -> serveSlides(req, out)
                    "x" -> serveInline(req, out)
                    else -> empty(out, 404, "Not Found")
                } } finally { if (media) { readers.decrementAndGet(); lastRead = System.currentTimeMillis() } }
                out.flush()
            } catch (e: IOException) {
                // Souvent normal (la télé ferme la connexion pour avancer ou s'arrêter), mais utile au diagnostic.
                Log.i(TAG, "connexion close : ${e.javaClass.simpleName} ${e.message}")
            } catch (e: Exception) {
                Log.w(TAG, "proxy", e)
            }
        }
    }

    private fun readLine(input: InputStream): String? {
        val sb = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0) return if (sb.isEmpty()) null else sb.toString()
            if (c == '\n'.code) return sb.toString().trimEnd('\r')
            sb.append(c.toChar())
            if (sb.length > 16 * 1024) throw IOException("line too long")
        }
    }

    private fun head(out: OutputStream, code: Int, reason: String, h: List<Pair<String, String>>) {
        val sb = StringBuilder("HTTP/1.1 $code $reason\r\n")
        for ((k, v) in h) sb.append(k).append(": ").append(v).append("\r\n")
        sb.append("Server: Android/1.0 UPnP/1.0 DLNADOC/1.50 UniversalTVCast/1.0\r\n")
        // CORS : le lecteur Google Cast (une page web) exige ces en-têtes pour la vidéo, le HLS et les sous-titres.
        sb.append("Access-Control-Allow-Origin: *\r\n")
        sb.append("Access-Control-Allow-Methods: GET, HEAD, OPTIONS\r\n")
        sb.append("Access-Control-Allow-Headers: *\r\n")
        sb.append("Access-Control-Expose-Headers: Content-Length, Content-Range, Accept-Ranges, Content-Type\r\n")
        sb.append("Connection: close\r\n\r\n")
        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
    }

    private fun empty(out: OutputStream, code: Int, reason: String) =
        head(out, code, reason, listOf("Content-Length" to "0"))

    private fun dlna(seekable: Boolean): List<Pair<String, String>> {
        val h = mutableListOf(
            "transferMode.dlna.org" to "Streaming",
            "contentFeatures.dlna.org" to
                "DLNA.ORG_OP=${if (seekable) "01" else "00"};DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
        )
        subtitleUrl?.let { h += "CaptionInfo.sec" to it }
        return h
    }

    // ------------------------------------------------------------------ vidéo distante

    private fun serveRemote(req: Req, out: OutputStream) {
        val id = req.seg.getOrNull(1) ?: ""
        val r = remotes[id] ?: return empty(out, 404, "Not Found")
        if (Streams.multicast(r.url)) return serveMulticast(r.url, req, out)
        if (r.kind == Kind.MAIN && req.method == "HEAD") {
            if (metas[id] == null) prefetchMeta(id)
            metas[id]?.let { m ->
                val type = mimeOverride ?: if (Mime.isMedia(m.type)) m.type!! else Mime.guess(r.url)
                val h = mutableListOf("Content-Type" to type)
                if (m.ranges) h += "Accept-Ranges" to "bytes"
                val start = req.headers["range"]?.let { RANGE_START.find(it)?.groupValues?.get(1)?.toLongOrNull() }
                if (start != null && m.ranges && m.total > 0 && start < m.total) {
                    h += "Content-Range" to "bytes $start-${m.total - 1}/${m.total}"
                    h += "Content-Length" to (m.total - start).toString()
                    head(out, 206, "Partial Content", h + dlna(seekable = true))
                } else {
                    if (m.total > 0) h += "Content-Length" to m.total.toString()
                    head(out, 200, "OK", h + dlna(seekable = m.ranges))
                }
                Log.i(TAG, "HEAD $id -> (mémoire) total=${m.total} plage=${req.headers["range"]}")
                return
            }
        }
        val t0 = System.currentTimeMillis()
        val range = if (r.kind == Kind.MAIN) req.headers["range"] else null
        val conn = Http.open(r.url, r.headers, range, readTimeout = if (r.kind == Kind.MAIN) 120_000 else 30_000)
        try {
            val code = conn.responseCode
            if (r.kind == Kind.MAIN) Log.i(TAG, "${req.method} $id range=$range -> source $code " +
                "len=${conn.getHeaderField("Content-Length")} en ${System.currentTimeMillis() - t0} ms")
            if (code >= 400) {
                if (r.kind == Kind.MAIN) onSourceError?.invoke(code)
                return empty(out, code, "Upstream Error")
            }
            val ct = conn.contentType?.substringBefore(';')?.trim()

            if (r.kind == Kind.PLAYLIST || ct?.contains("mpegurl", true) == true ||
                (r.kind == Kind.MAIN && Mime.ext(r.url) == "m3u8")
            ) {
                val bytes = conn.inputStream.use { it.readBytes() }
                if (Hls.isPlaylist(bytes)) {
                    val body = rewritePlaylist(id, String(bytes, Charsets.UTF_8), conn.url.toString(), r.headers)
                        .toByteArray(Charsets.UTF_8)
                    sendBytes(req, out, body, "application/vnd.apple.mpegurl", listOf("Cache-Control" to "no-cache"))
                    return
                }
                sendBytes(req, out, bytes, ct ?: Mime.guess(r.url))
                return
            }

            when (r.kind) {
                Kind.SEGMENT -> {
                    var bytes = conn.inputStream.use { it.readBytes() }
                    val ext = Mime.ext(r.url)
                    val type = when {
                        Mime.isMedia(ct) -> ct!!
                        ext == "m4s" || ext == "mp4" -> "video/mp4"
                        else -> "video/mp2t"
                    }
                    // « video/MP2T » chez beaucoup de diffuseurs (6ter) : la comparaison ignore la casse, sinon rien
                    // n'était corrigé pour Google Cast (le doublon d'image de 6ter passait tel quel).
                    if (type.equals("video/mp2t", ignoreCase = true)) bytes = KeyEcho.process(r.url, Hls.syncTs(bytes))
                    sendBytes(req, out, bytes, type)
                }
                Kind.KEY -> sendBytes(req, out, conn.inputStream.use { it.readBytes() }, "application/octet-stream")
                else -> {
                    val type = mimeOverride ?: if (Mime.isMedia(ct)) ct!! else Mime.guess(r.url)
                    val h = mutableListOf("Content-Type" to type, "Accept-Ranges" to "bytes")
                    conn.getHeaderField("Content-Length")?.let { h += "Content-Length" to it }
                    conn.getHeaderField("Content-Range")?.let { h += "Content-Range" to it }
                    val chunked = conn.getHeaderField("Content-Length") == null && req.method != "HEAD"
                    if (chunked) h += "Transfer-Encoding" to "chunked"
                    h += dlna(seekable = true)
                    if (code == 206) head(out, 206, "Partial Content", h) else head(out, 200, "OK", h)
                    if (req.method != "HEAD") {
                        val from = if (code == 206) conn.getHeaderField("Content-Range")
                            ?.let { CONTENT_RANGE_START.find(it)?.groupValues?.get(1)?.toLongOrNull() } ?: 0L else 0L
                        // La correction (voix, Dolby Vision) porte sur le contenu, avant un éventuel découpage en blocs.
                        if (chunked) {
                            val c = ChunkedOutputStream(out)
                            val w = patched(id, type, from, c)
                            conn.inputStream.use { it.copyTo(w, 64 * 1024) }
                            w.flush()
                            c.finish()
                        } else {
                            val w = patched(id, type, from, out)
                            conn.inputStream.use { it.copyTo(w, 64 * 1024) }
                            w.flush()
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Réponse complète déjà en mémoire (corps omis pour une demande HEAD) ; par défaut, en-têtes DLNA d'une vidéo. */
    private fun sendBytes(req: Req, out: OutputStream, bytes: ByteArray, type: String, extra: List<Pair<String, String>> = dlna(true)) {
        head(out, 200, "OK", listOf("Content-Type" to type, "Content-Length" to bytes.size.toString()) + extra)
        if (req.method != "HEAD") out.write(bytes)
    }

    private fun rewritePlaylist(listId: String, text: String, base: String, headers: Map<String, String>): String {
        var nextIsPlaylist = false
        // Adresse du relais cherchée une fois par liste (elle parcourt les interfaces réseau), pas à chaque ligne.
        val relay = baseUrl()
        val ids = HashSet<String>()
        return text.lines().joinToString("\n") { raw ->
            val line = raw.trim()
            when {
                line.isEmpty() -> raw
                line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO") && audioChoice != null &&
                    URI_ATTR.find(line)?.groupValues?.get(1)?.let { Http.resolve(base, it) } != audioChoice -> ""
                line.startsWith("#") -> {
                    if (line.startsWith("#EXT-X-STREAM-INF")) nextIsPlaylist = true
                    val kind = when {
                        line.startsWith("#EXT-X-KEY") || line.startsWith("#EXT-X-SESSION-KEY") -> Kind.KEY
                        line.startsWith("#EXT-X-MAP") -> Kind.SEGMENT
                        else -> Kind.PLAYLIST
                    }
                    URI_ATTR.replace(raw) { m ->
                        "URI=\"" + proxied(relay, Http.resolve(base, m.groupValues[1]), headers, kind, ids) + "\""
                    }
                }
                else -> {
                    val abs = Http.resolve(base, line)
                    val kind = if (nextIsPlaylist || Mime.ext(abs) == "m3u8") Kind.PLAYLIST else Kind.SEGMENT
                    nextIsPlaylist = false
                    proxied(relay, abs, headers, kind, ids)
                }
            }
        }.also { track(listId, ids) }
    }

    private fun proxied(relay: String, abs: String, headers: Map<String, String>, kind: Kind, ids: MutableSet<String>): String {
        val id = register(abs, headers, kind)
        ids += id
        val name = when (kind) {
            Kind.PLAYLIST -> "index.m3u8"
            Kind.KEY -> "key.bin"
            else -> abs.substringBefore('?').substringAfterLast('/').replace(NOT_NAME, "").take(40)
                .ifEmpty { "seg.ts" }
        }
        return "$relay/r/$id/$name"
    }

    // ------------------------------------------------------------------ UDP / RTP multicast (box des opérateurs)

    /**
     * Chaîne diffusée en multicast sur le réseau de la maison (MPEG-TS sur UDP, ou sur RTP) : le téléphone rejoint
     * le groupe et renvoie les paquets en HTTP, flux continu que la télé (ou le lecteur du téléphone) lit comme un direct.
     */
    private fun serveMulticast(url: String, req: Req, out0: OutputStream) {
        val (group, port) = Streams.group(url) ?: return empty(out0, 404, "Not Found")
        val h = listOf("Content-Type" to "video/mp2t", "Cache-Control" to "no-cache")
        if (req.method == "HEAD") { head(out0, 200, "OK", h + dlna(false)); return }
        val wifi = ctx.applicationContext.getSystemService(android.content.Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        val lock = wifi.createMulticastLock("tvcast-multicast").apply { setReferenceCounted(false); acquire() }
        try {
            java.net.MulticastSocket(port).use { sock ->
                sock.soTimeout = 15_000
                sock.receiveBufferSize = 1 shl 20
                @Suppress("DEPRECATION") sock.joinGroup(java.net.InetAddress.getByName(group))
                head(out0, 200, "OK", h + ("Transfer-Encoding" to "chunked") + dlna(false))
                val out = ChunkedOutputStream(out0)
                val buf = ByteArray(65536)
                Log.i(TAG, "multicast $group:$port : réception")
                while (true) {
                    val p = java.net.DatagramPacket(buf, buf.size)
                    sock.receive(p) // 15 s sans rien : la chaîne ne passe pas (ou plus) sur ce réseau
                    var off = 0
                    // En-tête RTP (version 2) devant le MPEG-TS : 12 octets, plus les sources et l'extension.
                    if (p.length > 12 && (buf[0].toInt() and 0xC0) == 0x80 && buf[0].toInt() != 0x47) {
                        off = 12 + 4 * (buf[0].toInt() and 0x0F)
                        if (buf[0].toInt() and 0x10 != 0 && off + 4 <= p.length) off += 4 + 4 * (((buf[off + 2].toInt() and 0xFF) shl 8) or (buf[off + 3].toInt() and 0xFF))
                    }
                    if (off < p.length) out.write(buf, off, p.length - off)
                    out.flush()
                }
            }
        } catch (e: IOException) {
            Log.i(TAG, "multicast $group:$port : fin (${e.javaClass.simpleName})")
        } finally {
            lock.release()
        }
    }

    // ------------------------------------------------------------------ HLS en flux continu

    private fun serveContinuous(req: Req, out0: OutputStream) {
        val r = remotes[req.seg.getOrNull(1)] ?: return empty(out0, 404, "Not Found")
        val start = req.query["start"]?.toDoubleOrNull() ?: 0.0
        val fmp4Path = req.seg.lastOrNull()?.endsWith(".mp4") == true
        val type = mimeOverride ?: if (fmp4Path) "video/mp4" else "video/mp2t"
        // Taille inconnue d'avance : envoi « par blocs » (chunked). Sans cela, certaines télés
        // (Philips Titan OS, lecteur GStreamer) attendent indéfiniment.
        if (req.method == "HEAD") {
            head(out0, 200, "OK", listOf("Content-Type" to type, "Cache-Control" to "no-cache") + dlna(false))
            return
        }
        val plan0 = try {
            Hls.load(r.url, r.headers)
        } catch (e: HttpError) {
            // Le site refuse (liens à usage unique, protection) : on le dit à l'appli plutôt qu'un échec muet.
            if (e.code == 401 || e.code == 403) onSourceDenied?.invoke(e.code)
            onSourceError?.invoke(e.code)
            throw e
        }
        var plan = plan0
        head(out0, 200, "OK", listOf(
            "Content-Type" to type,
            "Cache-Control" to "no-cache",
            "Transfer-Encoding" to "chunked",
        ) + dlna(false))
        val out = ChunkedOutputStream(out0)
        // Direct (image et son ensemble) : lu depuis l'enregistrement du téléphone (contrôle du direct).
        if (!plan.endList && r.audio == null) {
            serveLive(req.seg[1], r, plan, start, out)
            return
        }

        var idx = 0
        var vTime = 0.0 // début du prochain morceau d'image, en secondes
        if (plan.endList) {
            var acc = 0.0
            while (idx < plan.segs.size - 1 && acc + plan.segs[idx].duration <= start) {
                acc += plan.segs[idx].duration; idx++
            }
            vTime = acc
        } else {
            // Direct : « start » = secondes de retard voulues sur le direct (on remonte dans ce que garde le flux).
            val seg = plan.segs.map { it.duration }.average().takeIf { it > 0 } ?: plan.targetDuration
            idx = (plan.segs.size - 3 - (start / seg).toInt()).coerceAtLeast(0)
        }
        val keys = ConcurrentHashMap<String, ByteArray>()
        // Son servi à part : on le recolle à l'image, morceau par morceau (même début dans le temps).
        // MP4 par morceaux (CMAF) avec le son à part : piste son choisie, sinon celle par défaut de la liste maîtresse.
        val fmp4Audio = if (plan.fmp4 && plan.splitAudio) r.audio ?: audioChoice
            ?: runCatching { Hls.tracks(r.url, r.headers).first.let { t -> t.firstOrNull { it.default } ?: t.firstOrNull() }?.uri }.getOrNull()
            else null
        val audioPlan = (if (plan.fmp4) fmp4Audio else r.audio)?.let { runCatching { Hls.load(it, r.headers) }.getOrNull() }
        val merger = if (audioPlan != null && !plan.fmp4) TsMerge() else null
        val fmerger = if (audioPlan != null && plan.fmp4) Fmp4Merge() else null
        var mergedInit = false
        // Coupures (publicités, pré-roll) : horloge recalée pour que la télé ne se fige pas à la jonction.
        val tsClock = TsClock()
        val mp4Clock = Fmp4Clock()
        var aIdx = 0
        var aTime = 0.0
        if (audioPlan != null) {
            while (aIdx < audioPlan.segs.size - 1 && aTime + audioPlan.segs[aIdx].duration <= vTime) {
                aTime += audioPlan.segs[aIdx].duration; aIdx++
            }
            if (merger != null) Log.i(TAG, "image et son séparés (TS) : fusion (son à partir de ${aTime.toInt()} s)")
        }
        val queue = ArrayDeque<Pair<Hls.Seg, Future<ByteArray?>>>()
        var lastSeq = -1L
        var currentMap: String? = null
        var failures = 0
        try {
            while (true) {
                while (queue.size < 3 && idx < plan.segs.size) {
                    val s = plan.segs[idx++]
                    val fmp4 = plan.fmp4
                    queue.add(s to pool.submit<ByteArray?> { fetchSegment(s, r.headers, keys, !fmp4) })
                }
                if (queue.isEmpty()) {
                    if (plan.endList) break
                    Thread.sleep((plan.targetDuration * 500).toLong().coerceIn(1000, 5000))
                    plan = Hls.reload(plan, r.headers)
                    idx = plan.segs.indexOfFirst { it.seq > lastSeq }.let { if (it < 0) plan.segs.size else it }
                    continue
                }
                val (seg, fut) = queue.removeFirst()
                val data = try { fut.get(90, TimeUnit.SECONDS) } catch (_: Exception) { null }
                    ?.let { if (plan.fmp4) it else KeyEcho.process(seg.url, it) }
                if (data == null) {
                    if (++failures > 8) break
                    continue
                }
                failures = 0
                val map = seg.map
                if (map != null && seg.mapId != currentMap) {
                    val vInit = Hls.bytes(map, seg.mapRange, r.headers)
                    mp4Clock.init(vInit)
                    // Son à part (MP4) : un seul en-tête pour les deux pistes, envoyé une fois.
                    val aSeg0 = audioPlan?.segs?.getOrNull(aIdx)
                    val merged = if (fmerger != null && !mergedInit && aSeg0?.map != null)
                        runCatching { fmerger.init(vInit, Hls.bytes(aSeg0.map, aSeg0.mapRange, r.headers)) }.getOrNull() else null
                    if (merged != null) {
                        out.write(merged); mergedInit = true; mp4Clock.init(merged)
                        Log.i(TAG, "image et son séparés (MP4) : fusion à partir de ${aTime.toInt()} s")
                    } else if (!mergedInit) out.write(vInit)
                    currentMap = seg.mapId
                }
                vTime += seg.duration
                // Le premier morceau envoyé n'est pas une « coupure » (rien avant lui dans ce flux). L'horloge est
                // recalée sur le morceau complet (image et son recollés), pour que les deux restent ensemble.
                val cut = seg.discontinuity && lastSeq >= 0
                fun send(bytes: ByteArray) =
                    out.write(if (plan.fmp4) mp4Clock.process(bytes, seg.duration, cut) else tsClock.process(bytes, cut))
                // Son à part : ses morceaux jusqu'au même moment que l'image, recollés à elle (MP4 une fois son
                // en-tête commun envoyé, ou MPEG-TS).
                val merge: ((ByteArray, ByteArray) -> ByteArray)? = when {
                    fmerger != null && mergedInit -> fmerger::merge
                    merger != null -> merger::merge
                    else -> null
                }
                if (merge != null && audioPlan != null) {
                    val sound = java.io.ByteArrayOutputStream()
                    while (aIdx < audioPlan.segs.size && aTime < vTime) {
                        val aSeg = audioPlan.segs[aIdx++]
                        fetchSegment(aSeg, r.headers, keys, ts = merger != null)?.let(sound::write)
                        aTime += aSeg.duration
                    }
                    send(merge(data, sound.toByteArray()))
                } else send(data)
                out.flush()
                lastSeq = seg.seq
            }
            out.finish()
        } finally {
            queue.forEach { it.second.cancel(true) }
        }
    }

    private val liveBuffers = ConcurrentHashMap<String, LiveBuffer>()

    /** Arrête d'enregistrer le direct et efface ce qui l'a été. */
    fun stopLive() { liveBuffers.values.forEach { it.close() }; liveBuffers.clear() }

    /** Retard de la télé sur le direct et jusqu'où on peut remonter (secondes), pour ce flux. */
    fun liveStatus(id: String): Pair<Double, Double>? = liveBuffers[id]?.let { it.behind to it.window }

    private fun serveLive(id: String, r: Remote, plan: Hls.Plan, start: Double, out: ChunkedOutputStream) {
        val buf = liveBuffers.computeIfAbsent(id) {
            val keys = ConcurrentHashMap<String, ByteArray>()
            LiveBuffer(r.headers, plan, java.io.File(ctx.cacheDir, "direct/$id")) { s -> fetchSegment(s, r.headers, keys, !plan.fmp4) }
        }
        var seq = buf.startFor(start)
        var currentMap: String? = null
        while (true) {
            val e = buf.await(seq) ?: break
            seq = e.seg.seq + 1
            val data = runCatching { e.file?.readBytes() }.getOrNull() ?: continue // effacé entre-temps : suivant
                .let { if (plan.fmp4) it else KeyEcho.process(e.seg.url, it) }
            val map = e.seg.map
            if (map != null && e.seg.mapId != currentMap) {
                out.write(Hls.bytes(map, e.seg.mapRange, r.headers))
                currentMap = e.seg.mapId
            }
            out.write(data)
            out.flush()
            buf.readerEnd = e.end
            if (e.seg.seq % 30 == 0L) Log.i(TAG, "direct : morceau ${e.seg.seq}, retard ${buf.behind.toInt()} s, remontée possible ${buf.window.toInt()} s")
        }
        out.finish()
    }

    private fun fetchSegment(s: Hls.Seg, headers: Map<String, String>, keys: MutableMap<String, ByteArray>, ts: Boolean): ByteArray? {
        var data: ByteArray? = null
        for (attempt in 0 until 3) {
            data = runCatching { Hls.bytes(s.url, s.range, headers) }.getOrNull()
            if (data != null) break
            Thread.sleep(500L * (attempt + 1))
        }
        var d = data ?: return null
        val k = s.key
        if (k != null && k.method == "AES-128" && k.uri != null) {
            val key = keys.getOrPut(k.uri) { Http.fetch(k.uri, headers).bytes }
            val iv = k.iv ?: ByteBuffer.allocate(16).putLong(8, s.seq).array()
            val c = Cipher.getInstance("AES/CBC/PKCS5Padding")
            c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(iv))
            d = c.doFinal(d)
        }
        return if (ts) Hls.syncTs(d) else d
    }

    // ------------------------------------------------------------------ fichiers du téléphone

    /** Un fichier du téléphone : sa taille et une façon de le lire à partir d'un octet donné. */
    private class LocalFile(val total: Long, val type: String?, val open: (Long) -> InputStream)

    /**
     * Ouvre un fichier du téléphone de la façon la plus robuste : trois méthodes essayées l'une après l'autre
     * (certains sélecteurs, dont celui de MIUI, renvoient des fichiers que la première ne sait pas ouvrir).
     */
    private fun openLocal(uri: Uri): LocalFile {
        val cr = ctx.contentResolver
        val type = runCatching { cr.getType(uri) }.getOrNull()
        runCatching {
            cr.openAssetFileDescriptor(uri, "r")!!.use { afd ->
                val total = afd.length.takeIf { it >= 0 } ?: afd.parcelFileDescriptor.statSize
                LocalFile(total, type) { off ->
                    val a = cr.openAssetFileDescriptor(uri, "r")!!
                    a.createInputStream().also { skipFully(it, off) }
                }
            }
        }.onSuccess { return it }.onFailure { Log.i(TAG, "fichier local (méthode 1) : ${it.message}") }
        runCatching {
            cr.openFileDescriptor(uri, "r")!!.use { pfd ->
                LocalFile(pfd.statSize, type) { off ->
                    // Le descripteur se ferme avec le flux (un FileInputStream sur son fileDescriptor le laissait ouvert).
                    android.os.ParcelFileDescriptor.AutoCloseInputStream(cr.openFileDescriptor(uri, "r")!!).also { skipFully(it, off) }
                }
            }
        }.onSuccess { return it }.onFailure { Log.i(TAG, "fichier local (méthode 2) : ${it.message}") }
        val size = runCatching {
            cr.query(uri, arrayOf(android.provider.OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else -1L
            }
        }.getOrNull() ?: -1L
        return LocalFile(size, type) { off -> (cr.openInputStream(uri) ?: throw IOException("unreadable")).also { skipFully(it, off) } }
    }

    private fun skipFully(ins: InputStream, n: Long) {
        var left = n
        while (left > 0) {
            val k = ins.skip(left)
            if (k > 0) { left -= k; continue }
            if (ins.read() < 0) break
            left--
        }
    }

    private fun serveLocal(req: Req, out: OutputStream) {
        val uri = locals[req.seg.getOrNull(1)] ?: return empty(out, 404, "Not Found")
        val f = try {
            openLocal(uri)
        } catch (e: Exception) {
            Log.i(TAG, "fichier local illisible : ${e.message}")
            return empty(out, 404, "Not Found")
        }
        val total = f.total
        val type = mimeOverride ?: f.type?.takeIf { Mime.isMedia(it) } ?: Mime.guess(uri.toString())
        val range = parseRange(req.headers["range"], total)
        if (range == null) {
            val h = mutableListOf("Content-Type" to type, "Accept-Ranges" to "bytes")
            if (total > 0) h += "Content-Length" to total.toString() else h += "Transfer-Encoding" to "chunked"
            head(out, 200, "OK", h + dlna(total > 0))
            if (req.method != "HEAD") f.open(0).use { ins ->
                val lid = req.seg.getOrNull(1) ?: ""
                if (total > 0) patched(lid, type, 0, out).let { w -> ins.copyTo(w, 64 * 1024); w.flush() }
                else ChunkedOutputStream(out).let { c -> patched(lid, type, 0, c).let { w -> ins.copyTo(w, 64 * 1024); w.flush() }; c.finish() }
            }
        } else {
            val (a, b) = range
            head(out, 206, "Partial Content", listOf(
                "Content-Type" to type,
                "Accept-Ranges" to "bytes",
                "Content-Range" to "bytes $a-$b/$total",
                "Content-Length" to (b - a + 1).toString(),
            ) + dlna(true))
            if (req.method != "HEAD") f.open(a).use { ins ->
                patched(req.seg.getOrNull(1) ?: "", type, a, out).let { w -> Io.copyUpTo(ins, w, b - a + 1); w.flush() }
            }
        }
    }

    // ------------------------------------------------------------------ sous-titres intégrés (MP4)

    private class Embedded(val plan: Mp4Subtitler.Plan, val read: (Long, Long) -> InputStream)
    private val embedded = ConcurrentHashMap<String, Embedded>()

    /** Lit une plage d'octets de la source (vidéo distante ou fichier du téléphone). */
    private fun sourceReader(id: String): Pair<Long, (Long, Long) -> InputStream>? {
        remotes[id]?.let { r ->
            if (metas[id] == null) prefetchMeta(id)
            val m = metas[id] ?: return null
            if (!m.ranges || m.total <= 0) return null
            return m.total to { off: Long, len: Long ->
                val c = Http.open(r.url, r.headers, "bytes=$off-${off + len - 1}", readTimeout = 120_000)
                if (c.responseCode != 206) { c.disconnect(); throw IOException("plage refusée (${c.responseCode})") }
                c.inputStream
            }
        }
        locals[id]?.let { uri ->
            val f = openLocal(uri)
            if (f.total <= 0) return null
            return f.total to { off: Long, len: Long -> LimitedStream(f.open(off), len) }
        }
        return null
    }

    /**
     * Prépare un MP4 « avec sous-titres intégrés » pour les télés DLNA qui ignorent les sous-titres externes.
     * Renvoie vrai si c'est possible (MP4 classique, source qui accepte les plages).
     */
    fun prepareEmbedded(id: String, srt: ByteArray, lang: String): Boolean = try {
        val (size, read) = sourceReader(id) ?: throw IOException("source sans plages")
        val plan = Mp4Subtitler(size) { off, len -> read(off, len.toLong()).use { Io.readUpTo(it, len) } }
            .build(Mp4Subtitler.parseSrt(srt), lang)
        embedded[id] = Embedded(plan, read)
        Log.i(TAG, "sous-titres intégrés prêts pour $id : ${plan.total} octets")
        true
    } catch (e: Exception) {
        Log.i(TAG, "intégration des sous-titres impossible : ${e.message}")
        false
    }

    /**
     * Le flux envoyé à la télé, corrigé au passage si le début de la vidéo doit l'être (déclaration Dolby Vision
     * masquée : mêmes longueurs, rien d'autre ne bouge, les plages et l'avance rapide restent justes).
     * Les voix, elles, ne sont pas retouchées : la télé les propose elle-même (une Philips s'arrêtait sur un en-tête
     * dont une voix était effacée).
     */
    private fun patched(id: String, type: String, from: Long, out: OutputStream): OutputStream {
        if (!type.contains("matroska", true) && !type.contains("mkv", true) && !type.contains("webm", true)) return out
        if (from >= MkvProbe.HEAD_BYTES) return out
        if (!maskDolbyVision) return out
        val head = heads.getOrPut(id) {
            runCatching {
                val r = remotes[id]
                if (r != null) {
                    // Début déjà lu à l'ouverture (pistes, chapitres) : rien à redemander à la source.
                    if (metas[id] == null) prefetchMeta(id)
                    val m = metas[id]
                    if (m == null || !m.ranges || m.total <= 0) ByteArray(0)
                    else Probe.head(r.url, r.headers, MkvProbe.HEAD_BYTES, connectTimeout = 15_000, readTimeout = 120_000)
                } else {
                    val (total, read) = sourceReader(id) ?: return@runCatching ByteArray(0)
                    read(0, minOf(total, MkvProbe.HEAD_BYTES.toLong())).use { Io.readUpTo(it, MkvProbe.HEAD_BYTES) }
                }
            }.getOrElse { Log.i(TAG, "début du MKV illisible : ${it.message}"); ByteArray(0) }
        }
        val patches = mutableListOf<Pair<Long, ByteArray>>()
        if (maskDolbyVision) MkvProbe.dolbyVisionMask(head).forEach { (at, b) -> patches += at.toLong() to b }
        if (patches.isNotEmpty() && from == 0L) Log.i(TAG, "MKV Dolby Vision : déclaration masquée pour la télé (HDR10)")
        return if (patches.isEmpty()) out else PatchStream(out, from, patches)
    }

    /** Ce fichier est-il un MKV dont la déclaration Dolby Vision serait à masquer pour une télé DLNA ? */
    fun hidesDolbyVision(uri: Uri, type: String): Boolean = type.contains("matroska", true) && runCatching {
        ctx.contentResolver.openInputStream(uri)!!.use { MkvProbe.dolbyVisionMask(Io.readUpTo(it, MkvProbe.HEAD_BYTES)).any() }
    }.getOrDefault(false)

    /** Écrit en remplaçant, aux positions données du fichier, les octets par d'autres de même longueur. */
    private class PatchStream(private val inner: OutputStream, private var pos: Long,
                              private val patches: List<Pair<Long, ByteArray>>) : OutputStream() {
        override fun write(b: Int) { write(byteArrayOf(b.toByte()), 0, 1) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            var buf = b; var o = off
            for ((at, bytes) in patches) {
                val s = maxOf(at, pos); val e = minOf(at + bytes.size, pos + len)
                if (s >= e) continue
                if (buf === b) { buf = b.copyOfRange(off, off + len); o = 0 }
                System.arraycopy(bytes, (s - at).toInt(), buf, (s - pos).toInt(), (e - s).toInt())
            }
            inner.write(buf, o, len)
            pos += len
        }
        override fun flush() = inner.flush()
    }

    private class LimitedStream(private val inner: InputStream, private var left: Long) : InputStream() {
        override fun read(): Int = if (left <= 0) -1 else inner.read().also { if (it >= 0) left-- }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (left <= 0) return -1
            val n = inner.read(b, off, minOf(len.toLong(), left).toInt())
            if (n > 0) left -= n
            return n
        }
        override fun close() = inner.close()
    }

    private fun serveEmbedded(req: Req, out: OutputStream) {
        val e = embedded[req.seg.getOrNull(1)] ?: return empty(out, 404, "Not Found")
        val total = e.plan.total
        val range = parseRange(req.headers["range"], total)
        val (a, b) = range ?: (0L to total - 1)
        val h = mutableListOf("Content-Type" to "video/mp4", "Accept-Ranges" to "bytes", "Content-Length" to (b - a + 1).toString())
        if (range != null) h += "Content-Range" to "bytes $a-$b/$total"
        head(out, if (range != null) 206 else 200, if (range != null) "Partial Content" else "OK", h + dlna(true))
        if (req.method == "HEAD") return
        var pos = 0L
        for (seg in e.plan.segments) {
            val segStart = pos
            val segEnd = pos + seg.length - 1
            pos += seg.length
            if (segEnd < a || segStart > b) continue
            val from = maxOf(a, segStart) - segStart
            val to = minOf(b, segEnd) - segStart
            when (seg) {
                is Mp4Subtitler.Segment.Mem -> out.write(seg.bytes, from.toInt(), (to - from + 1).toInt())
                is Mp4Subtitler.Segment.Src -> e.read(seg.from + from, to - from + 1).use { it.copyTo(out, 64 * 1024) }
            }
        }
    }

    // ------------------------------------------------------------------ photos

    private val images = ConcurrentHashMap<String, ByteArray>()

    /** Photo déjà préparée (JPEG redimensionné, bien orienté) à servir à la télé. */
    fun registerImage(jpeg: ByteArray): String {
        val id = "i" + counter.incrementAndGet()
        val old = images.keys.filter { it.startsWith("i") }.sortedBy { it.drop(1).toLongOrNull() ?: 0 }
        if (old.size > 6) old.take(old.size - 6).forEach { images.remove(it) }
        images[id] = jpeg
        return id
    }

    /** Image à adresse fixe (l'écran d'attente), jamais effacée. */
    fun putImage(id: String, jpeg: ByteArray) { images[id] = jpeg }

    /** Photos réellement téléchargées par la télé (pas seulement vérifiées) : preuve qu'elle les affiche. */
    private val fetched = java.util.Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    fun imageFetched(id: String) = id in fetched

    private fun serveImage(req: Req, out: OutputStream) {
        val bytes = images[req.seg.getOrNull(1)] ?: return empty(out, 404, "Not Found")
        if (req.method == "GET") req.seg.getOrNull(1)?.let { fetched += it }
        sendBytes(req, out, bytes, "image/jpeg", listOf(
            "transferMode.dlna.org" to "Interactive",
            "contentFeatures.dlna.org" to "DLNA.ORG_PN=JPEG_LRG;DLNA.ORG_OP=00;DLNA.ORG_FLAGS=00900000000000000000000000000000",
        ))
    }

    private fun parseRange(h: String?, total: Long): Pair<Long, Long>? {
        if (h == null || total <= 0) return null
        val m = RANGE.find(h) ?: return null
        val a = m.groupValues[1]
        val b = m.groupValues[2]
        return when {
            a.isEmpty() && b.isNotEmpty() -> (total - b.toLong()).coerceAtLeast(0) to total - 1
            a.isNotEmpty() -> {
                val s = a.toLong()
                if (s >= total) return null
                s to (b.toLongOrNull() ?: (total - 1)).coerceAtMost(total - 1)
            }
            else -> null
        }
    }

    // ------------------------------------------------------------------ diaporama en flux vidéo

    /** Flux du diaporama en cours (une seule vidéo en direct pour tout l'album). */
    @Volatile var slides: SlideStream? = null

    /** Demandes de vidéo de la télé en cours (flux continu, plage d'un fichier…) et fin de la dernière. */
    private val readers = java.util.concurrent.atomic.AtomicInteger(0)
    @Volatile private var lastRead = 0L
    /** Depuis combien de temps (ms) la télé ne vient plus chercher la vidéo (0 si elle lit en ce moment). */
    fun idleForMs(): Long = if (readers.get() > 0) 0L else System.currentTimeMillis() - lastRead
    /** Type annoncé pour le flux continu du diaporama (celui que la télé déclare accepter pour du MPEG-TS). */
    @Volatile var slidesMime: String = "video/mp2t"

    private fun serveSlides(req: Req, out: OutputStream) {
        val st = slides ?: return empty(out, 404, "Not Found")
        st.lastPull = System.currentTimeMillis()
        val name = req.seg.getOrNull(1) ?: ""
        when {
            // Emballages B et C (MP4 fragmenté, son à part) : liste principale, listes des pistes, init, morceaux.
            name == "live.m3u8" && st.format != 'A' -> sendBytes(req, out, st.masterSplit().toByteArray(), "application/vnd.apple.mpegurl", listOf("Cache-Control" to "no-cache"))
            name == "video.m3u8" || name == "audio.m3u8" ->
                sendBytes(req, out, st.splitPlaylist(name == "audio.m3u8").toByteArray(), "application/vnd.apple.mpegurl", listOf("Cache-Control" to "no-cache"))
            name == "vinit.mp4" -> st.videoInit()?.let { sendBytes(req, out, it, "video/mp4", emptyList()) } ?: empty(out, 404, "Not Found")
            name == "ainit.mp4" -> sendBytes(req, out, st.audioInit(), "audio/mp4", emptyList())
            (name.startsWith("v") || name.startsWith("a")) && name.substring(1).substringBefore('.').toIntOrNull() != null -> {
                val n = name.substring(1).substringBefore('.').toInt()
                val audio = name.startsWith("a")
                val mp4 = name.endsWith(".m4s")
                val b = st.splitSegment(n, audio, mp4) ?: return empty(out, 404, "Not Found")
                sendBytes(req, out, b, when { mp4 && audio -> "audio/mp4"; mp4 -> "video/mp4"; audio -> "audio/aac"; else -> "video/mp2t" }, emptyList())
            }
            name.endsWith(".m3u8") -> {
                // Liste des morceaux, sans liste principale : avec une liste principale qui déclare « H.264 + AAC », le
                // lecteur Google Cast d'une LG répondait « erreur » (état IDLE, raison ERROR) et n'affichait plus rien
                // (rapport du 12/12 15h09). Sans elle, il lit l'image (mais pas le son : à régler, voir journal).
                val body = st.playlist()
                sendBytes(req, out, body.toByteArray(), "application/vnd.apple.mpegurl", listOf("Cache-Control" to "no-cache"))
            }
            name.startsWith("seg") -> {
                val b = name.removePrefix("seg").substringBefore('.').toIntOrNull()?.let(st::segment)
                    ?: return empty(out, 404, "Not Found")
                sendBytes(req, out, b, "video/mp2t", emptyList())
            }
            else -> {
                // Flux MPEG-TS continu (télés DLNA) : envoyé par blocs, sans fin, tant que la télé lit.
                head(out, 200, "OK", listOf(
                    "Content-Type" to slidesMime,
                    "Transfer-Encoding" to "chunked",
                    "transferMode.dlna.org" to "Streaming",
                    "contentFeatures.dlna.org" to "DLNA.ORG_OP=00;DLNA.ORG_CI=0;DLNA.ORG_FLAGS=01700000000000000000000000000000",
                ))
                // Pour comprendre une télé qui coupe : ce qu'elle demande, et si elle revient chercher la suite.
                com.rollandostudio.universaltvcast.cast.AmbLog.add("la télé demande le flux : ${req.method} plage=${req.headers["range"] ?: "-"} (${req.headers["user-agent"] ?: "?"})")
                if (req.method == "HEAD") return
                out.flush()
                val q = st.subscribe()
                val c = ChunkedOutputStream(out)
                try {
                    while (true) {
                        val b = q.poll(5, java.util.concurrent.TimeUnit.SECONDS) ?: if (st.alive) continue else break
                        if (b.isEmpty()) break
                        c.write(b, 0, b.size)
                        if (q.isEmpty()) c.flush()
                    }
                    c.finish()
                } finally {
                    st.unsubscribe(q)
                }
            }
        }
    }

    // ------------------------------------------------------------------ sous-titres

    private fun serveSubtitle(req: Req, out: OutputStream) {
        val srt = subtitle ?: return empty(out, 404, "Not Found")
        val vtt = Mime.ext(req.seg.lastOrNull() ?: "") == "vtt"
        val bytes = if (vtt) Subtitles.srtToVtt(srt) else srt
        sendBytes(req, out, bytes, if (vtt) "text/vtt; charset=utf-8" else "text/srt; charset=utf-8", emptyList())
    }

    /** Encodage HTTP/1.1 « chunked ». */
    private class ChunkedOutputStream(private val out: OutputStream) : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (len == 0) return
            out.write((Integer.toHexString(len) + "\r\n").toByteArray(Charsets.ISO_8859_1))
            out.write(b, off, len)
            out.write("\r\n".toByteArray(Charsets.ISO_8859_1))
        }
        override fun flush() = out.flush()
        fun finish() { out.write("0\r\n\r\n".toByteArray(Charsets.ISO_8859_1)); out.flush() }
    }

    companion object {
        private const val TAG = "TvCastProxy"
        /** Morceaux de direct sortis des listes encore servis : quelques minutes de direct. */
        private const val DROPPED_KEPT = 500
        // Expressions compilées une fois : elles servent à chaque requête de la télé et à chaque ligne de liste.
        private val RANGE_START = Regex("bytes=(\\d+)-")
        private val RANGE = Regex("bytes=(\\d*)-(\\d*)")
        private val CONTENT_RANGE_START = Regex("bytes (\\d+)-")
        private val URI_ATTR = Regex("URI=\"([^\"]+)\"")
        private val NOT_NAME = Regex("[^A-Za-z0-9._-]")
    }
}
