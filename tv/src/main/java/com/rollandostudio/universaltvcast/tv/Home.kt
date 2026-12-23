package com.rollandostudio.universaltvcast.tv

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.ui.focus.focusRequester
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import com.rollandostudio.universaltvcast.net.Images
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.Row
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.material.icons.rounded.Star
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.Media
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Details
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.ResumeItem
import com.rollandostudio.universaltvcast.data.Supporter
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.data.OpenSources
import kotlinx.coroutines.launch
import com.rollandostudio.universaltvcast.data.orderedFavorites
import com.rollandostudio.universaltvcast.data.resumeItems
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Presence
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.Videotheque
import com.rollandostudio.universaltvcast.ui.Labels
import com.rollandostudio.universaltvcast.ui.genreLabel
import com.rollandostudio.universaltvcast.ui.runtimeLabel

/**
 * Le bandeau du haut de l'écran : l'élément sélectionné, comme l'en-tête de sa fiche sur le téléphone, en plus court
 * (pas de résumé) : titre, note, année, durée ou saisons, genres. [backdrop] : son image horizontale (jamais une
 * affiche étirée ; null : le titre seul). [lookup] : titre, année, série, pour compléter avec l'annuaire (TMDB).
 */
data class Hero(
    val title: String,
    val sub: String? = null,
    val backdrop: String? = null,
    val rating: Double? = null,
    val year: Int? = null,
    val durSec: Double? = null,
    val genres: List<String> = emptyList(),
    val seasons: Int? = null,
    val lookup: Triple<String, Int?, Boolean>? = null,
    /** Le titre dessiné (logo officiel, image transparente), affiché à la place du texte quand il y en a un. */
    val logo: String? = null,
)

private const val ROW_MAX = 12

