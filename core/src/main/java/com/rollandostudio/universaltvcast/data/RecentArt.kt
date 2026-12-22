package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.Tmdb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.Normalizer

/**
 * Une image pour les cartes « Reprendre » qui n'en ont pas (vidéo d'un site sans image, fichier non reconnu,
 * vidéo venue du PC) : celle de TMDB quand le titre y est exactement, sinon une image tirée de la vidéo elle-même,
 * là où l'on s'était arrêté. Chaque vidéo n'est essayée qu'une fois par lancement de l'appli.
 */
object RecentArt {
    private val tried = HashSet<String>()

    suspend fun fill(ctx: Context, recents: List<Recent>) = withContext(Dispatchers.IO) {
        // Sans image, ou avec l'image vide que TMDB donnait parfois (« …/w1280null »).
        for (r in recents.filter { (it.poster == null || it.poster.endsWith("null")) && !it.live }.take(8)) {
            if (!tried.add(r.key)) continue
            val image = fromTmdb(r) ?: runCatching { frame(ctx, r) }.onFailure { android.util.Log.i("RecentArt", "« ${r.title} » : ${it.message}") }.getOrNull()
            if (image == null) continue
            Library.setRecentPoster(r.key, image)
        }
    }

    /** TMDB, seulement si le titre trouvé est exactement celui de la vidéo (une vidéo de site au titre banal ne prend pas l'affiche d'un film). */
    private suspend fun fromTmdb(r: Recent): String? {
        val info = Catalog.parse(r.seriesTitle)
        val name = info.title.ifBlank { return null }
        val series = r.season != null || r.episodeNumber != null
        val m = runCatching { Tmdb.find(name, info.year, series) }.getOrNull() ?: return null
        // Même titre, et même année quand elle est écrite (« Vacances au ski 2024 » n'est pas le film de 1980).
        if (fold(m.title) != fold(name) || info.year != null && m.year != info.year) return null
        return (m.backdrop ?: m.poster)?.takeIf { !it.endsWith("null") }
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

    private fun fold(s: String) = Normalizer.normalize(s, Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        .lowercase().replace(Regex("[^a-z0-9]+"), "")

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
