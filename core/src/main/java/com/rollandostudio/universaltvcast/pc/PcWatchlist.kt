package com.rollandostudio.universaltvcast.pc

import com.rollandostudio.universaltvcast.data.Watchlist
import org.json.JSONArray
import org.json.JSONObject

/**
 * « À voir » en commun avec un PC relié (POST /v1/watchlist) : le téléphone donne toutes ses listes (une par profil,
 * retraits compris), le PC les réunit avec les siennes et rend toutes ses listes, que le téléphone réunit de même
 * ([Watchlist.mergeAll]). Le protocole parle en profils (« » : celui de départ) ; le téléphone, en clés de préférences
 * (« list », « list:<profil> »).
 */
internal object PcWatchlist {
    /** Les listes du téléphone ([Watchlist.allJson] : clé → liste en JSON) pour le PC. */
    fun request(all: JSONObject): JSONObject {
        val lists = JSONObject()
        all.keys().forEach { k ->
            val profile = profileOf(k) ?: return@forEach
            lists.put(profile, runCatching { JSONArray(all.getString(k)) }.getOrDefault(JSONArray()))
        }
        return JSONObject().put("lists", lists)
    }

    /** Les listes rendues par le PC, en clés du téléphone, à réunir ([Watchlist.mergeAll]) ; null : réponse sans listes. */
    fun merged(reply: JSONObject): JSONObject? {
        val lists = reply.optJSONObject("lists") ?: return null
        val out = JSONObject()
        lists.keys().forEach { p ->
            if (!PROFILE.matches(p)) return@forEach
            lists.optJSONArray(p)?.let { out.put(if (p.isEmpty()) Watchlist.KEY else "${Watchlist.KEY}:$p", it.toString()) }
        }
        return out
    }

    private val PROFILE = Regex("[A-Za-z0-9_-]{0,40}")

    private fun profileOf(key: String): String? = when {
        key == Watchlist.KEY -> ""
        key.startsWith(Watchlist.KEY + ":") -> key.removePrefix(Watchlist.KEY + ":").takeIf { PROFILE.matches(it) }
        else -> null
    }
}
