package com.rollandostudio.universaltvcast.data

import android.content.Context
import com.rollandostudio.universaltvcast.util.objects
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Les profils de la famille : chacun son « Reprendre » et ses « vu ». Un profil enfant ne montre que ce qui est de
 * son âge (âge conseillé de TMDB ; inconnu : caché), sans les services de chaînes.
 *
 * Discret : sans profil ajouté, rien ne change (le profil de départ, sans nom, garde les réglages d'avant). La liste
 * est recopiée sur la télé reliée ; le profil choisi reste propre à chaque appareil.
 */
object Profiles {
    /**
     * [maxAge] : profil enfant, âge conseillé maximal (6, 10, 12, 16) ; null : profil adulte. [showUnknown] : profil
     * enfant, montrer aussi ce dont l'âge est inconnu (vidéos perso, fichiers non reconnus) ; caché par défaut.
     * [gone] : supprimé (pour la recopie). [at] : dernier changement, en millisecondes (0 : d'avant) ; entre le téléphone
     * et un PC relié, qui changent tous deux la liste, le plus récent gagne.
     */
    data class Profile(val id: String, val name: String, val maxAge: Int? = null, val color: Long = 0xFFFFB74D, val gone: Boolean = false,
                       val showUnknown: Boolean = false, val at: Long = 0) {
        val kid: Boolean get() = maxAge != null
    }

    /** Le profil de départ : ses données gardent les clés d'avant les profils. */
    const val MAIN = ""

    private lateinit var shared: android.content.SharedPreferences
    private lateinit var local: android.content.SharedPreferences
    private val _all = MutableStateFlow<List<Profile>>(emptyList())
    /** Profils ajoutés (le profil de départ n'y est pas) ; vide : pas de profils. */
    val all: StateFlow<List<Profile>> = _all
    private val _current = MutableStateFlow(MAIN)
    val current: StateFlow<String> = _current

    /** Appelés au changement de profil (historique, « vu »…) pour relire leurs données. */
    private val listeners = mutableListOf<() -> Unit>()
    fun onSwitch(f: () -> Unit) { synchronized(listeners) { listeners += f } }

    fun init(ctx: Context) {
        if (::shared.isInitialized) return
        shared = ctx.getSharedPreferences("profiles", Context.MODE_PRIVATE)
        local = ctx.getSharedPreferences("profile_here", Context.MODE_PRIVATE)
        setAll(read(shared.getString("list", "[]")!!).filter { !it.gone })
        setCurrent(local.getString("current", MAIN)!!.takeIf { it == MAIN || _all.value.any { p -> p.id == it } } ?: MAIN)
    }

    /**
     * Relit la liste et le profil choisi : après une recopie du téléphone appliquée au démarrage de la télé (les profils
     * ont été lus juste avant, par le fournisseur de contenu qui démarre avec le moteur).
     */
    fun reload() {
        if (!::shared.isInitialized) return
        setAll(read(shared.getString("list", "[]")!!).filter { !it.gone })
        setCurrent(local.getString("current", MAIN)!!.takeIf { it == MAIN || _all.value.any { p -> p.id == it } } ?: MAIN)
    }

    /**
     * Profil enfant choisi ? Un flux, pour que l'écran se refasse au changement de profil (lire [kid] pendant le dessin
     * ne le préviendrait pas). Tenu à jour à chaque changement de la liste ou du profil choisi.
     */
    private val _isKid = MutableStateFlow(false)
    val isKid: StateFlow<Boolean> = _isKid
    private fun setAll(l: List<Profile>) { _all.value = l; _isKid.value = kid }
    private fun setCurrent(id: String) { _current.value = id; _isKid.value = kid }

    /** Le profil choisi (null : celui de départ). */
    fun profile(): Profile? = _all.value.firstOrNull { it.id == _current.value }
    val kid: Boolean get() = profile()?.kid == true
    val maxAge: Int? get() = profile()?.maxAge

    /** Clé d'une donnée propre au profil choisi (« recents » → « recents:k3f… »). */
    fun key(base: String): String = if (_current.value == MAIN) base else "$base:${_current.value}"

    /**
     * Ce qui peut être montré au profil choisi : tout pour un adulte ; pour un enfant, l'âge connu et pas au-dessus, et
     * ce dont l'âge est inconnu seulement s'il l'a permis ([Profile.showUnknown]).
     */
    fun allows(age: Int?): Boolean {
        val p = profile() ?: return true
        val m = p.maxAge ?: return true
        return if (age == null || age < 0) p.showUnknown else age <= m
    }

    fun switchTo(id: String) {
        if (id == _current.value || (id != MAIN && _all.value.none { it.id == id })) return
        setCurrent(id)
        local.edit().putString("current", id).apply()
        synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
    }

    fun add(name: String, maxAge: Int?, showUnknown: Boolean = false): Profile {
        val colors = listOf(0xFF4FC3F7, 0xFF81C784, 0xFFF06292, 0xFFBA68C8, 0xFFFFD54F, 0xFF4DB6AC)
        val p = Profile(java.util.UUID.randomUUID().toString().take(8), name.trim().take(30), maxAge, colors[_all.value.size % colors.size], showUnknown = showUnknown && maxAge != null, at = System.currentTimeMillis())
        save(raw() + p)
        return p
    }

    fun edit(id: String, name: String, maxAge: Int?, showUnknown: Boolean = false) = save(raw().map {
        if (it.id == id) it.copy(name = name.trim().take(30), maxAge = maxAge, showUnknown = showUnknown && maxAge != null, at = System.currentTimeMillis()) else it
    })

    /** Supprime un profil (ses « vu » et son historique partent avec lui). */
    fun remove(id: String) {
        if (_current.value == id) switchTo(MAIN)
        save(raw().map { if (it.id == id) it.copy(gone = true, at = System.currentTimeMillis()) else it })
    }

    private fun raw() = read(shared.getString("list", "[]")!!)

    private fun save(list: List<Profile>) {
        shared.edit().putString("list", write(list)).apply()
        setAll(list.filter { !it.gone })
    }

    /** La liste enregistrée (avec les profils supprimés), pour l'autre appareil. */
    fun listJson(): String = if (::shared.isInitialized) shared.getString("list", "[]")!! else "[]"

    /** Téléphone : les profils créés sur la télé ou sur un PC relié (ou supprimés) rejoignent la liste. */
    fun mergeFrom(json: String) {
        if (!::shared.isInitialized) return
        save(read(mergeJson(listJson(), json)))
        if (_current.value != MAIN && _all.value.none { it.id == _current.value }) switchTo(MAIN)
    }

    /**
     * Deux listes (téléphone et télé, ou PC) en une : tous les profils, un supprimé l'est partout ; sinon le changement le
     * plus récent gagne, et à égalité (listes d'avant la date) celui de [b].
     */
    fun mergeJson(a: String?, b: String?): String {
        val x = read(a ?: "[]"); val y = read(b ?: "[]")
        val out = LinkedHashMap<String, Profile>()
        (x + y).forEach { p ->
            val o = out[p.id]
            out[p.id] = when {
                o == null -> p
                p.gone || o.gone -> o.copy(gone = true, at = maxOf(o.at, p.at))
                p.at >= o.at -> p
                else -> o
            }
        }
        return write(out.values.toList())
    }

    private fun read(json: String): List<Profile> = runCatching {
        val a = JSONArray(json)
        a.objects().map { o ->
            Profile(o.getString("id"), o.optString("name"), o.optInt("age", -1).takeIf { it >= 0 }, o.optLong("color", 0xFFFFB74D), o.optBoolean("gone"), o.optBoolean("unknown"), o.optLong("at"))
        }
    }.getOrDefault(emptyList())

    private fun write(list: List<Profile>) = JSONArray(list.map { p ->
        JSONObject().put("id", p.id).put("name", p.name).put("age", p.maxAge ?: -1).put("color", p.color).put("gone", p.gone).put("unknown", p.showUnknown).put("at", p.at)
    }).toString()

    /**
     * Âge conseillé d'une classification, quel que soit le pays : « 12 », « -12 », « FSK 16 », « PG-13 », « TV-14 »,
     * « TP », « U », « G » (tous publics : 0), « PG » (7), « R », « TV-MA » (17)… null : inconnu.
     */
    fun ageOf(cert: String?): Int? {
        val c = cert?.trim()?.uppercase() ?: return null
        if (c.isEmpty() || c in setOf("NR", "NOT RATED", "UNRATED", "E", "EXEMPT")) return null
        when (c) {
            "TP", "U", "G", "TV-G", "TV-Y", "AL", "T", "L", "ATP", "TOUS PUBLICS", "A", "ALL", "BTL", "S", "K-3" -> return 0
            "PG", "TV-PG", "TV-Y7", "TV-Y7-FV", "UC", "M" -> return 7
            "R", "TV-MA", "NC-17", "MA15+" -> return 17
            "X", "XXX", "R18+", "R21" -> return 18
        }
        return Regex("(\\d{1,2})").find(c)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 0..21 }
    }
}
