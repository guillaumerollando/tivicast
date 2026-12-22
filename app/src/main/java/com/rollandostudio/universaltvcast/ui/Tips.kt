package com.rollandostudio.universaltvcast.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.SettingsRemote
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Background
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.net.Mime
import com.rollandostudio.universaltvcast.net.Net

/**
 * Conseil préventif : l'appli qui sert la vidéo ou la nôtre risque d'être mis en veille
 * par Android, ce qui fige la télé dès qu'on avance. Une seule carte à la fois ; « Ne plus afficher » la retire.
 */
@Composable
fun BackgroundTip(s: CastState) {
    val context = LocalContext.current
    val dismissed by Library.dismissedTips.collectAsState()
    val media = s.media ?: return
    // Rien n'est relayé vers la télé : lecture sur le téléphone, télé qui lit sur le PC, ou lecture pilotée (PC relié, télé avec l'appli).
    if (s.onPhone || s.direct || s.remote != null) return
    val source = media.sourceApp?.takeIf { media.fromPhoneApp }
    val target: Pair<String, String>? = when {
        source != null && "src:$source" !in dismissed && Background.atRisk(context, source) -> "src:$source" to source
        s.active && "self" !in dismissed && Background.atRisk(context, context.packageName) -> "self" to context.packageName
        else -> null
    }
    target ?: return
    val (key, pkg) = target
    val name = Background.appLabel(context, pkg)
    val c = MaterialTheme.colorScheme
    InfoCard(
        stringResource(if (key == "self") R.string.tip_self_title else R.string.tip_source_title, name),
        stringResource(if (key == "self") R.string.tip_self_body else R.string.tip_source_body, name) + " " + stringResource(Background.howTo()),
        Icons.Rounded.BatteryAlert, Tone.Advice,
    ) {
        // Boutons l'un sous l'autre : le libellé (« Ouvrir les réglages de … ») est long sur un petit écran.
        BigButton(stringResource(R.string.action_source_settings, name), kind = ButtonKind.Tonal,
            onClick = { Background.openSettings(context, pkg) })
        TextButton(onClick = { Library.dismissTip(key) }, modifier = Modifier.align(Alignment.End)) {
            Text(stringResource(R.string.action_dont_show))
        }
    }
}

/** Faut-il proposer la télécommande dans les notifications (Android 13 et plus, autorisation pas encore donnée) ? */
@Composable
fun needsNotificationTip(s: CastState): Boolean {
    val context = LocalContext.current
    val dismissed by Library.dismissedTips.collectAsState()
    if (android.os.Build.VERSION.SDK_INT < 33 || !s.active || "notif" in dismissed) return false
    // Revérifié à chaque retour dans l'appli (l'autorisation a pu être donnée dans les réglages).
    val resumed = LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState().value
    return remember(resumed) {
        context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED
    }
}

/**
 * La demande d'autorisation des notifications arrive ici, au moment où l'on pilote une lecture, avec ce qu'elle
 * apporte : la télécommande dans les notifications et sur l'écran verrouillé. Rien au démarrage de l'appli.
 * Un refus (ou « Non merci ») est respecté : la carte ne revient plus.
 */
@Composable
fun NotificationTip() {
    var asked by remember { mutableStateOf(false) }
    val ask = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted -> asked = true; if (!granted) Library.dismissTip("notif") }
    if (asked) return
    val c = MaterialTheme.colorScheme
    InfoCard(stringResource(R.string.tip_notif_title), stringResource(R.string.tip_notif_body), Icons.Rounded.SettingsRemote, Tone.Info) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { Library.dismissTip("notif") }) { Text(stringResource(R.string.action_no_thanks)) }
            Spacer(Modifier.width(Gaps.stack))
            FilledTonalButton(onClick = { ask.launch(android.Manifest.permission.POST_NOTIFICATIONS) }) {
                Text(stringResource(R.string.action_notif_allow))
            }
        }
    }
}

private enum class Diag { TV, FREEZE, FORMAT, SUBS, HDMI, SLEEP }

private data class Help(val title: Int, val body: Int, val diag: Diag)

private val HELP = listOf(
    Help(R.string.help_tv_title, R.string.help_tv_body, Diag.TV),
    Help(R.string.help_freeze_title, R.string.help_freeze_body, Diag.FREEZE),
    Help(R.string.help_format_title, R.string.help_format_body, Diag.FORMAT),
    Help(R.string.help_subs_title, R.string.help_subs_body, Diag.SUBS),
    Help(R.string.help_hdmi_title, R.string.help_hdmi_body, Diag.HDMI),
    Help(R.string.help_sleep_title, R.string.help_sleep_body, Diag.SLEEP),
)

/** Panneau d'aide : problèmes courants (avec l'état réel et les bons boutons), puis « Signaler un problème ». */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HelpSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val state by TvCast.state.collectAsState()
    // Toujours ouvert en grand : déplier une réponse ne fait plus redescendre le panneau.
    AppSheet(onDismiss, title = stringResource(R.string.help_title), full = true) {
        item { TroubleshootingSection(state, onDismiss) }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(Gaps.stack)) {
                Text(stringResource(R.string.help_report_hint), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                BigButton(stringResource(R.string.help_report), icon = Icons.Rounded.BugReport, kind = ButtonKind.Tonal,
                    onClick = { Report.send(context, state) })
            }
        }
    }
}

