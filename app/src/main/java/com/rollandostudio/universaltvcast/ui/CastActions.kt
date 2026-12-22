package com.rollandostudio.universaltvcast.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.FolderOpen
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.AMBIANCE_COLOR
import com.rollandostudio.universaltvcast.cast.Ambiance
import com.rollandostudio.universaltvcast.core.R as CoreR

// Les façons de caster : leurs couleurs, la rangée « Caster autre chose », les grandes tuiles du nouveau venu.

/** Couleur de chaque façon de caster : la même partout (tuiles de l'accueil, grandes tuiles du nouveau venu). */
internal object ActionColors {
    // La palette commune (celle des favoris personnalisés) : couleurs franches, une par façon de caster.
    const val WEB = Palette.BLUE
    const val ALBUM = Palette.PINK
    const val NETWORK = Palette.GREEN
    const val LINK = Palette.ORANGE
    const val LISTS = Palette.VIOLET
    const val FILES = Palette.SLATE
    const val MOVIES = Palette.RED
}

/**
 * « Caster autre chose » : une rangée de tuiles au format des favoris et des chaînes, une couleur par action.
 * [highlightLink] : la tuile « Lien » s'allume (on vient de copier le lien des chaînes gratuites).
 */
@Composable
internal fun CastActionsRow(
    onBrowse: () -> Unit, onPickPhotos: () -> Unit, onNetwork: () -> Unit, onPasteLink: () -> Unit, onPickFile: () -> Unit,
    shown: Set<KidFilter.Action>, highlightLink: Boolean,
) {
    // Ambiance : gratuite (les idées toutes faites ; le pack soutien ouvre la personnalisation), toujours en deuxième.
    LazyRow(contentPadding = PaddingValues(horizontal = Tiles.edge), horizontalArrangement = Arrangement.spacedBy(Tiles.gap)) {
        // Pas de « Sites web » ici : l'onglet Navigateur est là pour ça (il reste dans les grandes tuiles du nouveau venu).
        // [shown] : profil enfant, ni lien à coller ni listes de chaînes (KidFilter).
        item { ActionTile(Icons.Rounded.PhotoLibrary, stringResource(CoreR.string.home_photos), ActionColors.ALBUM, onClick = onPickPhotos) }
        item(key = "amb") { AmbianceTile() }
        // Ambiances favorites, juste après : un toucher et elles partent sur la télé.
        item { ActionTile(Icons.Rounded.Lan, stringResource(R.string.home_network), ActionColors.NETWORK, onClick = onNetwork) }
        if (KidFilter.Action.LINK in shown) item { ActionTile(Icons.Rounded.Link, stringResource(R.string.home_link_tile), ActionColors.LINK, highlight = highlightLink, onClick = onPasteLink) }
        if (KidFilter.Action.LISTS in shown) item { ActionTile(Icons.Rounded.LiveTv, stringResource(R.string.home_lists_tile), ActionColors.LISTS) { Nav.iptv.value = "" } }
        item { ActionTile(Icons.Rounded.FolderOpen, stringResource(R.string.home_files_tile), ActionColors.FILES, onClick = onPickFile) }
    }
}

/** Une tuile d'action, au format des favoris : fond à sa couleur, icône et nom en blanc. [locked] : petit cadenas. */
@Composable
internal fun ActionTile(icon: ImageVector, label: String, color: Long, highlight: Boolean = false, locked: Boolean = false, onClick: () -> Unit) {
    FavTileFrame(label, emptyList(), onClick, background = favBrush(Color(color)),
        modifier = Modifier.highlightGlow(highlight, ChannelTiles.corner)) {
        Icon(icon, null, tint = Color.White, modifier = Modifier.align(Alignment.Center).padding(bottom = 14.dp).size(24.dp))
        if (locked) Icon(Icons.Rounded.Lock, stringResource(R.string.pack_locked), tint = Color.White.copy(alpha = Alpha.onColorSecondary),
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(14.dp))
    }
}

/** Grande tuile du nouveau venu : la même couleur que la petite, avec une ligne d'explication. */
@Composable
internal fun BigActionTile(icon: ImageVector, title: String, sub: String, color: Long, modifier: Modifier, highlight: Boolean = false, onClick: () -> Unit) {
    Surface(onClick = onClick, shape = RoundedCornerShape(Radius.panel), color = Color.Transparent,
        modifier = modifier.height(118.dp).highlightGlow(highlight, Radius.panel)) {
        Column(Modifier.background(favBrush(Color(color))).padding(16.dp), verticalArrangement = Arrangement.SpaceBetween) {
            IconBadge(icon, color = Color.White)
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium,
                    color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(sub, style = MaterialTheme.typography.bodySmall, color = Color.White.copy(alpha = Alpha.onColorSecondary), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

/**
 * « C'est ici » : une lueur ambrée qui pulse autour de la tuile (sans contour), allumée et éteinte en fondu.
 */
internal fun Modifier.highlightGlow(highlight: Boolean, corner: Dp): Modifier = composed {
    val c = MaterialTheme.colorScheme
    val level by animateFloatAsState(
        if (highlight) 1f else 0f,
        tween(if (highlight) 450 else 1100, easing = FastOutSlowInEasing),
        label = "repère",
    )
    val pulse = rememberInfiniteTransition(label = "repère")
    val beat by pulse.animateFloat(0.25f, 1f, infiniteRepeatable(
        tween(650), RepeatMode.Reverse), label = "repère")
    val glow = beat * level
    if (level <= 0f) this else this
        .drawBehind {
            val r = size.maxDimension * (0.95f + 0.35f * glow)
            drawCircle(
                Brush.radialGradient(
                    listOf(c.primary.copy(alpha = 0.85f * glow), c.primary.copy(alpha = 0.35f * glow), Color.Transparent),
                    center = center, radius = r,
                ),
                radius = r, center = center,
            )
        }
        .shadow((18 * glow).dp, RoundedCornerShape(corner), clip = false, ambientColor = c.primary, spotColor = c.primary)
}

/** La tuile Ambiance (gratuite : sans le pack soutien, les idées toutes faites ; avec, toute la personnalisation). */
@Composable
internal fun AmbianceTile() {
    ActionTile(Icons.Rounded.AutoAwesome, stringResource(CoreR.string.amb_title), AMBIANCE_COLOR) { Nav.ambiance.value = true }
}
