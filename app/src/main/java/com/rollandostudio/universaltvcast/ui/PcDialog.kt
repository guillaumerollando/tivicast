package com.rollandostudio.universaltvcast.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.lan.LanDevice
import com.rollandostudio.universaltvcast.link.PhoneLink
import com.rollandostudio.universaltvcast.pc.Pc
import com.rollandostudio.universaltvcast.pc.PcCrypto
import com.rollandostudio.universaltvcast.pc.PcError
import com.rollandostudio.universaltvcast.pc.PcInvite
import kotlinx.coroutines.launch

/** Un PC à relier : par son QR code, déjà lu ([invite]) — il ne reste qu'à dire oui — ou trouvé sur le réseau ([found]) — le code se tape. */
class PcToLink(val name: String, val invite: PcInvite? = null, val found: Pc.Found? = null)

@Composable
internal fun PcLinkDialog(pc: PcToLink, onDismiss: () -> Unit, onDone: (LanDevice) -> Unit) {
    val scope = rememberCoroutineScope()
    val ctx = LocalContext.current
    var code by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf<String?>(null) }
    val ready = !busy && (pc.invite != null || PcCrypto.cleanCode(code).length == PcCrypto.CODE_LENGTH)
    fun submit() {
        if (!ready) return
        busy = true; failed = null
        scope.launch {
            runCatching { if (pc.invite != null) Pc.link(pc.invite) else Pc.link(pc.found!!, code) }
                .onSuccess {
                    android.widget.Toast.makeText(ctx, ctx.getString(R.string.pc_link_ok, it.name), android.widget.Toast.LENGTH_LONG).show()
                    // Les télés reliées reçoivent l'accès au PC tout de suite.
                    PhoneLink.syncAll()
                    onDone(it)
                }
                .onFailure { e ->
                    android.util.Log.i("TvCastPc", "liaison impossible : $e")
                    failed = if (e is PcError) ctx.getString(Pc.message(e), e.code) else ctx.getString(R.string.pc_err_other, e.javaClass.simpleName)
                }
            busy = false
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(Icons.Rounded.Computer, null) },
        title = { Text(stringResource(R.string.pc_link_title, pc.name)) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(if (pc.invite != null) R.string.pc_link_ask else R.string.pc_link_how), style = MaterialTheme.typography.bodyMedium)
                if (pc.invite == null) OutlinedTextField(code, { v ->
                    // Tiret et espaces du code affiché : ignorés.
                    code = PcCrypto.cleanCode(v).take(PcCrypto.CODE_LENGTH); failed = null
                }, singleLine = true, label = { Text(stringResource(R.string.pc_link_code)) },
                    textStyle = MaterialTheme.typography.headlineSmall.copy(fontFamily = FontFamily.Monospace),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { submit() }))
                failed?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            TextButton(onClick = ::submit, enabled = ready) { if (busy) InlineSpinner() else Text(stringResource(R.string.pc_link_do)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.action_cancel)) } },
    )
}
