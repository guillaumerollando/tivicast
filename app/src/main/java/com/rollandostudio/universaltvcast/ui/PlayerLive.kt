package com.rollandostudio.universaltvcast.ui

import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast

// Le direct : l'en-tête d'une chaîne, la barre du direct (retard, « Revenir au direct ») et son point rouge.

/** En-tête d'une chaîne en direct : à sa couleur, son nom en grand, l'état de la lecture. */
@Composable
internal fun ChannelHeader(s: CastState, modifier: Modifier = Modifier.fillMaxWidth()) {
    val m = s.media ?: return
    val playing = s.phase == Phase.PLAYING && !s.onPhone
    Box(
        modifier.aspectRatio(16f / 9f).clip(RoundedCornerShape(Radius.hero))
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        // Le logo de la chaîne (ou son nom) sur un fond assorti, comme sur l'accueil.
        // En lecture sur la télé : sur un fond sombre, un halo respire derrière le logo (sur un fond clair, il ne ferait
        // qu'une ombre grise : les barres de « En lecture » suffisent).
        ChannelArt(
            name = m.channel ?: m.title, logo = m.posterUrl, streamUrl = m.url, pad = 56.dp,
            textStyle = MaterialTheme.typography.displaySmall,
            modifier = Modifier.matchParentSize(),
            underlay = if (playing) ({ ink -> if (ink == Color.White) CastHalo(Color.White, size = 360.dp) }) else null,
        )
        // Voile sombre en bas : l'état de la lecture reste lisible sur n'importe quel fond.
        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(64.dp)
            .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = Alpha.scrim)))))
        Box(Modifier.align(Alignment.BottomStart).padding(18.dp)) { CastStatus(s, Color.White.copy(alpha = 0.92f)) }
        if (s.phase == Phase.LOADING || s.phase == Phase.SENDING || s.phase == Phase.BUFFERING) {
            LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
        }
    }
}

/**
 * Direct : la même barre que pour une vidéo, en rouge. Au direct, elle est pleine ; en pause ou en remontant,
 * le curseur recule dans ce que le téléphone a enregistré, et l'on voit le retard (« −1:24 ») et « Revenir au direct ».
 * Sans rien à parcourir (flux lu directement par la télé), pas de barre : seulement l'état du direct.
 */
@Composable
internal fun LiveBar(s: CastState) {
    val c = MaterialTheme.colorScheme
    val red = AppColors.live
    val max = TvCast.maxLiveBack(s)
    val seekable = s.active && s.continuous && max > 5
    var dragging by remember { mutableStateOf(false) }
    var dragValue by remember { mutableFloatStateOf(0f) }
    val behindD = if (dragging) max - dragValue else s.liveBehind
    val behind = behindD.toLong()
    val paused = s.phase == Phase.PAUSED
    // Précis à la seconde : dès 1 s de retard (ou en pause), on l'affiche et on propose de revenir au direct.
    val atLive = behind < 1 && !paused
    val liveLabel = stringResource(R.string.player_live)
    val delayText = "−%d:%02d".format(behind / 60, behind % 60)
    Column {
        if (seekable) Slider(
            value = (max - behindD).toFloat().coerceIn(0f, max.toFloat()),
            onValueChange = { dragging = true; dragValue = it },
            onValueChangeFinished = { dragging = false; TvCast.seekLive(max - dragValue) },
            valueRange = 0f..max.toFloat(),
            colors = SliderDefaults.colors(thumbColor = red, activeTrackColor = red),
            modifier = Modifier.semantics { stateDescription = if (atLive) liveLabel else delayText },
        )
        Row(Modifier.fillMaxWidth().padding(top = if (seekable) 0.dp else 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.clip(Radius.pill)
                    .background(if (atLive) red else c.surfaceContainerHighest)
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(if (atLive) Color.White else c.onSurfaceVariant))
                Spacer(Modifier.width(6.dp))
                Text(
                    if (atLive) liveLabel.uppercase() else delayText,
                    style = MaterialTheme.typography.labelMedium, color = if (atLive) Color.White else c.onSurface,
                )
            }
            Spacer(Modifier.weight(1f))
            // Disponible en lecture comme en pause, dès qu'on a du retard.
            if (!atLive && s.active) TextButton(onClick = TvCast::goLive) {
                Text(stringResource(R.string.live_back))
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.SkipNext, null, Modifier.size(IconSize.small))
            }
        }
    }
}

/** Petit point « à l'antenne » : rouge du direct, qui pulse pendant la lecture ; éteint (gris) sinon, comme dans LiveBar. */
@Composable
internal fun LiveDot(active: Boolean) {
    val t = rememberInfiniteTransition(label = "direct")
    val a by t.animateFloat(1f, 0.35f, infiniteRepeatable(tween(900), RepeatMode.Reverse), label = "alpha")
    Box(
        Modifier.size(9.dp).clip(CircleShape)
            .background(if (active) AppColors.live.copy(alpha = a) else MaterialTheme.colorScheme.onSurfaceVariant)
    )
}
