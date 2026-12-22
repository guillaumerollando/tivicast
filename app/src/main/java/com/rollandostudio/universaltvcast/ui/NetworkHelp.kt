package com.rollandostudio.universaltvcast.ui

import android.content.Intent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.BuildConfig
import com.rollandostudio.universaltvcast.R

// L'aide de l'écran Réseau : comment partager un dossier depuis Windows, Mac, Linux ou un NAS.

/** La page du programme pour ordinateur (décidée le 2026-12-22) : courte, parce qu'on la tape sur le clavier de l'ordinateur ; elle passe toute seule dans la langue du navigateur. */
private const val PC_PAGE = "rollandostudio.com/tivicast/pc"

/**
 * La page et le programme sont-ils en ligne ? Tant que non, la carte ne se voit que dans la version de débogage. À passer à
 * vrai dans la version qui sait se relier au programme.
 */
private const val PC_ONLINE = false

/** Le programme pour ordinateur, proposé là où l'on cherche les vidéos de son ordinateur : l'adresse, ou se l'envoyer. */
@Composable
internal fun ComputerAppCard() {
    if (!PC_ONLINE && !BuildConfig.DEBUG) return
    val c = MaterialTheme.colorScheme
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(Radius.panel)).background(c.primaryContainer.copy(alpha = Alpha.scrim)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconBadge(Icons.Rounded.Computer)
            Spacer(Modifier.width(14.dp))
            Text(stringResource(R.string.net_pc_title), style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
        }
        Text(stringResource(R.string.net_pc_body), style = MaterialTheme.typography.bodyMedium)
        Column {
            Text(stringResource(R.string.net_pc_open), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
            Text(PC_PAGE, style = MaterialTheme.typography.titleLarge, color = c.primary)
        }
        BigButton(stringResource(R.string.net_pc_send), icon = Icons.Rounded.Share, onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "https://$PC_PAGE")
            runCatching { ctx.startActivity(Intent.createChooser(send, null)) }
        })
    }
}

/** Comment partager un dossier depuis un ordinateur : Windows, Mac, NAS. Ouvert d'office tant que rien n'est trouvé. */
@Composable
internal fun ShareHelp(startOpen: Boolean) {
    val c = MaterialTheme.colorScheme
    var open by remember(startOpen) { mutableStateOf(startOpen) }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp).clip(RoundedCornerShape(Radius.panel)).background(c.surfaceContainer)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.net_help_title), style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
        }
        AnimatedVisibility(open) {
            Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.net_help_intro), style = MaterialTheme.typography.bodyMedium, color = c.onSurfaceVariant)
                // Chacun déplie seulement ce qui le concerne.
                HelpBlock("Windows", stringResource(R.string.net_help_windows))
                HelpBlock("Mac", stringResource(R.string.net_help_mac))
                HelpBlock("Linux", stringResource(R.string.net_help_linux))
                HelpBlock(stringResource(R.string.net_help_nas_title), stringResource(R.string.net_help_nas))
            }
        }
    }
}

/** Un système (Windows, Mac…) : replié, on ne déplie que le sien. */
@Composable
internal fun HelpBlock(title: String, body: String) {
    val c = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(Radius.row)).background(c.surfaceContainerHigh)) {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = c.primary, modifier = Modifier.weight(1f))
            Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null, tint = c.onSurfaceVariant)
        }
        AnimatedVisibility(open) {
            Text(body, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp))
        }
    }
}