/**
 * L'accueil de la télé : le même que celui du téléphone (Reprendre, Mes favoris, Chaînes, puis les films et séries
 * de toutes les sources), dessiné pour la télécommande. Le haut de l'écran montre l'élément sélectionné.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun HomeScreen() {
    val recents by Library.recents.collectAsState()
    val bookmarks by Library.bookmarks.collectAsState()
    val folders by LanStore.folders.collectAsState()
    val favChannels by Library.favChannels.collectAsState()
    val order by Library.favOrder.collectAsState()
    val presetsAll by Ambiance.presets.collectAsState()
    val packOn by Supporter.unlocked.collectAsState()
    val away by Presence.away.collectAsState()
    val missing by Presence.missing.collectAsState()
    // Profil enfant : son « Reprendre » (sans pages de sites, comme sur le téléphone) et la vidéothèque de son âge ; ni
    // favoris, ni chaînes, ni services.
    val kid = kidProfile()
    val resume = remember(recents, bookmarks, away, kid) {
        resumeItems(recents, bookmarks).filter { r -> r.recent?.let { !Presence.hides(it.url, away) } == true }
            .filter { r -> !kid || r.recent?.isWeb != true }.distinctBy { it.key }
    }
    // Cartes « Reprendre » sans image : la même règle que le PC et le téléphone (fond TMDB, image du fichier, affiche).
    val artCtx = LocalContext.current
    LaunchedEffect(recents) { com.rollandostudio.universaltvcast.data.RecentArt.fill(artCtx, recents.filter { r -> resume.any { it.recent === r } }) }
    val channels = remember(recents, kid) { if (kid) emptyList() else recents.filter { it.live }.distinctBy { it.url } }
    // Pas de navigateur sur la télé : les sites en favori restent sur le téléphone.
    val favs = remember(folders, favChannels, order, presetsAll, packOn, kid) {
        if (kid) return@remember emptyList()
        orderedFavorites(folders, favChannels, emptyList(), if (packOn) presetsAll else emptyList(), order).distinctBy { it.first }
    }
    val feed = feedRows(kid)
    // « À voir » : les titres mis de côté (ici ou sur le téléphone relié), retrouvés dans les sources de la télé.
    val toWatch by com.rollandostudio.universaltvcast.data.Watchlist.items.collectAsState()
    val pool = remember(feed) { feed.flatMap { it.items }.distinctBy { it.key } }
    val watchRow by produceState(emptyList<Pair<com.rollandostudio.universaltvcast.data.Watchlist.Entry, HomeFeed.Item?>>(), toWatch, pool) {
        value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { com.rollandostudio.universaltvcast.data.Watchlist.resolve(toWatch, pool) }
    }
    var gone by remember { mutableStateOf<com.rollandostudio.universaltvcast.data.Watchlist.Entry?>(null) }
    val activity = LocalContext.current as? android.app.Activity
    LaunchedEffect(feed) { prefetchHeroes(feed) }

    var hero by remember { mutableStateOf(TvNav.homeHero) }
    LaunchedEffect(hero) { TvNav.homeHero = hero }
    // En revenant (lecteur, fiche), la sélection retourne sur la vignette qu'on avait quittée.
    val spot = remember { TvNav.homeSpot }
    val list = rememberLazyListState(initialFirstVisibleItemIndex = spot?.first ?: 0)
    // À l'arrivée sur l'accueil (ou quand le contenu apparaît), la sélection va sur la première vignette.
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    val hasContent = resume.isNotEmpty() || favs.isNotEmpty() || channels.isNotEmpty() || feed.isNotEmpty()
    val back = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(hasContent) {
        if (!hasContent) return@LaunchedEffect
        kotlinx.coroutines.delay(150)
        if (spot == null || runCatching { back.requestFocus() }.isFailure) runCatching { first.requestFocus() }
    }
    // L'élément sélectionné vient de disparaître (son PC s'est éteint) : le haut de l'écran ne reste pas sur lui, la
    // sélection repart de la première vignette.
    val titles = remember(resume, feed) {
        resume.mapTo(HashSet()) { com.rollandostudio.universaltvcast.lan.Catalog.displayTitle(it.title) }.apply { feed.forEach { r -> r.items.forEach { add(it.hero().title) } } }
    }
    val before = remember { mutableStateOf(titles) }
    LaunchedEffect(titles) {
        val gone = hero?.title?.let { it in before.value && it !in titles } == true
        before.value = titles
        if (!gone) return@LaunchedEffect
        hero = null
        TvNav.homeSpot = null
        runCatching { list.scrollToItem(0) }
        kotlinx.coroutines.delay(150)
        runCatching { first.requestFocus() }
    }
    fun f(row: Int, k: Int): Modifier = Modifier
        .onFocusChanged { if (it.isFocused) TvNav.homeSpot = row to k }
        .then(if (spot == row to k) Modifier.focusRequester(back) else if (row == 0 && k == 0) Modifier.focusRequester(first) else Modifier)
    fun startAt(row: Int) = spot?.takeIf { it.first == row }?.second?.let { (it - 1).coerceAtLeast(0) } ?: 0

    Box(Modifier.fillMaxSize()) {
        Cinema(hero)
        if (resume.isEmpty() && favs.isEmpty() && channels.isEmpty() && feed.isEmpty()) {
            Welcome()
            AwayNote(missing)
            return@Box
        }
        // Les rangées défilent sous le haut de l'écran, qui reste à l'élément sélectionné.
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides PinStart(58f)) {
        LazyColumn(
            state = list,
            // Le haut de la zone des rangées s'efface en fondu : la rangée d'avant disparaît sous le titre sans bord net.
            modifier = Modifier.fillMaxSize().then(rowsMotion()).padding(top = 206.dp)
                .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
                .drawWithContent {
                    drawContent()
                    drawRect(Brush.verticalGradient(0f to Color.Transparent, 14.dp.toPx() / size.height to Color.Transparent, 28.dp.toPx() / size.height to Color.Black),
                        blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                },
            // En haut, la place où se cale le titre de la rangée sélectionnée (34 dp) : la première rangée y est déjà ; au-dessus, le
            // fondu efface ce qui reste de la rangée d'avant.
            contentPadding = PaddingValues(top = 34.dp, bottom = 300.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            var idx = 0
            if (resume.isNotEmpty()) { val i = idx++; item(key = "resume") {
                TvRow(stringResource(R.string.home_resume), startAt = startAt(i)) {
                    items(resume.take(ROW_MAX).size, key = { resume[it].key }) { k -> val r = resume[k]; ResumeCard(r, f(i, k), onFocus = { hero = it }) { openResume(r, activity) } }
                }
            } }
            if (watchRow.isNotEmpty()) { val i = idx++; item(key = "watchlist") {
                val goneLabel = stringResource(R.string.watchlist_gone)
                TvRow(stringResource(R.string.watchlist_title), startAt = startAt(i)) {
                    items(watchRow.size, key = { "wl" + watchRow[it].first.id }) { k -> val (e, it0) = watchRow[k]
                        if (it0 != null) PosterCard(it0.poster, it0.title, f(i, k), onFocus = { hero = it0.hero() }) { openFeed(it0) }
                        // Plus dans aucune source de la télé : gardé, pâli ; OK propose de le retirer.
                        else PosterCard(e.poster, e.title, f(i, k).alpha(0.55f), badge = goneLabel, onFocus = { hero = Hero(e.title, year = e.year) }) { gone = e }
                    }
                }
            } }
            if (favs.isNotEmpty()) { val i = idx++; item(key = "favs") {
                TvRow(stringResource(R.string.home_favorites), startAt = startAt(i)) {
                    items(favs.size, key = { favs[it].first }) { k -> FavTile(favs[k].second, f(i, k)) { hero = it } }
                }
            } }
            if (channels.isNotEmpty()) { val i = idx++; item(key = "channels") {
                TvRow(stringResource(R.string.home_channels), startAt = startAt(i)) {
                    items(channels.take(ROW_MAX).size, key = { channels[it].url }) { k -> val ch = channels[k]
                        ChannelTile(ch, f(i, k), onFocus = { hero = Hero(ch.channelName) }) { play(ch.toMedia()) }
                    }
                    item { SeeAllTile(stringResource(R.string.home_see_all)) { TvNav.menu(Screen.Channels) } }
                }
            } }
            feed.forEach { row ->
                val i = idx++
                item(key = row.key) {
                    val keys = remember(row) { uniqueKeys(row.items.take(24).map { it.key }) }
                    TvRow(rowTitle(row), startAt = startAt(i)) {
                        items(keys.size, key = { keys[it] }) { k -> val it0 = row.items[k]
                            PosterCard(it0.poster, it0.title, f(i, k), onFocus = { hero = it0.hero() }) { openFeed(it0) }
                        }
                    }
                }
            }
        }
        }
        AwayNote(missing)
        gone?.let { e -> GoneDialog(e) { gone = null } }
    }
}

/** Un titre « À voir » qu'aucune source de la télé ne donne plus : le retirer, ou le garder (il peut revenir). */
@Composable
private fun GoneDialog(e: com.rollandostudio.universaltvcast.data.Watchlist.Entry, onDismiss: () -> Unit) {
    val focus = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { kotlinx.coroutines.delay(100); runCatching { focus.requestFocus() } }
    androidx.compose.ui.window.Dialog(onDismissRequest = onDismiss) {
        Column(Modifier.clip(RoundedCornerShape(TvDims.posterCorner)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(28.dp).width(520.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(e.title, style = MaterialTheme.typography.headlineSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(stringResource(R.string.watchlist_gone_body_tv), style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Pill(null, stringResource(R.string.watchlist_remove), Modifier.focusRequester(focus)) {
                    com.rollandostudio.universaltvcast.data.Watchlist.remove(e.id); onDismiss()
                }
                Pill(null, stringResource(R.string.watchlist_keep)) { onDismiss() }
            }
        }
    }
}

/** En bas de l'écran, discret : pourquoi les films de cet appareil ne sont pas là. */
@Composable
private fun androidx.compose.foundation.layout.BoxScope.AwayNote(names: List<String>) {
    if (names.isEmpty()) return
    Text(stringResource(R.string.home_away, names.joinToString(", ")), style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.align(Alignment.BottomStart).padding(start = TvDims.edge - 12.dp, bottom = 16.dp).background(MaterialTheme.colorScheme.background.copy(alpha = 0.85f), RoundedCornerShape(10.dp))
            .padding(horizontal = 12.dp, vertical = 6.dp))
}

/**
 * Accueil ↔ fiche : en ouvrant un film, les rangées descendent hors de l'écran (le bandeau, lui, devient la fiche) ;
 * au retour, elles remontent. Les autres changements d'écran gardent le fondu habituel.
 */
@OptIn(androidx.compose.animation.ExperimentalAnimationApi::class)
@Composable
private fun rowsMotion(): Modifier {
    val anim = LocalScreenAnim.current ?: return Modifier
    val toDetail = TvNav.current is Screen.Detail
    val fromDetail = TvNav.left is Screen.Detail
    val ease = androidx.compose.animation.core.FastOutSlowInEasing
    return with(anim) {
        Modifier.animateEnterExit(
            enter = if (fromDetail) androidx.compose.animation.slideInVertically(tween(460, easing = ease)) { it } else androidx.compose.animation.EnterTransition.None,
            exit = if (toDetail) androidx.compose.animation.slideOutVertically(tween(460, easing = ease)) { it } else androidx.compose.animation.ExitTransition.None,
        )
    }
}

/**
 * Défilement des applis de télé : l'élément sélectionné se cale au début (rangée en haut sous le titre, affiche à
 * gauche de sa rangée) et le reste glisse derrière lui, en douceur. Remplace le défilement par défaut, qui amène
 * seulement l'élément à l'écran (on voyait alors le bas de la rangée d'avant).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private class PinStart(private val startDp: Float) : androidx.compose.foundation.gestures.BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val density = android.content.res.Resources.getSystem().displayMetrics.density
        val d = offset - startDp * density
        // La vignette sélectionnée grandit (et la précédente rétrécit) : ses bords bougent de quelques points pendant
        // l'animation. Les suivre faisait sauter la rangée entière ; on ne défile que pour un vrai déplacement.
        return if (kotlin.math.abs(d) < 16 * density) 0f else d
    }
}

// ------------------------------------------------------------------ haut de l'écran

/** L'image de l'élément sélectionné, à droite, fondue dans le fond ; elle change en fondu enchaîné. */
@Composable
internal fun Cinema(hero: Hero?) {
    // Le bandeau cinéma (choix de Guillaume) : l'image horizontale de la sélection en grand, en haut à droite, fondue
    // dans le fond vers le texte et vers les rangées ; elle change en fondu enchaîné. Jamais une affiche verticale
    // étirée : sans image horizontale (chaîne, dossier), seulement le titre sur le dégradé de l'appli.
    // Ce que l'annuaire ajoute (note, genres, durée, image), demandé quand la sélection s'arrête un instant sur l'élément
    // (pas à chaque vignette survolée) ; gardé tant que l'appli tourne (au retour d'une fiche, rien ne clignote).
    val extras = heroExtras
    LaunchedEffect(hero?.lookup) {
        val l = hero?.lookup ?: return@LaunchedEffect
        if (l in extras) return@LaunchedEffect
        // Déjà dans l'annuaire du téléphone (sans réseau) : tout de suite ; sinon après un court arrêt sur la vignette.
        if (!com.rollandostudio.universaltvcast.lan.Tmdb.known(l.first, l.second, l.third)) kotlinx.coroutines.delay(300)
        lookupHero(l)
    }
    fun more(h: Hero?) = h?.lookup?.let { extras[it] }
    Banner(hero?.let { it.backdrop ?: more(it)?.backdrop })
    Box(Modifier.fillMaxWidth().height(330.dp)) {
        AnimatedContent(hero, transitionSpec = {
            (fadeIn(tween(380, delayMillis = 120)) + slideInVertically(tween(380, delayMillis = 120)) { it / 6 }) togetherWith fadeOut(tween(160))
        }, label = "heroText", modifier = Modifier.padding(start = TvDims.edge, top = TvDims.top, end = TvDims.heroTextEnd)) { h ->
            Column {
                if (h == null) {
                    Text(androidx.compose.ui.text.buildAnnotatedString {
                        append("Tivi")
                        pushStyle(androidx.compose.ui.text.SpanStyle(color = MaterialTheme.colorScheme.primary)); append("cast"); pop()
                    }, style = MaterialTheme.typography.displaySmall)
                } else {
                    TitleArt(more(h)?.title?.takeIf { h.lookup != null } ?: h.title, h.logo ?: more(h)?.logo)
                    HeroFacts(h, more(h))
                    h.sub?.let { Text(it, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 8.dp)) }
                }
            }
        }
    }
}

private val heroExtras = androidx.compose.runtime.mutableStateMapOf<Triple<String, Int?, Boolean>, Catalog.Overview>()

private suspend fun lookupHero(l: Triple<String, Int?, Boolean>) {
    if (l !in heroExtras) runCatching { Catalog.overview(l.first, l.second, l.third) }.getOrNull()?.let { heroExtras[l] = it }
    // Le logo du titre, chargé d'avance : il s'affiche d'emblée, sans passer par le texte.
    heroExtras[l]?.logo?.let { Images.load(it, LOGO_SIDE) }
}

private const val LOGO_SIDE = 600

/**
 * Le titre en grand (bandeau, fiche) : son logo officiel quand l'annuaire en a un (comme Netflix), sinon le texte.
 * Le logo ne remplace le texte que s'il est déjà chargé ou une fois chargé (préchargé avec les infos du bandeau).
 */
@Composable
internal fun TitleArt(title: String, logo: String?) {
    val bmp by produceState(Images.peek(logo), logo) { value = logo?.let { Images.load(it, LOGO_SIDE) } }
    val b = bmp
    if (b != null) androidx.compose.foundation.Image(b.asImageBitmap(), title,
        Modifier.heightIn(max = 96.dp).widthIn(max = 420.dp), contentScale = ContentScale.Fit, alignment = Alignment.CenterStart)
    else Text(title, style = MaterialTheme.typography.displaySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
}

/** Les infos de l'annuaire des premières vignettes de chaque rangée, demandées une à une en arrière-plan. */
private suspend fun prefetchHeroes(rows: List<HomeFeed.Row>) {
    rows.flatMap { it.items.take(12) }.mapNotNull { it.hero().lookup }.distinct().take(120).forEach { lookupHero(it) }
}

/** L'image que le bandeau a déjà trouvée dans l'annuaire pour ce titre : la fiche l'affiche dès son ouverture. */
internal fun bannerBackdrop(title: String, year: Int?, series: Boolean): String? = heroExtras[Triple(title, year, series)]?.backdrop

/**
 * Le fond du bandeau : le dégradé de l'appli, et l'image horizontale de la sélection en haut à droite, fondue dans le
 * fond ; elle change en fondu enchaîné. Le même sur l'accueil et sur la fiche (choix de Guillaume) : en ouvrant un
 * film, l'image ne bouge pas, seules les rangées descendent.
 */
@Composable
internal fun Banner(backdrop: String?) {
    androidx.compose.animation.Crossfade(backdrop, animationSpec = tween(450), label = "backdrop") { b ->
        // Les bords s'effacent (masque) au lieu d'être peints de la couleur du fond : la lueur verte passe derrière, et une
        // couleur unie y laissait une cassure nette sous l'image.
        if (b != null) Box(Modifier.fillMaxWidth().height(400.dp)
            .graphicsLayer { compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.Offscreen }
            .drawWithContent {
                drawContent()
                drawRect(BANNER_SIDE, blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
                drawRect(BANNER_BOTTOM, blendMode = androidx.compose.ui.graphics.BlendMode.DstIn)
            }) {
            NetImage(b, Modifier.align(Alignment.TopEnd).fillMaxHeight().aspectRatio(16f / 9f), maxSide = 1280)
        }
    }
}

private val BANNER_SIDE = Brush.horizontalGradient(0.32f to Color.Transparent, 0.62f to Color.Black.copy(alpha = 0.65f), 1f to Color.Black)
private val BANNER_BOTTOM = Brush.verticalGradient(0.55f to Color.Black, 1f to Color.Transparent)

/** La ligne d'infos du bandeau : la note dans son encadré, puis année · durée (ou saisons) · deux genres. */
@Composable
internal fun HeroFacts(h: Hero, more: Catalog.Overview?) {
    val ctx = LocalContext.current
    val rating = com.rollandostudio.universaltvcast.data.Ratings.normalize(h.rating ?: more?.rating)
    val series = h.lookup?.third == true || h.seasons != null
    val seasons = h.seasons?.let { have -> more?.seasons?.takeIf { it > have } ?: have } ?: more?.seasons?.takeIf { series }
    val duration = if (series) null else runtimeLabel(h.durSec) ?: more?.runtime?.takeIf { !series }
    val genres = h.genres.ifEmpty { more?.genres.orEmpty() }.take(2).map { Labels.genre(ctx, it) }
    val line = listOfNotNull((h.year ?: more?.year)?.toString(), seasons?.let { pluralStringResource(R.plurals.lan_seasons, it, it) },
        duration, genres.joinToString(", ").ifEmpty { null }).joinToString("   ·   ")
    // Sans animation (Guillaume : moins d'animations, les télés sont peu puissantes) ; les infos de l'annuaire sont
    // demandées à l'avance (prefetchHeroes), elles sont presque toujours là dès l'arrivée sur la vignette.
    if (rating != null || line.isNotEmpty()) Row(Modifier.padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        if (rating != null) Row(Modifier.padding(end = 14.dp).clip(RoundedCornerShape(10.dp)).background(Color.White.copy(alpha = 0.14f))
            .padding(horizontal = 10.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Star, null, tint = TvColors.star, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(5.dp))
            Text(String.format(java.util.Locale.getDefault(), "%.1f", rating), style = MaterialTheme.typography.titleSmall, color = Color.White)
        }
        Text(line, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}


/** Rien encore sur la télé : relier le téléphone, ou commencer tout de suite avec les films libres. */
@Composable
private fun Welcome() {
    val first = remember { androidx.compose.ui.focus.FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.padding(start = TvDims.edge, top = 200.dp, end = TvDims.textEnd)) {
        Text(stringResource(R.string.tv_empty_title), style = MaterialTheme.typography.headlineMedium)
        Text(stringResource(R.string.tv_empty_body), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 12.dp))
        androidx.compose.foundation.layout.Row(Modifier.padding(top = 28.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
            Pill(androidx.compose.material.icons.Icons.Rounded.PhoneAndroid, stringResource(R.string.tv_link_phone),
                androidx.compose.ui.Modifier.focusRequester(first)) { TvNav.go(Screen.Link) }
            Pill(Icons.Rounded.Movie, stringResource(R.string.tv_free_films)) { Xtream.setFree(true) }
        }
    }
}

// ------------------------------------------------------------------ rangées et tuiles

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
fun TvRow(title: String, modifier: Modifier = Modifier, startAt: Int = 0, content: androidx.compose.foundation.lazy.LazyListScope.() -> Unit) {
    val state = rememberLazyListState(initialFirstVisibleItemIndex = startAt)
    Column(modifier) {
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(start = TvDims.edge, bottom = 12.dp))
        androidx.compose.runtime.CompositionLocalProvider(androidx.compose.foundation.gestures.LocalBringIntoViewSpec provides PinStart(40f)) {
            LazyRow(state = state, contentPadding = PaddingValues(horizontal = TvDims.edge), horizontalArrangement = Arrangement.spacedBy(TvDims.gap), content = content)
        }
    }
}

@Composable
private fun ResumeCard(r: ResumeItem, modifier: Modifier, onFocus: (Hero) -> Unit, onClick: () -> Unit) {
    // Bandeau : l'épisode ou le site, et ce qu'il reste à voir (« Encore 12 min »).
    val where = resumeSub(r)
    val left = r.recent?.takeIf { !it.done && it.dur > 60 && it.pos > 0 }?.let { ((it.dur - it.pos) / 60).toInt().coerceAtLeast(1) }
        ?.let { stringResource(R.string.tv_left, it) }
    val hero = Hero(com.rollandostudio.universaltvcast.lan.Catalog.displayTitle(r.title), listOfNotNull(where, left).joinToString("   ·   ").ifEmpty { null }, r.image)
    Column(Modifier.width(TvDims.wideW)) {
        TvCard(TvDims.wideW, TvDims.wideH, TvDims.cardCorner, modifier, onFocus = { onFocus(hero) }, onClick = onClick) {
            NetImage(r.image, Modifier.fillMaxSize())
            r.progress?.let { ProgressBar(it, Modifier.align(Alignment.BottomStart)) }
        }
        // Le titre garde ses distances avec la vignette, même agrandie par la sélection.
        Text(com.rollandostudio.universaltvcast.lan.Catalog.displayTitle(r.title), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = TvDims.nameGap))
        resumeSub(r)?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1) }
    }
}

@Composable
private fun resumeSub(r: ResumeItem): String? {
    val s = r.season; val e = r.episode
    return when {
        s != null && e != null -> stringResource(R.string.resume_season_episode, s, e)
        e != null -> stringResource(R.string.bookmark_episode, e)
        else -> r.host.takeIf { it.isNotEmpty() }
    }
}



@Composable
private fun ColorTile(icon: ImageVector, label: String, color: Long, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    val c = Color(color)
    TvCard(TvDims.tileW, TvDims.tileH, TvDims.cardCorner, modifier, onFocus = onFocus, onClick = onClick) {
        Column(Modifier.fillMaxSize().background(Brush.linearGradient(listOf(c, c.copy(red = c.red * 0.6f, green = c.green * 0.6f, blue = c.blue * 0.6f)))),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(icon, null, tint = Color.White, modifier = Modifier.size(24.dp))
            Text(label, color = Color.White, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 6.dp, start = 8.dp, end = 8.dp))
        }
    }
}

@Composable
private fun FavTile(f: Any, modifier: Modifier, setHero: (Hero) -> Unit) {
    when (f) {
        is LanStore.Folder -> {
            val col = f.color ?: 0xFF6D3FD8
            ColorTile(if (f.icon == "series") Icons.Rounded.VideoLibrary else if (f.icon == "movie") Icons.Rounded.Movie else Icons.Rounded.Folder,
                f.name, col, modifier, { setHero(Hero(f.name, f.deviceName)) }) { TvNav.go(Screen.Folder(f)) }
        }
        is Library.FavChannel -> ChannelLike(f.name, f.logo, modifier, { setHero(Hero(f.name)) }) {
            play(f.toMedia())
        }
        is Ambiance.Preset -> {
            val col = f.color ?: AMBIANCE_COLOR
            ColorTile(Icons.Rounded.AutoAwesome, f.name, col, modifier, { setHero(Hero(f.name)) }) {
                // Ambiance favorite : elle se lance tout de suite, sur la télé.
                Ambiance.applyPreset(f, start = true); TvNav.go(Screen.AmbiancePlay)
            }
        }
    }
}

@Composable
private fun ChannelTile(r: Recent, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) = ChannelLike(r.channelName, r.poster, modifier, onFocus, onClick)

/** Tuile de chaîne, pour d'autres écrans (toutes les chaînes). */
@Composable
fun ChannelTileFor(name: String, logo: String?, modifier: Modifier, onClick: () -> Unit) = ChannelLike(name, logo, modifier, {}, onClick)

/** Une chaîne : son logo sur fond sombre, sinon son nom. */
@Composable
private fun ChannelLike(name: String, logo: String?, modifier: Modifier, onFocus: () -> Unit, onClick: () -> Unit) {
    TvCard(TvDims.tileW, TvDims.tileH, TvDims.cardCorner, modifier, onFocus = onFocus, onClick = onClick) {
        Box(Modifier.fillMaxSize().background(TvColors.emptyCard), contentAlignment = Alignment.Center) {
            if (logo != null) NetImage(logo, Modifier.fillMaxSize().padding(14.dp), maxSide = 300, scale = ContentScale.Fit)
            else Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(8.dp))
        }
    }
}

