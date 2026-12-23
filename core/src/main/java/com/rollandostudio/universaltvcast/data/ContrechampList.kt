package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * « À voir dans Contrechamp » : la liste « À voir » du compte Contrechamp (autre appli du studio), que Contrechamp garde
 * en copie sur le téléphone et donne par son fournisseur `com.rollandostudio.contrechamp.watchlist`. Sens unique :
 * Tivicast la lit, n'y écrit jamais (décision de Guillaume). L'écran ne montre que les titres lisibles ici.
 *
 * Contrat (« Gestion de projet/lien-contrechamp-universal-tv-cast.md », section 4) : `/info` (`api`, `count`,
 * `updated_at`) et `/titles` (`type` movie|show, `tmdb_id`, `added_at` ms), les derniers ajoutés d'abord. Contrechamp
 * ne répond qu'à Tivicast (nom du paquet et empreinte de son certificat) ; dans l'autre sens, on vérifie ici que le
 * fournisseur est bien Contrechamp, signé d'une clé connue ([Callers]) : une autre appli qui prendrait ce nom
 * d'autorité (Contrechamp absent) n'est pas lue.
 */
object ContrechampList {
    private const val TAG = "TvCastContrechamp"
    const val AUTHORITY = "com.rollandostudio.contrechamp.watchlist"
    /** Version du contrat que Tivicast sait lire. */
    const val API = 1

    data class Title(val type: Available.Type, val tmdb: Int, val added: Long)

    /** Le fournisseur appartient à Contrechamp, signé d'une clé acceptée ; sinon on ne lit rien. */
    fun trusted(ctx: Context): Boolean = runCatching {
        val info = ctx.packageManager.resolveContentProvider(AUTHORITY, 0) ?: return false
        if (info.packageName != Callers.CONTRECHAMP) return false
        val certs = Callers.certificates(ctx, info.packageName) ?: return false
        Callers.trusted(certs, Callers.ALLOWED_SHA256)
    }.getOrDefault(false)

    /**
     * La liste, les derniers ajoutés d'abord ; vide : Contrechamp absent, trop ancien, pas connecté, liste vide, ou
     * fournisseur pas digne de confiance. Jamais de réseau (Contrechamp répond depuis sa copie).
     */
    suspend fun titles(ctx: Context): List<Title> = withContext(Dispatchers.IO) {
        if (!trusted(ctx)) return@withContext emptyList()
        runCatching {
            val r = ctx.contentResolver
            val api = r.query(Uri.parse("content://$AUTHORITY/info"), null, null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getInt(c.getColumnIndexOrThrow("api")) else 0
            } ?: 0
            if (api < API) return@runCatching emptyList()
            r.query(Uri.parse("content://$AUTHORITY/titles"), null, null, null, null)?.use { c ->
                val t = c.getColumnIndexOrThrow("type"); val id = c.getColumnIndexOrThrow("tmdb_id"); val at = c.getColumnIndex("added_at")
                buildList {
                    while (c.moveToNext()) {
                        val type = Available.Type.of(c.getString(t)) ?: continue
                        val tmdb = c.getInt(id).takeIf { it > 0 } ?: continue
                        add(Title(type, tmdb, if (at >= 0) c.getLong(at) else 0L))
                    }
                }
            }.orEmpty()
        }.onFailure { Log.i(TAG, "liste de Contrechamp illisible : ${it.message}") }.getOrDefault(emptyList())
    }

    /**
     * Ce qu'on montre : les titres de Contrechamp que les sources d'ici donnent ([pool]), dans l'ordre de Contrechamp,
     * sans doublon. [tmdbOf] : l'identifiant d'une tuile (remplacé dans les essais).
     */
    fun playable(titles: List<Title>, pool: List<HomeFeed.Item>,
                 tmdbOf: (HomeFeed.Item) -> Pair<Available.Type, Int>? = Watchlist::tmdbOf): List<HomeFeed.Item> {
        val entries = titles.distinctBy { it.type to it.tmdb }.map {
            Watchlist.Entry(Watchlist.idOf(it.type, it.tmdb, null), "", type = it.type, tmdb = it.tmdb)
        }
        return Watchlist.resolve(entries, pool, tmdbOf).mapNotNull { it.second }.distinctBy { it.key }
    }
}
