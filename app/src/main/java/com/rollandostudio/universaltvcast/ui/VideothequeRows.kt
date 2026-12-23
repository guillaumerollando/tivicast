package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Copyright
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Details
import com.rollandostudio.universaltvcast.data.Downloads
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.Lan
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Presence
import com.rollandostudio.universaltvcast.lan.Videotheque

/**
 * Le contenu de l'accueil, toutes sources mêlées (vidéothèque du réseau, films libres, services de chaînes), comme
 * Canal+ : les rangées viennent de [HomeFeed] ; ici, on les dessine. Une série d'un service s'ouvre par [onVodSeries].
 */
@Composable
internal fun FeedRows(vod: HomeFeed.VodData, web: List<OpenSources.Hit>, onVodSeries: (HomeFeed.Vod) -> Unit) {
    val all by Videotheque.items.collectAsState()
    // Seulement ce qu'on peut lire : les films d'un appareil absent attendent son retour.
    val here by Presence.here.collectAsState()
    val roots by Videotheque.roots.collectAsState()
    val scanning by Videotheque.scanning.collectAsState()
    val watched by LanStore.watched.collectAsState()
    val ctx = LocalContext.current
    // Autre profil (enfant : la vidéothèque de son âge) : rangées refaites.
    val profileNow by Profiles.current.collectAsState()
    // Les rangées ne dépendent que de ce qui est vu ou pas (le « déjà vu » sort des récents), pas de la position de
    // lecture enregistrée toutes les 15 s : elles ne sont refaites que quand un film passe à « vu ».
    val seen = remember(watched) { watched.filterValues { it.finished }.keys }
    val rows = remember(here, roots, seen, vod, web, profileNow) {
        val name = { code: String -> Labels.genre(ctx, code) }
        HomeFeed.rows(Videotheque.homeRows(here, roots, LanStore.watched.value), vod, name, web)
    }
    var full by remember { mutableStateOf<HomeFeed.Row?>(null) }
    // Un toucher ouvre la fiche (titre, résumé, grand bouton « Lire »), comme toutes les applis de films.
    var detail by remember { mutableStateOf<Detail?>(null) }
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val open = { i: HomeFeed.Item -> detail = detailOf(i, { h -> launchHit(h, ctx, scope) }, onVodSeries) }
    // « Tout voir » : Rechercher, filtré sur ce que montre la rangée (sa source, son genre, films ou séries) ; les
    // rangées sans filtre possible (récents, au hasard, vidéos non reconnues) s'ouvrent en grille.
    val seeAll = { row: HomeFeed.Row ->
        val f = when (row.kind) {
            HomeFeed.Kind.MOVIES -> SearchFilter(kind = "MOVIES")
            HomeFeed.Kind.SERIES -> SearchFilter(kind = "SERIES")
            HomeFeed.Kind.GENRE -> SearchFilter(genre = Labels.genre(ctx, row.genre.orEmpty()))
            HomeFeed.Kind.SERIES_GENRE -> SearchFilter(kind = "SERIES", genre = Labels.genre(ctx, row.genre.orEmpty()))
            HomeFeed.Kind.MINE -> SearchFilter(sources = row.sources)
            HomeFeed.Kind.CATEGORY -> row.sources?.let { SearchFilter(sources = it, genre = row.label) }
            else -> null
        }
        if (f != null) { Nav.searchFilter.value = f; Nav.tab.value = Tab.SEARCH } else full = row
    }
    detail?.let { d -> DetailSheet(d) { detail = null } }
    // Tout ce que les sources donnent aujourd'hui : de quoi retrouver les titres « À voir » (ceux d'ici, ceux de Contrechamp).
    val pool = remember(rows) { rows.flatMap { it.items }.distinctBy { it.key } }
    Column(verticalArrangement = Arrangement.spacedBy(Gaps.section)) {
        if (rows.isEmpty() && scanning && roots.any { it.on }) LoadingBlock(stringResource(R.string.home_lib_scanning))
        DownloadedRow(all, roots, open)
        WatchlistRow(pool, open)
        ContrechampWatchRow(pool, open)
        rows.forEach { row ->
            Column {
                SectionTitle(rowTitle(row))
                LazyRow(state = rememberRowState(row.items), contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                    items(row.items.take(ROW), key = { it.key }) { t -> Box(Modifier.width(CARD_WIDTH)) { FeedCard(t) { open(t) } } }
                    if (row.items.size > ROW) item(key = "all") {
                        SeeAllTile(stringResource(R.string.home_see_all), Modifier.width(CARD_WIDTH).aspectRatio(2f / 3f), Radius.tile) { seeAll(row) }
                    }
                }
            }
        }
    }
    full?.let { r -> FeedGrid(r, onVodSeries) { full = null } }
    HitChooser()
}

