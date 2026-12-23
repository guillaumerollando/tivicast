package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.Icon
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.padding
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.pc.Pc

/**
 * Réglages → « Relier un ordinateur » : présente Tivicast pour ordinateur (lien vers sa page de téléchargement), la marche
 * à suivre, les ordinateurs déjà reliés et ceux qui s'annoncent sur le réseau. Relier passe par la même fenêtre que
 * l'écran Réseau ([PcLinkDialog]) ; le QR code se scanne avec l'appareil photo (lien ouvert par [MainActivity]).
 */
@Composable
fun LinkPcSheet(onDismiss: () -> Unit) {
    val uri = LocalUriHandler.current
    val found by Pc.found.collectAsState()
    val status by Pc.status.collectAsState()
    var linked by remember { mutableStateOf(linkedPcs()) }
    var linkFor by remember { mutableStateOf<PcToLink?>(null) }
    val url = stringResource(R.string.link_pc_url)
    AppSheet(onDismiss, title = stringResource(R.string.link_pc_title), gap = Gaps.stack) {
        item(key = "intro") {
            Text(stringResource(R.string.link_pc_intro), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        item(key = "download") { BigButton(stringResource(R.string.link_pc_download), onClick = { runCatching { uri.openUri(url) } }) }
        item(key = "steps") { Text(stringResource(R.string.link_pc_steps), style = MaterialTheme.typography.bodyMedium) }
        if (linked.isNotEmpty()) item(key = "linked") {
            Text(stringResource(R.string.link_pc_linked), style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        }
        items(linked, key = { "l" + it.host }) { s ->
            val removed = status[s.host] == Pc.Status.REMOVED
            ListItem(headlineContent = { Text(s.name) },
                supportingContent = { Text(stringResource(when (status[s.host]) {
                    Pc.Status.ONLINE -> R.string.pc_online
                    Pc.Status.PAUSED -> R.string.pc_paused
                    Pc.Status.OFFLINE -> R.string.pc_off
                    Pc.Status.REMOVED -> R.string.pc_to_link
                    else -> R.string.pc_connecting
                })) },
                leadingContent = { Icon(Icons.Rounded.Computer, null, tint = MaterialTheme.colorScheme.primary) },
                trailingContent = { TextButton(onClick = { Pc.forget(s.host); linked = linkedPcs() }) { Text(stringResource(R.string.tv_forget)) } },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                // Plus relié du côté du PC : le toucher le relie de nouveau (s'il s'annonce sur le réseau).
                modifier = Modifier.bleed(16.dp).then(if (removed) Modifier.clickable {
                    found.firstOrNull { it.id == s.host }?.let { linkFor = PcToLink(s.name, found = it) }
                } else Modifier))
        }
        val others = found.filter { f -> linked.none { it.host == f.id } }
        if (others.isEmpty() && linked.isEmpty()) item(key = "searching") { LoadingBlock(stringResource(R.string.link_pc_searching), inset = 0.dp) }
        items(others, key = { "f" + it.id }) { pc ->
            ListItem(headlineContent = { Text(pc.name) }, supportingContent = { Text(stringResource(R.string.pc_to_link)) },
                leadingContent = { Icon(Icons.Rounded.Computer, null) },
                colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                modifier = Modifier.bleed(16.dp).clickable { linkFor = PcToLink(pc.name, found = pc) })
        }
    }
    linkFor?.let { pc ->
        PcLinkDialog(pc, onDismiss = { linkFor = null }) { linkFor = null; linked = linkedPcs() }
    }
}

private fun linkedPcs(): List<LanStore.Saved> = LanStore.all().filter { it.kind == LanDevice.Kind.PC }
