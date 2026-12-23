package com.rollandostudio.universaltvcast.data

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import com.rollandostudio.universaltvcast.Engine
import com.rollandostudio.universaltvcast.core.BuildConfig

/**
 * Ce que Contrechamp (autre appli du studio) peut lire : la liste des films et séries disponibles ([Available]),
 * par identifiant TMDB, rien d'autre (ni titre, ni source, ni adresse). Lecture seule, toujours depuis la mémoire ou
 * le fichier, jamais de réseau. Contrat écrit dans « Gestion de projet/lien-contrechamp-tivicast.md »
 * (version [API]) :
 * - `/info` : `api`, `count`, `updated_at` ;
 * - `/titles` (`?type=movie|show`) : `type`, `tmdb_id`, une ligne par titre ;
 * - `/titles/{type}/{tmdbId}` : la même ligne si on l'a, aucune sinon.
 * Seul Contrechamp a le droit de demander ([Callers]) ; sinon `SecurityException`.
 */
class TitlesProvider : ContentProvider() {
    companion object {
        const val AUTHORITY = "com.rollandostudio.universaltvcast.titles"
        const val API = 1
        private const val INFO = 1
        private const val TITLES = 2
        private const val ONE = 3
        private val COLUMNS = arrayOf("type", "tmdb_id")
        /** Essais sur émulateur (`adb shell content query`) : le shell est accepté, en version de débogage seulement. */
        private const val SHELL = "com.android.shell"
    }

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply {
        addURI(AUTHORITY, "info", INFO)
        addURI(AUTHORITY, "titles", TITLES)
        addURI(AUTHORITY, "titles/*/#", ONE)
    }

    override fun onCreate(): Boolean {
        // Créé par Android avant tout écran (l'appli peut n'avoir jamais été ouverte) : le moteur, sans attendre.
        Engine.init(context!!)
        return true
    }

    /** Le paquet qui appelle (vérifié par Android) doit être Contrechamp, signé d'une clé connue. */
    private fun check() {
        val ctx = context ?: throw SecurityException("pas prêt")
        val pkg = callingPackage ?: throw SecurityException("appelant inconnu")
        // Le nom annoncé appartient bien à l'appelant (même identifiant système).
        val uidOk = ctx.packageManager.getPackagesForUid(Binder.getCallingUid())?.contains(pkg) == true
        if (BuildConfig.DEBUG && pkg == SHELL && uidOk) return
        if (pkg != Callers.CONTRECHAMP || !uidOk) throw SecurityException("$pkg n'a pas accès à cette liste")
        val certs = Callers.certificates(ctx, pkg) ?: throw SecurityException("signature illisible")
        if (!Callers.trusted(certs, Callers.ALLOWED_SHA256)) throw SecurityException("$pkg : signature inconnue")
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        val code = matcher.match(uri)
        if (code == UriMatcher.NO_MATCH) return null
        check()
        val snap = Available.snapshot()
        return when (code) {
            INFO -> MatrixCursor(arrayOf("api", "count", "updated_at"), 1).apply { addRow(arrayOf<Any>(API, snap.count, snap.updatedAt)) }
            TITLES -> {
                val only = uri.getQueryParameter("type")?.let { Available.Type.of(it) ?: return MatrixCursor(COLUMNS, 0) }
                val types = only?.let { listOf(it) } ?: Available.Type.entries
                MatrixCursor(COLUMNS, types.sumOf { snap.ids(it).size }).apply {
                    for (t in types) for (id in snap.ids(t)) addRow(arrayOf<Any>(t.word, id))
                }
            }
            else -> {
                val seg = uri.pathSegments
                val t = Available.Type.of(seg.getOrNull(1))
                val id = seg.getOrNull(2)?.toIntOrNull()
                MatrixCursor(COLUMNS, 1).apply { if (t != null && id != null && snap.has(t, id)) addRow(arrayOf<Any>(t.word, id)) }
            }
        }
    }

    override fun getType(uri: Uri): String? = when (matcher.match(uri)) {
        INFO, ONE -> "vnd.android.cursor.item/vnd.$AUTHORITY"
        TITLES -> "vnd.android.cursor.dir/vnd.$AUTHORITY"
        else -> null
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("lecture seule")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("lecture seule")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("lecture seule")
}
