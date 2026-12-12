package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.Recent
import com.rollandostudio.universaltvcast.data.ResumeItem
import com.rollandostudio.universaltvcast.lan.LanStore
import androidx.compose.foundation.lazy.grid.items as gridItems

// Les vignettes de l'accueil : cartes « Reprendre » (et leur « Tout voir »), chaînes, chaînes et ambiances favorites.

/** « Tout voir » : toutes les séries et vidéos à reprendre, en grille. */
@Composable
internal fun AllResume(items: List<ResumeItem>, resuming: String?, onBrowse: (String?) -> Unit, onClose: () -> Unit) {
    Column(Modifier.fillMaxSize()) {
        ScreenHeader(stringResource(R.string.home_resume), onBack = onClose)
        LazyVerticalGrid(
            columns = GridCells.Adaptive(160.dp),
            contentPadding = PaddingValues(start = Tiles.edge, end = Tiles.edge, top = 4.dp, bottom = 16.dp + LocalBottomInset.current),
            horizontalArrangement = Arrangement.spacedBy(Tiles.gap),
            verticalArrangement = Arrangement.spacedBy(Tiles.gapUnderText),
        ) {
            gridItems(items, key = { "a" + it.key }) { r -> ResumeCard(r, resuming, onBrowse, Modifier.fillMaxWidth()) }
        }
    }
}

@Composable
internal fun ResumeCard(r: ResumeItem, resuming: String?, onBrowse: (String?) -> Unit, modifier: Modifier = Modifier.width(RESUME_WIDTH)) {
    val season = r.season; val episode = r.episode
    val badge = when {
        season != null && episode != null -> stringResource(R.string.resume_season_episode, season, episode)
        episode != null -> stringResource(R.string.bookmark_episode, episode)
        else -> null
    }
    // « Reprendre » n'est pas un lieu de favoris : seulement « Retirer » (série finie, film vu…).
    val menu = listOf(stringResource(if (r.episode != null) R.string.resume_series_done else R.string.resume_remove) to {
        if (r.recent != null) Library.removeRecent(r.key)
        r.bookmark?.let { Library.removeBookmark(it) }; Unit
    })
    PosterCard(
        title = r.title, image = r.image, host = r.host, badge = badge, starred = false,
        onClick = {
            val page = r.openUrl
            // Vidéo trouvée sur un site : son lien a souvent expiré. La page de l'épisode est rouverte en
            // arrière-plan, sa vidéo repérée et lancée là où on s'était arrêté, sans passer par le site (ses pubs,
            // son lecteur). Introuvable : le navigateur montre la page.
            if (page != null) {
                if (Nav.resuming.value == null) { Nav.resuming.value = page; Nav.nextEpisode.value = page }
            } else r.recent?.let {
                // Vidéo du NAS ou de l'ordinateur : vérifiée (appareil allumé ?) avant d'être relancée.
                if (LanStore.isLan(it.url)) { Nav.nextEpisode.value = it.url; return@let }
                playNow(it.toMedia())
            }
        },
        menu = menu, modifier = modifier, progress = r.progress,
        loading = resuming != null && resuming == r.openUrl,
    )
}

/** Chaîne en favori : son logo, ouverte d'un appui (sur son site si elle en vient), retirée par appui long. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FavChannelTile(ch: Library.FavChannel, onBrowse: (String?) -> Unit, extraMenu: List<Pair<String, () -> Unit>> = emptyList()) {
    var rename by remember { mutableStateOf(false) }
    if (rename) RenameDialog(ch.name, onDismiss = { rename = false }) { Library.renameFavChannel(ch.url, it) }
    val menu = listOf(stringResource(R.string.fav_rename) to { rename = true }) + extraMenu +
        listOf(stringResource(R.string.cd_bookmark_remove) to { Library.toggleFavChannel(ch) })
    // La chaîne telle quelle : son logo sur son fond, comme dans « Chaînes ».
    FavTileFrame(ch.name, menu, showLabel = false, onClick = {
        if (ch.page != null) onBrowse(ch.page)
        else playNow(ch.toMedia())
    }) {
        ChannelArt(name = ch.name, logo = ch.logo, streamUrl = ch.url, pad = ChannelTiles.logoPad, modifier = Modifier.matchParentSize())
    }
}

/**
 * Chaîne en direct : son logo (ou son nom sur sa couleur), au format des favoris. Un toucher la relance au direct ;
 * appui long : favori, renommer, retirer.
 */
