package com.rollandostudio.universaltvcast.cast

import android.content.Context
import java.io.File

/**
 * Petit journal de l'Ambiance (et des flux en direct), gardé par l'appli : départ, télé branchée ou débranchée,
 * retards rattrapés, relances, arrêt. Le journal d'Android ne suffit pas : sur certains téléphones (Xiaomi), le
 * système y écrit une ligne à chaque image dessinée et n'en garde que quelques minutes.
 * Fichier : Android/data/<appli>/files/ambiance-journal.txt (lisible par adb), 256 Ko au plus (l'ancien gardé à côté).
 */
object AmbLog {
    @Volatile private var file: File? = null
    private val time = java.text.SimpleDateFormat("MM-dd HH:mm:ss", java.util.Locale.ROOT)

    fun init(ctx: Context) {
        file = runCatching { File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "ambiance-journal.txt") }.getOrNull()
    }

    /** Les [n] dernières lignes (pour le mail « Signaler un problème »). */
    @Synchronized fun tail(n: Int): String = runCatching { file?.readLines()?.takeLast(n)?.joinToString("\n") }.getOrNull().orEmpty()

    @Synchronized fun add(msg: String) {
        val f = file ?: return
        runCatching {
            if (f.length() > 256 * 1024) { File(f.parentFile, "ambiance-journal-ancien.txt").delete(); f.renameTo(File(f.parentFile, "ambiance-journal-ancien.txt")) }
            f.appendText("${time.format(java.util.Date())}  $msg\n")
        }
    }
}
