package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Look
import org.json.JSONObject

/**
 * La personnalisation (couleur d'accent et noir intégral) en commun avec un PC relié (POST /v1/look) : la même sur le
 * téléphone et dans la fenêtre du PC. Chacun garde la date de son dernier choix ; le plus récent gagne (le téléphone à
 * égalité). Elle ne s'applique qu'avec le pack soutien, de chaque côté ; sans lui, elle est gardée sans effet.
 */
internal object PcLook {
    fun request(accent: Look.Accent, oled: Boolean, at: Long): JSONObject =
        JSONObject().put("accent", accent.name.lowercase()).put("oled", oled).put("at", at)

    /** Ce que le PC a choisi : (couleur, noir intégral, date), à reprendre ; null s'il n'est pas plus récent qu'ici. */
    data class Choice(val accent: Look.Accent?, val oled: Boolean, val at: Long)

    fun newer(reply: JSONObject, localAt: Long): Choice? {
        if (!reply.has("at")) return null
        val at = reply.optLong("at")
        if (at <= localAt) return null
        // Couleur inconnue (PC plus récent que l'appli) : on garde la sienne, on prend le reste.
        val accent = Look.Accent.entries.firstOrNull { it.name.equals(reply.optString("accent"), ignoreCase = true) }
        return Choice(accent, reply.optBoolean("oled"), at)
    }
}
