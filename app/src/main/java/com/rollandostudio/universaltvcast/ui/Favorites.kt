package com.rollandostudio.universaltvcast.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.Bookmark
import com.rollandostudio.universaltvcast.data.Channels
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.data.ResumeItem
import com.rollandostudio.universaltvcast.data.SiteItem
import com.rollandostudio.universaltvcast.data.resumeItems
import com.rollandostudio.universaltvcast.data.siteItems
import com.rollandostudio.universaltvcast.lan.LanStore
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Logos des sites (favicons), donnés par le navigateur lui-même et gardés sur le téléphone. */
object Favicons {
    internal fun file(ctx: Context, host: String) = File(File(ctx.filesDir, "favicons").apply { mkdirs() }, host.replace('/', '_') + ".png")

    fun save(ctx: Context, host: String, icon: Bitmap) {
        if (host.isBlank()) return
        runCatching { file(ctx, host).outputStream().use { icon.compress(Bitmap.CompressFormat.PNG, 100, it) } }
    }

    suspend fun load(ctx: Context, host: String): Bitmap? = withContext(Dispatchers.IO) {
        runCatching { BitmapFactory.decodeFile(file(ctx, host).path) }.getOrNull()
    }
}

/** Logo du site, ou sa première lettre sur une pastille. */
@Composable
fun SiteIcon(host: String, size: Int = 28) {
    val ctx = LocalContext.current
    val icon by produceState<Bitmap?>(null, host) { value = Favicons.load(ctx, host) }
    val c = MaterialTheme.colorScheme
    Box(
        Modifier.size(size.dp).clip(RoundedCornerShape((size / 3.5).dp)).background(c.surfaceContainerHighest),
        contentAlignment = Alignment.Center,
    ) {
        val bmp = icon
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size((size * 0.75).dp))
        else Text(host.firstOrNull()?.uppercase() ?: "?", style = MaterialTheme.typography.labelLarge, color = c.primary)
    }
}

/** Rangée des favoris (accueil du navigateur, et sites sur l'accueil) : les séries et films d'abord, les sites ensuite. */
@Composable
fun FavoritesRow(bookmarks: List<Bookmark>, onOpen: (String) -> Unit) {
    val ordered = bookmarks.filter { it.isSeries }
    LazyRow(
        contentPadding = PaddingValues(horizontal = Tiles.edge),
        horizontalArrangement = Arrangement.spacedBy(Tiles.gap),
        verticalAlignment = Alignment.Top,
    ) {
        items(ordered.size, key = { ordered[it].key }) { i ->
            val b = ordered[i]
            PosterCard(
                title = b.title, image = b.image, host = b.host,
                badge = b.episode?.let { stringResource(R.string.bookmark_episode, it) }, starred = true,
                onClick = { onOpen(b.url) },
                menu = listOf(stringResource(R.string.cd_bookmark_remove) to { Library.removeBookmark(b) }),
            )
        }
    }
}

/**
 * Carte d'une série ou d'un film (« Reprendre » et favoris) : grande image, pastille de l'épisode où l'on en est,
 * titre et site. Un toucher reprend ; un appui long propose de la suivre en favori ou de la retirer.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PosterCard(
    title: String, image: String?, host: String, badge: String?, starred: Boolean,
    onClick: () -> Unit, menu: List<Pair<String, () -> Unit>>, modifier: Modifier = Modifier.width(200.dp),
    /** Avancement dans la vidéo (0 à 1), montré par une fine barre au bas de l'image. */
    progress: Float? = null,
    /** Vidéo en cours de reprise : un rond de chargement sur l'image. */
    loading: Boolean = false,
) {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Comme les applis de streaming : l'image au premier plan, sans cadre ; le titre et l'épisode juste dessous.
    Box {
        Column(
            modifier.clip(RoundedCornerShape(Radius.row))
                .combinedClickable(
                    role = Role.Button, onClick = onClick,
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); open = true },
                )
                .semantics {
                    contentDescription = title + (badge?.let { ", $it" } ?: "") + (if (host.isNotEmpty()) ", $host" else "")
                    customActions = menu.map { (label, action) -> CustomAccessibilityAction(label) { action(); true } }
                },
        ) {
            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.row)).background(c.surfaceContainerHighest)) {
                if (image?.startsWith("/") == true) FileImage(image, Modifier.matchParentSize())
                else if (image != null) RemoteImage(image, Modifier.matchParentSize(), maxSide = 480)
                else Box(Modifier.matchParentSize(), contentAlignment = Alignment.Center) {
                    if (host.isNotEmpty()) SiteIcon(host, 44) else Icon(Icons.Rounded.Movie, null, Modifier.size(40.dp), tint = c.onSurfaceVariant)
                }
                if (loading) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = Alpha.scrim)), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = Color.White)
                }
                // Avancement : fine barre arrondie au bas de l'image.
                if (progress != null) ProgressStrip(progress, Modifier.align(Alignment.BottomStart).padding(horizontal = 10.dp, vertical = 8.dp))
                // Suivie en favori : elle reste ici même quand on ne la regarde plus depuis longtemps.
                if (starred) Box(
                    Modifier.align(Alignment.TopEnd).padding(8.dp).size(26.dp).clip(CircleShape)
                        .background(Color.Black.copy(alpha = Alpha.scrim)),
                    contentAlignment = Alignment.Center,
                ) { Icon(Icons.Rounded.Star, null, tint = c.primary, modifier = Modifier.size(16.dp)) }
            }
            Spacer(Modifier.height(6.dp))
            Text(title, style = AppType.cardTitle,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
            // Dessous : l'épisode où l'on en est, sinon « Reprendre » (un film).
            Text(badge ?: stringResource(R.string.bookmark_resume), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(horizontal = 2.dp))
        }
        CardMenu(open, { open = false }, menu)
    }
}

