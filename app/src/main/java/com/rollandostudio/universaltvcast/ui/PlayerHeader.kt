package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Forward10
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Replay10
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.util.Text.clock
import com.rollandostudio.universaltvcast.core.R as CoreR

// L'en-tête d'un film et l'état de la lecture, la barre d'avancement et les commandes (lecture, ±10 s, arrêt).

/** En-tête « film » : grande image, logo du titre (ou titre), état de la lecture en surimpression. */
@Composable
internal fun FilmHeader(state: CastState, modifier: Modifier = Modifier.fillMaxWidth()) {
    val media = state.media ?: return
    var logoOk by remember(media.logoUrl) { mutableStateOf(false) }
    val desc = media.title + ", " + phaseLabel(state)
    Box(
        modifier
            .aspectRatio(16f / 9f)
            .clip(RoundedCornerShape(Radius.hero))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .semantics(mergeDescendants = true) { contentDescription = desc; liveRegion = LiveRegionMode.Polite },
    ) {
        // Pas d'image large : l'affiche du film (posée à côté du fichier, par exemple), recadrée sur son centre.
        RemoteImage(media.backdropUrl ?: media.posterUrl, Modifier.matchParentSize())
        Box(
            Modifier.matchParentSize().background(
                Brush.verticalGradient(0f to Color.Transparent, 0.45f to Color.Black.copy(alpha = 0.15f), 1f to Color.Black.copy(alpha = Alpha.scrimStrong))
            )
        )
        Column(Modifier.align(Alignment.BottomStart).padding(18.dp)) {
            RemoteImage(
                media.logoUrl, maxSide = 600, contentScale = ContentScale.Fit, alignment = Alignment.CenterStart,
                modifier = Modifier.heightIn(max = 64.dp).widthIn(max = 230.dp), onState = { logoOk = it },
            )
            if (!logoOk) {
                Text(media.title, style = MaterialTheme.typography.headlineSmall, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
            } else if (media.season != null && media.episode != null) {
                // Le logo remplace le titre : on garde l'épisode visible.
                Text(
                    stringResource(R.string.episode_label, media.season!!, media.episode!!),
                    style = MaterialTheme.typography.titleMedium, color = Color.White, modifier = Modifier.padding(top = 6.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            CastStatus(state, Color.White.copy(alpha = 0.92f))
        }
        if (state.phase == Phase.LOADING || state.phase == Phase.SENDING || state.phase == Phase.BUFFERING) {
            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
        }
    }
}

/**
 * Ligne d'état sous chaque cadre (chaîne, film, vidéo) : l'indicateur (barres qui dansent en lecture, immobiles en
 * pause) puis « En lecture · Salon ». La même partout.
 */
@Composable
internal fun CastStatus(state: CastState, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        if (state.active) EqualizerBars(active = state.phase == Phase.PLAYING, color = MaterialTheme.colorScheme.primary)
        else LiveDot(active = false)
        Spacer(Modifier.width(8.dp))
        Text(
            // Lecture pilotée (PC relié) : le nom de sa télé, pas celle choisie sur le téléphone.
            phaseLabel(state) + ((state.remote ?: state.renderer?.name)?.takeIf { state.active }?.let { " · $it" } ?: ""),
            style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun phaseLabel(s: CastState): String = stringResource(
    when (s.phase) {
        Phase.LOADING -> R.string.phase_loading
        Phase.SENDING -> R.string.phase_sending
        Phase.BUFFERING -> R.string.phase_buffering
        Phase.PLAYING -> R.string.phase_playing
        Phase.PAUSED -> R.string.phase_paused
        Phase.STOPPED -> if (s.idle) R.string.phase_tv_waiting else R.string.phase_stopped
        Phase.IDLE -> R.string.phase_ready
    }
)

@Composable
internal fun Progress(s: CastState) {
    if (s.live) { LiveBar(s); return }
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val hasDuration = s.duration > 0
    val shown = if (dragging) dragValue.toDouble() else s.position
    Column {
        Slider(
            value = if (hasDuration) shown.toFloat().coerceIn(0f, s.duration.toFloat()) else 0f,
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { dragging = false; TvCast.seekTo(dragValue.toDouble()) },
            valueRange = 0f..(if (hasDuration) s.duration.toFloat() else 1f),
            enabled = hasDuration && s.active,
            modifier = Modifier.semantics { stateDescription = "${clock(shown)} / ${clock(s.duration)}" },
        )
        Row(Modifier.fillMaxWidth()) {
            Text(clock(shown), style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.weight(1f))
            Text(
                if (hasDuration) clock(s.duration) else if (s.active) stringResource(R.string.player_live) else "",
                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun Controls(s: CastState, compact: Boolean = false) {
    // Téléphone couché : des boutons un peu plus petits, pour que tout tienne sans défiler.
    val small = if (compact) 48.dp else 56.dp
    val big = if (compact) 64.dp else 80.dp
    // Pendant le chargement ou l'envoi, lecture, pause et ±10 s ne font rien : un seul bouton, pour annuler.
    // (Aussi quand la télé n'a jamais démarré, en veille par exemple : on doit pouvoir abandonner.)
    if (s.phase == Phase.LOADING || s.phase == Phase.SENDING || s.notice?.res == CoreR.string.notice_tv_not_starting) {
        Box(Modifier.fillMaxWidth().height(big), contentAlignment = Alignment.Center) {
            BigButton(stringResource(R.string.action_cancel), icon = Icons.Rounded.Close, kind = ButtonKind.Outlined,
                modifier = Modifier, onClick = TvCast::cancel)
        }
        return
    }
    val enabled = (s.renderer != null || s.onPhone || s.remote != null) && s.phase != Phase.LOADING
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
        AnimatedSkip(forward = false, onSkip = { TvCast.skip(-10.0) }) { iconMod, click ->
            FilledTonalIconButton(onClick = click, enabled = enabled && s.active && (!s.live || s.continuous), modifier = Modifier.size(small)) {
                Icon(Icons.Rounded.Replay10, stringResource(CoreR.string.cd_rewind), Modifier.size(28.dp).then(iconMod))
            }
        }
        val playing = s.phase == Phase.PLAYING || s.phase == Phase.BUFFERING || s.phase == Phase.SENDING
        FilledIconButton(
            onClick = TvCast::togglePlay, enabled = enabled, modifier = Modifier.size(big),
            colors = IconButtonDefaults.filledIconButtonColors(),
        ) {
            Icon(
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                stringResource(if (playing) CoreR.string.action_pause else CoreR.string.action_play), Modifier.size(if (compact) 36.dp else 44.dp),
            )
        }
        AnimatedSkip(forward = true, onSkip = { TvCast.skip(10.0) }) { iconMod, click ->
            FilledTonalIconButton(onClick = click, enabled = enabled && s.active && (!s.live || s.continuous && s.liveBehind >= 1), modifier = Modifier.size(small)) {
                Icon(Icons.Rounded.Forward10, stringResource(CoreR.string.cd_forward10), Modifier.size(28.dp).then(iconMod))
            }
        }
        FilledTonalIconButton(onClick = TvCast::stop, enabled = enabled && s.active, modifier = Modifier.size(small)) {
            Icon(Icons.Rounded.Stop, stringResource(CoreR.string.action_stop), Modifier.size(28.dp))
        }
    }
}
