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
 * Discret : sans profil ajouté, rien ne change (le profil de départ, « Principal », garde les réglages d'avant ; on
 * peut lui donner un nom, une couleur, ou en faire un profil enfant, comme aux autres : [main]). La liste et le profil de
 * départ sont recopiés sur la télé reliée et mis en commun avec un PC relié ; le profil choisi reste propre à chaque
 * appareil.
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

    /** Couleurs qu'on peut choisir : celle de l'appli, puis celles données aux nouveaux profils (mêmes sur le PC). */
    private val NEXT = listOf(0xFF4FC3F7, 0xFF81C784, 0xFFF06292, 0xFFBA68C8, 0xFFFFD54F, 0xFF4DB6AC)
    val COLORS = listOf(0xFFFFB74D) + NEXT

    /** Le profil de départ tel qu'à l'origine : sans nom (« Principal »), couleur de l'appli (0), adulte. */
    private val PLAIN = Profile(MAIN, "", color = 0)
    private val _main = MutableStateFlow(PLAIN)
    /** Le profil de départ : nom (vide : « Principal »), couleur (0 : celle de l'appli), enfant ou pas. */
    val main: StateFlow<Profile> = _main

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
        setMain(readMain(shared.getString("main", null)))
        setCurrent(local.getString("current", MAIN)!!.takeIf { it == MAIN || _all.value.any { p -> p.id == it } } ?: MAIN)
    }

    /**
     * Relit la liste et le profil choisi : après une recopie du téléphone appliquée au démarrage de la télé (les profils
     * ont été lus juste avant, par le fournisseur de contenu qui démarre avec le moteur).
     */
    fun reload() {
        if (!::shared.isInitialized) return
        setAll(read(shared.getString("list", "[]")!!).filter { !it.gone })
        setMain(readMain(shared.getString("main", null)))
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
    private fun setMain(p: Profile) { _main.value = p; _isKid.value = kid }

    /** Le profil choisi (null : celui de départ, voir [main]). */
    fun profile(): Profile? = _all.value.firstOrNull { it.id == _current.value }
    /** Le profil choisi, celui de départ compris. */
    private fun chosen(): Profile = profile() ?: _main.value
    val kid: Boolean get() = chosen().kid
    val maxAge: Int? get() = chosen().maxAge
    /** Des profils à montrer : un profil ajouté, ou celui de départ modifié. */
    val any: Boolean get() = _all.value.isNotEmpty() || _main.value.copy(at = 0) != PLAIN

    /** Le nom d'un profil, celui de départ compris (vide : [default], « Principal » dans la langue de l'appareil). */
    fun nameOf(id: String, default: String): String =
        (if (id == MAIN) _main.value.name else _all.value.firstOrNull { it.id == id }?.name).orEmpty().ifBlank { default }

    /** Clé d'une donnée propre au profil choisi (« recents » → « recents:k3f… »). */
    fun key(base: String): String = if (_current.value == MAIN) base else "$base:${_current.value}"

    /**
     * Ce qui peut être montré au profil choisi : tout pour un adulte ; pour un enfant, l'âge connu et pas au-dessus, et
     * ce dont l'âge est inconnu seulement s'il l'a permis ([Profile.showUnknown]).
     */
    fun allows(age: Int?): Boolean {
        val p = chosen()
        val m = p.maxAge ?: return true
        return if (age == null || age < 0) p.showUnknown else age <= m
    }

    fun switchTo(id: String) {
        if (id == _current.value || (id != MAIN && _all.value.none { it.id == id })) return
        setCurrent(id)
        local.edit().putString("current", id).apply()
        synchronized(listeners) { listeners.toList() }.forEach { runCatching { it() } }
    }

    /** Ajoute un profil ; [color] 0 : la suivante de la liste. */
    fun add(name: String, maxAge: Int?, showUnknown: Boolean = false, color: Long = 0): Profile {
        val p = Profile(java.util.UUID.randomUUID().toString().take(8), name.trim().take(30), maxAge, color.takeIf { it != 0L } ?: NEXT[_all.value.size % NEXT.size],
            showUnknown = showUnknown && maxAge != null, at = System.currentTimeMillis())
        save(raw() + p)
        return p
    }

    /**
     * Modifie un profil ; [color] 0 : la même. Le profil de départ ([MAIN]) aussi : son nom peut rester vide
     * (« Principal »), sa couleur revenir à celle de l'appli (0) ; il ne se supprime pas.
     */
    fun edit(id: String, name: String, maxAge: Int?, showUnknown: Boolean = false, color: Long = 0) {
        val now = System.currentTimeMillis()
        if (id == MAIN) return saveMain(Profile(MAIN, name.trim().take(30), maxAge, color, showUnknown = showUnknown && maxAge != null, at = now))
        save(raw().map {
            if (it.id == id) it.copy(name = name.trim().take(30), maxAge = maxAge, showUnknown = showUnknown && maxAge != null, at = now,
                color = color.takeIf { c -> c != 0L } ?: it.color) else it
        })
    }

    private fun saveMain(p: Profile) {
        shared.edit().putString("main", writeMain(p)).apply()
        setMain(p)
    }

    /** Le profil de départ, pour l'autre appareil (recopié sur la télé avec la liste, donné au PC). */
    fun mainJson(): String = writeMain(_main.value)

    /** Le profil de départ reçu d'un PC relié : pris s'il a changé plus récemment qu'ici. */
    fun mainFrom(json: String) {
        if (!::shared.isInitialized) return
        val p = readMain(json)
        if (p.at > _main.value.at) saveMain(p)
    }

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

    /** Le profil de départ, au format d'un profil de la liste (sans identifiant) ; illisible ou absent : tel qu'à l'origine. */
    fun readMain(json: String?): Profile = runCatching {
        val o = JSONObject(json ?: return PLAIN)
        val age = o.optInt("age", -1).takeIf { it >= 0 }
        Profile(MAIN, o.optString("name").trim().take(30), age, o.optLong("color", 0), false, o.optBoolean("unknown") && age != null, o.optLong("at"))
    }.getOrDefault(PLAIN)

    fun writeMain(p: Profile): String =
        JSONObject().put("name", p.name).put("age", p.maxAge ?: -1).put("color", p.color).put("unknown", p.showUnknown).put("at", p.at).toString()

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
