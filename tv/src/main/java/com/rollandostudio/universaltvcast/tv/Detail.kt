package com.rollandostudio.universaltvcast.tv

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import kotlinx.coroutines.launch
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.foundation.border
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.data.Details
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Videotheque

/**
 * La fiche d'un film ou d'une série, sur la télé : la même que la petite fiche du téléphone, en grand. Le fond à
 * droite, le titre, l'année, la durée, la note, les genres, le résumé (dans la langue de la télé, d'après TMDB), et
 * le bouton « Lire » déjà sélectionné : OK lance tout de suite. Série : saisons et épisodes de la série entière, et
 * combien sont là (« 73 épisodes (3 disponibles) ») ; le bouton lance l'épisode où l'on en est ; « Épisodes » ouvre
 * le dossier. Film du réseau : « Vu / Marquer comme vu ».
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun DetailScreen(s: Screen.Detail) {
    val i = s.item
    val ctx = LocalContext.current
    val c = MaterialTheme.colorScheme
    val watched by LanStore.watched.collectAsState()
    val lib = i as? HomeFeed.Lib
    val vod = i as? HomeFeed.Vod
    val movie = lib?.tile?.movie
    val firstEp = lib?.tile?.episodes?.firstOrNull()
    val series = (lib != null && movie == null) || vod?.series != null
    // L'annuaire se cherche avec le titre tiré du fichier (le titre affiché peut être déjà traduit) : règle commune.
    val lookup: Pair<String, Int?>? = remember(i) { Details.lookup(i) }
    var looked by remember(i) { mutableStateOf(lookup == null) }
    val extra by produceState<Catalog.Overview?>(null, i) {
        value = lookup?.let { (t, y) -> runCatching { Catalog.overview(t, y, series) }.getOrNull() }
        looked = true
    }
    // Ce que la fiche ajoute (accroche, bande-annonce, âge conseillé, distribution), d'après l'annuaire.
    val more by produceState<com.rollandostudio.universaltvcast.lan.Tmdb.Extras?>(null, i) {
        val (t, y) = lookup ?: return@produceState
        value = runCatching { com.rollandostudio.universaltvcast.lan.Tmdb.find(t, y, series)?.let { com.rollandostudio.universaltvcast.lan.Tmdb.extras(it.id, series) } }.getOrNull()
    }
    // Série d'un service : ses épisodes, demandés au service (pour lancer le premier).
    val vodEps by produceState<Details.VodSeries?>(null, i) { value = vod?.let { Details.loadVodSeries(it) } }

    val title = extra?.title ?: if (vod != null) Catalog.displayTitle(i.title) else i.title
    // Image horizontale seulement (jamais une affiche verticale étirée), comme le bandeau de l'accueil.
    val image = (movie ?: firstEp)?.backdrop ?: vod?.movie?.backdrop ?: extra?.backdrop ?: lookup?.let { (t, y) -> bannerBackdrop(t, y, series) }
    // Série : ce qu'on a et la série entière d'après l'annuaire, sans faire croire qu'elle est courte (règle commune).
    val have = remember(i, vodEps) { Details.have(i, vodEps) }
    val facts = have?.let { Details.facts(it, extra) }
    // Deuxième ligne, sous celle du bandeau (inchangée) : ce que la fiche ajoute (épisodes, durée d'un épisode).
    val moreMeta = facts?.let { f ->
        listOfNotNull(
            pluralStringResource(R.plurals.lan_episodes, f.episodes, f.episodes) +
                (f.available?.let { " (" + pluralStringResource(R.plurals.detail_available, it, it) + ")" } ?: ""),
            f.avgMin?.let { stringResource(R.string.detail_avg, it) } ?: f.runtime?.let { "≈ $it" })
    }.orEmpty().joinToString("   ·   ")
    // Résumé de l'annuaire (dans la langue de la télé) ; celui de la source sinon, une fois l'annuaire répondu.
    val plot = extra?.description?.takeIf { it.isNotBlank() }
        ?: (vod?.movie?.plot ?: vod?.series?.plot)?.takeIf { it.isNotBlank() && looked }

    // Le bouton principal : ce qu'il dit et ce qu'il lance (règle commune avec le téléphone).
    val next = remember(i, watched, vodEps) { Details.next(i, watched, vodEps) }
    val action = Details.playAction(series, next, Details.watchUrl(i)?.let { watched[it] })
    // Ce qui a été vu et où l'on en est : film du NAS, et aussi film d'un service ou film libre (même suivi).
    val watchUrl = remember(i) { Details.watchUrl(i) }
    val w = watchUrl?.let { watched[it] }
    val playLabel = when (action.kind) {
        Details.Play.RESUME_EPISODE -> stringResource(R.string.detail_resume)
        Details.Play.NEXT_EPISODE -> stringResource(R.string.detail_next_ep, action.season, action.episode)
        Details.Play.PLAY_EPISODE -> stringResource(R.string.detail_play_ep, action.season, action.episode)
        Details.Play.RESUME -> stringResource(R.string.detail_resume)
        Details.Play.EPISODES, Details.Play.PLAY -> stringResource(R.string.detail_play)
    }
    // Série : ses épisodes, pour la rangée façon Netflix (titres, images et résumés de l'annuaire, saison par saison).
    val tvId by produceState<Int?>(null, i) {
        if (!series) return@produceState
        val (t, y) = lookup ?: return@produceState
        value = runCatching { com.rollandostudio.universaltvcast.lan.Tmdb.find(t, y, true)?.id }.getOrNull()
    }
    val libEps = remember(i) { lib?.tile?.takeIf { movie == null }?.let { Videotheque.episodes(it) }.orEmpty() }
    val tmdbEps = remember(i) { androidx.compose.runtime.mutableStateMapOf<Int, Map<Int, com.rollandostudio.universaltvcast.lan.Tmdb.Ep>>() }
    LaunchedEffect(tvId, vodEps) {
        val id = tvId ?: return@LaunchedEffect
        val seasons = (libEps.map { Catalog.parse(it.name).season ?: 1 } + vodEps?.info?.episodes.orEmpty().map { it.season }).distinct()
        seasons.forEach { s -> if (s !in tmdbEps) tmdbEps[s] = com.rollandostudio.universaltvcast.lan.Tmdb.season(id, s) }
    }
    val tmdbNow = tmdbEps.toMap()
    val cards: List<EpisodeCard> = remember(libEps, vodEps, watched, tmdbNow) { if (lib != null) libEps.mapIndexed { k, e ->
        val p = Catalog.parse(e.name); val sn = p.season ?: 1; val n = p.episode ?: (k + 1)
        val t = tmdbNow[sn]?.get(n); val wt = watched[e.url]
        EpisodeCard(sn, n, t?.name, t?.still, t?.overview, e.dur ?: t?.runtime?.let { it * 60.0 }, wt?.progress, wt?.finished == true) {
            // Cet épisode et les suivants ; tous retenus (« Épisode suivant » et la reprise les retrouvent).
            Details.play(i, from = e)?.let { play(it.first) }
        }
    } else vodEps?.let { vs -> vs.info.episodes.mapIndexedNotNull { k, ep ->
        val t = tmdbNow[ep.season]?.get(ep.number)
        val m = vs.medias.getOrNull(k) ?: return@mapIndexedNotNull null
        EpisodeCard(ep.season, ep.number, ep.title.takeIf { it.isNotBlank() && !it.contains(i.title, true) } ?: t?.name, ep.image ?: t?.still,
            ep.plot?.takeIf { it.isNotBlank() } ?: t?.overview, t?.runtime?.let { it * 60.0 }, null, false) { play(m) }
    } }.orEmpty() }
    val nextCard = next?.let { n -> cards.firstOrNull { it.season == n.season && it.number == n.episode } } ?: cards.firstOrNull()

    val canPlay = !(vod?.series != null && vodEps == null)
    // Un film (repris selon la règle commune), ou l'épisode où l'on en est et les suivants.
    val onPlay = { Details.play(i, loaded = vodEps)?.let { play(it.first) }; Unit }

    val first = remember { FocusRequester() }
    LaunchedEffect(canPlay) { kotlinx.coroutines.delay(150); runCatching { first.requestFocus() } }
    Box(Modifier.fillMaxSize()) {
        // Le fond du bandeau de l'accueil, tel quel : en ouvrant le film, l'image reste où elle était.
        Banner(image)
        // La page défile quand la sélection descend vers les épisodes (série) ; le fond reste en place.
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides ScrollWhenHidden) {
        val scroll = androidx.compose.foundation.rememberScrollState()
        val scope = androidx.compose.runtime.rememberCoroutineScope()
        Column(Modifier.fillMaxSize().verticalScroll(scroll)) {
        Column(Modifier.padding(start = TvDims.edge, top = TvDims.top).width(500.dp)) {
            TitleArt(title, (movie ?: firstEp)?.logo ?: extra?.logo)
            // La ligne d'infos du bandeau de l'accueil, telle quelle (rien ne bouge en ouvrant la fiche), puis une ligne
            // de plus : l'âge conseillé et, pour une série, ses épisodes et leur durée.
            HeroFacts(remember(i) { i.hero() }, extra)
            if (more?.age != null || moreMeta.isNotEmpty()) Row(Modifier.padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                more?.age?.let { AgeBadge(it) }
                if (moreMeta.isNotEmpty()) Text(moreMeta, style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
            }
            more?.tagline?.let { Text(it, style = MaterialTheme.typography.titleMedium.copy(fontStyle = androidx.compose.ui.text.font.FontStyle.Italic),
                color = c.onSurface.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 16.dp)) }
            if (plot != null) Text(plot, style = MaterialTheme.typography.bodyLarge, maxLines = if (more?.cast.isNullOrEmpty() && cards.isEmpty()) 5 else 3, overflow = TextOverflow.Ellipsis,
                color = c.onSurface.copy(alpha = 0.9f), modifier = Modifier.padding(top = 18.dp))
            // Revenir sur les boutons remonte la fiche tout en haut (titre et infos de nouveau visibles).
            Row(Modifier.padding(top = 30.dp).onFocusChanged { if (it.hasFocus && scroll.value > 0) scope.launch { scroll.animateScrollTo(0) } },
                horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                if (canPlay) Pill(Icons.Rounded.PlayArrow, playLabel, Modifier.focusRequester(first), on = true, big = true, onClick = onPlay)
                // Série du réseau sans épisodes reconnus : le dossier de ses saisons (sinon, la rangée des épisodes dessous).
                if (lib != null && movie == null && cards.isEmpty()) Videotheque.seriesFolder(lib.tile)?.let { f ->
                    Pill(Icons.Rounded.VideoLibrary, stringResource(R.string.detail_ep_list), if (canPlay) Modifier else Modifier.focusRequester(first)) {
                        TvNav.go(Screen.Folder(f))
                    }
                }
                // Bande-annonce : dans l'appli YouTube de la télé (ou le navigateur, sinon).
                more?.trailer?.takeIf { canOpenTrailer(ctx, it) }?.let { key -> Pill(Icons.Rounded.Movie, stringResource(R.string.tv_trailer)) { openTrailer(ctx, key) } }
                // Mettre de côté pour plus tard, quelle que soit la source (même liste que le téléphone relié).
                val toWatch by com.rollandostudio.universaltvcast.data.Watchlist.items.collectAsState()
                val listed = remember(toWatch, i, tvId) { com.rollandostudio.universaltvcast.data.Watchlist.find(toWatch, i, tvId) != null }
                Pill(if (listed) Icons.Rounded.Check else Icons.Rounded.Add, stringResource(R.string.watchlist_title), on = false) {
                    com.rollandostudio.universaltvcast.data.Watchlist.toggle(i, tvId)
                }
                if (watchUrl != null) {
                    val seen = w?.finished == true
                    Pill(if (seen) Icons.Rounded.CheckCircle else Icons.Rounded.RadioButtonUnchecked,
                        stringResource(if (seen) R.string.detail_seen else R.string.detail_mark_seen)) {
                        if (seen) LanStore.unmark(watchUrl) else LanStore.finished(watchUrl)
                    }
                }
            }
        }
            if (cards.isNotEmpty()) SeriesEpisodes(cards, nextCard, Modifier.padding(top = 34.dp))
            // Distribution : réalisation ou création d'abord, puis les premiers rôles (sans sélection : rien à ouvrir).
            more?.cast?.takeIf { it.isNotEmpty() }?.let { cast ->
                Row(Modifier.padding(start = TvDims.edge, top = 28.dp, bottom = 40.dp), horizontalArrangement = Arrangement.spacedBy(TvDims.gap)) { cast.take(7).forEach { CastFace(it) } }
            }
        }
        }
    }
}

/**
 * Défilement de la fiche : rien tant que l'élément sélectionné se voit (sur télé, Compose le place sinon d'office au
 * tiers de l'écran : la fiche s'ouvrait déjà défilée, titre caché) ; en descendant vers les épisodes, juste assez pour
 * voir aussi leur titre et le résumé dessous.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private object ScrollWhenHidden : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val below = 150 * android.content.res.Resources.getSystem().displayMetrics.density
        val above = 40 * android.content.res.Resources.getSystem().displayMetrics.density
        return when {
            offset < 0 -> offset - above
            offset + size + below > containerSize -> offset + size + below - containerSize
            else -> 0f
        }
    }
}

/** Âge conseillé (« 12+ », ou la mention du pays : « PG-13 ») ; rien pour « tous publics ». */
@Composable
private fun AgeBadge(age: String) {
    val label = age.trim().let { a -> if (a.all { it.isDigit() }) "$a+" else a }
    if (label.uppercase() in setOf("U", "TP", "G", "0+", "AL", "ALL", "TV-G", "TV-Y")) return
    Text(label, style = MaterialTheme.typography.titleSmall, color = Color.White, modifier = Modifier.padding(end = 14.dp)
        .border(1.5.dp, Color.White.copy(alpha = 0.7f), RoundedCornerShape(6.dp)).padding(horizontal = 8.dp, vertical = 3.dp))
}

