package com.rollandostudio.universaltvcast.data

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Dernier plantage de l'appli, et pourquoi Android l'a fermée les dernières fois (manque de mémoire, plantage,
 * blocage). Gardé sur le téléphone seulement, et joint au mail « Signaler un problème » : sans cela, un plantage sur
 * le téléphone de quelqu'un d'autre (sauvegarde qui ferme l'appli sur un petit téléphone, décembre 2026) ne laisse
 * aucune trace. Rien n'est envoyé ailleurs.
 */
object CrashLog {
    private lateinit var file: File

    fun install(ctx: Context) {
        file = File(ctx.filesDir, "dernier-plantage.txt")
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val trace = e.stackTraceToString().take(6000)
                file.writeText("${stamp(System.currentTimeMillis())} · fil ${t.name}\n$trace")
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** Texte pour le rapport : fermetures récentes vues par Android (API 30+), puis le dernier plantage. */
    fun report(ctx: Context): String = buildString {
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val am = ctx.getSystemService(ActivityManager::class.java)
            val exits = am.getHistoricalProcessExitReasons(ctx.packageName, 0, 4)
            if (exits.isNotEmpty()) append("Fermetures récentes :\n")
            for (x in exits) {
                append("- ").append(stamp(x.timestamp)).append(" · ").append(reason(x.reason))
                x.description?.takeIf { it.isNotBlank() }?.let { append(" · ").append(it.take(120)) }
                append(" · mémoire ").append(x.pss / 1024).append(" Mo\n")
            }
        }
        if (::file.isInitialized && file.exists()) {
            append("Dernier plantage :\n").append(runCatching { file.readText() }.getOrDefault("").take(3000)).append('\n')
        }
        val am = ctx.getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        append("Mémoire du téléphone : ").append(mi.totalMem / (1024 * 1024)).append(" Mo, libre ")
            .append(mi.availMem / (1024 * 1024)).append(" Mo").append(if (am.isLowRamDevice) " (petit téléphone)" else "").append('\n')
    }

    private fun reason(r: Int): String = when (r) {
        ApplicationExitInfo.REASON_LOW_MEMORY -> "manque de mémoire"
        ApplicationExitInfo.REASON_CRASH -> "plantage"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "plantage (natif)"
        ApplicationExitInfo.REASON_ANR -> "blocage (ANR)"
        ApplicationExitInfo.REASON_EXIT_SELF -> "fermée par l'appli"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "fermée par l'utilisateur"
        ApplicationExitInfo.REASON_SIGNALED -> "arrêtée par le système"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "trop de ressources"
        else -> "raison $r"
    }

    private fun stamp(t: Long) = SimpleDateFormat("dd/MM HH:mm:ss", Locale.FRANCE).format(Date(t))
}