@Composable
private fun SeeAllTile(label: String, onClick: () -> Unit) {
    TvCard(TvDims.tileW, TvDims.tileH, TvDims.cardCorner, onClick = onClick) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Row2(Icons.Rounded.LiveTv, label) }
    }
}

@Composable
private fun Row2(icon: ImageVector, label: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
fun PosterCard(poster: String?, title: String, modifier: Modifier = Modifier, badge: String? = null,
               onFocus: () -> Unit, onClick: () -> Unit) {
    TvCard(TvDims.posterW, TvDims.posterH, TvDims.posterCorner, modifier, onFocus = onFocus, onClick = onClick) {
        Text(title, style = MaterialTheme.typography.labelLarge, maxLines = 4, overflow = TextOverflow.Ellipsis, modifier = Modifier.align(Alignment.Center).padding(10.dp))
        NetImage(poster, Modifier.fillMaxSize(), maxSide = 480)
        // Ce qui sert au tri (l'année, la note), en haut à droite (recherche).
        badge?.let { Text(it, style = MaterialTheme.typography.labelSmall, color = Color.White, modifier = Modifier.align(Alignment.TopEnd).padding(5.dp)
            .clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 6.dp, vertical = 2.dp)) }
    }
}

// ------------------------------------------------------------------ contenu (films, séries, toutes sources)

