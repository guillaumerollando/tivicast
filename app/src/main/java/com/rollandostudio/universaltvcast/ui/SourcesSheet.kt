package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.AccountBalance
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Lan
import androidx.compose.material.icons.rounded.LiveTv
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.PlayCircle
import androidx.compose.material.icons.rounded.Theaters
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.data.FreeServices
import com.rollandostudio.universaltvcast.data.OpenSources
import com.rollandostudio.universaltvcast.data.Xtream
import com.rollandostudio.universaltvcast.lan.Videotheque

// « Sources » : ce que l'appli parcourt et cherche, et la fenêtre qui dit où retrouver une source ajoutée.

/**
 * « Sources » : ce que l'appli peut parcourir et chercher. Sources ouvertes (gratuites et légales) d'un interrupteur ;
 * abonnements IPTV et appareils du réseau rappelés, avec leur écran pour les ajouter.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SourcesSheet(onDismiss: () -> Unit) {
    val open by OpenSources.on.collectAsState()
    val free by Xtream.freeOn.collectAsState()
    val c = MaterialTheme.colorScheme
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val services = remember { FreeServices.available(ctx) }
    // Première source ajoutée : une petite fenêtre dit où la retrouver (personne ne doit se sentir perdu).
    var hint by remember { mutableStateOf(false) }
    fun added(on: Boolean) { if (on && OpenSources.firstAdd()) hint = true }
    if (hint) SourceAddedDialog { hint = false }
    AppSheet(onDismiss, title = stringResource(R.string.sources_title), gap = Gaps.stack) {
            item {
                Text(stringResource(R.string.sources_sub), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp))
            }
            item { SourceRow(Icons.Rounded.Movie, stringResource(R.string.free_title), stringResource(R.string.free_sub), free) { Xtream.setFree(it); added(it) } }
            item { SourceRow(Icons.Rounded.PlayCircle, "PeerTube", stringResource(R.string.sources_peertube), OpenSources.Source.PEERTUBE in open) { OpenSources.set(OpenSources.Source.PEERTUBE, it); added(it) } }
            item { SourceRow(Icons.Rounded.AccountBalance, "Internet Archive", stringResource(R.string.sources_archive), OpenSources.Source.ARCHIVE in open) { OpenSources.set(OpenSources.Source.ARCHIVE, it); added(it) } }
            // Services gratuits du pays (Arte, Plex…) : rien n'est ajouté d'office, chacun choisit.
            if (services.isNotEmpty()) item {
                Column(Modifier.padding(top = 6.dp)) {
                    Text(stringResource(R.string.sources_services), style = MaterialTheme.typography.titleSmall, color = c.primary)
                    Text(stringResource(R.string.sources_services_sub), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                }
            }
            items(services) { s ->
                SourceRow(Icons.Rounded.Theaters, s.service!!.name,
                    stringResource(if (s.service!!.ads) R.string.sources_service_ads else R.string.sources_service_free), s in open) { OpenSources.set(s, it); added(it) }
            }
            // Pubs de ces services : laissées par défaut (elles les paient) ; bloquées seulement si on le choisit.
            if (services.any { it.service!!.ads }) item {
                val block by FreeServices.blockAds.collectAsState()
                SwitchSetting(stringResource(R.string.sources_block_ads), stringResource(R.string.sources_block_ads_sub), block, onChange = { FreeServices.setBlockAds(it) })
            }
            // Mention demandée par TMDB pour ces données, et ce qui n'est pas de notre fait : le catalogue vient d'un tiers.
            if (services.isNotEmpty()) item {
                Text(stringResource(R.string.sources_justwatch) + "\n" + stringResource(R.string.sources_third_party),
                    style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            }
            // Mes vidéos : les dossiers du réseau qui remplissent l'accueil (vidéothèque), allumés ou éteints ici.
            item {
                val roots by Videotheque.roots.collectAsState()
                val items by Videotheque.items.collectAsState()
                val scanning by Videotheque.scanning.collectAsState()
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(stringResource(R.string.sources_videos), style = MaterialTheme.typography.titleSmall, color = c.primary)
                            Text(stringResource(R.string.sources_videos_sub), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                        }
                        if (scanning) InlineSpinner()
                        else if (roots.isNotEmpty()) TextButton(onClick = { Videotheque.refresh(force = true) }) {
                            Text(stringResource(R.string.sources_videos_refresh))
                        }
                    }
                    if (roots.isEmpty()) Text(stringResource(R.string.sources_videos_empty), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    roots.forEach { r ->
                        val n = items.count { it.root == r.key }
                        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.card)).background(c.surfaceContainerLow)
                            .clickable { Videotheque.setOn(r.key, !r.on) }.padding(start = 14.dp, top = 10.dp, bottom = 10.dp, end = 6.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Rounded.Lan, null, tint = c.primary, modifier = Modifier.size(IconSize.row))
                            Spacer(Modifier.width(14.dp))
                            Column(Modifier.weight(1f)) {
                                Text(r.title, style = MaterialTheme.typography.titleMedium, maxLines = 1)
                                Text(r.deviceName + " · " + stringResource(R.string.sources_videos_count, n), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant, maxLines = 1)
                            }
                            Switch(r.on, onCheckedChange = { Videotheque.setOn(r.key, it) })
                            IconButton(onClick = { Videotheque.remove(r.key) }) {
                                Icon(Icons.Rounded.Close, stringResource(R.string.sources_videos_remove), tint = c.onSurfaceVariant)
                            }
                        }
                    }
                    SourceLink(Icons.Rounded.Add, stringResource(R.string.sources_videos_add), stringResource(R.string.sources_lan_sub)) {
                        onDismiss(); Nav.network.value = true
                    }
                }
            }
            item {
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.sources_yours), style = MaterialTheme.typography.titleSmall, color = c.primary)
            }
            item {
                SourceLink(Icons.Rounded.LiveTv, stringResource(R.string.sources_iptv), stringResource(R.string.sources_iptv_sub)) {
                    // Un abonnement s'ajoute en collant le lien du fournisseur (comme toute liste de chaînes).
                    onDismiss(); Nav.pasteLink.value = true
                }
            }
            item {
                SourceLink(Icons.Rounded.Lan, stringResource(R.string.home_network), stringResource(R.string.sources_lan_sub)) {
                    onDismiss(); Nav.network.value = true
                }
            }
            item {
                Text(stringResource(R.string.sources_where), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp))
            }
    }
}

/** Une source qu'on allume ou éteint : la rangée de réglage commune, sur fond de carte. */
@Composable
internal fun SourceRow(icon: ImageVector, title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    SwitchSetting(title, sub, on, icon = icon,
        modifier = Modifier.clip(RoundedCornerShape(Radius.card)).background(MaterialTheme.colorScheme.surfaceContainerLow), onChange = onChange)
}

/** Une source qui s'ajoute ailleurs (abonnement, réseau) : la rangée de réglage commune, avec sa flèche. */
@Composable
internal fun SourceLink(icon: ImageVector, title: String, sub: String, onClick: () -> Unit) {
    SettingRow(title, sub, icon, Modifier.clip(RoundedCornerShape(Radius.card)),
        trailing = { Icon(Icons.AutoMirrored.Rounded.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant) }, onClick = onClick)
}

/** « Source ajoutée » : où voir son contenu, et où retrouver ses sources. Montrée une seule fois. */
@Composable
internal fun SourceAddedDialog(onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Tune, null) },
        title = { Text(stringResource(R.string.sources_added_title)) },
        text = { Text(stringResource(R.string.sources_added_body)) },
        confirmButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.sources_added_ok)) } },
    )
}