/**
 * Tuile de « Mes favoris » au format des chaînes (16:10, même largeur) : une chaîne y garde son logo tel quel ;
 * un dossier ou un site y prend un fond à sa couleur, son icône et son nom. Un appui ouvre ; un appui long montre [menu].
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FavTileFrame(
    label: String, menu: List<Pair<String, () -> Unit>>, onClick: () -> Unit,
    background: Brush? = null, showLabel: Boolean = true,
    modifier: Modifier = Modifier,
    /** Prend toute la largeur de sa case (mosaïque en grille) plutôt que la largeur d'une tuile de rangée. */
    fill: Boolean = false,
    art: @Composable BoxScope.() -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    Box {
        Box(
            modifier.then(if (fill) Modifier.fillMaxWidth() else Modifier.width(ChannelTiles.width)).aspectRatio(16f / 10f).clip(RoundedCornerShape(ChannelTiles.corner))
                .then(if (background != null) Modifier.background(background) else Modifier)
                .combinedClickable(
                    role = Role.Button, onClick = onClick,
                    onLongClick = if (menu.isEmpty()) null else ({ haptics.performHapticFeedback(HapticFeedbackType.LongPress); open = true }),
                )
                .semantics {
                    contentDescription = label
                    customActions = menu.map { (l, action) -> CustomAccessibilityAction(l) { action(); true } }
                },
        ) {
            art()
            if (showLabel) Text(
                label, style = AppType.tileLabel,
                color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.align(Alignment.BottomCenter).padding(start = 6.dp, end = 6.dp, bottom = 5.dp),
            )
        }
        CardMenu(open, { open = false }, menu)
    }
}

/** Fond d'une tuile de favori : la couleur, en dégradé vers le fond sombre des tuiles de chaînes. */
internal fun favBrush(color: Color): Brush {
    val dark = AppColors.tileDark
    return Brush.linearGradient(listOf(
        color.copy(alpha = 0.85f).compositeOver(dark), color.copy(alpha = 0.35f).compositeOver(dark)))
}

/** Petite tuile de site : son logo et son nom. Appui long : favori, ne plus proposer. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SiteTile(s: SiteItem, modifier: Modifier = Modifier.width(80.dp), extraMenu: List<Pair<String, () -> Unit>> = emptyList(),
             tile: Boolean = false, onOpen: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Appui long : renommer, déplacer, retirer.
    val menu = buildList {
        if (s.bookmark != null) add(stringResource(R.string.fav_rename) to { rename = true })
        addAll(extraMenu)
        if (s.bookmark != null) add(stringResource(R.string.cd_bookmark_remove) to { s.bookmark?.let { Library.removeBookmark(it) }; Unit })
    }
    if (rename && s.bookmark != null) RenameDialog(s.title, onDismiss = { rename = false }) { name -> s.bookmark?.let { Library.renameBookmark(it, name) } }
    if (tile) {
        val col = Color(Channels.colorFor(s.host))
        FavTileFrame(s.title, menu, onClick = { onOpen(s.url) }, background = favBrush(col)) {
            Box(Modifier.align(Alignment.Center).padding(bottom = 14.dp)) { SiteIcon(s.host, 26) }
        }
        return
    }
    Box(modifier) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.row))
                .combinedClickable(
                    role = Role.Button, onClick = { onOpen(s.url) },
                    onLongClick = { haptics.performHapticFeedback(HapticFeedbackType.LongPress); open = true },
                )
                .semantics {
                    contentDescription = s.title + ", " + s.host
                    customActions = menu.map { (label, action) -> CustomAccessibilityAction(label) { action(); true } }
                }
                .padding(vertical = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            SiteIcon(s.host, 52)
            Spacer(Modifier.height(6.dp))
            Text(s.title, style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp))
        }
        CardMenu(open, { open = false }, menu)
    }
}

/** Dossier du réseau en favori (« Films » du NAS) : ouvert directement d'un appui ; appui long pour le retirer. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun FolderTile(f: LanStore.Folder, modifier: Modifier = Modifier,
               extraMenu: List<Pair<String, () -> Unit>> = emptyList()) {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    var edit by remember { mutableStateOf(false) }
    val haptics = LocalHapticFeedback.current
    // Appui long : personnaliser (nom, icône, couleur) ou retirer.
    val menu = listOf(
        stringResource(R.string.fav_customize) to { edit = true },
    ) + extraMenu + listOf(
        stringResource(R.string.cd_bookmark_remove) to { LanStore.toggleFolder(f.device(), f.ref, f.title) },
    )
    if (edit) FolderStyleDialog(f, justAdded = false) { edit = false }
    val tint = f.color?.let { Color(it) } ?: c.primary
    FavTileFrame(f.name, menu, onClick = { Nav.networkFolder.value = f; Nav.network.value = true }, background = favBrush(tint)) {
        // L'icône choisie, sinon : l'appareil entier (NAS, ordinateur) ou un de ses dossiers.
        Icon(FolderStyle.icon(f), null, tint = Color.White,
            modifier = Modifier.align(Alignment.Center).padding(bottom = 14.dp).size(IconSize.row))
    }
}


/** Tous les sites, en grille (accueil du navigateur, « Tout voir »). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SitesGrid(sites: List<SiteItem>, modifier: Modifier = Modifier, onOpen: (String) -> Unit) {
    FlowRow(
        modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(Tiles.gap),
        verticalArrangement = Arrangement.spacedBy(Tiles.gapUnderText),
    ) {
        // Mêmes tuiles que « Mes favoris » sur l'accueil.
        sites.forEach { s -> SiteTile(s, tile = true, onOpen = onOpen) }
    }
}
