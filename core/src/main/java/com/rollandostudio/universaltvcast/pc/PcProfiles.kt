package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Profiles
import org.json.JSONArray
import org.json.JSONObject

/**
 * Les profils de la famille en commun avec un PC relié (POST /v1/profiles) : le téléphone donne toute sa liste (supprimés
 * compris, comme il la recopie sur sa télé) et le profil qu'il a choisi ; le PC rend les deux listes réunies. Le profil
 * choisi reste propre à chaque appareil ; le PC range l'historique de ce téléphone dans le profil qu'il a choisi, sauf si
 * on lui en a fixé un dans les réglages du PC.
 */
internal object PcProfiles {
    fun request(list: String, current: String): JSONObject =
        JSONObject().put("profiles", runCatching { JSONArray(list) }.getOrDefault(JSONArray())).put("current", current)

    /** La liste réunie rendue par le PC, à reprendre ([Profiles.mergeFrom]) ; null : réponse sans liste. */
    fun merged(reply: JSONObject): String? = reply.optJSONArray("profiles")?.toString()

    /**
     * L'historique d'un autre profil que celui de départ ne s'échange qu'avec un PC qui connaît les profils : un PC d'avant
     * le mettrait dans son unique historique, mêlé à celui de tout le monde.
     */
    fun canShareHistory(current: String, pcKnowsProfiles: Boolean) = current == Profiles.MAIN || pcKnowsProfiles
}
