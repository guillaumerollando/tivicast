package com.rollandostudio.universaltvcast.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import com.rollandostudio.universaltvcast.BuildConfig
import com.rollandostudio.universaltvcast.R
import com.rollandostudio.universaltvcast.cast.CastState

/** « Signaler un problème » : ouvre l'appli e-mail avec quelques infos utiles. Rien n'est envoyé sans l'utilisateur. */
object Report {
    private const val TO = "support@rollandostudio.com"

    fun send(ctx: Context, s: CastState) {
        val tv = s.renderer?.let { listOfNotNull(it.name, it.manufacturer, it.model).distinct().joinToString(" · ") } ?: "—"
        val last = s.notice?.let { n -> if (n.arg != null) ctx.getString(n.res, n.arg) else ctx.getString(n.res) } ?: "—"
        val source = s.media?.let { m -> listOfNotNull(m.sourceApp, m.host).joinToString(" · ").ifEmpty { "—" } } ?: "—"
        val body = buildString {
            append(ctx.getString(R.string.report_intro)).append("\n\n\n\n—\n")
            append("Tivicast ").append(BuildConfig.VERSION_NAME).append("\n")
            append("Android ").append(Build.VERSION.RELEASE).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n")
            append("TV : ").append(tv).append("\n")
            append("Source : ").append(source).append("\n")
            // Chaînes et directs : l'adresse du flux (sans ses paramètres) dit d'où vient la chaîne (6ter saccadée sur
            // une LG : il fallait savoir laquelle des listes la donnait).
            s.media?.takeIf { s.isHls || s.live }?.let { append("Flux : ").append(it.url.substringBefore('?').take(160)).append("\n") }
            append("État : ").append(s.phase).append(if (s.isHls) " · HLS" + (if (s.continuous) " continu" else " direct") else "").append("\n")
            append("Dernier message : ").append(last).append("\n")
            // Fermetures et dernier plantage (gardés sur le téléphone seulement) : de quoi comprendre un plantage à distance.
            append(runCatching { com.rollandostudio.universaltvcast.data.CrashLog.report(ctx) }.getOrDefault(""))
            // Journal de l'Ambiance (envoi, réponse de la télé en DLNA ou Google Cast, pistes trouvées) : une télé qu'on
            // ne peut pas essayer soi-même se comprend par là.
            com.rollandostudio.universaltvcast.cast.AmbLog.tail(60).takeIf { it.isNotBlank() }?.let { append("Journal de l'Ambiance :\n").append(it).append("\n") }
        }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(TO))
            // Sujet fixe, non traduit : la routine qui trie la boîte du studio repère « [Bug] ».
            putExtra(Intent.EXTRA_SUBJECT, "[Bug] Tivicast " + BuildConfig.VERSION_NAME)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        // Aucune appli de mail : l'adresse est copiée, pour l'écrire depuis où l'on veut.
        runCatching { ctx.startActivity(i) }.onFailure {
            val cb = ctx.getSystemService(android.content.ClipboardManager::class.java)
            cb?.setPrimaryClip(android.content.ClipData.newPlainText("email", TO))
            android.widget.Toast.makeText(ctx, ctx.getString(R.string.report_no_mail, TO), android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** « Signaler ce site » : la vidéo d'une page n'a pas été repérée ; l'adresse nous permet de la rendre compatible. */
    fun site(ctx: Context, pageUrl: String, details: String = "") {
        val host = runCatching { Uri.parse(pageUrl).host?.removePrefix("www.") }.getOrNull().orEmpty()
        val body = buildString {
            append(ctx.getString(R.string.report_site_intro)).append("\n\n\n\n—\n")
            append("Page : ").append(pageUrl).append("\n")
            append(details)
            append("Tivicast ").append(BuildConfig.VERSION_NAME).append("\n")
            append("Android ").append(Build.VERSION.RELEASE).append(" · ").append(Build.MANUFACTURER).append(' ').append(Build.MODEL).append("\n")
        }
        val i = Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:")).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(TO))
            putExtra(Intent.EXTRA_SUBJECT, "[Site] $host · Tivicast " + BuildConfig.VERSION_NAME)
            putExtra(Intent.EXTRA_TEXT, body)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { ctx.startActivity(i) }.onFailure {
            val cb = ctx.getSystemService(android.content.ClipboardManager::class.java)
            cb?.setPrimaryClip(android.content.ClipData.newPlainText("email", TO))
            android.widget.Toast.makeText(ctx, ctx.getString(R.string.report_no_mail, TO), android.widget.Toast.LENGTH_LONG).show()
        }
    }
}