private const val ROW = 20

/**
 * Une ligne discrète : pourquoi les films de cet appareil ne sont pas là. Un toucher ouvre les sources. Tout en haut de
 * l'accueil (HomeScreen), pour laisser les rangées près du pouce.
 */
@Composable
internal fun AwayNote(names: List<String>) {
    // Profil enfant : la ligne reste, sans ouvrir les sources (des services).
    val kid by Profiles.isKid.collectAsState()
    Row(Modifier.fillMaxWidth().clickable(enabled = !kid) { Nav.sources.value = true }.padding(horizontal = Screen.edge, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Rounded.CloudOff, null, Modifier.size(18.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(stringResource(R.string.home_away, names.joinToString(", ")), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/**
 * « Téléchargés » : ce qui est gardé sur le téléphone (ou en train de l'être), en tête, pour le train. Un film, ou
 * une série par carte ; un toucher ouvre sa fiche (lecture de la copie, retrait), sinon lance la copie directement.
 */
@Composable
private fun DownloadedRow(all: List<Videotheque.Item>, roots: List<Videotheque.Root>, open: (HomeFeed.Item) -> Unit) {
    val dls by Downloads.list.collectAsState()
    if (dls.isEmpty()) return
    val profileNow by Profiles.current.collectAsState()
    val kid by Profiles.isKid.collectAsState()
    val tiles = remember(all, roots, profileNow) { Videotheque.browse(all, roots) }
    // Chaque film ou épisode vers sa vignette, une fois (plutôt que de tout parcourir pour chaque téléchargement).
    val tileOf = remember(tiles) {
        HashMap<String, Videotheque.Tile>().apply {
            tiles.forEach { t -> t.movie?.let { put(it.url, t) }; t.episodes?.forEach { e -> put(e.url, t) } }
        }
    }
    // Profil enfant : seulement les téléchargements de son âge.
    val groups = remember(dls, tileOf, kid) {
        dls.groupBy { it.series ?: it.source }.values.toList().filter { g -> !kid || g.first().source in tileOf }
    }
    if (groups.isEmpty()) return
    Column {
        SectionTitle(stringResource(R.string.home_downloads))
        LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
            items(groups, key = { "dl" + it.first().source }) { g ->
                val d = g.first()
                val tile = tileOf[d.source]
                val busy = g.firstOrNull { it.state == Downloads.State.RUNNING }
                val badge = busy?.let { "${(it.fraction * 100).toInt()} %" }
                    ?: g.count { it.done }.takeIf { d.series != null && it > 0 }?.let { "$it ↓" }
                Box(Modifier.width(CARD_WIDTH)) {
                    MediaCard(tile?.title ?: d.series ?: d.title, tile?.poster ?: d.poster, badge = badge,
                        icon = if (d.series != null) Icons.Rounded.VideoLibrary else Icons.Rounded.Movie) {
                        if (tile != null) open(HomeFeed.Lib(tile))
                        else g.firstOrNull { it.done }?.let { x ->
                            playNow(Media(url = x.url, title = x.title, fileName = java.io.File(x.file).name,
                                posterUrl = x.poster, backdropUrl = x.backdrop, season = x.season, episode = x.episode,
                                startSec = LanStore.resumeAt(x.source)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun rowTitle(r: HomeFeed.Row): String = when (r.kind) {
    HomeFeed.Kind.MINE -> stringResource(R.string.home_mine)
    HomeFeed.Kind.RECENT -> stringResource(R.string.home_lib_recent)
    HomeFeed.Kind.MOVIES -> stringResource(R.string.fav_icon_movie)
    HomeFeed.Kind.SERIES -> stringResource(R.string.fav_icon_series)
    HomeFeed.Kind.GENRE -> genreLabel(r.genre.orEmpty())
    HomeFeed.Kind.SERIES_GENRE -> stringResource(R.string.home_series_genre, genreLabel(r.genre.orEmpty()))
    HomeFeed.Kind.CATEGORY -> r.label.orEmpty()
    HomeFeed.Kind.RANDOM -> stringResource(R.string.lan_random)
    HomeFeed.Kind.OTHER -> stringResource(R.string.home_lib_other)
}

@Composable
internal fun FeedCard(i: HomeFeed.Item, badge: String? = null, onClick: () -> Unit) {
    val series = i.isSeries
    // Film libre dont l'« affiche » est une image tirée du film (Internet Archive) : le titre est écrit dessus,
    // sinon on ne sait pas ce que c'est. Pas de note : sans source affichée, elle n'apprend rien.
    val v = i as? HomeFeed.Vod
    val frame = v != null && i.poster != null && v.movie?.url?.contains("archive.org/download") == true &&
        i.poster?.contains("wikimedia") != true && i.poster?.contains("tmdb.org") != true
    MediaCard(i.title, i.poster, caption = frame || (i as? HomeFeed.Web)?.hit?.caption == true && i.poster != null, badge = badge,
        icon = if (series) Icons.Rounded.VideoLibrary else Icons.Rounded.Movie, source = sourceLabel(i), onClick = onClick)
}

/** D'où vient une tuile, pour son repère : rien pour mes vidéos et mes abonnements, « Libre », le nom du service. */
@Composable
internal fun sourceLabel(i: HomeFeed.Item): SourceMark? = when (i) {
    is HomeFeed.Lib -> null
    is HomeFeed.Vod -> if (i.account == Xtream.FREE) SourceMark(stringResource(R.string.badge_free), icon = Icons.Rounded.Copyright, mirror = true) else null
    is HomeFeed.Web -> sourceMark(i.hit)
}

/** Toute une rangée en grille (« Tout voir »), plein écran. */
@Composable
private fun FeedGrid(row: HomeFeed.Row, onVodSeries: (HomeFeed.Vod) -> Unit, onClose: () -> Unit) {
    var detail by remember { mutableStateOf<Detail?>(null) }
    // Une série d'un service ouvre ses épisodes à l'accueil : la grille se ferme d'abord.
    val ctx = LocalContext.current
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    val open = { i: HomeFeed.Item -> detail = detailOf(i, { h -> launchHit(h, ctx, scope) }) { v -> onClose(); onVodSeries(v) } }
    // « Lire » (ou les épisodes) mène ailleurs : la grille se ferme pour ne pas rester par-dessus.
    val tab by Nav.tab.collectAsState()
    val net by Nav.network.collectAsState()
    val start = remember { tab to net }
    LaunchedEffect(tab, net) { if ((tab to net) != start) onClose() }
    Dialog(onDismissRequest = onClose, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.statusBarsPadding()) {
                ScreenHeader(rowTitle(row), onBack = onClose)
                // Mêmes écarts que partout ([Tiles]) ; la fiche s'ouvre par-dessus la grille (le retour y ramène).
                LazyVerticalGrid(GridCells.Adaptive(Tiles.poster), contentPadding = PaddingValues(start = Tiles.edge, end = Tiles.edge, top = 4.dp,
                    bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                    horizontalArrangement = Arrangement.spacedBy(Tiles.gap), verticalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                    items(row.items, key = { it.key }) { t -> FeedCard(t) { open(t) } }
                }
            }
        }
        detail?.let { d -> DetailSheet(d) { detail = null } }
    }
}

/** La fiche d'une tuile de l'accueil (vidéothèque ou service). */
internal fun detailOf(i: HomeFeed.Item, onHit: (OpenSources.Hit) -> Unit = {}, onVodSeries: (HomeFeed.Vod) -> Unit): Detail = when (i) {
    is HomeFeed.Lib -> {
        val t = i.tile
        val m = t.movie
        val f = m ?: t.episodes!!.first()
        Detail(title = t.title, year = m?.year, image = f.backdrop ?: f.poster, logo = f.logo, genres = m?.genres.orEmpty(), rating = m?.rating,
            // L'annuaire se cherche avec le titre tiré du fichier (le titre affiché peut être traduit).
            series = m == null, watchUrl = Details.watchUrl(i),
            lookup = Details.lookup(i),
            onPlay = { openTile(t) },
            seriesInfo = if (m == null) libSeries(i) else null,
            onEpisodes = if (m == null) ({ openTile(t) }) else null,
            dlItem = m, dlTile = t.takeIf { m == null },
            tmdb = m?.tmdb ?: t.episodes?.firstNotNullOfOrNull { it.tmdb }, item = i)
    }
    is HomeFeed.Vod -> {
        val mv = i.movie
        // « Big Buck Bunny (2008) » : l'année va sur la ligne d'infos, pas dans le titre.
        val sr = i.series
        Detail(title = Catalog.displayTitle(i.title), year = HomeFeed.year(i), image = i.poster, plot = mv?.plot ?: sr?.plot,
            durationSec = mv?.durSec?.toDouble(),
            // Film d'un service ou film libre : « vu » et reprise comme pour ceux du NAS.
            watchUrl = Details.watchUrl(i),
            series = mv == null, lookup = Details.lookup(i),
            onPlay = { openVod(i, onVodSeries) },
            // Série d'un service : ses épisodes sont demandés à l'ouverture de la fiche, pour lancer le premier.
            loadSeries = sr?.let { { vodSeries(i) } },
            onEpisodes = if (sr != null) ({ onVodSeries(i) }) else null,
            tmdb = mv?.tmdb ?: sr?.tmdb, item = i)
    }
    // Titre d'Arte, de Plex, d'Internet Archive… : « Lire » l'ouvre chez sa source.
    is HomeFeed.Web -> {
        val h = i.hit
        Detail(title = Catalog.displayTitle(h.title), year = h.year, image = h.image, plot = h.plot, rating = h.rating,
            genres = h.genres, onPlay = { onHit(h) }, tmdb = h.tmdb, item = i)
    }
}

/** Une série de la vidéothèque : saisons, épisodes, durée moyenne, et l'épisode à lancer (celui où l'on en est). */
private fun libSeries(i: HomeFeed.Lib): SeriesInfo =
    SeriesInfo(Details.have(i)!!, Details.next(i, LanStore.watched.value), play = { Details.play(i)?.let { playNow(it.first) } })

/** Une série d'un service : ses saisons et épisodes (demandés au service), le premier épisode à lancer. */
private suspend fun vodSeries(v: HomeFeed.Vod): SeriesInfo? {
    val loaded = Details.loadVodSeries(v) ?: return null
    val have = Details.have(v, loaded) ?: return null
    return SeriesInfo(have, Details.next(v, emptyMap(), loaded), play = { Details.play(v, loaded = loaded)?.let { playNow(it.first) } })
}

/** Un film d'un service : lu tout de suite (repris là où l'on s'était arrêté) ; une série : sa fiche (saisons, épisodes). */
private fun openVod(v: HomeFeed.Vod, onSeries: (HomeFeed.Vod) -> Unit) {
    if (v.movie != null) Details.play(v)?.let { playNow(it.first) }
    else onSeries(v)
}

/** Un film : lu tout de suite (reprise où on en était) ; une série : son dossier s'ouvre (saisons, épisodes). */
private fun openTile(t: Videotheque.Tile) {
    if (t.movie != null) Details.play(HomeFeed.Lib(t))?.let { playNow(it.first) }
    else Videotheque.seriesFolder(t)?.let { Nav.networkFolder.value = it; Nav.network.value = true }
}
