package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.Slideshow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.util.Text.clock
import com.rollandostudio.universaltvcast.core.R as CoreR

/** Album photo sur la télé : photo affichée, précédente / suivante, diaporama, vignettes. */
@Composable
fun SlideshowScreen(state: CastState) {
    val sl = state.slides ?: return
    val c = MaterialTheme.colorScheme
    val strip = rememberLazyListState()
    LaunchedEffect(sl.index) { strip.animateScrollToItem((sl.index - 2).coerceAtLeast(0)) }
    // La photo à gauche quand le téléphone est couché, comme pour l'Ambiance (voir PlayerLayout).
    PlayerLayout(ratio = 4f / 3f, spacing = 16.dp, preview = { m ->
        Box(
            m.aspectRatio(4f / 3f).clip(RoundedCornerShape(Radius.hero)).background(c.surfaceContainerHighest),
            contentAlignment = Alignment.Center,
        ) {
            Icon(Icons.Rounded.PhotoLibrary, null, Modifier.size(56.dp), tint = c.onSurfaceVariant)
            LocalImage(sl.uris[sl.index], Modifier.fillMaxSize(), side = 1200, contentScale = ContentScale.Fit)
            if (sl.isVideo) VideoBadge(Modifier.align(Alignment.TopStart).padding(14.dp))
            if (state.phase == Phase.SENDING || state.phase == Phase.LOADING) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }
    }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(R.string.photos_counter, sl.index + 1, sl.uris.size),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            )
            state.renderer?.let {
                Text(stringResource(R.string.player_on_tv, it.name), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
            }
        }
        if (sl.isVideo && state.media != null) AlbumVideoBar(state)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly, verticalAlignment = Alignment.CenterVertically) {
            FilledTonalIconButton(onClick = { TvCast.nextPhoto(-1) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.SkipPrevious, stringResource(CoreR.string.cd_prev_photo), Modifier.size(28.dp))
            }
            FilledIconButton(onClick = TvCast::toggleSlideshow, modifier = Modifier.size(80.dp)) {
                Icon(
                    if (sl.auto) Icons.Rounded.Pause else Icons.Rounded.Slideshow,
                    stringResource(if (sl.auto) R.string.cd_slideshow_stop else R.string.cd_slideshow_start), Modifier.size(40.dp),
                )
            }
            FilledTonalIconButton(onClick = { TvCast.nextPhoto(1) }, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.SkipNext, stringResource(CoreR.string.cd_next_photo), Modifier.size(28.dp))
            }
            FilledTonalIconButton(onClick = TvCast::stop, modifier = Modifier.size(56.dp)) {
                Icon(Icons.Rounded.Stop, stringResource(CoreR.string.action_stop), Modifier.size(28.dp))
            }
        }
        Text(
            stringResource(if (sl.auto) R.string.slideshow_on else R.string.slideshow_off),
            style = MaterialTheme.typography.labelLarge, color = if (sl.auto) c.primary else c.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
        )
        if (sl.uris.size > 1) {
            LazyRow(state = strip, contentPadding = PaddingValues(horizontal = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                itemsIndexed(sl.uris) { i, u ->
                    val sel = i == sl.index
                    val label = stringResource(R.string.photos_counter, i + 1, sl.uris.size) +
                        if (i in sl.videos) ", " + stringResource(R.string.album_video) else ""
                    Box(
                        Modifier.size(72.dp).clip(RoundedCornerShape(Radius.row)).background(c.surfaceContainerHigh)
                            .then(if (sel) Modifier.border(3.dp, c.primary, RoundedCornerShape(Radius.row)) else Modifier)
                            .clickable(role = Role.Button) { TvCast.photoAt(i) }
                            .semantics { contentDescription = label },
                    ) {
                        LocalImage(u, Modifier.fillMaxSize(), side = 200)
                        if (i in sl.videos) VideoBadge(Modifier.align(Alignment.BottomStart).padding(4.dp), small = true)
                    }
                }
            }
        }
    }
}

/** Pastille « vidéo » sur une vignette de l'album. */
@Composable
private fun VideoBadge(modifier: Modifier, small: Boolean = false) {
    Box(
        modifier.size(if (small) 22.dp else 36.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)),
        contentAlignment = Alignment.Center,
    ) { Icon(Icons.Rounded.PlayArrow, null, tint = Color.White, modifier = Modifier.size(if (small) 16.dp else 26.dp)) }
}

/** Vidéo de l'album en cours : avancement et lecture / pause. */
@Composable
private fun AlbumVideoBar(s: CastState) {
    val c = MaterialTheme.colorScheme
    val playing = s.phase == Phase.PLAYING || s.phase == Phase.BUFFERING
    Row(verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = TvCast::togglePlay, modifier = Modifier.size(48.dp)) {
            Icon(
                if (playing) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                stringResource(if (playing) CoreR.string.action_pause else CoreR.string.action_play),
            )
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            val p = if (s.duration > 0) (s.position / s.duration).toFloat().coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth().clip(CircleShape))
            Spacer(Modifier.height(4.dp))
            Text(
                clock(s.position) + if (s.duration > 0) " / " + clock(s.duration) else "",
                style = MaterialTheme.typography.labelMedium, color = c.onSurfaceVariant,
            )
        }
    }
}
