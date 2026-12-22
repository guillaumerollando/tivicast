package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Profiles
import org.json.JSONArray
import org.json.JSONObject

/**
 * Les profils de la famille en commun avec un PC relié (POST /v1/profiles) : le téléphone donne toute sa liste (supprimés
 * compris, comme il la recopie sur sa télé), son profil de départ (nom, couleur, enfant) et le profil qu'il a choisi ; le
 * PC rend les listes réunies et le profil de départ le plus récent. Un téléphone, c'est un profil : le PC range son
 * historique dans celui qu'il a choisi. On peut le changer depuis le PC : la réponse donne alors « switch », le profil sur
 * lequel passer.
 */
internal object PcProfiles {
    fun request(list: String, current: String, main: String? = null): JSONObject =
        JSONObject().put("profiles", runCatching { JSONArray(list) }.getOrDefault(JSONArray())).put("current", current)
            .apply { main?.let { m -> runCatching { JSONObject(m) }.getOrNull()?.let { put("main", it) } } }

    /** La liste réunie rendue par le PC, à reprendre ([Profiles.mergeFrom]) ; null : réponse sans liste. */
    fun merged(reply: JSONObject): String? = reply.optJSONArray("profiles")?.toString()

    /** Le profil de départ rendu par le PC, à reprendre s'il est plus récent ([Profiles.mainFrom]) ; null : PC qui ne le donne pas. */
    fun main(reply: JSONObject): String? = reply.optJSONObject("main")?.toString()

    /**
     * Le profil sur lequel le PC demande à ce téléphone de passer (choisi dans ses réglages), s'il en demande un et qu'il
     * existe ici ([known] : les profils connus après la reprise de la liste) ; null : rien à faire.
     */
    fun switchTo(reply: JSONObject, current: String, known: Set<String>): String? {
        if (!reply.has("switch") || reply.isNull("switch")) return null
        val id = reply.optString("switch")
        return id.takeIf { it != current && (it == Profiles.MAIN || it in known) }
    }

    /**
     * L'historique d'un autre profil que celui de départ ne s'échange qu'avec un PC qui connaît les profils : un PC d'avant
     * le mettrait dans son unique historique, mêlé à celui de tout le monde.
     */
    fun canShareHistory(current: String, pcKnowsProfiles: Boolean) = current == Profiles.MAIN || pcKnowsProfiles
}