@Composable
private fun feedRows(kid: Boolean): List<HomeFeed.Row> {
    val iptvLists by com.rollandostudio.universaltvcast.data.IptvStore.lists.collectAsState()
    val freeFilms by Xtream.freeOn.collectAsState()
    // Profil enfant : ni services ni films libres (pas d'âge conseillé fiable) ; la vidéothèque est filtrée par âge.
    val accounts = remember(iptvLists, freeFilms, kid) { if (kid) emptyList() else Xtream.accounts(iptvLists, freeFilms) }
    val vod by produceState(HomeFeed.VodData.EMPTY, accounts) { value = if (accounts.isEmpty()) HomeFeed.VodData.EMPTY else HomeFeed.vod(accounts) }
    val all by Presence.here.collectAsState()
    val roots by Videotheque.roots.collectAsState()
    val watched by LanStore.watched.collectAsState()
    val ctx = LocalContext.current
    val profile by com.rollandostudio.universaltvcast.data.Profiles.current.collectAsState()
    // Sources ouvertes choisies sur le téléphone (recopiées) : PeerTube et Internet Archive, dont la vidéo se lit ici.
    // Pas les services (Arte, Plex, ARD, ZDF) : ils s'ouvrent dans un navigateur, que la télé n'a pas.
    val openOn by OpenSources.on.collectAsState()
    val web by produceState(emptyList<OpenSources.Hit>(), openOn, kid) {
        value = if (kid || openOn.none { it.service == null }) emptyList()
        else runCatching { OpenSources.catalog() }.getOrDefault(emptyList()).filter { tvPlayable(it) }
    }
    return remember(all, roots, watched, vod, profile, web) {
        val name = { code: String -> Labels.genre(ctx, code) }
        HomeFeed.rows(Videotheque.homeRows(all, roots, watched), vod, name, web)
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


/** Clés d'une rangée : la clé de l'élément, suivie de sa place s'il revient deux fois (une clé en double ferait planter la rangée). */
private fun uniqueKeys(keys: List<String>): List<String> {
    val seen = HashSet<String>()
    return keys.mapIndexed { k, key -> if (seen.add(key)) key else "$key#$k" }
}

internal fun HomeFeed.Item.hero(): Hero = when (this) {
    is HomeFeed.Lib -> {
        val m = tile.movie ?: tile.episodes?.firstOrNull()
        val series = tile.movie == null
        // L'annuaire se cherche avec le titre tiré du fichier (comme la fiche).
        val lookup = Details.lookup(this)?.let { (t, y) -> Triple(t, y, series) }
        Hero(title, backdrop = m?.backdrop, rating = rating, year = m?.year, durSec = tile.movie?.dur, genres = m?.genres.orEmpty(),
            seasons = if (series) Videotheque.facts(tile).seasons else null, lookup = lookup, logo = m?.logo)
    }
    is HomeFeed.Vod -> {
        // « Big Buck Bunny (2008) » : l'année va sur la ligne d'infos, pas dans le titre (comme sur le téléphone).
        val p = Catalog.parse(title)
        val y = HomeFeed.year(this)
        Hero(p.title.ifBlank { title }, backdrop = movie?.backdrop, rating = rating, year = y, durSec = movie?.durSec?.toDouble(),
            lookup = Details.lookup(this)?.let { (t, ly) -> Triple(t, ly ?: y, series != null) })
    }
    // Source ouverte dont la vidéo se lit ici (PeerTube, Internet Archive).
    is HomeFeed.Web -> Hero(title, backdrop = poster, rating = rating, year = hit.year)
}

// ------------------------------------------------------------------ ouvrir

fun play(m: Media) { TvCast.open(m); TvNav.go(Screen.Player) }

/** Reprendre : la vidéo là où on s'est arrêté ; une vidéo de site est d'abord retrouvée dans sa page (SiteResume). */
private fun openResume(r: ResumeItem, activity: android.app.Activity?) {
    val rec = r.recent ?: return
    // Où reprendre : la règle commune (5 s avant, du début sous 30 s ou si c'est fini), dans rec.resumeAt / toMedia().
    if (activity != null && rec.pageUrl?.startsWith("http") == true) SiteResume.start(activity, rec, rec.resumeAt)
    else play(rec.toMedia())
}

/** Un film ou une série : sa fiche (résumé, durée, note ; « Lire », « Reprendre », l'épisode suivant). */
private fun openFeed(i: HomeFeed.Item) {
    // Source ouverte : sa vidéo est cherchée puis lancée (pas de fiche pour elle sur la télé).
    if (i is HomeFeed.Web) { openScope.launch { runCatching { i.hit.open() }.getOrNull()?.let { play(it) } }; return }
    TvNav.go(Screen.Detail(i))
}

private val openScope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main)

/** Un titre de source ouverte que la télé sait lire : une vidéo à elle (PeerTube, Internet Archive), pas un site. */
internal fun tvPlayable(h: OpenSources.Hit): Boolean =
    h.places.isEmpty() && (h.source == OpenSources.Source.PEERTUBE || h.source == OpenSources.Source.ARCHIVE)

/** Lire tout de suite (depuis la fiche) : un film, ou l'épisode où l'on en est d'une série (et les suivants). */
internal fun playFeed(i: HomeFeed.Item) { com.rollandostudio.universaltvcast.data.Details.play(i)?.let { play(it.first) } }

/** Le profil choisi sur cette télé est-il un profil enfant ? */
@Composable
internal fun kidProfile(): Boolean = com.rollandostudio.universaltvcast.data.Profiles.isKid.collectAsState().value