@Composable
internal fun ChannelTile(r: Recent, favChannels: List<Library.FavChannel>, onBrowse: (String?) -> Unit) {
    val name = r.channelName
    var rename by remember { mutableStateOf(false) }
    val renameLabel = stringResource(R.string.channel_rename)
    val fav = favChannels.any { it.url == r.url }
    val menu = listOf(
        stringResource(if (fav) R.string.cd_bookmark_remove else R.string.cd_bookmark_add) to {
            Library.toggleFavChannel(Library.FavChannel(r.url, name, r.poster, r.headers, r.pageUrl?.takeIf { it.startsWith("http") }))
        },
        renameLabel to { rename = true },
        stringResource(R.string.channel_remove) to { Library.removeRecent(r.key) },
    )
    FavTileFrame("$name, ${stringResource(R.string.player_live)}", menu, showLabel = false, onClick = {
        val page = r.pageUrl
        if (page != null && page.startsWith("http")) onBrowse(page)
        else playNow(r.toMedia().copy(startSec = 0.0, title = name))
    }) {
        ChannelArt(name = name, logo = r.poster, streamUrl = r.url, pad = ChannelTiles.logoPad, modifier = Modifier.matchParentSize())
    }
    if (rename) RenameDialog(name, onDismiss = { rename = false }, title = renameLabel,
        label = stringResource(R.string.channel_name)) { Library.renameChannel(r.key, it) }
}

/** Une ambiance favorite : sa tuile à la couleur de l'Ambiance ; sans télé choisie, on la choisit d'abord. */
@Composable
internal fun PresetTile(p: Ambiance.Preset, extraMenu: List<Pair<String, () -> Unit>> = emptyList()) {
    val A = Ambiance
    var edit by remember { mutableStateOf(false) }
    if (edit) PresetStyleDialog(p) { edit = false }
    // Le nom en entier (sur deux lignes) : c'est lui qui distingue les ambiances. Appui long : personnaliser, déplacer, retirer.
    val menu = listOf(stringResource(R.string.fav_customize) to { edit = true }) + extraMenu +
        listOf(stringResource(R.string.cd_bookmark_remove) to { A.deletePreset(p) })
    FavTileFrame(p.name, menu, onClick = {
        // Comme une vidéo : on charge ses réglages et la fenêtre de l'Ambiance s'ouvre ; la diffusion attend qu'on
        // appuie sur « Lancer sur la télé » (la télé retenue n'est peut-être pas la bonne).
        A.applyPreset(p, start = false); Nav.ambiance.value = true
    }, background = favBrush(Color(p.color ?: AMBIANCE_COLOR)), showLabel = false) {
        Column(Modifier.fillMaxSize().padding(horizontal = 8.dp, vertical = 6.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Icon(FolderStyle.icons.firstOrNull { it.first == p.icon }?.second ?: Icons.Rounded.AutoAwesome, null,
                tint = Color.White.copy(alpha = Alpha.onColorSecondary), modifier = Modifier.size(16.dp))
            Spacer(Modifier.height(3.dp))
            Text(p.name, style = AppType.tileLabel.copy(lineHeight = 13.sp),
                color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
        }
    }
}

/** Largeur d'une carte « Reprendre » (image 16:9, titre dessous). */
internal val RESUME_WIDTH = 220.dp
