package com.rollandostudio.universaltvcast.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.data.HomeFeed
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Profiles
import com.rollandostudio.universaltvcast.data.SiteItem
import com.rollandostudio.universaltvcast.data.Supporter
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.data.orderedFavorites
import com.rollandostudio.universaltvcast.data.resumeItems
import com.rollandostudio.universaltvcast.data.siteItems
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.Presence
import com.rollandostudio.universaltvcast.lan.Videotheque
import kotlinx.coroutines.launch

@Composable
fun HomeScreen(
    onBrowse: (String?) -> Unit,
    onPickFile: () -> Unit,
    onNetwork: () -> Unit,
    onPickPhotos: () -> Unit,
    onPasteLink: () -> Unit,
    shown: Boolean = true,
) {
    val recents by Library.recents.collectAsState()
    val bookmarks by Library.bookmarks.collectAsState()
    val c = MaterialTheme.colorScheme
    // Profil enfant : son « Reprendre » et la vidéothèque de son âge ; ni favoris, ni chaînes, ni services.
    val profileNow by Profiles.current.collectAsState()
    val kid by Profiles.isKid.collectAsState()

    // Une vidéo d'un NAS ou d'un ordinateur absent ne pourrait pas reprendre : elle revient avec lui.
    val away by Presence.away.collectAsState()
    // Enfant : sans les pages de sites (KidFilter).
    val resume = remember(recents, bookmarks, away, kid) {
        KidFilter.resume(resumeItems(recents, bookmarks), kid).filter { r -> r.recent?.let { Presence.hides(it.url, away) } != true }
    }
    val sites = remember(bookmarks) { siteItems(bookmarks) }
    val channels = remember(recents) { recents.filter { it.live } }
    // Carte « Reprendre » en cours de réouverture (sa roue) : lu une fois ici, pas dans chaque carte.
    val resuming by Nav.resuming.collectAsState()
    val folders by LanStore.folders.collectAsState()
    val favChannels by Library.favChannels.collectAsState()
    // « Mes favoris » : un seul ordre pour dossiers du réseau, chaînes et sites ; le dernier ajouté à gauche.
    val order by Library.favOrder.collectAsState()
    // Ambiances favorites (pack soutien) : des favoris comme les autres.
    val presetsAll by Ambiance.presets.collectAsState()
    val packOn by Supporter.unlocked.collectAsState()
    val presets = if (packOn) presetsAll else emptyList()
    val favs = remember(folders, favChannels, sites, order, presets) {
        orderedFavorites(folders, favChannels, sites, presets, order)
    }
    LaunchedEffect(favs) {
        val keys = favs.map { it.first }
        if (keys != order.filter { k -> keys.contains(k) } || order.isEmpty()) Library.setFavOrder(keys)
    }
    val leftLabel = stringResource(R.string.fav_move_left)
    val rightLabel = stringResource(R.string.fav_move_right)
    val favTile: @Composable (Int) -> Unit = { i ->
        fun move(d: Int): () -> Unit = {
            val keys = favs.map { it.first }.toMutableList()
            java.util.Collections.swap(keys, i, i + d)
            Library.setFavOrder(keys)
        }
        val moves = buildList {
            if (i > 0) add(leftLabel to move(-1))
            if (i < favs.size - 1) add(rightLabel to move(1))
        }
        when (val x = favs[i].second) {
            is LanStore.Folder -> FolderTile(x, extraMenu = moves)
            is Library.FavChannel -> FavChannelTile(x, onBrowse, moves)
            is SiteItem -> SiteTile(x, extraMenu = moves, tile = true) { onBrowse(it) }
            is Ambiance.Preset -> PresetTile(x, moves)
        }
    }
    // « Tout voir » : 1 = tout « Reprendre », 2 = tous les favoris.
    var showAll by rememberSaveable { mutableIntStateOf(0) }
    if (showAll == 1 && resume.isNotEmpty() || showAll == 2 && favs.isNotEmpty()) {
        BackHandler(enabled = shown) { showAll = 0 }
        if (showAll == 1) AllResume(resume, resuming, onBrowse) { showAll = 0 }
        else Column(Modifier.fillMaxSize()) {
            ScreenHeader(stringResource(R.string.home_favorites), onBack = { showAll = 0 })
            // Tous les favoris en grille, mêmes tuiles ; les déplacements s'y animent aussi.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(ChannelTiles.width),
                contentPadding = PaddingValues(start = Tiles.edge, end = Tiles.edge, top = 4.dp, bottom = 16.dp + LocalBottomInset.current),
                horizontalArrangement = Arrangement.spacedBy(Tiles.gap, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(Tiles.gapUnderText),
            ) {
                items(favs.size, key = { favs[it].first }) { i -> Box(Modifier.animateItem()) { favTile(i) } }
            }
        }
        return
    }

    // Abonnement IPTV « Xtream » : ses films et séries en rangées d'affiches, sous les chaînes (comme Netflix).
    val iptvLists by IptvStore.lists.collectAsState()
    val freeFilms by Xtream.freeOn.collectAsState()
    val vodAccounts = remember(iptvLists, freeFilms) { Xtream.accounts(iptvLists, freeFilms) }
    val vodData by produceState(HomeFeed.VodData.EMPTY, vodAccounts) {
        value = if (vodAccounts.isEmpty()) HomeFeed.VodData.EMPTY
            else HomeFeed.vod(vodAccounts)
    }
    val libRoots by Videotheque.roots.collectAsState()
    val hasLib = libRoots.any { it.on }
    // Sources ouvertes ajoutées (PeerTube, Internet Archive) : leurs rangées à elles, sous les films.
    val openOn by OpenSources.on.collectAsState()
    val openRows by produceState(emptyList<OpenSources.Row>(), openOn) {
        value = if (openOn.isEmpty()) emptyList() else OpenSources.homeRows()
    }
    val missing by com.rollandostudio.universaltvcast.lan.Presence.missing.collectAsState()
    var vodSeries by remember { mutableStateOf<VodItem?>(null) }
    vodSeries?.series?.let { sr -> SeriesSheet(vodSeries!!.account, sr, onDismiss = { vodSeries = null }, onPlayed = { vodSeries = null }) }

    // Habitué (des séries en cours, des sites en favori, un abonnement) : ce qu'il regarde d'abord, les façons de
    // caster en une rangée compacte. Nouveau venu : la présentation et les grandes tuiles.
    if (resume.isNotEmpty() || sites.isNotEmpty() || channels.isNotEmpty() || folders.isNotEmpty() || favChannels.isNotEmpty() || vodAccounts.isNotEmpty() || openOn.isNotEmpty() || presets.isNotEmpty() || hasLib) {
        // « Coller un lien » de la carte des chaînes gratuites : l'accueil remonte jusqu'à la tuile « Lien » et la fait
        // briller, comme pour un nouveau venu (on saura où la trouver la prochaine fois).
        val guideScope = rememberCoroutineScope()
        val linkSpot = remember { BringIntoViewRequester() }
        var showLink by remember { mutableStateOf(false) }
        LaunchedEffect(showLink) { if (showLink) { kotlinx.coroutines.delay(3200); showLink = false } }
        // Autre profil : un autre accueil, vu depuis le haut.
        val homeList = rememberLazyListState()
        LaunchedEffect(profileNow) { homeList.scrollToItem(0) }
        LazyColumn(
            state = homeList,
            contentPadding = PaddingValues(top = 2.dp, bottom = 16.dp + LocalBottomInset.current),
            verticalArrangement = Arrangement.spacedBy(Gaps.section),
        ) {
            // Un appareil absent (PC éteint…) : dit tout en haut, en une ligne, avant les rangées.
            if (missing.isNotEmpty()) item(key = "away") { AwayNote(missing) }
            // Chaque rubrique : son titre collé à son contenu ; l'espace entre rubriques marque la hiérarchie.
            // Chaque rangée : 8 éléments au plus, puis une tuile « Tout voir » à leur format (comme Netflix, Canal+).
            if (resume.isNotEmpty()) item {
                Column {
                    SectionTitle(stringResource(R.string.home_resume))
                    // Même écart entre cartes que toutes les autres rangées.
                    LazyRow(state = rememberRowState(resume), contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                        items(resume.take(ROW_MAX), key = { "r" + it.key }) { r -> ResumeCard(r, resuming, onBrowse) }
                        if (resume.size > ROW_MAX) item(key = "r-all") {
                            SeeAllTile(stringResource(R.string.home_see_all), Modifier.width(RESUME_WIDTH), Radius.row, captioned = true) { showAll = 1 }
                        }
                    }
                }
            }
            // « Mes favoris » juste sous « Reprendre » : dossiers du réseau mis en ★ (NAS, ordinateur), chaînes en ★, sites.
            if (favs.isNotEmpty() && !kid) item {
                Column {
                    SectionTitle(stringResource(if (folders.isEmpty() && favChannels.isEmpty() && presets.isEmpty()) R.string.home_sites else R.string.home_favorites))
                    // Même rangée que les chaînes : tuiles 16:10 serrées ; un favori déplacé glisse à sa nouvelle place.
                    LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                        items(minOf(favs.size, ROW_MAX), key = { favs[it].first }) { i -> Box(Modifier.animateItem()) { favTile(i) } }
                        if (favs.size > ROW_MAX) item(key = "f-all") {
                            SeeAllTile(stringResource(R.string.home_see_all), Modifier.width(ChannelTiles.width).aspectRatio(16f / 10f), ChannelTiles.corner, low = true) { showAll = 2 }
                        }
                    }
                }
            }
            if (channels.isNotEmpty() && !kid) item {
                Column {
                    SectionTitle(stringResource(R.string.home_channels))
                    LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                        items(channels.take(ROW_MAX), key = { "c" + it.key }) { ch -> ChannelTile(ch, favChannels, onBrowse) }
                        // Toujours au bout : toutes les chaînes des listes importées (bien plus que les récentes).
                        item(key = "c-all") {
                            SeeAllTile(stringResource(R.string.home_see_all), Modifier.width(ChannelTiles.width).aspectRatio(16f / 10f), ChannelTiles.corner, low = true) {
                                Nav.iptv.value = ""
                            }
                        }
                    }
                }
            }
            // Reprendre, favoris, chaînes (une rangée de petites tuiles), puis le contenu, toutes sources mêlées comme
            // Canal+ : vidéothèque du réseau, films libres, services de chaînes dans les mêmes rangées.
            item(key = "feed") { FeedRows(if (kid) HomeFeed.VodData.EMPTY else vodData) { v -> vodSeries = VodItem(v.account, null, v.series) } }
            // Sources ouvertes (PeerTube, Internet Archive) : une rangée par chaîne ou collection.
            items(if (kid) 0 else openRows.size, key = { "o" + (openRows[it].name ?: openRows[it].title) }) { i ->
                val row = openRows[i]
                Column {
                    SectionTitle(row.name ?: stringResource(row.title))
                    LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
                        items(row.hits, key = { it.key }) { h -> HitCard(h, Modifier.width(if (h.wide) CARD_WIDE_WIDTH else CARD_WIDTH)) }
                    }
                }
            }
            // Sous le contenu : de quoi choisir ses sources (vidéothèque, films libres, services…), toujours à portée.
            // Pas pour un enfant : les sources sont des services.
            if (!kid && (hasLib || vodAccounts.isNotEmpty() || openOn.isNotEmpty())) item {
                TextButton(onClick = { Nav.sources.value = true }, modifier = Modifier.padding(start = 8.dp)) {
                    Icon(Icons.Rounded.Tune, null, Modifier.size(Buttons.icon))
                    Spacer(Modifier.width(Buttons.iconGap))
                    Text(stringResource(R.string.sources_change))
                }
            }
            item { Column(Modifier.bringIntoViewRequester(linkSpot)) {
                SectionTitle(stringResource(R.string.home_cast_more))
                CastActionsRow(onBrowse = { onBrowse(null) }, onPickPhotos = onPickPhotos, onNetwork = onNetwork,
                    onPasteLink = { showLink = false; onPasteLink() }, onPickFile = onPickFile, shown = KidFilter.actions(kid, lists = channels.isEmpty()), highlightLink = showLink)
            } }
            // La découverte continue pas à pas : ce qui n'a pas encore été essayé reste proposé (une liste de chaînes,
            // un site), et disparaît une fois fait. Toujours en bas, même avec des sources : du contenu en plus.
            item {
                val lists by IptvStore.lists.collectAsState()
                // Sites gratuits suggérés tant que l'accueil n'est pas chargé (moins de 6 sites), sauf ceux déjà connus.
                StarterSection(onBrowse = { onBrowse(it) }, onPasteLink = {
                    guideScope.launch { linkSpot.bringIntoView(); showLink = true }
                },
                    showChannels = lists.isEmpty(), showSites = sites.size < 6, known = sites.map { it.host }.toSet())
            }
            // L'astuce reste utile après les premiers essais : en bas de page, discrète.
            item { OtherAppTip() }
        }
        return
    }

    NewcomerHome(onBrowse, onPickFile, onNetwork, onPickPhotos, onPasteLink)
}

/** Nombre d'éléments d'une rangée de l'accueil avant la tuile « Tout voir ». */
private const val ROW_MAX = 8

/** Astuce « Depuis une autre appli » : partager ou « Ouvrir avec » une vidéo vers Tivicast. */
@Composable
internal fun OtherAppTip() {
    InfoCard(stringResource(R.string.home_other_title), stringResource(R.string.home_other_body), Icons.AutoMirrored.Rounded.OpenInNew,
        modifier = Modifier.padding(horizontal = Screen.edge))
}
