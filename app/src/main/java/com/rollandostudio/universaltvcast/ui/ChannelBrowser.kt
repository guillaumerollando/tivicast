package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.Iptv
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Power
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.util.Text.fold
import dev.chrisbanes.haze.hazeSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// La mosaïque des chaînes (et les films et séries d'un abonnement) : recherche, filtres en pilules, « En ce moment ».

@Composable
internal fun ChannelBrowser(channels: List<Iptv.Channel>?, onClose: () -> Unit) {
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    // Deux vues des mêmes chaînes : la mosaïque, ou « En ce moment » (ce qui passe sur chacune).
    var onNow by rememberSaveable { mutableStateOf(false) }
    // Abonnement « Xtream » : ses films et ses séries, à côté des chaînes (puces Chaînes / Films / Séries).
    val lists by IptvStore.lists.collectAsState()
    val freeOn by Xtream.freeOn.collectAsState()
    val accounts = remember(lists, freeOn) { Xtream.accounts(lists, freeOn) }
    // Arrivé par « Tout voir » d'une rangée Films ou Séries de l'accueil : directement là, sur sa catégorie.
    val start = remember { Nav.vodStart.value }
    // La demande est lue une fois, puis effacée après la composition (pas d'écriture pendant qu'on dessine).
    LaunchedEffect(Unit) { Nav.vodStart.value = null }
    var section by rememberSaveable { mutableStateOf(start?.first ?: "MOVIES".takeIf { lists.isEmpty() }) } // null : chaînes ; "MOVIES" / "SERIES"
    val vodKind = section?.let { Xtream.Kind.valueOf(it) }
    var vodCats by remember(section) { mutableStateOf<List<String>>(emptyList()) }
    var vodCat by rememberSaveable(section) { mutableStateOf(start?.takeIf { it.first == section }?.second) }
    val vodState = rememberLazyGridState()
    val all = channels.orEmpty()
    val ctx = androidx.compose.ui.platform.LocalContext.current
    // Les catégories dans la langue du téléphone ; une chaîne peut en avoir plusieurs (« News;Sports »).
    val names = remember(all) { all.mapNotNull { it.group }.distinct().associateWith { ChannelGroups.of(ctx, it) } }
    val groups = remember(all) {
        // Le pays du téléphone en premier (les listes classées par pays les nomment en anglais), puis les plus fournis.
        val here = setOf(java.util.Locale.getDefault().getDisplayCountry(java.util.Locale.ENGLISH),
            java.util.Locale.getDefault().displayCountry).map { fold(it) }
        all.flatMap { names[it.group].orEmpty() }.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { fold(it.key) in here }.thenByDescending { it.value })
            .map { it.key }.take(60)
    }
    val hidden by IptvStore.hidden.collectAsState()
    val recents by Library.recents.collectAsState()
    val favChannels by Library.favChannels.collectAsState()
    val live = rememberLiveRecents()
    // Noms normalisés de toutes les chaînes, une fois par liste (pas à chaque lettre tapée ni à chaque seconde de lecture).
    val folded by produceState(emptyList<String>(), all) { value = withContext(Dispatchers.Default) { all.map { fold(it.name) } } }
    val byUrl = remember(all) { all.associateBy { it.url } }
    // Par son flux, sinon par son nom (une chaîne présente dans deux listes n'en garde qu'un).
    val byName = remember(all, folded) { if (folded.size != all.size) emptyMap() else all.indices.associate { folded[it].filter(Char::isLetterOrDigit) to all[it] } }
    val recent = remember(byUrl, byName, live, hidden) {
        live.mapNotNull { byUrl[it.url] ?: byName[channelKey(it.channelName)] }
            .filter { it.url !in hidden }.distinctBy { it.url }.take(12)
    }
    val shown = remember(all, folded, query, group, hidden) {
        val q = fold(query.trim())
        val ready = folded.size == all.size
        val list = all.filterIndexed { i, it -> it.url !in hidden && (group == null || group in names[it.group].orEmpty()) &&
            (q.isEmpty() || (if (ready) folded[i] else fold(it.name)).contains(q)) }
        // Sans recherche ni catégorie : les chaînes du pays du téléphone d'abord (l'ordre reste celui des listes).
        val here = java.util.Locale.getDefault().country.lowercase()
        if (q.isEmpty() && group == null && here.length == 2) list.sortedByDescending { it.country == here } else list
    }
    var lastHidden by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(lastHidden) { if (lastHidden != null) { kotlinx.coroutines.delay(5000); lastHidden = null } }
    fun play(ch: Iptv.Channel) { playChannel(ch); onClose() }
    fun hide(ch: Iptv.Channel) { IptvStore.hide(ch.url); lastHidden = ch.url }
    // Recherche et catégories : elles s'effacent quand on descend dans la mosaïque et reviennent dès qu'on remonte.
    val density = LocalDensity.current
    var headerPx by remember { mutableIntStateOf(0) }
    var shift by remember { mutableFloatStateOf(0f) }
    val conn = remember {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                shift = (shift + available.y).coerceIn(-headerPx.toFloat(), 0f)
                return Offset.Zero
            }
        }
    }
    val headerDp = with(density) { headerPx.toDp() }
    val glass = remember { dev.chrisbanes.haze.HazeState() }
    val c = MaterialTheme.colorScheme
    val gridState = rememberLazyGridState()
    val nowState = rememberLazyListState()
    val saving by Power.saving.collectAsState()
    // Rien dessous tant qu'on est tout en haut : pas de verre fumé (pas de bandeau inutile).
    val overContent by remember { derivedStateOf {
        if (vodKind != null) vodState.firstVisibleItemIndex > 0 || vodState.firstVisibleItemScrollOffset > 0
        else if (onNow) nowState.firstVisibleItemIndex > 0 || nowState.firstVisibleItemScrollOffset > 0
        else gridState.firstVisibleItemIndex > 0 || gridState.firstVisibleItemScrollOffset > 0
    } }
    Box(Modifier.fillMaxSize().nestedScroll(conn).clipToBounds()) {
        Box(Modifier.fillMaxSize().hazeSource(glass)) {
        when {
            vodKind != null -> XtreamCatalog(
                kind = vodKind, accounts = accounts, query = query, category = vodCat, onCategories = { vodCats = it },
                state = vodState,
                contentPadding = PaddingValues(top = headerDp,
                    bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                onClose = onClose,
            )
            channels == null -> LoadingBlock(modifier = Modifier.padding(top = headerDp))
            onNow && shown.isNotEmpty() -> NowOnList(
                // Les chaînes qu'on regarde d'abord, comme dans la mosaïque.
                channels = remember(shown, recent, query, group) {
                    if (query.isBlank() && group == null) (recent + shown).distinctBy { it.url } else shown
                },
                state = nowState,
                contentPadding = PaddingValues(top = headerDp, end = 4.dp,
                    bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                onPlay = ::play, onHide = ::hide,
            )
            shown.isEmpty() -> EmptyText(stringResource(R.string.iptv_none_found), Modifier.padding(top = headerDp))
            else -> LazyVerticalGrid(
                columns = GridCells.Adaptive(ChannelTiles.width),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = ChannelTiles.edge, end = ChannelTiles.edge, top = headerDp,
                    bottom = 16.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()),
                horizontalArrangement = Arrangement.spacedBy(ChannelTiles.gap),
                verticalArrangement = Arrangement.spacedBy(ChannelTiles.gap),
            ) {
                // Les chaînes qu'on regarde, en premier (sans recherche ni filtre en cours).
                if (recent.isNotEmpty() && query.isBlank() && group == null) {
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SectionTitle(stringResource(R.string.iptv_recent), inset = 0.dp)
                    }
                    // En mosaïque, comme toutes les chaînes : on les voit d'un coup d'œil, sans faire défiler.
                    items(recent, key = { "r" + it.url }) { ch ->
                        ChannelTile(ch, favChannels, onClick = { play(ch) }, onHide = { hide(ch) }, onForget = {
                            recents.firstOrNull { it.url == ch.url }?.let { Library.removeRecent(it.key) }
                        })
                    }
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        SectionTitle(stringResource(R.string.iptv_all_channels), Modifier.padding(top = 8.dp), inset = 0.dp)
                    }
                }
                items(shown, key = { it.url }) { ch -> ChannelTile(ch, favChannels, onClick = { play(ch) }, onHide = { hide(ch) }) }
            }
        }
        }
        // Recherche et filtres, dans la continuité de l'en-tête : au-dessus des chaînes, le même fond d'ambiance que le
        // titre (dégradé vert sombre de l'appli), redessiné à sa place exacte sur l'écran ; pas de verre fumé.
        var topInRoot by remember { mutableStateOf(0f) }
        Column(
            Modifier.fillMaxWidth()
                .onSizeChanged { headerPx = it.height }
                .offset { IntOffset(0, shift.toInt()) }
                .onGloballyPositioned { topInRoot = it.positionInRoot().y }
                .then(if (overContent) Modifier.drawBehind {
                    clipRect {
                        drawRect(c.background)
                        translate(top = -topInRoot) { drawAmbientGlow(c) }
                    }
                } else Modifier)
                .padding(bottom = 10.dp),
        ) {
            SearchPill(query, { query = it }, if (vodKind != null) R.string.xtream_search else R.string.iptv_search)
            LazyRow(contentPadding = PaddingValues(horizontal = Screen.edge), horizontalArrangement = Arrangement.spacedBy(Gaps.chip),
                verticalAlignment = Alignment.CenterVertically) {
                // Abonnement Xtream : chaînes, films ou séries, d'abord.
                if (accounts.isNotEmpty()) {
                    // Sans liste de chaînes (catalogue libre seul) : pas de puce « Chaînes » vide.
                    if (lists.isNotEmpty()) item { Pill(stringResource(R.string.home_channels), section == null, icon = Icons.Rounded.LiveTv) { section = null } }
                    item { Pill(stringResource(R.string.fav_icon_movie), section == "MOVIES", icon = Icons.Rounded.Movie) { section = "MOVIES" } }
                    // Pas de puce « Séries » quand aucun compte n'en a (catalogue libre seul).
                    if (accounts.any { it != Xtream.FREE })
                        item { Pill(stringResource(R.string.fav_icon_series), section == "SERIES", icon = Icons.Rounded.VideoLibrary) { section = "SERIES" } }
                    item { PillDivider() }
                }
                if (vodKind != null) {
                    // Catégories du fournisseur pour les films ou les séries.
                    item { Pill(stringResource(R.string.xtream_all), vodCat == null) { vodCat = null } }
                    items(vodCats) { g -> Pill(g, vodCat == g) { vodCat = if (vodCat == g) null else g } }
                } else {
                // La vue « En ce moment » d'abord, séparée des catégories (elle se combine avec elles et la recherche).
                item { Pill(stringResource(R.string.epg_now), onNow, icon = Icons.Rounded.Schedule) { onNow = !onNow } }
                if (groups.size > 1) {
                    item { PillDivider() }
                    item { Pill(stringResource(R.string.iptv_all), group == null) { group = null } }
                    items(groups) { g -> Pill(g, group == g) { group = if (group == g) null else g } }
                }
                }
            }
        }
        // « Chaîne masquée · Annuler », quelques secondes.
        AppSnackbar(lastHidden != null, stringResource(R.string.iptv_hidden_done),
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(Screen.edge),
            icon = Icons.Rounded.VisibilityOff, action = stringResource(R.string.action_undo)) {
            lastHidden?.let { IptvStore.unhide(it) }; lastHidden = null
        }
    }
}
