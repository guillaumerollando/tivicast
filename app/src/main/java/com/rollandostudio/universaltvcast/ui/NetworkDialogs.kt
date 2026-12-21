package com.rollandostudio.universaltvcast.ui

import android.net.Uri
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.lan.Lan
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.lan.LanStore
import com.rollandostudio.universaltvcast.lan.MediaServers
import com.rollandostudio.universaltvcast.lan.Smb
import com.rollandostudio.universaltvcast.pc.Pc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// Les fenêtres de l'écran Réseau : se connecter à un dossier partagé, ajouter un ordinateur par son adresse.

/** La vraie cause d'un échec : mot de passe refusé, ordinateur muet, ou l'erreur qu'il a donnée. */
internal fun smbErrorText(ctx: android.content.Context, d: LanDevice, e: Throwable): String = when (Smb.failure(e)) {
    Smb.Failure.REFUSED -> ctx.getString(R.string.net_login_failed)
    Smb.Failure.DENIED -> ctx.getString(R.string.net_login_denied)
    Smb.Failure.UNREACHABLE -> ctx.getString(R.string.net_unreachable, d.name)
    Smb.Failure.OTHER -> ctx.getString(R.string.net_login_error, Smb.detail(e))
}

@Composable
internal fun LoginDialog(d: LanDevice, onDismiss: () -> Unit, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    val saved = remember(d) { LanStore.find(LanDevice.Kind.SHARE, d.host, d.port) }
    var user by remember { mutableStateOf(saved?.user.orEmpty()) }
    var password by remember { mutableStateOf("") }
    var show by remember { mutableStateOf(false) }
    var remember by remember { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val ctx = LocalContext.current
    fun submit() {
        busy = true; failed = null
        scope.launch {
            // « PC\nom » : le domaine est séparé de l'identifiant (une adresse e-mail reste entière, voir Smb.domainsFor).
            val (domain, name) = if ('\\' in user) user.substringBefore('\\').trim() to user.substringAfter('\\').trim() else null to user.trim()
            runCatching { Smb.answering { Smb.login(d, name, password, domain, remember) } }
                .onSuccess { onDone() }
                .onFailure {
                    android.util.Log.i("TvCastLan", "connexion échouée : $it", it.cause ?: it)
                    failed = smbErrorText(ctx, d, it)
                }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Lock, null) },
        title = { Text(stringResource(R.string.net_login_title, d.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.net_login_help), style = MaterialTheme.typography.bodyMedium)
                OutlinedTextField(user, { user = it }, singleLine = true, label = { Text(stringResource(R.string.net_user)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Next))
                OutlinedTextField(password, { password = it }, singleLine = true, label = { Text(stringResource(R.string.net_password)) },
                    visualTransformation = if (show) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!busy && user.isNotBlank()) submit() }),
                    trailingIcon = {
                        IconButton(onClick = { show = !show }) {
                            Icon(if (show) Icons.Rounded.VisibilityOff else Icons.Rounded.Visibility, stringResource(R.string.net_password))
                        }
                    })
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { remember = !remember }) {
                    Checkbox(remember, { remember = it })
                    Text(stringResource(R.string.net_remember), style = MaterialTheme.typography.bodyMedium)
                }
                failed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = !busy && user.isNotBlank()) {
                if (busy) InlineSpinner() else Text(stringResource(R.string.net_login))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}

/** Ajout à la main d'un ordinateur ou d'un NAS que la recherche ne trouve pas (autre réseau, nom inconnu…). */
@Composable
internal fun AddDialog(onDismiss: () -> Unit, onFound: (LanDevice) -> Unit) {
    val scope = rememberCoroutineScope()
    var address by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    fun submit() {
        val (host0, port) = Lan.parseAddress(address) ?: run { failed = true; return }
        val share = Lan.parseShare(address)
        busy = true; failed = false
        scope.launch {
            val d = withContext(Dispatchers.IO) {
                val host = runCatching { java.net.InetAddress.getByName(host0).hostAddress }.getOrNull() ?: host0
                val name = if (host != host0) host0 else Smb.netbiosName(host) ?: host
                // Port donné : serveur multimédia d'abord (8200, 9000…), sinon dossiers partagés. Sans port : partage d'abord.
                val dlna = { runCatching { MediaServers.probe(host, port.takeIf { it > 0 }) }.getOrNull() }
                val smb = { if (Lan.portOpen(host, if (port > 0) port else 445, 1500)) LanDevice(LanDevice.Kind.SHARE, name, host, port, share = share) else null }
                // Le programme Tivicast de l'ordinateur d'abord : rien à régler, pas de mot de passe.
                val pc = if (share == null) Pc.probe(host, if (port > 0) port else 47632) else null
                if (pc != null) LanDevice(LanDevice.Kind.PC, pc.name, pc.id)
                else if (port > 0 && share == null) dlna() ?: smb() else smb() ?: dlna()
            }
            busy = false
            if (d != null) onFound(d) else failed = true
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.net_add)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(address, { address = it; failed = false }, singleLine = true,
                    label = { Text(stringResource(R.string.net_add_hint)) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { if (!busy && address.isNotBlank()) submit() }))
                Text(stringResource(R.string.net_add_help), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (failed) Text(stringResource(R.string.net_add_none), color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = !busy && address.isNotBlank()) {
                if (busy) InlineSpinner() else Text(stringResource(R.string.action_ok))
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
