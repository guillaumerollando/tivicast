package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.rollandostudio.universaltvcast.core.BuildConfig
import java.security.MessageDigest

/**
 * Qui a le droit de lire la liste des titres disponibles ([TitlesProvider]) : seulement Contrechamp, reconnu à son
 * nom de paquet ET à l'empreinte SHA-256 de son certificat de signature. Pas de permission « signature » : avec
 * Play App Signing, chaque appli a sa propre clé.
 */
object Callers {
    const val CONTRECHAMP = "com.rollandostudio.contrechamp"

    /**
     * Clés de signature de Contrechamp sur Google Play (Play App Signing, lues dans la Play Console le 2026-12-18,
     * `~/Dev/Infra/projets/contrechamp.md`) : la clé actuelle, et la précédente qui signe encore pour les anciens Android.
     */
    private val CONTRECHAMP_PLAY = listOf(
        "1E:63:4C:14:02:37:BB:4E:95:25:71:3D:09:6E:DB:38:77:FB:3D:24:1D:D4:30:24:59:EA:EE:98:37:2F:BC:86",
        "83:20:A9:2F:4C:6D:CE:52:7E:51:83:96:EE:24:55:75:F6:8E:51:B7:BB:29:AD:DB:78:18:71:B1:E7:09:E1:21",
    )
    /** Clé d'envoi de Contrechamp (`contrechamp-upload.jks`) : ses versions de release installées à la main. */
    private const val CONTRECHAMP_UPLOAD = "E9:C1:AA:42:AB:59:5C:0F:8E:F9:1E:D6:F9:7A:82:68:DA:BA:C0:5A:98:42:C1:FE:84:00:5A:3E:28:C7:DD:65"
    /**
     * Clé de debug des modèles React Native / Expo, avec laquelle Contrechamp est construit en local. Elle est
     * publique (n'importe qui peut signer avec) : acceptée seulement par les versions de débogage d'UTC.
     */
    private const val CONTRECHAMP_DEBUG = "FA:C6:17:45:DC:09:03:78:6F:B9:ED:E6:2A:96:2B:39:9F:73:48:F0:BB:6F:89:9B:83:32:66:75:91:03:3B:9C"

    /**
     * Les empreintes acceptées (format « AB:CD:… ») : Play App Signing, clé d'envoi, debug (celle-ci en débogage
     * seulement).
     */
    val ALLOWED_SHA256: Set<String> = allowed(BuildConfig.DEBUG)

    fun allowed(debug: Boolean): Set<String> =
        (CONTRECHAMP_PLAY + CONTRECHAMP_UPLOAD + listOfNotNull(CONTRECHAMP_DEBUG.takeIf { debug }))
            .filter { it.isNotBlank() }.map { it.uppercase() }.toSet()

    /** « AB:CD:… » : l'empreinte SHA-256 d'un certificat, comme l'écrivent keytool et la Play Console. */
    fun sha256(cert: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(cert).joinToString(":") { "%02X".format(it) }

    /** Tous les certificats présentés ([certs], octets bruts) sont dans [allowed] ; aucun certificat : refusé. */
    fun trusted(certs: List<ByteArray>, allowed: Set<String>): Boolean =
        certs.isNotEmpty() && allowed.isNotEmpty() && certs.all { sha256(it) in allowed }

    /** Les certificats actuels du paquet [pkg] (null : pas installé ou illisible). */
    @Suppress("DEPRECATION")
    fun certificates(ctx: Context, pkg: String): List<ByteArray>? = runCatching {
        val pm = ctx.packageManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val info = pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo ?: return null
            // Plusieurs signataires : tous ; sinon le certificat actuel (le dernier de l'historique de rotation).
            if (info.hasMultipleSigners()) info.apkContentsSigners.map { it.toByteArray() }
            else listOfNotNull(info.signingCertificateHistory?.lastOrNull()?.toByteArray())
        } else pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES).signatures?.map { it.toByteArray() }
    }.getOrNull()

    /** Contrechamp est installé (pour « Voir dans Contrechamp » : sinon sa page du Play Store). */
    fun installed(ctx: Context, pkg: String = CONTRECHAMP): Boolean =
        runCatching { ctx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
}