/** Les problèmes courants : l'explication, puis ce que l'appli constate et de quoi agir tout de suite. */
@Composable
fun TroubleshootingSection(state: CastState, onClose: () -> Unit = {}) {
    Column {
        Text(stringResource(R.string.help_section), style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(vertical = 8.dp).semantics { heading() })
        HELP.forEach { h ->
            var open by rememberSaveable(h.title) { mutableStateOf(false) }
            val stateText = stringResource(if (open) R.string.state_expanded else R.string.state_collapsed)
            Column(Modifier.fillMaxWidth().animateContentSize()) {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .clickable(role = Role.Button) { open = !open }
                        .semantics { stateDescription = stateText }
                        .padding(vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(stringResource(h.title), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    Icon(if (open) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                }
                if (open) {
                    Text(
                        stringResource(h.body) + if (h.diag == Diag.SLEEP) " " + stringResource(Background.howTo()) else "",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(10.dp))
                    DiagPanel(h.diag, state, onClose)
                    Spacer(Modifier.height(12.dp))
                }
            }
        }
    }
}

/** Ce que l'appli sait de la situation, avec les boutons utiles. */
@Composable
private fun DiagPanel(d: Diag, s: CastState, onClose: () -> Unit) {
    val context = LocalContext.current
    val c = MaterialTheme.colorScheme
    val embed by Library.embedSubs.collectAsState()
    InfoCard(title = null) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (d) {
                Diag.TV -> {
                    val ip = Net.localIp()
                    Status(ip != null, if (ip != null) stringResource(R.string.diag_wifi_ok, ip) else stringResource(R.string.diag_wifi_none))
                    Status(s.renderers.isNotEmpty(), stringResource(R.string.diag_tvs_found, s.renderers.size))
                    ActionRow {
                        FilledTonalButton(onClick = { TvCast.discover() }, enabled = !s.searching) {
                            Text(stringResource(if (s.searching) R.string.tv_searching else R.string.tv_search_again))
                        }
                        TextButton(onClick = { onClose(); Nav.tvs.value = true }) { Text(stringResource(R.string.tv_add_ip)) }
                    }
                }
                Diag.FREEZE, Diag.SLEEP -> {
                    val self = context.packageName
                    AppStatus(self)
                    val src = s.media?.let { m -> m.sourceApp?.takeIf { m.fromPhoneApp && it != self } }
                    if (d == Diag.FREEZE) {
                        if (src != null) AppStatus(src)
                        else Text(stringResource(R.string.diag_source_unknown), style = MaterialTheme.typography.bodySmall, color = c.onSurfaceVariant)
                    }
                }
                Diag.FORMAT -> {
                    val m = s.media
                    if (m == null) Text(stringResource(R.string.diag_no_video), style = MaterialTheme.typography.bodyMedium)
                    else {
                        val r = s.renderer
                        val fmt = when {
                            s.isHls -> "HLS"
                            else -> Mime.ext(m.fileName ?: m.title).ifEmpty {
                                Mime.ext(m.url)
                            }.uppercase().ifEmpty { "?" }
                        }
                        val via = when {
                            r == null -> "—"
                            r.cast && !TvCast.usingFallback -> "Google Cast"
                            else -> "DLNA"
                        }
                        Text(stringResource(R.string.diag_current, fmt, via), style = MaterialTheme.typography.bodyMedium)
                        ActionRow {
                            FilledTonalButton(onClick = { onClose(); TvCast.cast() }, enabled = r != null) { Text(stringResource(R.string.action_send_again)) }
                            if (r?.cast == true && r.fallback != null && !TvCast.usingFallback) {
                                TextButton(onClick = { onClose(); TvCast.castWithDlna() }) { Text(stringResource(R.string.action_try_dlna)) }
                            }
                        }
                        if (s.isHls) SwitchLine(stringResource(R.string.settings_continuous), s.continuous) { TvCast.setContinuous(it) }
                    }
                }
                Diag.SUBS -> {
                    val r = s.renderer
                    Text(
                        stringResource(when {
                            r == null -> R.string.diag_no_tv
                            r.cast && !TvCast.usingFallback -> R.string.diag_tv_cast
                            else -> R.string.diag_tv_dlna
                        }),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    s.media?.let { Status(it.subs.isNotEmpty(), stringResource(R.string.diag_subs_found, it.subs.size)) }
                    SwitchLine(stringResource(R.string.settings_embed), embed) { Library.setEmbedSubs(it) }
                }
                Diag.HDMI -> {
                    Status(s.renderer != null, s.renderer?.name ?: stringResource(R.string.diag_no_tv))
                    if (s.renderer != null) ActionRow {
                        TextButton(onClick = { onClose(); TvCast.disconnect() }) { Text(stringResource(R.string.tv_disconnect)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun Status(ok: Boolean, text: String) {
    val c = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline, null,
            tint = if (ok) c.secondary else c.primary, modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        Text(text, style = MaterialTheme.typography.bodyMedium)
    }
}

/** État « arrière-plan » d'une appli, avec le bouton vers ses réglages si elle risque d'être endormie. */
@Composable
private fun AppStatus(pkg: String) {
    val context = LocalContext.current
    val name = Background.appLabel(context, pkg)
    val risk = Background.atRisk(context, pkg)
    Status(!risk, stringResource(if (risk) R.string.diag_app_risk else R.string.diag_app_ok, name))
    if (risk) {
        FilledTonalButton(onClick = { Background.openSettings(context, pkg) }) {
            Text(stringResource(R.string.action_open_settings_of, name), maxLines = 1)
        }
    }
}

@Composable
private fun ActionRow(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { content() }
}

@Composable
private fun SwitchLine(label: String, on: Boolean, onChange: (Boolean) -> Unit) {
    // Le même interrupteur que dans les réglages ; sa marge intérieure tombe sur celle de la carte.
    SwitchSetting(label, null, on, modifier = Modifier.bleed(16.dp), onChange = onChange)
}
