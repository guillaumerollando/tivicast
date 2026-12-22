package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Une image pour les cartes « Reprendre » qui n'en ont pas, avec la même règle que le PC (`frontend/library.js`,
 * `goingCard`) :
 * - une vidéo du PC relié : l'image que le PC tire du fichier (sa carte, quand il n'a pas d'image de fond TMDB) ;
 * - un fichier (NAS, PC, téléphone) : l'image de fond TMDB du titre reconnu dans son nom (comme la vidéothèque), sinon
 *   une image tirée du fichier là où l'on s'était arrêté, sinon l'affiche TMDB ;
 * - une vidéo de site ou un lien : l'image donnée par la page ou l'appareil qui l'a lancée ; à défaut, l'image de la
 *   page (og:image), une image tirée de la vidéo si c'est un lien direct, enfin TMDB si le titre y est exactement.
 * But : aucune carte sans image (retour du 22/12 : « sur le PC, il y a toujours une image »).
 * Chaque vidéo n'est essayée qu'une fois par lancement de l'appli.
 */
object RecentArt {
    private val tried = HashSet<String>()

    suspend fun fill(ctx: Context, recents: List<Recent>) = withContext(Dispatchers.IO) {
        // Sans image, ou avec l'image vide que TMDB donnait parfois (« …/w1280null »).
        for (r in recents.filter { (it.poster == null || it.poster.endsWith("null")) && !it.live }.take(8)) {
            if (!tried.add(r.key)) continue
            val file = isFile(r)
            // Vidéo du PC relié : l'image que le PC tire lui-même du fichier, celle de sa carte (le PC a déjà donné son
            // image de fond TMDB, « art » de /v1/history, s'il en a une).
            if (com.rollandostudio.universaltvcast.pc.Pc.owns(r.url)) {
                runCatching { pcStill(ctx, r) }.getOrNull()?.let { Library.setRecentPoster(r.key, it); continue }
            }
            val meta = if (file) tmdb(r) else null
            val image = meta?.backdrop?.takeIf(::real)
                ?: (if (!file) r.pageUrl?.let { runCatching { pageImage(it, r.headers) }.onFailure { e -> android.util.Log.i("RecentArt", "page « ${r.title} » : $e") }.getOrNull() } else null)
                ?: runCatching { frame(ctx, r) }.onFailure { android.util.Log.i("RecentArt", "« ${r.title} » : ${it.message}") }.getOrNull()
                ?: meta?.poster?.takeIf(::real)
                ?: (if (!file) exactTmdb(r) else null)
                ?: continue
            Library.setRecentPoster(r.key, image)
        }
    }

    private fun real(u: String) = !u.endsWith("null")

    /** L'image tirée du fichier par le PC relié, gardée ici. */
    private suspend fun pcStill(ctx: Context, r: Recent): String? {
        val out = File(ctx.cacheDir, "recent-art/pc-${r.url.hashCode().toUInt()}.jpg")
        if (out.exists()) return out.absolutePath
        val b = com.rollandostudio.universaltvcast.pc.Pc.still(r.url) ?: return null
        out.parentFile?.mkdirs()
        out.writeBytes(b)
        return out.absolutePath
    }

    /** Un fichier : nom de fichier connu, ou vidéo du NAS ou du PC. */
    private fun isFile(r: Recent) = r.fileName != null || r.url.startsWith("content:") || r.url.startsWith("/") ||
        com.rollandostudio.universaltvcast.lan.LanStore.isLan(r.url)

