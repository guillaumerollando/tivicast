package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.Profiles
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Cast
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.rollandostudio.universaltvcast.data.Available
import com.rollandostudio.universaltvcast.lan.LanStore
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.browser.Episodes
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.Phase
import com.rollandostudio.universaltvcast.cast.PhoneEngine
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.IptvStore
import com.rollandostudio.universaltvcast.core.R as CoreR

@Composable
fun PlayerScreen(state: CastState, onChooseTv: () -> Unit) {
    if (state.ambiance != null) {
        AmbiancePlayer(state)
        return
    }
    if (state.slides != null) {
        SlideshowScreen(state)
        return
    }
    val media = state.media
    if (media == null) {
        Empty()
        return
    }
    val c = MaterialTheme.colorScheme
    // Une chaîne reste une chaîne même si son flux ne répond pas (écran de chaîne, zapping pour passer à une autre).
    val channel = state.live || media.channel != null
    // Un film : une image large, ou à défaut son affiche (posée à côté du fichier sur le réseau, par exemple).
    val film = media.backdropUrl != null || (!channel && media.posterUrl != null)
    val iptvOpen by Nav.iptv.collectAsState()
    // Lueur aux couleurs de l'image : dessinée par l'éclairage de fond de l'appli (voir TvCastApp), en-tête compris.
    LaunchedEffect(state.onPhone, media.url) { PhoneEngine.glow.value = null }
    // L'image de ce qui passe sur la télé : un film, une chaîne, ou un grand cadre (vidéo, musique).
    val header: @Composable (Modifier) -> Unit = { m ->
        if (film) FilmHeader(state, m)
        else if (channel) ChannelHeader(state, m)
        else Box(
            m
                .aspectRatio(16f / 9f)
                .clip(RoundedCornerShape(Radius.hero))
                .background(Brush.linearGradient(listOf(c.primaryContainer, c.surfaceContainerHighest, c.secondaryContainer))),
            contentAlignment = Alignment.Center,
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                // La télé dans un disque ; pendant la lecture, un halo qui respire derrière (comme le logo d'une chaîne).
                Box(contentAlignment = Alignment.Center, modifier = Modifier.size(88.dp)) {
                    if (state.phase == Phase.PLAYING) CastHalo(c.primary, size = 300.dp)
                    Box(Modifier.size(88.dp).clip(CircleShape).background(c.onPrimaryContainer.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                        Icon(if (state.active) Icons.Rounded.Tv else Icons.Rounded.Movie, null, Modifier.size(44.dp), tint = c.onPrimaryContainer)
                    }
                }
                Spacer(Modifier.height(12.dp))
                Box(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) { CastStatus(state, c.onPrimaryContainer) }
            }
            if (state.phase == Phase.LOADING || state.phase == Phase.SENDING || state.phase == Phase.BUFFERING) {
                LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.BottomCenter))
            }
        }
    }
    // Le titre, les commandes et les réglages : sous l'image debout, à sa droite couché.
    val wide = isLandscape() && !state.onPhone
    val controls: @Composable ColumnScope.() -> Unit = {
        // Sur le téléphone : la chaîne par son logo (comme partout ailleurs), un film par son titre.
        if (state.onPhone && channel) Row(verticalAlignment = Alignment.CenterVertically) {
            ChannelArt(
                name = media.channel ?: media.title, logo = media.posterUrl, streamUrl = media.url, pad = ChannelTiles.logoPad,
                modifier = Modifier.width(ChannelTiles.width).aspectRatio(16f / 10f).clip(RoundedCornerShape(ChannelTiles.corner))
                    .semantics { contentDescription = media.channel ?: media.title },
            )
            Spacer(Modifier.width(14.dp))
            NowNext(media, Modifier.weight(1f))
        }
        // Sur la télé : le programme en cours sous l'en-tête de la chaîne.
        else if (channel) NowNext(media)
        else if (state.onPhone && film) Text(media.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (!film && !channel) Column {
            Text(media.title, style = if (wide) MaterialTheme.typography.titleMedium else MaterialTheme.typography.titleLarge, maxLines = if (wide) 1 else 2, overflow = TextOverflow.Ellipsis)
            media.host?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant) }
        }
        // Couché, la hauteur manque : la barre et les boutons de lecture d'abord, juste sous le titre, sans défiler.
        if (wide) { SkipSegmentButton(state, Modifier.align(Alignment.End)); Progress(state); Controls(state, compact = true) }

        // Une carte à la fois : la télécommande dans les notifications d'abord, puis le conseil batterie.
        if (needsNotificationTip(state)) NotificationTip() else BackgroundTip(state)

        state.notice?.let { n ->
            InfoCard(
                title = null,
                body = n.arg.let { a -> if (a != null) stringResource(n.res, a) else stringResource(n.res) },
                icon = if (n.error) Icons.Rounded.ErrorOutline else Icons.Rounded.Info,
                tone = if (n.error) Tone.Problem else Tone.Info,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Assertive },
                onDismiss = TvCast::dismissNotice,
                actions = if (!n.error && !(n.res == CoreR.string.notice_source_asleep && media.sourceApp != null)) null else ({
                    if (n.error) Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(onClick = { Nav.help.value = true }) { Text(stringResource(R.string.action_help)) }
                        // Chaîne qui ne marche pas : la masquer d'un geste (elle se retrouve dans ⋮ › Chaînes masquées).
                        if (media.channel != null) {
                            val hidden by IptvStore.hidden.collectAsState()
                            val isHidden = media.url in hidden
                            Spacer(Modifier.weight(1f))
                            if (isHidden) Text(stringResource(R.string.iptv_hidden_done), style = MaterialTheme.typography.labelLarge)
                            TextButton(onClick = { if (isHidden) IptvStore.unhide(media.url) else IptvStore.hide(media.url) }) {
                                if (!isHidden) { Icon(Icons.Rounded.VisibilityOff, null, Modifier.size(Buttons.icon)); Spacer(Modifier.width(Gaps.chip)) }
                                Text(stringResource(if (isHidden) R.string.action_undo else R.string.iptv_hide))
                            }
                        }
                    }
                    val pkg = media.sourceApp
                    if (n.res == CoreR.string.notice_source_asleep && pkg != null) {
                        val context = LocalContext.current
                        TextButton(onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }
                        }) { Text(stringResource(R.string.action_source_settings, n.arg ?: "")) }
                    }
                }),
            )
        }

        // Une télé à qui envoyer : celle choisie, ou une déjà vue sur le Wi-Fi, même si elle semble en veille (certaines,
        // comme les Philips Titan OS, ne répondent pas à la recherche une fois au repos). Sans aucune télé : le téléphone.
        val tvAvailable = state.renderer != null || state.renderers.isNotEmpty()
        if (!state.active && !state.onPhone && !tvAvailable) {
            BigButton(stringResource(R.string.phone_watch), icon = Icons.Rounded.Smartphone, enabled = state.phase != Phase.LOADING,
                onClick = { TvCast.toPhone() })
        } else if (!state.active) {
            BigButton(
                if (state.onPhone) stringResource(R.string.phone_play_here)
                else state.renderer?.let { stringResource(R.string.action_cast_to, it.name) } ?: stringResource(R.string.action_cast_pick),
                icon = if (state.onPhone) Icons.Rounded.Smartphone else Icons.Rounded.Cast, enabled = state.phase != Phase.LOADING,
                onClick = { if (state.renderer == null && !state.onPhone) { TvCast.castWhenTvChosen(); onChooseTv() } else TvCast.cast() })
        }

        // « Passer l'intro / le récap / le générique » : juste au-dessus de la barre, à droite.
        if (!wide) {
            SkipSegmentButton(state, Modifier.align(Alignment.End))
            Progress(state)
            Controls(state)
        }
        // Un seul écran pour les deux : sur la télé, ou sur ce téléphone (finir l'épisode dans son lit), au même endroit.
        // Lecture du PC que le téléphone ne sait pas lire lui-même (abonnement, site) : pas de bouton qui ne ferait rien.
        if ((tvAvailable || (state.active && !state.onPhone)) && (state.onPhone || TvCast.canHandOff())) BigButton(
            stringResource(if (state.onPhone) R.string.phone_watch_tv else R.string.phone_watch),
            icon = if (state.onPhone) Icons.Rounded.Cast else Icons.Rounded.Smartphone, kind = ButtonKind.Outlined,
            enabled = state.phase != Phase.LOADING,
            onClick = { if (state.onPhone) { TvCast.toTv(); if (state.renderer == null) onChooseTv() } else TvCast.toPhone() })
        // Épisode suivant (lien repéré sur le site, ou déduit de l'adresse) : il s'ouvre dans le navigateur.
        val nextEp = remember(media.nextUrl, media.pageUrl, channel) { if (channel) null else media.nextEpisodeUrl() }
        // Chargé en arrière-plan : la vidéo en cours continue jusqu'à ce que l'épisode suivant prenne le relais.
        val nextLoading by Nav.nextLoading.collectAsState()
        if (nextEp != null) BigButton(stringResource(if (nextLoading) R.string.next_episode_loading else R.string.next_episode),
            icon = Icons.Rounded.SkipNext, kind = ButtonKind.Outlined, enabled = !nextLoading, loading = nextLoading,
            onClick = { Nav.nextEpisode.value = nextEp })
        // Fin d'un film ou d'un épisode (ou déjà vu) : ce qu'en disent les gens, dans Contrechamp. Discret, sous le reste.
        val ending = !channel && ((state.duration > 0 && state.position >= state.duration * 0.9) ||
            LanStore.watched.collectAsState().value[media.url]?.finished == true)
        if (ending) {
            val title by produceState<Pair<Available.Type, Int>?>(null, media.url) {
                value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { runCatching { Available.forMedia(media) }.getOrNull() }
            }
            title?.let { (t, id) -> ContrechampRow(t, id) }
        }
        // Direct : pas de sous-titres à régler ; à la place, de quoi zapper. Le mode de lecture des listes HLS
        // (flux continu ou non) se règle seulement dans les Réglages.
        // Langue et sous-titres : deux réglages de même nature, rapprochés.
        // Profil enfant : pas d'autres chaînes à proposer.
        if (channel && !Profiles.isKid.collectAsState().value) ZapSection(media) else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { AudioCard(state); SubtitlesCard(state) }
    }
    if (!state.onPhone) {
        PlayerLayout(header, spacing = if (wide) 8.dp else 12.dp, controls = controls)
        return
    }
    Column(Modifier.fillMaxSize()) {
        // Sur le téléphone, la vidéo reste en haut pendant qu'on fait défiler le reste (couché : plein écran, voir AppOverlays).
        Box(Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp)) {
            PhoneVideo(state, active = iptvOpen == null, onGlow = { PhoneEngine.glow.value = it.toArgb() })
        }
        // L'ambiance (image du film floutée) est dessinée derrière tout l'écran, en-tête compris : voir Ambient().
        Column(
            Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            controls()
            Spacer(Modifier.height(8.dp + LocalBottomInset.current))
        }
    }
}

@Composable
private fun Empty() {
    Box(Modifier.fillMaxSize().padding(bottom = LocalBottomInset.current).padding(32.dp), contentAlignment = Alignment.Center) {
        EmptyState(Icons.Rounded.Cast, stringResource(R.string.player_empty_title), stringResource(R.string.player_empty_body))
    }
}
