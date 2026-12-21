package com.rollandostudio.universaltvcast.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Backspace
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.pc.PcCrypto
import com.rollandostudio.universaltvcast.pc.PcError
import kotlinx.coroutines.launch

/**
 * Réglages : les ordinateurs reliés (par le téléphone, qui donne aussi son accès à la télé, ou ici même), et ceux qui
 * s'annoncent sur le réseau, à relier par leur code.
 */
@Composable
fun PcSection() {
    val c = MaterialTheme.colorScheme
    val found by Pc.found.collectAsState()
    val status by Pc.status.collectAsState()
    var linked by remember { mutableStateOf(LanStore.all().filter { it.kind == LanDevice.Kind.PC }) }
    Text(stringResource(R.string.pc_computers), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 18.dp))
    val others = found.filter { f -> linked.none { it.host == f.id && status[f.id] != Pc.Status.REMOVED } }
    if (linked.isEmpty() && others.isEmpty())
        Text(stringResource(R.string.pc_none_tv), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
    linked.forEach { s ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(s.name, style = MaterialTheme.typography.titleMedium)
            Text(stringResource(when (status[s.host]) {
                Pc.Status.ONLINE -> R.string.pc_online
                Pc.Status.PAUSED -> R.string.pc_paused
                Pc.Status.OFFLINE -> R.string.pc_off
                Pc.Status.REMOVED -> R.string.pc_err_removed
                else -> R.string.pc_connecting
            }), style = MaterialTheme.typography.bodyLarge, color = c.onSurfaceVariant)
            // Relié par le téléphone : c'est lui qui l'oublie (l'oublier ici lui couperait l'accès aussi).
            if (Pc.isOwn(s.host)) Pill(null, stringResource(R.string.tv_forget)) { Pc.forget(s.host); linked = linked - s }
        }
    }
    others.forEach { f -> Row { Pill(Icons.Rounded.Computer, stringResource(R.string.pc_link_title, f.name)) { TvNav.go(Screen.LinkPc(f)) } } }
}

/** Les signes des codes du programme (sans I, L, O, U, 0 ni 1, qu'on confond). */
private const val SIGNS = "ABCDEFGHJKMNPQRSTVWXYZ23456789"

/** Relier un ordinateur : son code de 8 signes se tape sur une grille faite pour la télécommande. */
@Composable
fun PcPairScreen(pc: Pc.Found) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val c = MaterialTheme.colorScheme
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }

    fun type(ch: Char) {
        if (busy || code.length >= PcCrypto.CODE_LENGTH) return
        failed = null
        code += ch
        // Le dernier signe tapé : on relie, sans bouton de plus à chercher.
        if (code.length == PcCrypto.CODE_LENGTH) scope.launch {
            busy = true
            runCatching { Pc.link(pc, code) }
                .onSuccess {
                    android.widget.Toast.makeText(ctx, ctx.getString(R.string.pc_link_ok, it.name), android.widget.Toast.LENGTH_LONG).show()
                    TvNav.menu(Screen.Home)
                }
                .onFailure { e ->
                    failed = if (e is PcError) ctx.getString(Pc.message(e), e.code) else ctx.getString(R.string.pc_err_other, e.javaClass.simpleName)
                    code = ""
                }
            busy = false
        }
    }

    Row(Modifier.fillMaxSize().padding(horizontal = 76.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
        Column(Modifier.width(360.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            Text(stringResource(R.string.pc_link_title, pc.name), style = MaterialTheme.typography.displaySmall)
            Text(stringResource(R.string.pc_link_how_tv), style = MaterialTheme.typography.titleMedium, color = c.onSurfaceVariant)
            Text(if (busy) stringResource(R.string.pc_connecting) else failed.orEmpty(), style = MaterialTheme.typography.titleMedium,
                color = if (busy) c.onSurfaceVariant else c.error, minLines = 2)
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(28.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                repeat(PcCrypto.CODE_LENGTH) { i ->
                    if (i == 4) Text("-", style = MaterialTheme.typography.headlineSmall, color = c.onSurfaceVariant)
                    Box(Modifier.width(40.dp).height(54.dp).clip(RoundedCornerShape(10.dp)).background(c.surfaceContainerHigh)
                        .border(1.5.dp, c.primary.copy(alpha = if (i == code.length) 1f else 0.3f), RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
                        Text(code.getOrNull(i)?.toString().orEmpty(), style = MaterialTheme.typography.headlineSmall)
                    }
                }
            }
            // Des colonnes bien droites (la télécommande monte et descend sans se décaler) ; « Effacer » finit la dernière.
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SIGNS.chunked(8).forEachIndexed { r, row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        row.forEachIndexed { i, ch ->
                            Key(if (r == 0 && i == 0) Modifier.focusRequester(first) else Modifier, onClick = { type(ch) }) {
                                Text(ch.toString(), style = MaterialTheme.typography.titleMedium)
                            }
                        }
                        if (row.length < 8) Key(width = 92, onClick = { if (!busy) code = code.dropLast(1) }) { Icon(Icons.AutoMirrored.Rounded.Backspace, null) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Key(modifier: Modifier = Modifier, width: Int = 42, onClick: () -> Unit, content: @Composable () -> Unit) {
    Box(modifier.size(width.dp, 42.dp).tvSelectable(corner = 10.dp, scale = TvDims.scaleButton, onClick = onClick)
        .clip(RoundedCornerShape(10.dp)).background(TvColors.buttonBg), contentAlignment = Alignment.Center) { content() }
}