    /** L'image que la page annonce (og:image, twitter:image), lue dans les premiers 256 Ko de la page. */
    private fun pageImage(page: String, headers: Map<String, String>): String? {
        if (!page.startsWith("http")) return null
        val html = String(com.rollandostudio.universaltvcast.net.Http.fetch(page, headers.filterKeys { it.equals("User-Agent", true) || it.equals("Cookie", true) },
            connectTimeout = 8000, range = "bytes=0-262143").bytes)
        val tag = Regex("""<meta[^>]+(?:property|name)=["'](?:og:image(?::secure_url)?|twitter:image)["'][^>]*>""", RegexOption.IGNORE_CASE).find(html)?.value
            ?: return null
        val u = Regex("""content=["']([^"']+)["']""", RegexOption.IGNORE_CASE).find(tag)?.groupValues?.get(1)
            ?.let { var v = it; while ("&amp;" in v) v = v.replace("&amp;", "&"); v } ?: return null
        return runCatching { java.net.URL(java.net.URL(page), u).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
    }

    /** Une page : TMDB seulement si le titre y est exactement (et l'année, si elle est écrite). */
    private suspend fun exactTmdb(r: Recent): String? {
        val info = Catalog.parse(r.seriesTitle)
        val name = info.title.ifBlank { return null }
        val m = runCatching { Tmdb.find(name, info.year, r.season != null || r.episodeNumber != null) }.getOrNull() ?: return null
        fun fold(s: String) = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
            .lowercase().replace(Regex("[^a-z0-9]+"), "")
        if (fold(m.title) != fold(name) || info.year != null && m.year != info.year) return null
        return (m.backdrop ?: m.poster)?.takeIf(::real)
    }

    /** Le titre reconnu dans le nom du fichier, comme pour la vidéothèque (premier résultat de TMDB). */
    private suspend fun tmdb(r: Recent): Tmdb.Meta? {
        val info = Catalog.parse(r.fileName ?: r.title)
        val name = info.title.ifBlank { return null }
        val series = r.season != null || info.season != null || r.episodeNumber != null
        return runCatching { Tmdb.find(name, info.year, series) }.getOrNull()
    }

    /** Une image de la vidéo (fichier, fichier du PC ou du NAS, adresse http directe ; pas les listes HLS/DASH, qu'Android ne sait pas lire ainsi). */
    private fun frame(ctx: Context, r: Recent): String? {
        val u = r.url
        if (!u.startsWith("http") && !u.startsWith("/") && !u.startsWith("file:") && !u.startsWith("content:")) return null
        if (r.mime?.contains("mpegurl", true) == true || r.mime?.contains("dash", true) == true ||
            u.substringBefore('?').let { it.endsWith(".m3u8") || it.endsWith(".mpd") }) return null
        val out = File(ctx.cacheDir, "recent-art/${r.key.hashCode().toUInt()}.jpg")
        if (out.exists()) return out.absolutePath
        val m = MediaMetadataRetriever()
        try {
            when {
                // Lu par morceaux ici (en-têtes du site compris) : le lecteur d'Android refuse souvent les adresses réseau.
                u.startsWith("http") -> m.setDataSource(HttpSource(u, r.headers))
                // Fichier du PC ou du NAS servi par l'appli elle-même.
                u.startsWith("content:") -> m.setDataSource(ctx, android.net.Uri.parse(u))
                else -> m.setDataSource(u.removePrefix("file://"))
            }
            val dur = m.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()?.div(1000.0) ?: r.dur
            // Là où l'on s'était arrêté, sinon un peu après le début (le générique d'ouverture est souvent noir).
            val at = when { r.pos > 10 -> r.pos; dur > 0 -> dur * 0.1; else -> 60.0 }
            val b = m.getFrameAtTime((at * 1_000_000).toLong(), MediaMetadataRetriever.OPTION_CLOSEST_SYNC) ?: return null
            val w = 480; val s = Bitmap.createScaledBitmap(b, w, (b.height * w / b.width.coerceAtLeast(1)).coerceAtLeast(1), true)
            out.parentFile?.mkdirs()
            out.outputStream().use { s.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            return out.absolutePath
        } finally { runCatching { m.release() } }
    }


    /** Une vidéo distante lue par plages (« Range »), par blocs de 256 Ko gardés en mémoire le temps de tirer l'image. */
    private class HttpSource(private val url: String, private val headers: Map<String, String>) : android.media.MediaDataSource() {
        private val blocks = LinkedHashMap<Long, ByteArray>()
        private var size = -1L
        private val block = 256 * 1024L

        private fun open(from: Long, to: Long): java.net.HttpURLConnection =
            (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                connectTimeout = 8000; readTimeout = 12000
                headers.forEach { (k, v) -> setRequestProperty(k, v) }
                setRequestProperty("Range", "bytes=$from-$to")
            }

        override fun getSize(): Long {
            if (size >= 0) return size
            val c = open(0, 0)
            try {
                size = c.getHeaderField("Content-Range")?.substringAfter('/')?.toLongOrNull() ?: c.contentLengthLong
            } finally { c.disconnect() }
            return size
        }

        private fun blockAt(i: Long): ByteArray = blocks.getOrPut(i) {
            if (blocks.size > 64) blocks.remove(blocks.keys.first())
            val c = open(i * block, i * block + block - 1)
            try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
        }

        override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
            val total = getSize()
            if (total in 0..position) return -1
            var done = 0
            while (done < size) {
                val p = position + done
                if (total in 0..p) break
                val b = blockAt(p / block)
                val inB = (p % block).toInt()
                if (inB >= b.size) break
                val n = minOf(size - done, b.size - inB)
                System.arraycopy(b, inB, buffer, offset + done, n)
                done += n
            }
            return if (done == 0) -1 else done
        }

        override fun close() { blocks.clear() }
    }
}
