package com.rollandostudio.universaltvcast.data

import android.net.Uri
import com.rollandostudio.universaltvcast.browser.Episodes

// Ce que montre l'accueil (« Reprendre », « Mes favoris »), calculé une fois pour le téléphone et la télé :
// les écrans ne font que le dessiner.

/**
 * Une carte « Reprendre » : une série (ou un film) avec l'épisode où l'on en est. Réunit l'historique (une entrée
 * par série) et les séries en favori, qui y restent même sans avoir été regardées récemment.
 */
data class ResumeItem(
    val key: String, val title: String, val image: String?, val host: String,
    val season: Int?, val episode: Int?, val time: Long,
    val recent: Recent?, val bookmark: Bookmark?, val openUrl: String?,
    val progress: Float? = null,
)

fun resumeItems(recents: List<Recent>, bookmarks: List<Bookmark>): List<ResumeItem> {
    val series = bookmarks.filter { it.isSeries }
    // Une seule carte par série : l'épisode regardé en dernier (l'historique est rangé du plus récent au plus ancien).
    val latest = recents.filter { !it.live }.fold(emptyList<Recent>()) { acc, r ->
        if (acc.any { it.key == r.key || it.sameSeriesAs(r) }) acc else acc + r
    }
    val fromRecents = latest.mapNotNull { r ->
        val b = series.firstOrNull { it.sameSeries(r) }
        // Une page de site sans numéro d'épisode (accueil, bande-annonce…) : son titre ne dirait rien.
        // Page de site sans épisode : on la garde (film, vidéo à identifiant), sauf l'accueil d'un site et les
        // vidéos courtes (bande-annonce, aperçu), dont le titre ne dirait rien.
        if (r.isWeb && r.episodeNumber == null && b == null && (r.isHomePage || r.dur in 1.0..600.0)) return@mapNotNull null
        var ep = r.episodeNumber
        var open = r.pageUrl?.takeIf { r.isWeb }
        if (r.finished) {
            // Épisode fini : on propose le suivant ; un film (ou un épisode sans suite connue) fini disparaît.
            val cur = if (r.isWeb) r.pageUrl?.let { Episodes.find(it) } else null
            // Le lien repéré sur la page (fiable) avant celui déduit de l'adresse ; dernière partie (« 4/4 ») : pas de suite.
            if (r.nextUrl != null) { ep = cur?.number?.plus(1); open = r.nextUrl }
            else if (cur != null && cur.next.isNotEmpty()) { ep = cur.number + 1; open = cur.next }
            // Suite introuvable : un épisode reste là (« Série terminée » à l'appui long le retire) ; un film disparaît.
            else if (b == null && ep == null) return@mapNotNull null
        }
        // Le favori a pu avancer plus loin (épisode ouvert sans être casté) : on reprend au plus loin.
        val bookmarkAhead = b != null && (b.episode ?: b.titleEpisode ?: 0) > (ep ?: 0)
        ResumeItem(
            key = r.key, title = b?.seriesTitle ?: r.seriesTitle, image = r.poster ?: b?.image,
            host = Library.hostOf(r.pageUrl ?: r.url).takeIf { it != "127.0.0.1" && it != "localhost" }.orEmpty(),
            season = r.season, episode = if (bookmarkAhead) b!!.episode ?: b.titleEpisode else ep, time = maxOf(r.time, b?.time ?: 0),
            recent = r, bookmark = b, openUrl = if (bookmarkAhead) b!!.url else open,
            progress = if (bookmarkAhead) null else r.progress,
        )
    }
    val onlyBookmarked = series.filter { b -> recents.none { b.sameSeries(it) } }.map { b ->
        ResumeItem(b.key, b.seriesTitle, b.image, b.host, null, b.episode ?: b.titleEpisode, b.time, null, b, b.url)
    }
    return (fromRecents + onlyBookmarked).sortedByDescending { it.time }
}

/** Un site de « Mes sites » : en favori (site ou page sans épisode), ou simplement déjà utilisé pour caster. */
data class SiteItem(val id: String, val host: String, val title: String, val url: String, val bookmark: Bookmark?, val time: Long)

fun siteItems(bookmarks: List<Bookmark>): List<SiteItem> {
    // Seulement les sites mis en favori par l'utilisateur : un site d'où vient une vidéo n'y entre pas tout seul.
    return bookmarks.filter { !it.isSeries }.map {
        // Nom choisi, sinon le titre court de la page : « Otakubinge - Accueil » → « Otakubinge ».
        SiteItem(it.key, it.host, it.name ?: it.title.split(Regex("\\s+[-|·•–—:]\\s+")).first().trim().ifBlank { it.host }, it.url, it, it.time)
    }.sortedByDescending { it.time }
}

/**
 * « Mes favoris » dans leur ordre : dossiers du réseau (« f: »), chaînes (« c: »), sites (« s: ») et ambiances
 * (« a: », pack soutien), le dernier ajouté à gauche ; [order] est l'ordre enregistré (Library.favOrder).
 */
fun orderedFavorites(
    folders: List<com.rollandostudio.universaltvcast.lan.LanStore.Folder>,
    channels: List<Library.FavChannel>,
    sites: List<SiteItem>,
    presets: List<com.rollandostudio.universaltvcast.cast.Ambiance.Preset>,
    order: List<String>,
): List<Pair<String, Any>> {
    val raw = folders.map { "f:" + it.key to (it as Any) } + channels.map { "c:" + it.url to (it as Any) } +
        sites.map { "s:" + it.id to (it as Any) } + presets.map { "a:" + it.id to (it as Any) }
    return if (order.isEmpty()) raw // premier affichage : l'ordre d'avant, enregistré juste après
    else raw.filter { it.first !in order }.reversed() + raw.filter { it.first in order }.sortedBy { order.indexOf(it.first) }
}
