package com.rollandostudio.universaltvcast.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.RemoteOffer

/**
 * Comme YouTube : l'ordinateur relié passe une vidéo sur une télé pendant que ce téléphone a sa propre lecture (même en
 * pause). Un bandeau monte du bas : « Ton PC diffuse sur <télé> · <titre> », « Rejoindre la lecture » (l'écran de lecture
 * montre et pilote alors celle du PC) ou la croix (cette lecture n'est plus proposée). Il s'en va quand elle s'arrête.
 */
@Composable
internal fun PcJoinBanner(offer: RemoteOffer?, bottom: Dp, onJoin: () -> Unit, onDismiss: () -> Unit, top: Dp? = null) {
    // Gardé pendant qu'il s'en va, une fois la proposition retirée.
    var last by remember { mutableStateOf(offer) }
    if (offer != null) last = offer
    // [top] : sur l'écran de lecture, il se pose en haut, sur l'image (en bas, il cacherait les commandes de lecture).
    val down = top != null
    Box(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, bottom = if (down) 0.dp else bottom, top = top ?: 0.dp),
        contentAlignment = if (down) Alignment.TopCenter else Alignment.BottomCenter) {
        AnimatedVisibility(offer != null, enter = slideInVertically { if (down) -it else it } + fadeIn(),
            exit = slideOutVertically { if (down) -it else it } + fadeOut()) {
            last?.let { PcJoinCard(it, onJoin, onDismiss) }
        }
    }
}

@Composable
private fun PcJoinCard(o: RemoteOffer, onJoin: () -> Unit, onDismiss: () -> Unit) {
    val c = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(Radius.card), color = c.surfaceContainerHigh, contentColor = c.onSurface, shadowElevation = 8.dp,
        modifier = Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }) {
        Column(Modifier.padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val poster = o.media.posterUrl
                if (poster != null) RemoteImage(poster, maxSide = 200,
                    modifier = Modifier.size(width = 40.dp, height = 60.dp).clip(RoundedCornerShape(Radius.badge)).background(c.surfaceVariant))
                else IconBadge(Icons.Rounded.Computer)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(if (o.tv.isNotEmpty()) stringResource(R.string.pc_join_on, o.tv) else stringResource(R.string.pc_join_any),
                        style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(o.media.title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Rounded.Close, stringResource(R.string.action_close)) }
            }
            Spacer(Modifier.height(10.dp))
            Button(onClick = onJoin, modifier = Modifier.fillMaxWidth().padding(end = 8.dp)) { Text(stringResource(R.string.pc_join_do)) }
        }
    }
}
