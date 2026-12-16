package com.rollandostudio.universaltvcast.tv

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.material.icons.rounded.BugReport
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

/**
 * Les 4 incontournables du studio (`Gestion de projet/standard-incontournables.md`), version télé : la télé n'a ni
 * appli de mail ni feuille de partage, alors « Partager » et « Signaler un problème » montrent un QR code à viser avec
 * le téléphone (le mail s'y ouvre tout prêt, avec les infos de la télé) ; « Noter » ouvre la fiche du Play Store de la
 * télé (QR code sans Play Store) ; tout en bas, la version et la signature Rollando Studio. Plus la mention TMDB.
 */
@Composable
fun AboutSection(show: (Qr) -> Unit) {
    val ctx = LocalContext.current
    val store = "https://play.google.com/store/apps/details?id=" + ctx.packageName
    Text(stringResource(R.string.about_title_tv), style = MaterialTheme.typography.titleLarge, modifier = Modifier.padding(top = 18.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        Pill(Icons.Rounded.Share, stringResource(R.string.settings_share)) {
            show(Qr(ctx.getString(R.string.settings_share), ctx.getString(R.string.settings_share_sub), store))
        }
        Pill(Icons.Rounded.Star, stringResource(R.string.settings_rate)) {
            val market = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + ctx.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (runCatching { ctx.startActivity(market) }.isFailure)
                show(Qr(ctx.getString(R.string.settings_rate), ctx.getString(R.string.settings_rate_sub), store))
        }
        Pill(Icons.Rounded.BugReport, stringResource(R.string.help_report)) {
            show(Qr(ctx.getString(R.string.help_report), ctx.getString(R.string.tv_report_sub), reportMailto(ctx), shown = TO))
        }
    }
    // La signature du studio, et la version juste au-dessus.
    Text(stringResource(R.string.app_name) + " · " + stringResource(R.string.about_version, versionName(ctx)),
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 26.dp))
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
        Column {
            Text(stringResource(R.string.about_made_by), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Image(painterResource(R.drawable.rollando_studio), "Rollando Studio", Modifier.padding(top = 8.dp).width(190.dp))
        }
        Pill(null, stringResource(R.string.about_more)) {
            show(Qr(ctx.getString(R.string.about_more), "rollandostudio.com", "https://rollandostudio.com"))
        }
    }
    Row(Modifier.padding(top = 18.dp, bottom = 40.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Image(painterResource(R.drawable.tmdb_logo), "TMDB", Modifier.height(12.dp))
        Text("Film and series data and images: TMDB. This product uses the TMDB API but is not endorsed or certified by TMDB.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Ce qu'un QR code montre : un titre, une phrase, le lien encodé, et le texte lisible dessous ([shown], sinon le lien). */
data class Qr(val title: String, val sub: String, val link: String, val shown: String = link.removePrefix("https://"))

/** Le QR code par-dessus l'écran ; Retour ou OK le ferme. */
@Composable
fun QrDialog(q: Qr, close: () -> Unit) {
    BackHandler { close() }
    val bmp = remember(q.link) { qr(q.link, 640) }
    val ok = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { ok.requestFocus() } }
    Box(Modifier.fillMaxSize().zIndex(5f).background(Color.Black.copy(alpha = 0.7f)), contentAlignment = Alignment.Center) {
        Row(Modifier.clip(RoundedCornerShape(28.dp)).background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(36.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(36.dp)) {
            Box(Modifier.clip(RoundedCornerShape(16.dp)).background(Color.White).padding(14.dp)) {
                Image(bmp.asImageBitmap(), q.shown, Modifier.size(240.dp))
            }
            Column(Modifier.width(380.dp)) {
                Text(q.title, style = MaterialTheme.typography.headlineSmall)
                Text(q.sub, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 10.dp))
                Text(stringResource(R.string.tv_scan), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 22.dp))
                Text(q.shown, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp))
                Box(Modifier.padding(top = 24.dp)) { Pill(null, stringResource(android.R.string.ok), Modifier.focusRequester(ok)) { close() } }
            }
        }
    }
}

private const val TO = "support@rollandostudio.com"

/** Le mail de signalement, prérempli (sujet trié par la routine du studio, infos utiles, rien de personnel). */
private fun reportMailto(ctx: Context): String {
    val body = ctx.getString(R.string.report_intro) + "\n\n\n—\nTivicast " + versionName(ctx) + " (télé)\n" +
        "Android " + Build.VERSION.RELEASE + " · " + Build.MANUFACTURER + " " + Build.MODEL + "\n" +
        "Langue : " + java.util.Locale.getDefault().toLanguageTag()
    return "mailto:" + TO + "?subject=" + Uri.encode("[Bug] Tivicast " + versionName(ctx)) + "&body=" + Uri.encode(body)
}

private fun versionName(ctx: Context): String =
    runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty()

/** Un QR code en noir sur blanc, [size] pixels de côté. */
private fun qr(text: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 0))
    val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) 0xFF000000.toInt() else 0xFFFFFFFF.toInt() }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}