/** Une personne de la distribution : sa photo en rond, son nom (et « Réalisation » ou « Création »). */
@Composable
private fun CastFace(p: com.rollandostudio.universaltvcast.lan.Tmdb.Person) {
    // Pas le nom du personnage (il peut révéler l'intrigue, surtout dans une série) : seulement réalisation ou création.
    val role = when (p.role) { "director" -> stringResource(R.string.tv_director); "creator" -> stringResource(R.string.tv_creator); else -> null }
    Column(Modifier.width(104.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(64.dp).clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.surfaceContainerHigh),
            contentAlignment = Alignment.Center) {
            Text(p.name.split(' ').mapNotNull { it.firstOrNull()?.uppercase() }.take(2).joinToString(""), style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            NetImage(p.photo, Modifier.fillMaxSize(), maxSide = 200)
        }
        Text(p.name, style = MaterialTheme.typography.labelLarge, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(top = 6.dp))
        role?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

/** La bande-annonce [key] (YouTube) : l'appli YouTube de la télé, sinon le navigateur ; null si la télé n'a ni l'un ni l'autre. */
private fun trailerIntent(ctx: android.content.Context, key: String): android.content.Intent? =
    listOf("vnd.youtube:$key", "https://www.youtube.com/watch?v=$key")
        .map { android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(it)) }
        // Android TV sans navigateur a un faux (« frameworkpackagestubs ») qui dit seulement « pas d'appli » : écarté.
        .firstOrNull { i -> ctx.packageManager.queryIntentActivities(i, 0).any { it.activityInfo.packageName != "com.android.tv.frameworkpackagestubs" } }

private fun canOpenTrailer(ctx: android.content.Context, key: String) = trailerIntent(ctx, key) != null
private fun openTrailer(ctx: android.content.Context, key: String) { trailerIntent(ctx, key)?.let { runCatching { ctx.startActivity(it) } } }
