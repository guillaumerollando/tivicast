package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R

/**
 * La mise en page de toutes les vignettes de l'appli (affiches, chaînes, favoris, vidéos), sur tous les écrans :
 * - [edge] : la marge sur les côtés d'une rangée ou d'une grille, alignée sur les titres des rubriques ;
 * - [gap] : l'écart entre deux vignettes, en largeur comme en hauteur ;
 * - [gapUnderText] : l'écart en hauteur quand un nom est écrit sous la vignette ;
 * - [poster] : largeur minimale d'une affiche en grille (trois colonnes sur un téléphone).
 * Une grille ou une rangée de vignettes prend toujours ces valeurs, jamais les siennes.
 */
internal object Tiles {
    val edge = 16.dp
    val gap = 4.dp
    val gapUnderText = 8.dp
    val poster = 104.dp
}

/** Largeur d'une affiche (2:3) dans une rangée ; une vignette large (16:9) prend la place de deux. */
internal val CARD_WIDTH = 112.dp
internal val CARD_WIDE_WIDTH = 200.dp

/**
 * La carte de tout film, série ou vidéo de l'appli (accueil, Rechercher, catalogues, sources, dossiers du réseau),
 * comme Netflix : l'affiche seule. Le titre n'apparaît que s'il le faut :
 * - pas d'image (ou en attendant qu'elle arrive) : le titre au centre d'une jaquette sobre ;
 * - [caption] : l'image n'est pas une affiche (image tirée du film, vignette de vidéo), le titre est posé en bas,
 *   dans l'image, sur un dégradé ;
 * - [below] : le titre (et [belowSub]) écrits sous l'image (option « Titres sous les affiches »).
 * [wide] : vignette 16:9 (vidéos) au lieu d'une affiche 2:3. [busy] : on cherche l'adresse de la vidéo.
 * [local] : image prise sur le téléphone ou le réseau (chemin du cache, content://), avant [image].
 * [progress] / [seen] : avancement de la lecture, coche « vu ». [marker] : petite étiquette en haut à gauche (dossier).
 */
@Composable
internal fun MediaCard(
    title: String,
    image: String?,
    modifier: Modifier = Modifier,
    wide: Boolean = false,
    caption: Boolean = false,
    rating: Double? = null,
    /** Petit texte en haut à droite à la place de la note (l'année quand on trie par année). */
    badge: String? = null,
    busy: Boolean = false,
    icon: ImageVector = Icons.Rounded.Movie,
    local: String? = null,
    progress: Float? = null,
    seen: Boolean = false,
    marker: ImageVector? = null,
    below: String? = null,
    belowSub: String? = null,
    description: String = title,
    /** D'où vient le titre (« Arte », « Libre ») : discret, en haut à droite ; rien pour mes vidéos. */
    source: SourceMark? = null,
    onClick: () -> Unit,
) {
    val c = MaterialTheme.colorScheme
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.tile)).clickable(enabled = !busy, onClick = onClick)
        .semantics { contentDescription = description }) {
        Box(Modifier.fillMaxWidth().aspectRatio(if (wide) 16f / 9f else 2f / 3f)) {
            MediaArt(title, image, Modifier.matchParentSize(), wide = wide, icon = icon, local = local)
            // En bas à gauche : le repère de la source, juste au-dessus du titre quand il est écrit sur l'image.
            val captioned = caption && (image != null || local != null)
            if (captioned || source != null) Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
                if (source != null) SourceBadge(source, Modifier.padding(start = 6.dp, bottom = if (captioned) 0.dp else 6.dp))
                if (captioned) Text(
                    title, style = MaterialTheme.typography.labelMedium, color = Color.White,
                    maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = Alpha.scrimStrong))))
                        .padding(start = 8.dp, end = 8.dp, top = 18.dp, bottom = 8.dp),
                )
            }
            if (progress != null) ProgressStrip(progress, Modifier.align(Alignment.BottomStart).padding(horizontal = 8.dp, vertical = 8.dp))
            val corner = badge ?: rating?.let { Labels.ratingValue(it) }
            // En haut à droite : la note ou le petit texte du tri.
            Column(Modifier.align(Alignment.TopEnd).padding(6.dp), horizontalAlignment = Alignment.End) {
                when {
                    badge != null -> ImageBadge(badge)
                    rating != null && Labels.ratingValue(rating) != null -> RatingBadge(rating)
                }
            }
            // « Vu » : coche en haut, à gauche si une pastille occupe déjà la droite.
            if (seen) SeenMark(Modifier.align(if (corner != null || marker != null) Alignment.TopStart else Alignment.TopEnd))
            if (marker != null) Box(
                Modifier.align(Alignment.TopStart).padding(6.dp).size(22.dp).clip(RoundedCornerShape(6.dp))
                    .background(c.surface.copy(alpha = Alpha.scrimStrong)),
                contentAlignment = Alignment.Center,
            ) { Icon(marker, null, tint = c.primary, modifier = Modifier.size(14.dp)) }
            if (busy) Box(Modifier.matchParentSize().background(Color.Black.copy(alpha = Alpha.scrim)), contentAlignment = Alignment.Center) {
                CircularProgressIndicator(color = Color.White)
            }
        }
        if (below != null) {
            Spacer(Modifier.height(6.dp))
            Text(below, style = AppType.cardTitle, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (belowSub != null) Text(belowSub, style = MaterialTheme.typography.labelSmall, color = c.onSurfaceVariant)
        }
    }
}

/**
 * L'image d'une carte : l'affiche (ou l'image locale), sur une jaquette sobre (icône et titre) qui se voit tant qu'il
 * n'y a pas d'image. Aussi pour une image seule (en-tête de série, vignette d'épisode).
 */
@Composable
internal fun MediaArt(title: String, image: String?, modifier: Modifier, wide: Boolean = false, icon: ImageVector = Icons.Rounded.Movie, local: String? = null) {
    val c = MaterialTheme.colorScheme
    Box(modifier.clip(RoundedCornerShape(Radius.tile)).background(Brush.verticalGradient(listOf(c.surfaceContainerHighest, c.surfaceContainerHigh)))) {
        Column(Modifier.fillMaxSize().padding(10.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = c.primary.copy(alpha = 0.8f), modifier = Modifier.size(28.dp))
            if (title.isNotEmpty()) {
                Spacer(Modifier.height(6.dp))
                Text(title, style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant, textAlign = TextAlign.Center,
                    maxLines = if (wide) 2 else 4, overflow = TextOverflow.Ellipsis)
            }
        }
        val side = if (wide) 480 else 400
        when {
            local?.startsWith("/") == true -> FileImage(local, Modifier.fillMaxSize())
            local != null -> LocalImage(local, Modifier.fillMaxSize(), side = side)
            image != null -> RemoteImage(image, Modifier.fillMaxSize(), maxSide = side)
        }
    }
}

/** Coche « vu » posée sur une image (affiche, vignette d'épisode). */
@Composable
internal fun SeenMark(modifier: Modifier = Modifier) {
    val c = MaterialTheme.colorScheme
    Box(modifier.padding(6.dp).size(22.dp).clip(CircleShape).background(c.primary), contentAlignment = Alignment.Center) {
        Icon(Icons.Rounded.Check, stringResource(R.string.lan_watched), tint = c.onPrimary, modifier = Modifier.size(15.dp))
    }
}
