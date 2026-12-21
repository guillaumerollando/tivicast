package com.rollandostudio.universaltvcast.pc

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Handler
import android.os.HandlerThread
import android.os.ParcelFileDescriptor
import android.os.ProxyFileDescriptorCallback
import android.os.storage.StorageManager
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.OsConstants
import android.util.Log
import com.rollandostudio.universaltvcast.Engine
import com.rollandostudio.universaltvcast.lan.Lan
import com.rollandostudio.universaltvcast.net.Http
import kotlinx.coroutines.runBlocking
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream

/**
 * Les vidéos d'un PC relié, lues comme des fichiers du téléphone : « content://<appli>.pc/<PC>/<vidéo>/<nom> ». Même
 * rôle que [com.rollandostudio.universaltvcast.lan.SmbProvider] : le lecteur, le relais, les miniatures et les
 * sous-titres n'ont rien à savoir du PC. Rien n'est copié. Privé à l'appli (non exporté).
 */
class PcProvider : ContentProvider() {
    override fun onCreate(): Boolean { Engine.init(context!!); return true }

    override fun getType(uri: Uri): String = Lan.mimeOf(uri.lastPathSegment.orEmpty())

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor {
        val cols = projection ?: arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val seg = uri.pathSegments
        val item = Pc.known(seg[0])?.items?.get(seg.getOrNull(1))
        return MatrixCursor(cols).apply {
            addRow(cols.map { if (it == OpenableColumns.DISPLAY_NAME) uri.lastPathSegment else if (it == OpenableColumns.SIZE && seg.size == 3) item?.size else null })
        }
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        if (mode != "r") throw FileNotFoundException("lecture seule")
        val seg = uri.pathSegments
        val sub = if (seg.getOrNull(2) == "sub") seg[3].toInt() else null
        fun source(fresh: Boolean): Pair<String, Long> = runBlocking {
            val l = Pc.link(uri.toString(), fresh)
            if (sub == null) l.url to l.size else (l.subs.getOrNull(sub) ?: throw FileNotFoundException("sous-titres disparus")).let { it to length(it) }
        }
        val (_, size) = try { source(false) } catch (e: Exception) {
            Log.i(TAG, "vidéo du PC illisible : ${e.message}")
            throw FileNotFoundException(e.message)
        }
        val reader = RangeReader { fresh -> source(fresh).first }
        val thread = HandlerThread("tvcast-pc").apply { start() }
        return context!!.getSystemService(StorageManager::class.java).openProxyFileDescriptor(ParcelFileDescriptor.MODE_READ_ONLY,
            object : ProxyFileDescriptorCallback() {
                override fun onGetSize(): Long = size
                override fun onRead(offset: Long, n: Int, data: ByteArray): Int {
                    if (offset >= size) return 0
                    return try { reader.read(offset, data, minOf(n.toLong(), size - offset).toInt()) } catch (e: Exception) {
                        Log.i(TAG, "lecture interrompue : ${e.message}")
                        throw ErrnoException("read", OsConstants.EIO)
                    }
                }
                override fun onRelease() { reader.close(); thread.quitSafely() }
            }, Handler(thread.looper))
    }

    private fun length(url: String): Long {
        val c = Http.open(url, emptyMap(), connectTimeout = 5000, readTimeout = 15_000)
        try { if (c.responseCode != 200) throw FileNotFoundException("réponse ${c.responseCode}"); return c.contentLengthLong } finally { c.disconnect() }
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    private companion object { const val TAG = "TvCastPc" }
}

/**
 * Lit un fichier HTTP à n'importe quel endroit en gardant la même liaison tant qu'on avance : une lecture suivie ne fait
 * qu'une demande. Un petit saut en avant se fait en lisant ; un grand, ou un retour, par une nouvelle demande.
 * [url] : l'adresse (vrai : une neuve, l'ancienne ne marche plus).
 */
internal class RangeReader(private val url: (Boolean) -> String) {
    private var input: InputStream? = null
    private var conn: java.net.HttpURLConnection? = null
    private var pos = 0L

    fun read(at: Long, out: ByteArray, n: Int): Int {
        for (attempt in 0..1) {
            try {
                if (input == null || at < pos || at - pos > SKIP) open(at, fresh = attempt > 0)
                val ins = input!!
                while (pos < at) { val k = ins.skip(at - pos); if (k > 0) pos += k else if (ins.read() >= 0) pos++ else throw IOException("fin inattendue") }
                var done = 0
                while (done < n) { val k = ins.read(out, done, n - done); if (k < 0) break; done += k; pos += k }
                if (done < n) throw IOException("fin inattendue")
                return done
            } catch (e: IOException) {
                close()
                if (attempt == 1) throw e
            }
        }
        return 0
    }

    private fun open(at: Long, fresh: Boolean) {
        close()
        val c = Http.open(url(fresh), emptyMap(), "bytes=$at-", connectTimeout = 5000, readTimeout = 30_000)
        if (c.responseCode != 206) { c.disconnect(); throw IOException("réponse ${c.responseCode}") }
        conn = c; input = c.inputStream; pos = at
    }

    fun close() { runCatching { conn?.disconnect() }; conn = null; input = null }

    private companion object { const val SKIP = 256 * 1024L }
}
