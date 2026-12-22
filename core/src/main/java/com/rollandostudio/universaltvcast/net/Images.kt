package com.rollandostudio.universaltvcast.net

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * Chargement d'images (logos, affiches, fonds) : réduites à la taille utile, gardées en mémoire (24 Mo au plus) et
 * sur le téléphone (dossier cache, 30 Mo au plus) : un logo déjà vu s'affiche aussitôt, même après un redémarrage.
 */
object Images {
    /**
     * Rangées par adresse et taille, comme sur le disque : une affiche chargée en petit (vignette) n'est pas resservie
     * floue en grand (fond d'écran).
     */
    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount
        override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
            if (newValue == null) sidesOf(key.substringAfter('|')).remove(key.substringBefore('|').toIntOrNull())
        }
    }
    /** Tailles gardées en mémoire pour chaque adresse (pour [peek] sans taille). */
    private val sides = ConcurrentHashMap<String, MutableSet<Int>>()
    private fun sidesOf(url: String) = sides.getOrPut(url) { ConcurrentHashMap.newKeySet() }

    /** Clé d'une image en mémoire : sa taille et son adresse (comme le nom du fichier sur le disque). */
    internal fun key(url: String, maxSide: Int) = "$maxSide|$url"

    /** Une même image (adresse, taille) demandée par plusieurs écrans à la fois : un seul téléchargement. */
    private val inFlight = ConcurrentHashMap<String, Deferred<Bitmap?>>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val missing = HashSet<String>()
    /**
     * Pas plus de 3 téléchargements par serveur à la fois : un mur d'affiches en demande des dizaines d'un coup, et
     * certains (Wikimedia) refusent alors en « trop de demandes ».
     */
    private val gates = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.sync.Semaphore>()
    private fun gate(url: String) = gates.getOrPut(runCatching { java.net.URI(url).host }.getOrNull() ?: "") { kotlinx.coroutines.sync.Semaphore(3) }
    @Volatile private var dir: java.io.File? = null
    private const val DISK_MAX = 30L * 1024 * 1024

    @Volatile private var app: android.content.Context? = null

    fun init(ctx: android.content.Context) {
        app = ctx.applicationContext
        if (dir != null) return
        dir = java.io.File(ctx.cacheDir, "images").apply { mkdirs() }
        // Ménage au démarrage : on garde les plus récemment utilisées.
        Thread { trim() }.start()
    }

    private fun trim() {
        val files = dir?.listFiles()?.sortedByDescending { it.lastModified() } ?: return
        var total = 0L
        files.forEach { f -> total += f.length(); if (total > DISK_MAX) f.delete() }
    }

    private fun fileFor(url: String, maxSide: Int): java.io.File? = dir?.let { d ->
        val h = java.security.MessageDigest.getInstance("SHA-1").digest(key(url, maxSide).toByteArray())
        java.io.File(d, h.joinToString("") { "%02x".format(it) } + ".webp")
    }

    private fun remember(url: String, maxSide: Int, b: Bitmap) {
        sidesOf(url) += maxSide
        cache.put(key(url, maxSide), b)
    }

    /**
     * Image déjà en mémoire, pour l'afficher sans attendre : à cette taille, ou sans taille la plus grande gardée
     * ([load] donne ensuite celle demandée).
     */
    fun peek(url: String?, maxSide: Int? = null): Bitmap? {
        url ?: return null
        if (maxSide != null) return cache.get(key(url, maxSide))
        return sides[url]?.sortedDescending()?.firstNotNullOfOrNull { cache.get(key(url, it)) }
    }

    suspend fun load(url: String, maxSide: Int = 1280): Bitmap? {
        val k = key(url, maxSide)
        cache.get(k)?.let { return it }
        // Lancé à part (et à la demande, une fois rangé) : l'écran qui l'a demandé peut disparaître sans priver les autres.
        val job = inFlight.computeIfAbsent(k) {
            scope.async(start = CoroutineStart.LAZY) { fetch(url, maxSide) }.also { d -> d.invokeOnCompletion { inFlight.remove(k, d) } }
        }
        job.start()
        return job.await()
    }

    private suspend fun fetch(url: String, maxSide: Int): Bitmap? {
        cache.get(key(url, maxSide))?.let { return it }
        if (synchronized(missing) { url in missing }) return null
        val file = fileFor(url, maxSide)
        if (file != null && file.exists()) {
            BitmapFactory.decodeFile(file.path)?.let { b ->
                file.setLastModified(System.currentTimeMillis())
                remember(url, maxSide, b)
                return b
            }
        }
        // Erreur passagère (serveur occupé, réseau lent) : on réessaiera plus tard ; seule une vraie absence est retenue.
        var transient = false
        var bmp = runCatching {
            // Image rangée sur le NAS à côté du film (« poster.jpg ») : lue par le partage, comme la vidéo.
            val bytes = if (url.startsWith("content:")) gate(url).withPermit {
                app!!.contentResolver.openInputStream(android.net.Uri.parse(url))!!.use { it.readBytes() }
            } else {
                val f = gate(url).withPermit { direct(url) }
                // Image supprimée chez Imgur : il renvoie une image « n'existe plus » à la place ; on la traite comme absente.
                if (f.finalUrl.contains("imgur.com/removed")) return@runCatching null
                f.bytes
            }
            decode(bytes, maxSide)
        }.onFailure { e ->
            // 404 & co : absente pour de bon ; 429 (trop de demandes), 5xx, coupure réseau : passager.
            transient = e is java.io.IOException && !(e is HttpError && e.code in 400..499 && e.code != 429)
        }.getOrNull()
        // Refusée au téléphone (site qui bloque son navigateur, page « vérification » à la place de l'image) : celle que le
        // PC relié a chargée, la même que dans sa fenêtre.
        if (bmp == null && url.startsWith("http")) fallback?.let { f ->
            bmp = runCatching { f(url)?.let { decode(it, maxSide) } }.getOrNull()
            if (bmp != null) transient = false
        }
        val got = bmp
        if (got == null) { if (!transient) synchronized(missing) { missing += url } } else {
            remember(url, maxSide, got)
            if (file != null) runCatching {
                @Suppress("DEPRECATION")
                // Logos : sans perte (traits nets) ; affiches et fonds : compressées.
                val fmt = when {
                    android.os.Build.VERSION.SDK_INT < 30 -> Bitmap.CompressFormat.WEBP
                    maxSide <= 400 -> Bitmap.CompressFormat.WEBP_LOSSLESS
                    else -> Bitmap.CompressFormat.WEBP_LOSSY
                }
                val tmp = java.io.File(file.path + ".tmp")
                tmp.outputStream().use { got.compress(fmt, if (maxSide <= 400) 100 else 85, it) }
                tmp.renameTo(file)
            }
        }
        return got
    }

    /**
     * Image distante. Refusée (401, 403, 406, 451) avec le nom d'un navigateur : redemandée comme le PC la demande (nom de
     * VLC), que les protections anti-robots laissent souvent passer quand le navigateur annoncé n'en est pas un.
     */
    internal fun direct(url: String): Http.Fetched = try {
        Http.fetch(url, emptyMap(), connectTimeout = 8000)
    } catch (e: HttpError) {
        if (e.code !in setOf(401, 403, 406, 451)) throw e
        Http.fetch(url, mapOf("User-Agent" to PC_UA), connectTimeout = 8000)
    }

    /** Le nom sous lequel le PC charge les images (tivicast-desktop, internal/online). */
    internal const val PC_UA = "VLC/3.0.21 LibVLC/3.0.21"

    /**
     * Dernier recours pour une image http introuvable ici : ses octets chargés par un autre appareil (le PC relié, voir
     * Pc.pcImage). Rien : pas d'autre appareil.
     */
    @Volatile var fallback: (suspend (String) -> ByteArray?)? = null

    /** Réduite à la taille utile (un logo de 2000 px n'occupe pas 16 Mo pour une tuile de 96 dp) ; rien si illisible. */
    private fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= maxSide) sample *= 2
        val raw = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val big = maxOf(raw.width, raw.height)
        return if (big > maxSide) Bitmap.createScaledBitmap(raw, raw.width * maxSide / big, raw.height * maxSide / big, true) else raw
    }
}
