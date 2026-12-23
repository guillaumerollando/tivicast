package com.rollandostudio.universaltvcast.ui

import com.rollandostudio.universaltvcast.data.Profiles
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Computer
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.StarRate
import androidx.compose.material.icons.rounded.Tv
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.rollandostudio.universaltvcast.BuildConfig
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.TvCast
import com.rollandostudio.universaltvcast.data.Backup
import com.rollandostudio.universaltvcast.data.Library
import com.rollandostudio.universaltvcast.lan.Catalog
import com.rollandostudio.universaltvcast.lan.Tmdb
import kotlinx.coroutines.launch
import com.rollandostudio.universaltvcast.core.R as CoreR

// Les réglages de l'appli : personnalisation, profils, sources, interrupteurs, sauvegarde, partager, à propos.

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsSheet(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val adBlock by Library.adBlock.collectAsState()
    val continuous by Library.continuousHls.collectAsState()
    var showStyle by remember { mutableStateOf(false) }
    if (showStyle) StyleSheet(onDismiss = { showStyle = false })
    var showLink by remember { mutableStateOf(false) }
    if (showLink) LinkTvSheet(onDismiss = { showLink = false })
    var showPc by remember { mutableStateOf(false) }
    if (showPc) LinkPcSheet(onDismiss = { showPc = false })
    var showProfiles by remember { mutableStateOf(false) }
    if (showProfiles) ProfilesSheet(onDismiss = { showProfiles = false })
    val kid by Profiles.isKid.collectAsState()
    AppSheet(onDismiss, title = stringResource(R.string.settings_title), edgeToEdge = true, gap = 0.dp) {
            item {
                // Personnalisation (pack soutien) : en tête, c'est la seule chose « jolie » des réglages.
                SettingRow(stringResource(R.string.style_title), sub = stringResource(R.string.style_sub), icon = Icons.Rounded.Palette) { showStyle = true }
            }
            // Profils de la famille : chacun son « Reprendre » ; un profil enfant ne voit que ce qui est de son âge.
            item { ProfileSettingsRow { showProfiles = true } }
            // Sources : ce que l'appli parcourt et cherche (sources ouvertes, abonnements, réseau) ; pas pour un enfant.
            if (!kid) item {
                SettingRow(stringResource(R.string.sources_title), sub = stringResource(R.string.sources_settings_sub), icon = Icons.Rounded.VideoLibrary) { onDismiss(); Nav.sources.value = true }
            }
            item {
                // Appli de la télé (Android TV / Google TV) : la relier pour qu'elle reçoive favoris, réseau et vidéos.
                SettingRow(stringResource(R.string.link_tv_title), sub = stringResource(R.string.link_tv_sub), icon = Icons.Rounded.Tv) { showLink = true }
            }
            item {
                // Tivicast pour ordinateur : le faire connaître (lien de téléchargement) et le relier.
                SettingRow(stringResource(R.string.link_pc_title), sub = stringResource(R.string.link_pc_sub), icon = Icons.Rounded.Computer) { showPc = true }
            }
            item {
                SwitchRow(stringResource(R.string.settings_adblock), stringResource(R.string.settings_adblock_sub), adBlock) {
                    Library.setAdBlock(it)
                }
            }
            item {
                SwitchRow(stringResource(R.string.settings_continuous), stringResource(R.string.settings_continuous_sub), continuous) {
                    TvCast.setContinuous(it)
                }
            }
            item {
                SettingRow(stringResource(R.string.settings_clear)) { Library.clearRecents() }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            item {
                val embed by Library.embedSubs.collectAsState()
                SwitchRow(stringResource(R.string.settings_embed), stringResource(R.string.settings_embed_sub), embed) {
                    Library.setEmbedSubs(it)
                }
            }
            item {
                // Affiches et vrais titres des vidéos du réseau : seul le titre nettoyé part vers l'annuaire de Stremio.
                var art by remember { mutableStateOf(Catalog.online) }
                SwitchRow(stringResource(R.string.settings_art), stringResource(R.string.settings_art_sub), art) {
                    art = it; Catalog.online = it
                    if (!it) Catalog.clear()
                }
            }
            item {
                val power by Library.powerSaver.collectAsState()
                SwitchRow(stringResource(R.string.settings_power), stringResource(R.string.settings_power_sub), power) {
                    Library.setPowerSaver(it)
                }
            }
            item {
                val smooth by Library.smoothSlides.collectAsState()
                SwitchRow(stringResource(R.string.settings_smooth_slides), stringResource(R.string.settings_smooth_slides_sub), smooth) {
                    Library.setSmoothSlides(it)
                }
            }
            item {
                val shake by Library.shakeHelp.collectAsState()
                SwitchRow(stringResource(R.string.settings_shake), stringResource(R.string.settings_shake_sub), shake) {
                    Library.setShakeHelp(it)
                }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            // Changer de téléphone sans compte ni serveur : tout dans un fichier, qu'on rouvre sur le nouveau.
            item { BackupRows() }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp)) }
            item {
                // Partager l'appli (standard des applis du studio) : la feuille de partage d'Android, avec le lien du store.
                val text = stringResource(R.string.share_text, BuildConfig.SHARE_URL)
                val title = stringResource(R.string.settings_share)
                SettingRow(title, sub = stringResource(R.string.settings_share_sub), icon = Icons.Rounded.Share) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    runCatching { context.startActivity(Intent.createChooser(send, title).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            // Noter l'appli (version Play) : toujours accessible ici, juste après « Partager ».
            if (StoreReview.AVAILABLE) item {
                val act = LocalActivity.current
                SettingRow(stringResource(R.string.settings_rate), sub = stringResource(R.string.settings_rate_sub), icon = Icons.Rounded.StarRate) { act?.let { StoreReview.openStore(it) } }
            }
            item {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(Gaps.stack)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(CoreR.drawable.ic_logo), null, Modifier.size(40.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(12.dp))
                        Column {
                            Text(stringResource(CoreR.string.app_name), style = MaterialTheme.typography.titleMedium)
                            Text(stringResource(R.string.about_version, BuildConfig.VERSION_NAME),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    Text(stringResource(R.string.about_body), style = MaterialTheme.typography.bodyMedium)
                    ContrechampAbout()
                    // Mention exigée par TMDB (affiches, titres et résumés des films) : son logo officiel, plus discret que
                    // celui de l'appli, et sa phrase officielle (en anglais) ; le logo mène à themoviedb.org.
                    if (Tmdb.enabled) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        val uri = LocalUriHandler.current
                        Image(painterResource(R.drawable.tmdb_logo), "TMDB",
                            Modifier.height(12.dp).clickable { runCatching { uri.openUri("https://www.themoviedb.org") } })
                        Text("Film and series data and images: TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB. Streaming availability: JustWatch.",
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            // La signature du studio : bien visible, c'est notre carte de visite (« qualité en guise de promo »).
            item {
                val open = {
                    runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://rollandostudio.com"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    }
                    Unit
                }
                Column(
                    Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 8.dp)
                        .clip(RoundedCornerShape(Radius.panel))
                        .background(MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.6f))
                        .clickable(role = Role.Button, onClick = open)
                        .padding(vertical = 22.dp, horizontal = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(stringResource(R.string.about_made_by), style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Spacer(Modifier.height(10.dp))
                    Image(
                        painterResource(CoreR.drawable.rollando_studio), "Rollando Studio",
                        Modifier.width(210.dp),
                    )
                    Spacer(Modifier.height(16.dp))
                    FilledTonalButton(onClick = open) { Text(stringResource(R.string.about_more)) }
                }
            }
        }
}

@Composable
private fun SwitchRow(title: String, sub: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    SwitchSetting(title, sub, checked, onChange = onChange)
}

/** « Sauvegarder mes données » / « Restaurer une sauvegarde » (fichier ZIP choisi par l'utilisateur). */
@Composable
private fun BackupRows() {
    val ctx = LocalContext.current
    val activity = LocalActivity.current
    val scope = rememberCoroutineScope()
    var restoreUri by remember { mutableStateOf<Uri?>(null) }
    fun toast(id: Int) = android.widget.Toast.makeText(ctx, id, android.widget.Toast.LENGTH_LONG).show()
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { Backup.export(ctx, uri) }.isSuccess
            }
            toast(if (ok) R.string.backup_done else R.string.backup_failed)
        }
    }
    val open = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> restoreUri = uri }
    val date = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()) }
    SettingRow(stringResource(R.string.backup_save), sub = stringResource(R.string.backup_save_sub), icon = Icons.Rounded.Save) {
        // Android 10 et plus : directement dans Téléchargements, sans ouvrir le sélecteur de fichiers. Sur un petit
        // téléphone, Android ferme l'appli pendant que le sélecteur est au premier plan : elle repartait de zéro.
        if (android.os.Build.VERSION.SDK_INT >= 29) scope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val values = android.content.ContentValues().apply {
                        put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME, "universal-tv-cast-$date.zip")
                        put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                        put(android.provider.MediaStore.MediaColumns.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS)
                    }
                    val uri = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                        ?: throw java.io.IOException("Téléchargements indisponible")
                    try { Backup.export(ctx, uri) } catch (e: Exception) { ctx.contentResolver.delete(uri, null, null); throw e }
                }.isSuccess
            }
            if (ok) toast(R.string.backup_done_downloads) else save.launch("universal-tv-cast-$date.zip")
        } else save.launch("universal-tv-cast-$date.zip")
    }
    SettingRow(stringResource(R.string.backup_restore), sub = stringResource(R.string.backup_restore_sub), icon = Icons.Rounded.Restore) { open.launch(arrayOf("application/zip", "application/octet-stream")) }
    restoreUri?.let { uri ->
        AlertDialog(
            onDismissRequest = { restoreUri = null },
            title = { Text(stringResource(R.string.backup_restore_title)) },
            text = { Text(stringResource(R.string.backup_restore_body)) },
            confirmButton = {
                TextButton(onClick = {
                    restoreUri = null
                    scope.launch {
                        val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                            runCatching { Backup.import(ctx, uri) }
                        }
                        if (r.isSuccess) activity?.let { Backup.restart(it) }
                        else toast(if (r.exceptionOrNull() is Backup.BadFile) R.string.backup_bad_file else R.string.backup_failed)
                    }
                }) { Text(stringResource(R.string.backup_restore_go)) }
            },
            dismissButton = { TextButton(onClick = { restoreUri = null }) { Text(stringResource(R.string.action_cancel)) } },
        )
    }
}
