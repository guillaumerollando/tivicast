package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.ContrechampList
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.data.Watchlist
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

// « À voir » : les titres mis de côté (toutes sources), et ceux de la liste de Contrechamp qu'on peut lire ici.

/**
 * La rangée « À voir » de l'accueil : chaque titre mis de côté, retrouvé dans les sources d'aujourd'hui ([pool]). Un
 * toucher ouvre sa fiche (où « ✓ À voir » le retire) ; un titre qu'aucune source ne donne plus reste, pâli et marqué
 * « Plus disponible » : un toucher propose de le chercher ou de le retirer. Rien quand la liste est vide.
 */
@Composable
internal fun WatchlistRow(pool: List<HomeFeed.Item>, open: (HomeFeed.Item) -> Unit) {
    val entries by Watchlist.items.collectAsState()
    if (entries.isEmpty()) return
    // Retrouver les titres demande l'identifiant TMDB de chaque tuile : calculé hors du fil de l'écran.
    val resolved by produceState(entries.map { it to (null as HomeFeed.Item?) }, entries, pool) {
        value = withContext(Dispatchers.Default) { Watchlist.resolve(entries, pool) }
    }
    var gone by remember { mutableStateOf<Watchlist.Entry?>(null) }
    gone?.let { e -> GoneDialog(e) { gone = null } }
    Column {
        SectionTitle(stringResource(R.string.watchlist_title))
        LazyRow(state = rememberRowState(entries), contentPadding = PaddingValues(horizontal = Tiles.edge),
            horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
            items(resolved, key = { "wl" + it.first.id }) { (e, item) ->
                Box(Modifier.width(CARD_WIDTH)) {
                    if (item != null) FeedCard(item) { open(item) }
                    else Box(Modifier.alpha(0.55f)) {
                        MediaCard(e.title, e.poster, badge = stringResource(R.string.watchlist_gone),
                            icon = if (e.series) Icons.Rounded.VideoLibrary else Icons.Rounded.Movie,
                            description = e.title + ", " + stringResource(R.string.watchlist_gone)) { gone = e }
                    }
                }
            }
        }
    }
}

/** Un titre plus disponible : le chercher (une autre source l'a peut-être), ou le retirer de la liste. */
@Composable
private fun GoneDialog(e: Watchlist.Entry, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(e.title) },
        text = { Text(stringResource(R.string.watchlist_gone_body)) },
        confirmButton = {
            TextButton(onClick = { onDismiss(); Nav.searchQuery.value = e.title; Nav.tab.value = Tab.SEARCH }) {
                Text(stringResource(R.string.watchlist_search))
            }
        },
        dismissButton = {
            TextButton(onClick = { Watchlist.remove(e.id); onDismiss() }) { Text(stringResource(R.string.watchlist_remove)) }
        },
    )
}

/**
 * « À voir dans Contrechamp » : la liste « À voir » du compte Contrechamp, seulement les titres lisibles ici. Relue
 * à chaque retour sur l'accueil (elle a pu changer dans Contrechamp) ; rien sans Contrechamp ou sans titre lisible.
 */
@Composable
internal fun ContrechampWatchRow(pool: List<HomeFeed.Item>, open: (HomeFeed.Item) -> Unit) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    var titles by remember { mutableStateOf<List<ContrechampList.Title>>(emptyList()) }
    LaunchedEffect(owner) {
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) { titles = ContrechampList.titles(ctx.applicationContext) }
    }
    if (titles.isEmpty()) return
    val items by produceState(emptyList<HomeFeed.Item>(), titles, pool) {
        value = withContext(Dispatchers.Default) { ContrechampList.playable(titles, pool) }
    }
    if (items.isEmpty()) return
    Column {
        SectionTitle(stringResource(R.string.watchlist_contrechamp))
        LazyRow(state = rememberRowState(items), contentPadding = PaddingValues(horizontal = Tiles.edge),
            horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
            items(items, key = { "cc" + it.key }) { i -> Box(Modifier.width(CARD_WIDTH)) { FeedCard(i) { open(i) } } }
        }
    }
}

/** Sur la fiche d'un titre, quelle que soit sa source : « + À voir », ou « ✓ À voir » (un toucher le retire). */
@Composable
internal fun WatchChip(item: HomeFeed.Item, tmdb: Int?, modifier: Modifier = Modifier) {
    val entries by Watchlist.items.collectAsState()
    val on = remember(entries, item, tmdb) { Watchlist.find(entries, item, tmdb) != null }
    FilterChip(
        selected = on,
        onClick = { Watchlist.toggle(item, tmdb) },
        label = { Text(stringResource(R.string.watchlist_title)) },
        leadingIcon = { Icon(if (on) Icons.Rounded.Check else Icons.Rounded.Add, null, Modifier.size(FilterChipDefaults.IconSize)) },
        colors = FilterChipDefaults.filterChipColors(selectedContainerColor = MaterialTheme.colorScheme.primaryContainer),
        modifier = modifier,
    )
}
