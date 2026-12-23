package com.rollandostudio.universaltvcast.cast

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.util.Log
import androidx.annotation.StringRes
import com.rollandostudio.universaltvcast.core.R
import com.rollandostudio.universaltvcast.data.Look
import com.rollandostudio.universaltvcast.data.Supporter
import com.rollandostudio.universaltvcast.dlna.Dlna
import com.rollandostudio.universaltvcast.dlna.Renderer
import com.rollandostudio.universaltvcast.net.Http
import com.rollandostudio.universaltvcast.util.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * Mode Ambiance (pack soutien) : la télé devient un cadre vivant. De belles photos défilent sans fin, en plein écran,
 * avec un fondu lent et un zoom très doux, l'heure par-dessus, et une radio en fond si on veut. Le tout en une
 * seule vidéo en direct ([SlideStream]) : la télé la lit comme un film (DLNA ou Google Cast).
 *
 * Photos : celles du téléphone (choisies dans la Personnalisation), ou des photos libres de Wikimedia Commons
 * (images de qualité, choisies par la communauté), créditées dans un coin comme leur licence le demande.
 * Radio : l'annuaire libre Radio Browser ([Radio]). Rien n'est envoyé d'autre que le thème ou le style demandé.
 */
object Ambiance {
    private const val TAG = "TvCastAmbiance"
    private const val UA = Http.APP_UA

    /** Thème des photos : les miennes, ou une catégorie d'images de qualité de Wikimedia Commons. */
    enum class Theme(val category: String?, @param:StringRes val label: Int) {
        MINE(null, R.string.amb_theme_mine),
        LANDSCAPES("Featured pictures of landscapes", R.string.amb_theme_landscapes),
        MOUNTAINS("Featured pictures of mountains", R.string.amb_theme_mountains),
        LAKES("Featured pictures of lakes", R.string.amb_theme_lakes),
        FORESTS("Featured pictures of forests", R.string.amb_theme_forests),
        CITIES("Featured pictures of cityscapes", R.string.amb_theme_cities),
        /** Le ciel : astronomie, galaxies, aurores boréales, Voie lactée, Lune (images remarquables). */
        SPACE("Featured pictures of astronomy|Featured pictures of galaxies|Featured pictures of aurora|Featured pictures of the Milky Way|" +
            "Featured pictures of the Moon", R.string.amb_theme_space),
        /**
         * Gros plans de matières (marbre, granit, béton, brique, rouille, mousse…), photographiées par ambientCG (CC0) pour
         * la 3D : seules les photos « Color » sont prises (pas les cartes de relief ou de rugosité). Recadrées pour remplir l'écran.
         */
        TEXTURES("Marble textures by ambientCG|Granite textures by ambientCG|Onyx textures by ambientCG|Travertine textures by ambientCG|Terrazzo textures by ambientCG|Concrete textures by ambientCG|Brick textures by ambientCG|Painted bricks textures by ambientCG|Painted plaster textures by ambientCG|Plaster textures by ambientCG|Rock textures by ambientCG|Moss textures by ambientCG|Bark textures by ambientCG|Wood textures by ambientCG|Planks textures by ambientCG|Leather textures by ambientCG|Fabric textures by ambientCG|Glazed terracotta textures by ambientCG|Lava textures by ambientCG|Ice textures by ambientCG|Paving stone textures by ambientCG|Rust textures by ambientCG|Paint textures by ambientCG|Tiles by ambientCG|Wicker textures by ambientCG|Bamboo textures by ambientCG|Roofing tiles textures by ambientCG|Thatched roof textures by ambientCG|Painted wood textures by ambientCG|Metal textures by ambientCG", R.string.amb_theme_textures),
        /**
         * Art : peintures (rangées par pays, Google Art Project, Cleveland Museum of Art), sculptures, bas-reliefs, vitraux,
         * mosaïques, céramiques et photo d'art, toutes « images remarquables » de Commons, en plein écran.
         */
        MUSEUM("Featured pictures of paintings/*|Featured pictures from the Google Art Project|Featured pictures from the Cleveland Museum of Art|" +
            "Featured pictures of sculptures|Featured pictures of statues|Featured pictures of reliefs|Featured pictures of stained glass|" +
            "Featured pictures of mosaics|Featured pictures of ceramics|Featured abstract photos|Featured pictures of light painting|" +
            "Featured minimalist photos|Featured still-life photographs|Featured pictures with multiple exposure|" +
            "Featured pictures with intentional camera movement|Featured pictures of light art|Featured pictures of graffiti", R.string.amb_theme_museum),
        /** Un peu de tout : chaque photo vient d'un thème tiré au hasard (paysages, art, textures…). */
        MIX(null, R.string.amb_theme_mix),
        /** Pas de photos : un visualiseur de la musique, dessiné en direct (voir [Visualizer]). */
        VISUALIZER(null, R.string.amb_theme_visualizer),
    }

    /**
     * Style de musique (étiquettes de l'annuaire de radios), ou pas de musique.
     * [picks] : radios triées sur le volet (sans pub, avec le titre du morceau), essayées dans l'ordre : la première est
     * celle du style ; « Choisir une radio » les propose toutes. Sans [picks] : les plus écoutées de l'annuaire, comme avant.
     * [safe] : radios sûres (Radio France, SomaFM), en dernier recours si l'annuaire ne répond pas.
     */
    enum class Mood(val tags: List<String>, @param:StringRes val label: Int, val safe: List<Radio.Station> = emptyList(),
                    val picks: List<Radio.Station> = emptyList()) {
        NONE(emptyList(), R.string.amb_mood_none),
        // Radios triées sur le volet (2026-12-03) : joignables partout, sans pub, avec le titre du morceau, 128 kb/s ou plus ;
        // vérifiées une à une (réponse, titre, 5 à 18 min d'écoute sans pub, et pas de séquence glissée au début de chaque
        // écoute : deux connexions à 12 s d'écart commencent différemment). Radio France (FIP, France Musique) glisse ~30 s
        // (une pub, parfois) au début de chaque écoute : gardée pour sa qualité (Guillaume : « une pub de temps en temps,
        // c'est la vie »), mais jamais en premier.
        LOUNGE(listOf("chillout", "lounge"), R.string.amb_mood_lounge, picks = listOf(
            soma("Groove Salad", "groovesalad"), soma("Secret Agent", "secretagent"), soma("Illinois Street Lounge", "illstreet"),
            soma("Groove Salad Classic", "gsclassic"), soma("Lush", "lush"))),
        // Musique seulement, sans voix entre les morceaux d'abord (Radio Swiss annonce les morceaux : en dernier).
        JAZZ(listOf("smooth jazz", "jazz"), R.string.amb_mood_jazz, picks = listOf(
            Radio.Station("Linn Jazz", "http://radio.linn.co.uk:8000/autodj"), soma("Sonic Universe", "sonicuniverse"),
            Radio.Station("Jazz24", "https://knkx-live-a.edge.audiocdn.com/6285_128k"), rf("FIP Jazz", "fipjazz", 65),
            rf("France Musique La Jazz", "francemusiquelajazz", 405), Radio.Station("Radio Swiss Jazz", "https://stream.srg-ssr.ch/m/rsj/mp3_128"))),
        CLASSICAL(listOf("classical"), R.string.amb_mood_classical, picks = listOf(
            Radio.Station("Linn Classical", "http://radio.linn.co.uk:8004/autodj"), Radio.Station("Venice Classic Radio", "https://uk2.streamingpulse.com/ssl/vcr1"),
            Radio.Station("YourClassical Relax", "https://relax.stream.publicradio.org/relax.mp3"),
            rf("France Musique Classique Plus", "francemusiqueclassiqueplus"), rf("France Musique Baroque", "francemusiquebaroque", 408),
            rf("France Musique Easy Classique", "francemusiqueeasyclassique"))),
        LOFI(listOf("lofi", "lo-fi"), R.string.amb_mood_lofi, picks = listOf(
            // SomaFM Fluid retirée : trop ambient pour du lo-fi (Guillaume). Elle reste en hip-hop.
            Radio.Station("NIA Radio Lo-Fi", "https://radio.nia.nc/radio/8020/lofi-hq-stream.aac"),
            Radio.Station("Chillofi", "http://streams.dez.ovh:8000/radio.mp3"), Radio.Station("LoFi Radio", "http://live.lofiradio.ru:8000/lofi_mp3_320"),
            Radio.Station("Nightride FM Chillsynth", "https://stream.nightride.fm/chillsynth.mp3"))),
        AMBIENT(listOf("ambient"), R.string.amb_mood_ambient, picks = listOf(
            soma("Drone Zone", "dronezone"), Radio.Station("Ambient Sleeping Pill", "https://radio.stereoscenic.com/asp-h"),
            soma("Deep Space One", "deepspaceone"), soma("Synphaera", "synphaera"), Radio.Station("Ambient Modern", "https://radio.stereoscenic.com/mod-h"))),
        PIANO(listOf("piano"), R.string.amb_mood_piano, picks = listOf(
            Radio.Station("YourClassical Peaceful Piano", "https://peacefulpiano.stream.publicradio.org/peacefulpiano.mp3"),
            rf("France Musique Piano Zen", "francemusiquepianozen", 410))),
        // Rap des années 90 d'abord (choix de Guillaume).
        HIPHOP(listOf("hiphop", "hip-hop", "rap"), R.string.amb_mood_hiphop, picks = listOf(
            Radio.Station("90s90s HipHop & Rap", "http://streams.90s90s.de/hiphop/mp3-192/streams.90s90s.de/"),
            Radio.Station("West Coast – G-Funk & Hip-Hop", "https://r.bgp.rodeo/listen/west_coast/radio.mp3"),
            Radio.Station("215god's Classic Mixtape", "https://mptserver.online/listen/215godcmh/radio.mp3"),
            rf("FIP Hip-Hop", "fiphiphop", 95), soma("Fluid", "fluid"))),
        REGGAE(listOf("reggae", "dub"), R.string.amb_mood_reggae, picks = listOf(
            Radio.Station("La Grosse Radio Reggae", "https://hd.lagrosseradio.info/lagrosseradio-reggae-192.mp3"),
            soma("Heavyweight Reggae", "reggae"), Radio.Station("Alpha Boys School Radio", "https://alphaboys-live.streamguys1.com/alphaboys.mp3"),
            Radio.Station("Rastapuls", "http://radio.rastapuls.com:8000/rastapuls"), rf("FIP Reggae", "fipreggae", 71))),
        // Électronique franche (techno, drum and bass, IDM, psytrance), pas de funk ni d'ambient planant (Guillaume) ;
        // écoutées 18 min chacune sans pub ni voix.
        ELECTRO(listOf("electronic", "electro"), R.string.amb_mood_electro, picks = listOf(
            // D'abord ce qu'on attend d'« électro » : dance et house qui bougent, puis techno ; la drum and bass ensuite.
            Radio.Station("Intense Radio (dance)", "https://secure.live-streams.nl/main"),
            Radio.Station("Deep Radio (house)", "http://stream.deep.radio/hd"),
            Radio.Station("Techno.FM", "http://stream.techno.fm/radio.mp3"),
            Radio.Station("DnBRadio", "https://azura.drmnbss.org/listen/dnbradio/radio.mp3"),
            Radio.Station("Jungletrain.net", "http://stream1.jungletrain.net:8000/"),
            soma("cliqhop idm", "cliqhop"),
            Radio.Station("Radio Caprice Dark Techno", "http://79.111.14.76:9139/"),
            Radio.Station("PsyStream", "http://radio.psymusic.co.uk:8040/radio1_192k.mp3"), rf("FIP Electro", "fipelectro", 74))),
        /** La radio choisie par l'utilisateur (« Mes radios »). */
        MY_RADIO(emptyList(), R.string.amb_mood_myradio),
        /** Les morceaux du téléphone (« Ma musique »). */
        MY_MUSIC(emptyList(), R.string.amb_mood_mymusic);

        /** Les radios de ce style, dans l'ordre où on les essaie (et la liste de « Choisir une radio »). */
        fun stations(): List<Radio.Station> =
            // Une liste choisie : elle seule (l'annuaire donnerait n'importe quoi : « 100% Acid Jazz » pour le piano).
            if (picks.isNotEmpty()) picks else (Radio.stations(tags) + safe).distinctBy { it.url }

        /** Ouvre la radio du style : la première des [picks] qui répond ; sinon les plus écoutées de l'annuaire. */
        fun open(accept: (Radio.Feed) -> Boolean = { true }): Radio.Feed? =
            if (picks.isNotEmpty()) Radio.openPreferred(picks, emptyList(), accept) else Radio.openFirst(stations().take(10), accept)
    }

    /** Ce qui passe en ce moment (pour l'écran de lecture). */
    /** [track] : le morceau qui passe (« Artiste - Titre »), quand la radio le dit. */
    data class Now(val theme: Theme, val mood: Mood, val station: String?, val credit: String?, val track: String? = null)

    private lateinit var app: Context

    /** Nom d'une ambiance pour les autres appareils (écran « En cours » du PC) : « Ambiance · Paysages · la radio ». */
    fun nameOf(now: Now): String {
        if (!::app.isInitialized) return "Ambiance"
        return listOfNotNull(app.getString(R.string.amb_title), app.getString(now.theme.label), now.station?.takeIf { it.isNotBlank() })
            .joinToString(" · ")
    }
    private val prefs get() = app.getSharedPreferences("ambiance", Context.MODE_PRIVATE)

    private val _theme = MutableStateFlow(Theme.LANDSCAPES)
    val theme: StateFlow<Theme> = _theme
    private val _mood = MutableStateFlow(Mood.LOUNGE)
    val mood: StateFlow<Mood> = _mood
    private val _clock = MutableStateFlow(true)
    val clock: StateFlow<Boolean> = _clock
    private val _seconds = MutableStateFlow(30)
    val seconds: StateFlow<Int> = _seconds
    /** La photo affichée sur la télé, réduite, pour l'écran de lecture du téléphone. */
    private val _preview = MutableStateFlow<Bitmap?>(null)
    val preview: StateFlow<Bitmap?> = _preview

    // ---- Visualiseur : ceux choisis (enregistrés, dans l'ordre de la liste), et celui qui tourne (pour en changer en direct).
    private val _vizSet = MutableStateFlow(listOf(Visualizer.Style.BARS))
    /** Les visualiseurs choisis : un seul reste affiché, plusieurs passent à tour de rôle (durée choisie). */
    val vizSet: StateFlow<List<Visualizer.Style>> = _vizSet
    @Volatile private var viz: Visualizer? = null
    fun setVizSet(v: Collection<Visualizer.Style>) {
        val list = Visualizer.Style.entries.filter { it in v }.ifEmpty { listOf(Visualizer.Style.BARS) }
        _vizSet.value = list
        prefs.edit().putString("viz_set", list.joinToString(",") { it.name }).apply()
        // Pas de changement en direct sur la télé : il s'applique avec « Appliquer sur la télé » ([apply]).
    }
    /** Coche ou décoche un visualiseur (il en reste toujours un). */
    fun toggleViz(v: Visualizer.Style) {
        val cur = _vizSet.value
        if (v in cur) { if (cur.size > 1) setVizSet(cur - v) } else setVizSet(cur + v)
    }

    // ---- Mes radios : celle choisie, et les dernières ajoutées (pour en changer d'un toucher).
    private val _myRadio = MutableStateFlow<Radio.Station?>(null)
    val myRadio: StateFlow<Radio.Station?> = _myRadio
    private val _myRadios = MutableStateFlow<List<Radio.Station>>(emptyList())
    val myRadios: StateFlow<List<Radio.Station>> = _myRadios

    /** Une ambiance gardée en favori : photos, musique (et la radio), heure, durée des photos, sous un nom. */
    data class Preset(val name: String, val theme: Theme, val mood: Mood, val radio: Radio.Station?, val clock: Boolean, val seconds: Int,
                      /** Identifiant stable (ordre des favoris), icône et couleur choisies (null : celles de l'Ambiance). */
                      val id: String = java.lang.Long.toHexString(System.nanoTime()), val icon: String? = null, val color: Long? = null,
                      /** Les visualiseurs choisis (thème Visualiseur), null : ceux du moment. */
                      val viz: List<Visualizer.Style>? = null,
                      /** Une ambiance toute faite mise en favori : gratuite, sans le pack soutien. */
                      val free: Boolean = false)
    private val _presets = MutableStateFlow<List<Preset>>(emptyList())
    val presets: StateFlow<List<Preset>> = _presets

    /** Le nom proposé pour l'ambiance réglée : « Paysages · FIP Reggae ». */
    fun suggestedName(): String = app.getString(theme.value.label) + " · " +
        (if (mood.value == Mood.MY_RADIO) myRadio.value?.name ?: app.getString(mood.value.label) else app.getString(mood.value.label))

    /** Les réglages du moment sont-ils ceux de cette ambiance gardée ? */
    fun matches(p: Preset): Boolean = p.theme == theme.value && p.mood == mood.value && p.clock == clock.value && p.seconds == seconds.value &&
        (p.mood != Mood.MY_RADIO || p.radio?.url == myRadio.value?.url) &&
        (p.theme != Theme.VISUALIZER || p.viz == null || p.viz.toSet() == vizSet.value.toSet())

    /** Garde l'ambiance réglée sous [name] ; [color] : sa couleur (celle de l'idée d'où elle vient), sinon celle de l'Ambiance. */
    fun savePreset(name: String, color: Long? = null) {
        val p = Preset(name.trim().ifEmpty { suggestedName() }.take(40), theme.value, mood.value, myRadio.value.takeIf { mood.value == Mood.MY_RADIO },
            clock.value, seconds.value, viz = vizSet.value.takeIf { theme.value == Theme.VISUALIZER }, color = color)
        _presets.update { l -> (l.filter { it.name != p.name } + p).take(12) }
        writePresets()
    }

    /** L'idée toute faite n° [index] est-elle en favori ? */
    fun isIdeaFavorite(index: Int): Boolean = _presets.value.any { it.id == "idea$index" }

    /** Met en favori (ou en retire) l'idée toute faite n° [index], sous [name] : gratuit, comme tout favori. */
    fun toggleIdeaFavorite(idea: AmbianceIdea, index: Int, name: String) {
        val id = "idea$index"
        if (_presets.value.any { it.id == id }) _presets.update { l -> l.filter { it.id != id } }
        else _presets.update { l -> l + Preset(name.take(40), idea.theme, idea.mood, null, clock = true, seconds = idea.seconds, id = id,
            color = idea.color, viz = idea.viz, free = true) }
        writePresets()
    }

    /** Personnalise une ambiance favorite (nom, icône, couleur), comme les autres favoris. */
    fun customizePreset(id: String, name: String, icon: String?, color: Long?) {
        _presets.update { l -> l.map { if (it.id == id) it.copy(name = name.trim().ifEmpty { it.name }.take(40), icon = icon, color = color) else it } }
        writePresets()
    }

    fun deletePreset(p: Preset) { _presets.update { it - p }; writePresets() }

    /** Remet les réglages de [p] (et lance l'ambiance si [start]). */
    fun applyPreset(p: Preset, start: Boolean) {
        setTheme(p.theme); setClock(p.clock); setSeconds(p.seconds)
        p.viz?.let { setVizSet(it) }
        if (p.mood == Mood.MY_RADIO && p.radio != null) useRadio(p.radio) else setMood(p.mood)
        if (start) start()
    }

    private fun writePresets() {
        val a = org.json.JSONArray()
        _presets.value.forEach { p ->
            a.put(org.json.JSONObject().put("n", p.name).put("t", p.theme.name).put("m", p.mood.name).put("c", p.clock).put("s", p.seconds)
                .put("rn", p.radio?.name ?: "").put("ru", p.radio?.url ?: "").put("id", p.id).put("i", p.icon ?: "").put("col", p.color ?: 0L)
                .put("v", p.viz?.joinToString(",") { it.name } ?: "").put("f", p.free))
        }
        prefs.edit().putString("presets", a.toString()).apply()
    }

    /** Styles de musique masqués (« Gérer » : on ne garde que ceux qu'on écoute). */
    private val _hiddenMoods = MutableStateFlow<Set<Mood>>(emptySet())
    val hiddenMoods: StateFlow<Set<Mood>> = _hiddenMoods
    fun setHidden(m: Mood, hidden: Boolean) {
        _hiddenMoods.update { if (hidden) it + m else it - m }
        prefs.edit().putStringSet("hidden_moods", _hiddenMoods.value.map { it.name }.toSet()).apply()
    }

    /** Écoute une radio de « Mes radios » d'un toucher (sans la remonter en tête : l'ordre reste celui choisi). */
    fun useRadio(st: Radio.Station) {
        _myRadio.value = st
        prefs.edit().putString("my_radio", st.url).apply()
        setMood(Mood.MY_RADIO)
    }

    /** Ajoute une radio à « Mes radios » (en tête, 20 au plus) et la choisit. */
    fun pickRadio(st: Radio.Station) {
        _myRadio.value = st
        _myRadios.update { l -> (listOf(st) + l.filter { it.url != st.url }).take(20) }
        val a = org.json.JSONArray(); _myRadios.value.forEach { a.put(org.json.JSONObject().put("n", it.name).put("u", it.url).put("l", it.logo ?: "")) }
        prefs.edit().putString("my_radios", a.toString()).putString("my_radio", st.url).apply()
        setMood(Mood.MY_RADIO)
    }

    fun forgetRadio(st: Radio.Station) {
        _myRadios.update { l -> l.filter { it.url != st.url } }
        if (_myRadio.value?.url == st.url) _myRadio.value = _myRadios.value.firstOrNull()
        val a = org.json.JSONArray(); _myRadios.value.forEach { a.put(org.json.JSONObject().put("n", it.name).put("u", it.url).put("l", it.logo ?: "")) }
        prefs.edit().putString("my_radios", a.toString()).putString("my_radio", _myRadio.value?.url ?: "").apply()
    }

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val p = prefs
        MyMusic.init(app)
        AmbLog.init(app)
        RadioPreview.init(app)
        // Liste des visualiseurs ; avant, un seul style (ou « Tour à tour » : tous).
        _vizSet.value = p.getString("viz_set", null)?.split(",")?.mapNotNull { n -> Visualizer.Style.entries.firstOrNull { it.name == n } }?.ifEmpty { null }
            ?: p.getString("viz", "BARS").let { old -> if (old == "AUTO") Visualizer.Style.entries.toList()
                else listOf(Visualizer.Style.entries.firstOrNull { it.name == old } ?: Visualizer.Style.BARS) }
        runCatching {
            val a = org.json.JSONArray(p.getString("presets", "[]"))
            _presets.value = (0 until a.length()).mapNotNull { i ->
                val o = a.getJSONObject(i)
                runCatching {
                    Preset(o.getString("n"), Theme.valueOf(o.getString("t")), Mood.valueOf(o.getString("m")),
                        o.optString("ru").takeIf { it.isNotEmpty() }?.let { Radio.Station(o.optString("rn"), it) }, o.optBoolean("c", true), o.optInt("s", 60),
                        id = o.optString("id").ifEmpty { "p$i" }, icon = o.optString("i").ifEmpty { null }, color = o.optLong("col").takeIf { it != 0L },
                        viz = o.optString("v").split(",").mapNotNull { n -> Visualizer.Style.entries.firstOrNull { it.name == n } }.ifEmpty { null },
                        free = o.optBoolean("f", false))
                }.getOrNull()
            }
        }
        _hiddenMoods.value = p.getStringSet("hidden_moods", emptySet()).orEmpty().mapNotNull { runCatching { Mood.valueOf(it) }.getOrNull() }.toSet()
        runCatching {
            val a = org.json.JSONArray(p.getString("my_radios", "[]"))
            _myRadios.value = (0 until a.length()).map { a.getJSONObject(it).let { o -> Radio.Station(o.getString("n"), o.getString("u"), logo = o.optString("l").ifEmpty { null }) } }
            val cur = p.getString("my_radio", "")
            _myRadio.value = _myRadios.value.firstOrNull { it.url == cur } ?: _myRadios.value.firstOrNull()
        }
        _theme.value = runCatching { Theme.valueOf(p.getString("theme", "LANDSCAPES")!!) }.getOrDefault(Theme.LANDSCAPES)
        _mood.value = runCatching { Mood.valueOf(p.getString("mood", "LOUNGE")!!) }.getOrDefault(Mood.LOUNGE)
        _clock.value = p.getBoolean("clock", true)
        _seconds.value = p.getInt("seconds", 60).coerceIn(10, 3600)
    }

    fun setTheme(t: Theme) { _theme.value = t; prefs.edit().putString("theme", t.name).apply() }
    fun setMood(m: Mood) { _mood.value = m; prefs.edit().putString("mood", m.name).apply() }
    fun setClock(on: Boolean) { _clock.value = on; prefs.edit().putBoolean("clock", on).apply() }
    fun setSeconds(s0: Int) { val s = s0.coerceIn(10, 3600); _seconds.value = s; prefs.edit().putInt("seconds", s).apply() }

    @Volatile private var current: SlideStream? = null
    @Volatile private var feed: Radio.Feed? = null
    private var loop: Job? = null
    @Volatile private var credit: String? = null
    @Volatile private var track: String? = null
    private fun fold(s: String) = Text.fold(s).filter { it.isLetterOrDigit() }

    // ------------------------------------------------------------------ lancement et arrêt

    /**
     * Sans le pack soutien, l'ambiance est gratuite mais pas personnalisable : photos, musique, visualiseurs et durée
     * viennent d'une idée toute faite ; l'heure est toujours affichée.
     */
    private fun packOn() = Supporter.unlocked.value
    private fun effSeconds() = seconds.value
    private fun effClock() = if (packOn()) clock.value else true

    /** Lance l'ambiance sur la télé choisie. */
    fun start() {
        // Tout de suite (avant la file des commandes) : l'écran de lecture montre « Préparation de l'ambiance » au lieu
        // d'un « rien à caster » le temps que tout démarre, et l'image de l'ambiance précédente s'efface.
        if (TvCast._state.value.renderer != null) {
            _preview.value = null
            track = null
            TvCast._state.update { it.copy(media = null, slides = null, phase = Phase.SENDING, idle = false, notice = null,
                ambiance = Now(theme.value, mood.value, null, null)) }
        }
        launch()
    }

    private var waitTv: Job? = null

    /** « Lancer » sans télé choisie : l'ambiance part toute seule dès qu'on en a choisi une (dans les 2 minutes). */
    fun startWhenTvChosen(onStart: () -> Unit) {
        waitTv?.cancel()
        val before = TvCast.state.value
        waitTv = TvCast.scope.launch {
            kotlinx.coroutines.withTimeoutOrNull(120_000) { TvCast.state.first { it.renderer != null } } ?: return@launch
            // Entre-temps, autre chose a été lancé : on n'y touche pas.
            if (TvCast.state.value.let { it.active || it.media?.url != before.media?.url || it.slides?.uris != before.slides?.uris }) return@launch
            start(); onStart()
        }
    }

    /** Heure affichée sur la télé : celle choisie au lancement (ou au dernier « Appliquer »), pas en direct. */
    /** Essais : emballage imposé (« --es format B » de la version de débogage). */
    @Volatile var formatOverride: Char? = null

    @Volatile private var shownClock = true
    @Volatile private var runningRadioUrl: String? = null

    /** Une ambiance passe sur la télé : la fenêtre propose « Appliquer sur la télé » au lieu de « Lancer ». */
    fun running(): Boolean = current?.alive == true && TvCast._state.value.ambiance != null

    /**
     * « Appliquer sur la télé » pendant une ambiance : mêmes photos et même musique → visualiseurs, durée et heure
     * changent tout de suite, sans couper l'image ni le son ; photos ou musique changées → l'ambiance repart.
     */
    fun apply() {
        val st = current
        val now = TvCast._state.value.ambiance
        val sameRadio = mood.value != Mood.MY_RADIO || myRadio.value?.url == runningRadioUrl
        if (st == null || !st.alive || now == null || now.theme != theme.value || now.mood != mood.value || !sameRadio) { start(); return }
        st.slideMs = effSeconds() * 1000L
        viz?.let { it.playlist = vizSet.value; it.autoMs = st.slideMs }
        shownClock = effClock()
        AmbLog.add("réglages appliqués sans couper")
    }

    private fun launch() = TvCast.exec {
        try {
            launchNow()
        } catch (e: Exception) {
            // Délai dépassé (il se déguise en annulation) ou erreur imprévue : l'ambiance ne reste pas bloquée sur
            // « Préparation », on remet tout à l'arrêt avec un message. Une vraie annulation (Stop) passe telle quelle.
            if (e is kotlinx.coroutines.CancellationException && e !is kotlinx.coroutines.TimeoutCancellationException) throw e
            Log.w(TAG, "départ de l'ambiance", e)
            AmbLog.add("départ raté : ${e.message ?: e.javaClass.simpleName}")
            Album.stopStream(); current?.stop(); current = null; stopFeed()
            TvCast._state.update { it.copy(phase = Phase.IDLE, ambiance = null, notice = Notice(R.string.amb_failed, null, true)) }
        }
    }

    private suspend fun launchNow() {
        val chosen = TvCast._state.value.renderer
        // Appli de la télé : l'ambiance se lit sur la télé elle-même (pas d'autre télé à choisir).
        if (chosen == null && !TvCast.thisDevice) {
            TvCast._state.update { it.copy(notice = Notice(R.string.notice_pick_tv)) }
            TvCast.discover()
            return
        }
        TvCast.pollJob?.cancel(); TvCast.seekJob?.cancel()
        Album.slideJob?.cancel()
        Album.stopStream()
        stopFeed()
        if (TvCast._state.value.onPhone) { PhoneEngine.stop(); TvCast._state.update { it.copy(onPhone = false) } }
        val th = theme.value
        val md = mood.value
        TvCast._state.update {
            it.copy(media = null, slides = null, phase = Phase.SENDING, idle = false, notice = null, position = 0.0, duration = 0.0,
                ambiance = Now(th, md, null, null))
        }
        val st = SlideStream.start(hd720 = chosen?.cast == true || Log.isLoggable("TvCastAac", Log.DEBUG)) ?: run {
            TvCast._state.update { it.copy(phase = Phase.IDLE, ambiance = null, notice = Notice(R.string.amb_failed, null, true)) }
            return
        }
        st.cover = true
        st.fadeMs = 1800
        st.slideMs = effSeconds() * 1000L
        shownClock = effClock()
        runningRadioUrl = myRadio.value?.url.takeIf { md == Mood.MY_RADIO }
        st.overlay = overlay()
        // Emballage : MPEG-TS image + son (A), celui des chaînes de télé. B et C restent pour les essais (--es format B).
        formatOverride?.let { st.format = it; AmbLog.add("emballage $it (imposé)") }
        current = st
        val images = Images(th)
        // La radio d'abord : le flux annonce sa piste son dès le départ (la télé ne la découvrirait pas en route).
        val f = withContext(Dispatchers.IO) {
            val forced = forcedRadio.also { forcedRadio = null }
            if (forced != null && md != Mood.NONE && md != Mood.MY_MUSIC) Radio.Feed.open(forced)?.let { return@withContext it }
            when (md) {
                Mood.NONE -> null
                Mood.MY_RADIO -> myRadio.value?.let { Radio.Feed.open(it) }
                Mood.MY_MUSIC -> MyMusic.feed(app)
                else -> md.open()
            }
        }
        if (f != null) {
            // Son des radios MP3 converti en AAC pour toute télé (le plus sûr : LG en DLNA comme en Google Cast) (essai sans appareil Cast : adb shell setprop log.tag.TvCastAac DEBUG).
            st.enableAudio(f.streamType, toAac = chosen != null || Log.isLoggable("TvCastAac", Log.DEBUG)); feed = f
            // Le morceau qui passe : sur le téléphone et, discrètement, sur la télé (pas le nom de la radio redit).
            f.onTitle = { t ->
                // Un indicatif de la radio (pas un morceau) : on garde le titre d'avant.
                val clean = cleanTitle(t)
                if (clean != null) {
                    val sameAsStation = fold(clean).let { c -> c == fold(f.station.name) || fold(f.station.name).contains(c) }
                    track = clean.takeIf { it.length > 2 && !sameAsStation }
                }
                TvCast._state.update { s -> if (s.ambiance != null) s.copy(ambiance = s.ambiance.copy(track = track)) else s }
            }
        }
        else if (md != Mood.NONE) Log.i(TAG, "aucune radio « ${md.name} » joignable : sans musique")
        // Visualiseur : il lui faut de la musique ; pas de photos à charger.
        if (th == Theme.VISUALIZER) {
            if (f == null) {
                st.stop(); current = null
                TvCast._state.update { it.copy(phase = Phase.IDLE, ambiance = null, notice = Notice(R.string.amb_viz_need_music, null, true)) }
                return
            }
            val sp = Spectrum(f.streamType)
            st.spectrum = sp
            viz = Visualizer(sp).also {
                it.playlist = vizSet.value
                it.accent = Look.accentNow().argb.toInt()
                it.autoMs = st.slideMs
                st.visual = it
            }
            credit = null
        }
        val first = if (th == Theme.VISUALIZER) null else withContext(Dispatchers.IO) { images.next() }
        if (first == null && th != Theme.VISUALIZER) {
            st.stop(); current = null; stopFeed()
            TvCast._state.update { it.copy(phase = Phase.IDLE, ambiance = null, notice = Notice(if (th == Theme.MINE) R.string.amb_no_photos else R.string.amb_failed, null, true)) }
            return
        }
        first?.let { showImage(st, it) }
        Album.useStream(st)
        // La radio est lue AVANT l'envoi à la télé : le lecteur Google Cast (Shaka) décide de ses pistes sur les premiers
        // morceaux. Lue après (jusqu'au 15/12/2026), ils annonçaient une piste son sans une seule trame : image sans son
        // pour toujours, ou flux refusé (erreur 3018) si la liste principale déclarait le son.
        feed?.let { first ->
            // La radio tourne tant que l'ambiance tourne : coupée pour de bon (elle abandonne après plusieurs essais),
            // on reprend la même puis d'autres radios du même style, au même format (la vidéo n'a qu'une piste son).
            Thread({
                var fd = first
                var tries = 0
                while (st.alive && current === st) {
                    fd.run(st)
                    if (!st.alive || current !== st || md == Mood.MY_MUSIC) break
                    // Radio choisie dans la liste : elle est déjà ouverte, on la prend tout de suite.
                    val handed = handoff.also { handoff = null }
                    val next = handed ?: run {
                        Log.i(TAG, "radio coupée : on en cherche une autre")
                        AmbLog.add("radio ${fd.station.name} coupée : on en cherche une autre")
                        Thread.sleep(2000)
                        when (md) {
                            Mood.MY_RADIO -> Radio.openFirst(listOfNotNull(myRadio.value)) { it.sameFormat(first) }
                            else -> Radio.openPreferred(listOf(fd.station), md.stations().filter { it.url != fd.station.url }.take(12)) { it.sameFormat(first) }
                        }
                    }
                    if (next == null) { if (++tries > 20) break; Thread.sleep(15_000); continue }
                    tries = 0
                    next.onTitle = fd.onTitle
                    feed = next; fd = next
                    st.spectrum?.reset()
                    if (handed != null) track = null
                    TvCast._state.update { s -> if (s.ambiance != null) s.copy(ambiance = s.ambiance.copy(station = next.station.name, track = track)) else s }
                }
            }, "ambiance-radio").start()
        }
        if (chosen == null) {
            // Télé : on lit soi-même le flux de l'ambiance (le même que celui envoyé aux autres télés).
            withContext(Dispatchers.IO) { st.awaitSegments(2, 18_000) }
            val url = TvCast.proxy.baseUrl() + "/s/live.m3u8"
            PhoneEngine.play(app, Media(url = url, title = app.getString(R.string.amb_title), mime = "application/x-mpegurl"), 0.0, null, true, null)
            TvCast._state.update { it.copy(onPhone = true) }
        } else try {
            // Le dernier qui lance gagne : le PC relié qui passait quelque chose sur cette télé l'apprend avant l'envoi.
            com.rollandostudio.universaltvcast.pc.PcAnnounce.taking(chosen, Now(th, md, null, null))
            val used = try {
                Album.sendStreamToTv(chosen, st, app.getString(R.string.amb_title))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // La télé peut refuser une fois (716, « ressource introuvable ») quand elle tient encore un ancien flux
                // disparu, par exemple après une mise à jour de l'appli : on l'arrête pour de bon et on réessaie.
                if (chosen.cast) throw e
                AmbLog.add("télé refuse le flux (${e.message}) : arrêt puis nouvel essai")
                runCatching { Dlna.stop(chosen) }
                delay(1500)
                Album.sendStreamToTv(chosen, st, app.getString(R.string.amb_title))
            }
            TvCast.via = if (used !== chosen) used else null
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.i(TAG, "flux refusé : ${e.message}")
            AmbLog.add("télé refuse le flux : ${e.message}")
            Album.stopStream(); stopFeed(); current = null
            TvCast._state.update { it.copy(phase = Phase.IDLE, ambiance = null, notice = Notice(R.string.amb_failed, null, true)) }
            return
        }
        CastService.start(app)
        TvCast._state.update { it.copy(phase = Phase.PLAYING, ambiance = Now(th, md, f?.station?.name, credit, track)) }
        Log.i(TAG, "ambiance sur ${chosen?.name ?: "cette télé"} : ${th.name}, radio ${f?.station?.name ?: "aucune"}")
        AmbLog.add("départ sur ${chosen?.name ?: "cette télé"} : ${th.name}, radio ${f?.station?.name ?: "aucune"}")
        if (chosen != null) watchTv(st, TvCast.via ?: chosen)
        loop?.cancel()
        loop = TvCast.scope.launch(Dispatchers.IO) {
            var next = if (th == Theme.VISUALIZER) null else images.next()
            var shown = System.currentTimeMillis()
            while (isActive && st.alive) {
                delay(500)
                if (System.currentTimeMillis() - shown < st.slideMs) continue
                if (th == Theme.VISUALIZER) { shown = System.currentTimeMillis(); continue }
                val img = next ?: images.next()
                if (img != null) showImage(st, img)
                shown = System.currentTimeMillis()
                next = images.next()
            }
            // Le flux s'est arrêté (arrêt, autre vidéo, écran d'attente) : l'ambiance est finie.
            if (current === st) {
                current = null
                stopFeed()
                _preview.value = null
                // Plus rien ne passe (pas de vidéo ni d'album à la place) : l'appli n'est plus « en lecture », la
                // notification s'en va. Avant, elle restait (« Pause », 00:00) après une ambiance refusée par la télé.
                val nothing = TvCast._state.value.let { it.media == null && it.slides == null }
                TvCast._state.update { it.copy(ambiance = null, phase = if (nothing) Phase.STOPPED else it.phase) }
                if (nothing) CastService.stop(app)
            }
        }
    }

    @Volatile private var watch: kotlinx.coroutines.Job? = null

    /**
     * Veille sur la télé pendant l'ambiance (télés DLNA) : certaines (vu sur une Philips, au bout d'une heure environ)
     * arrêtent d'elles-mêmes de lire le flux en direct, sans rien dire. Personne n'est plus branché sur le flux et la
     * télé se dit à l'arrêt : on relance la lecture. La télé ne répond plus du tout (éteinte) pendant une minute :
     * l'ambiance s'arrête proprement, et l'appli ne se dit plus « en diffusion ».
     */
    private fun watchTv(st: SlideStream, r: Renderer) {
        watch?.cancel()
        if (r.cast) {
            // Google Cast : lecteur fermé ou lecture arrêtée sur la télé → l'ambiance s'arrête (sans relance).
            watch = TvCast.scope.launch(Dispatchers.IO) {
                var played = false
                while (isActive && st.alive && current === st) {
                    delay(5000)
                    val t = runCatching { CastControl.snapshot().third }.getOrNull()
                    if (t == "PLAYING") played = true
                    if (played && (t == "CLOSED" || t == "QUIT")) { TvCast.stoppedOnTv("ambiance : ${if (t == "CLOSED") "lecteur Cast fermé" else "arrêtée sur la télé"}"); break }
                    // Télé éteinte : la session Cast peut rester ouverte un moment et redire « PLAYING », mais la télé ne
                    // vient plus chercher le flux (elle le redemande toutes les 2 s en lecture). 30 s sans rien : on s'arrête.
                    val pull = st.lastPull
                    if (played && pull > 0 && System.currentTimeMillis() - pull > 30_000 && t != "PAUSED_PLAYBACK") {
                        AmbLog.add("la télé ne demande plus le flux depuis 30 s ($t) : éteinte, ambiance arrêtée")
                        TvCast.stoppedOnTv("télé éteinte")
                        break
                    }
                }
            }
            return
        }
        watch = TvCast.scope.launch(Dispatchers.IO) {
            // La Philips abandonne parfois un envoi (l'adresse reçue, jamais lue) : si elle n'est pas venue chercher le
            // flux au bout de 8 s, on le lui renvoie aussitôt (deux fois au plus), au lieu de la laisser muette une minute.
            for (attempt in 1..2) {
                var waited = 0
                while (waited < 8000 && st.clients == 0 && st.alive && current === st) { delay(500); waited += 500 }
                if (!st.alive || current !== st || st.clients > 0) break
                AmbLog.add("la télé n'est pas venue chercher le flux : nouvel envoi ($attempt)")
                runCatching { Dlna.stop(r) }
                delay(1500)
                runCatching { Album.sendStreamToTv(r, st, app.getString(R.string.amb_title)) }
                    .onFailure { AmbLog.add("nouvel envoi refusé : ${it.message}") }
            }
            var played = 0L       // la télé s'est dite en lecture depuis (0 : pas encore, ou relancée)
            var away = 0L         // elle ne lit plus le flux depuis
            var silentSince = 0L
            var stops = 0
            val relaunches = ArrayDeque<Long>()
            var asked = 0L
            var relaunchedAt = 0L // dernière relance pas encore venue chercher le flux
            while (isActive && st.alive && current === st) {
                delay(3000)
                val now = System.currentTimeMillis()
                if (st.clients > 0) { // la télé lit le flux
                    away = 0L; silentSince = 0L; stops = 0; relaunchedAt = 0L
                    if (played == 0L && now - asked > 8000) {
                        asked = now
                        if (runCatching { Dlna.transportState(r) }.getOrNull() == "PLAYING") played = now
                    }
                    continue
                }
                val info = runCatching { Dlna.transport(r) }.getOrNull()
                val state = info?.first
                val error = info?.second == true
                if (state == null) {
                    if (silentSince == 0L) { silentSince = now; AmbLog.add("la télé ne répond plus") }
                    if (now - silentSince > 60_000) {
                        AmbLog.add("télé injoignable depuis une minute : ambiance arrêtée")
                        if (current === st) TvCast.stop()
                        break
                    }
                    continue
                }
                silentSince = 0L
                if (state == "PAUSED_PLAYBACK") { away = 0L; stops = 0; continue } // en pause à la télécommande : on la laisse
                if (away == 0L) { away = now; AmbLog.add("la télé ne lit plus le flux ($state${if (error) ", erreur signalée par la télé" else ""})") }
                // Elle lisait et se dit arrêtée, sans erreur : quelqu'un a quitté l'ambiance à la télécommande. On
                // s'arrête aussi au lieu de la relancer. Au-delà de 30 min, c'est peut-être une télé qui coupe seule (vu
                // sur une Philips) : une relance, après quoi un nouvel arrêt sera le bon.
                // Télé éteinte (vu le 2026-12-23 sur la Philips : en veille, elle répond encore et se dit « STOPPED ») :
                // une relance qu'elle ne vient pas chercher en 12 s veut dire qu'elle n'est plus là. On s'arrête tout
                // de suite (avant : deux relances, 1 min 17 s pendant lesquelles le téléphone disait encore « en cours »).
                if (relaunchedAt > 0 && now - relaunchedAt > 12_000) {
                    AmbLog.add("la télé n'a pas repris le flux après la relance ($state) : éteinte, ambiance arrêtée")
                    if (current === st) TvCast.stoppedOnTv("télé éteinte")
                    break
                }
                if (relaunchedAt > 0) continue
                val stopped = state == "STOPPED" || state == "NO_MEDIA_PRESENT"
                stops = if (stopped && !error && played > 0) stops + 1 else 0
                if (stops >= 2) {
                    // Arrêtée après moins de 30 min de lecture : quelqu'un l'a quittée à la télécommande.
                    if (now - played < 30 * 60_000L) { if (current === st) TvCast.stoppedOnTv("ambiance arrêtée sur la télé"); break }
                }
                // « En lecture » sans être branchée : on lui laisse une minute (une télé peut relire par morceaux).
                // Arrêtée après une longue lecture (télé qui coupe seule, ou éteinte) : une relance tout de suite, qui
                // tranche. Coincée en « TRANSITIONING » (vu sur la Philips : l'adresse reçue, jamais lue) : 20 s.
                if (now - away < (if (state == "PLAYING") 60_000 else if (stops >= 2) 0 else 20_000)) continue
                if (state == "PLAYING" && played > 0) {
                    if (current === st) TvCast.stoppedOnTv("la télé ne lit plus l'ambiance depuis une minute")
                    break
                }
                while (relaunches.isNotEmpty() && now - relaunches.first() > 10 * 60_000L) relaunches.removeFirst()
                if (relaunches.size >= 2) {
                    AmbLog.add("la télé s'arrête sans cesse ($state) : ambiance arrêtée")
                    if (current === st) TvCast.stop()
                    break
                }
                relaunches.addLast(now)
                AmbLog.add("la télé ne lit plus le flux ($state) : Stop puis relance")
                Log.i(TAG, "la télé ne lit plus le flux ($state) : relance")
                runCatching { Dlna.stop(r) }
                delay(1500)
                runCatching { Album.sendStreamToTv(r, st, app.getString(R.string.amb_title)) }
                    .onFailure { AmbLog.add("relance refusée : ${it.message}") }
                played = 0L; away = 0L; stops = 0
                relaunchedAt = System.currentTimeMillis()
            }
        }
    }

    @Volatile private var handoff: Radio.Feed? = null
    private val _radioBusy = kotlinx.coroutines.flow.MutableStateFlow(false)
    /** « Choisir une radio » ouvre la radio choisie (l’écran le montre). */
    val radioBusy: kotlinx.coroutines.flow.StateFlow<Boolean> = _radioBusy

    /** Il y a d'autres radios à proposer pour la musique en cours. */
    fun canSwitchRadio(): Boolean {
        val md = TvCast._state.value.ambiance?.mood ?: return false
        return feed != null && when (md) { Mood.MY_RADIO -> myRadios.value.size > 1; Mood.NONE, Mood.MY_MUSIC -> false; else -> true }
    }

    /** La radio qui joue en ce moment (pour la cocher dans la liste). */
    val currentRadioUrl: String? get() = feed?.station?.url

    /** Les radios proposées pour la musique en cours (style ou « Mes radios ») ; à appeler hors du fil principal. */
    fun radioChoices(): List<Radio.Station> = when (val md = TvCast._state.value.ambiance?.mood) {
        Mood.MY_RADIO -> myRadios.value
        null, Mood.NONE, Mood.MY_MUSIC -> emptyList()
        // Seulement les radios choisies du style (pas les radios de l'annuaire, tirées au hasard).
        else -> md.picks.ifEmpty { md.stations().take(12) }
    }

    /** Radio à prendre au prochain lancement (choisie dans la liste mais d'un autre format que celle qui jouait). */
    @Volatile private var forcedRadio: Radio.Station? = null

    /**
     * Passe sur la radio [target], sans couper l'image si elle est au même format que celle qui joue (la vidéo n'a
     * qu'une piste son : MP3 ou AAC) ; sinon l'ambiance repart aussitôt sur elle.
     */
    fun switchRadio(target: Radio.Station) {
        val fd = feed ?: return
        if (target.url == fd.station.url || _radioBusy.value) return
        _radioBusy.value = true
        TvCast.scope.launch(Dispatchers.IO) {
            try {
                val next = Radio.Feed.open(target)
                if (next == null) { AmbLog.add("radio ${target.name} : ne répond pas"); _radioFailed.tryEmit(Unit); return@launch }
                if (feed !== fd) { next.stop(); return@launch }
                AmbLog.add("radio choisie : ${target.name}")
                if (next.sameFormat(fd)) { handoff = next; fd.stop() }
                else { next.stop(); forcedRadio = target; start() }
            } finally { _radioBusy.value = false }
        }
    }
    private val _radioFailed = kotlinx.coroutines.flow.MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    /** La radio choisie ne répond pas (l'écran le dit). */
    val radioFailed: kotlinx.coroutines.flow.SharedFlow<Unit> = _radioFailed

    /**
     * Le titre tel qu'on l'affiche : sans les codes que certaines radios collent à la fin (« [48] », « [Rastapuls.com] »,
     * « {+info: …} »), « "Titre" - Compositeur - » remis en « Compositeur - Titre » ; null pour un indicatif de la radio
     * (« -- ID… », « SomaFM - … ID », une adresse web) : on garde alors le titre d'avant.
     */
    private fun cleanTitle(raw: String): String? {
        var t = raw.replace(SPACES, " ").trim()
        if (t.startsWith("--") || t.contains("www.", true) || SOMAFM.containsMatchIn(t) || STATION_ID.containsMatchIn(t)) return null
        t = t.replace(TRAILING_BRACES, "")
        while (true) { val u = t.replace(TRAILING_TAG, ""); if (u == t) break; t = u }
        QUOTED_TITLE.find(t)?.let { m -> t = m.groupValues[2] + " - " + m.groupValues[1] }
        return t.trim().trimEnd('-', ' ').ifEmpty { null }
    }
    // Compilées une fois : le titre change à chaque morceau de chaque radio.
    private val SPACES = Regex("\\s+")
    private val SOMAFM = Regex("(?i)^somafm\\b")
    private val STATION_ID = Regex("(?i)\\bID\\s*\\d*$")
    private val TRAILING_BRACES = Regex("\\s*\\{[^}]*\\}\\s*$")
    private val TRAILING_TAG = Regex("\\s*\\[(?![Ff](?:ea)?t\\.?\\s)[^\\]]{1,24}\\]\\s*$")
    private val QUOTED_TITLE = Regex("^\"(.+?)\"\\s*-\\s*(.+?)\\s*-?\\s*$")
    private val HTML_TAG = Regex("<[^>]+>")
    private val WIKIDATA_CODES = Regex("\\s*(label|title)\\s+QS:.*$")
    private val NOT_PHOTO = Regex("map|carte|diagram|panorama|pano|chart|comparison|size")

    /** Photo suivante tout de suite. */
    fun skip() {
        // Visualiseur : « suivant » passe au style suivant.
        if (current?.visual != null) {
            val v = viz ?: return
            // Plusieurs choisis : le suivant de la liste ; un seul : on passe au style suivant (qui devient le choix).
            if (v.playlist.size > 1) v.next()
            else { val all = Visualizer.Style.entries; setVizSet(listOf(all[(all.indexOf(v.current) + 1).mod(all.size)])); v.playlist = vizSet.value }
            return
        }
        current?.let { st -> TvCast.scope.launch(Dispatchers.IO) { Images(theme.value).next()?.let { showImage(st, it) } } }
    }

    private fun stopFeed() { feed?.stop(); feed = null }

    /** Appli de la télé : arrête l'ambiance qu'elle lit elle-même (image, radio, flux). */
    fun stopOnThisDevice() {
        PhoneEngine.stop()
        Album.stopStream()
        stopFeed()
        current = null
        _preview.value = null
        TvCast._state.update { it.copy(ambiance = null, phase = Phase.STOPPED, onPhone = true) }
    }

    private fun showImage(st: SlideStream, img: Image) {
        credit = img.credit
        st.show(img.bitmap)
        // Le crédit sous l'aperçu du téléphone suit la photo, qu'elle vienne du défilement ou de « Photo suivante ».
        TvCast._state.update { s -> if (s.ambiance != null) s.copy(ambiance = s.ambiance.copy(credit = credit)) else s }
        _preview.value = runCatching { Bitmap.createScaledBitmap(img.bitmap, 480, (480f * img.bitmap.height / img.bitmap.width).toInt().coerceAtLeast(1), true) }.getOrNull()
    }

    // ------------------------------------------------------------------ calque : heure, date, crédit

    private fun overlay(): (Canvas) -> Unit {
        val fonts = runCatching {
            androidx.core.content.res.ResourcesCompat.getFont(app, R.font.inter_display_extrabold) to androidx.core.content.res.ResourcesCompat.getFont(app, R.font.inter_regular)
        }.getOrNull()
        val bold = fonts?.first ?: Typeface.DEFAULT_BOLD
        val regular = fonts?.second ?: Typeface.DEFAULT
        val shade = Paint().apply {
            shader = LinearGradient(0f, SlideStream.H * 0.62f, 0f, SlideStream.H.toFloat(), 0x00000000, 0x99000000.toInt(), Shader.TileMode.CLAMP)
        }
        val time = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); textSize = 120f; typeface = bold; setShadowLayer(18f, 0f, 3f, 0x66000000) }
        val date = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xE6FFFFFF.toInt(); textSize = 40f; typeface = regular; setShadowLayer(12f, 0f, 2f, 0x66000000) }
        // Crédit de la photo : obligatoire (licence), mais discret.
        val small = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x73FFFFFF; textSize = 18f; typeface = regular; textAlign = Paint.Align.RIGHT; setShadowLayer(6f, 0f, 1f, 0x66000000) }
        // Le morceau, en bas à droite : titre blanc, artiste plus pâle, une note à la couleur de l'appli.
        val songTitle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xF2FFFFFF.toInt(); textSize = 30f; typeface = Typeface.create(regular, Typeface.BOLD); textAlign = Paint.Align.RIGHT; setShadowLayer(10f, 0f, 2f, 0x88000000.toInt()) }
        val songArtist = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt(); textSize = 23f; typeface = regular; textAlign = Paint.Align.RIGHT; setShadowLayer(8f, 0f, 1f, 0x88000000.toInt()) }
        val note = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 30f; typeface = regular; textAlign = Paint.Align.RIGHT; setShadowLayer(10f, 0f, 2f, 0x88000000.toInt()) }
        val timeFmt = android.text.format.DateFormat.getTimeFormat(app)
        val dateFmt = java.text.SimpleDateFormat("EEEE d MMMM", java.util.Locale.getDefault())
        var shownSong: String? = null
        var prevSong: String? = null
        var songAt = 0L
        /** Le morceau en bas à droite, avec une opacité [a] (0 à 1), décalé de [dy] vers le bas, note grossie de [noteK]. */
        fun drawSong(c: Canvas, s: String, a: Float, dy: Float, noteK: Float) {
            fun cut(t: String, n: Int) = if (t.length > n) t.take(n - 1) + "…" else t
            // « Artiste - Titre » : deux lignes ; sinon le texte tel quel.
            val parts = s.split(" - ", limit = 2)
            val (title, artist) = if (parts.size == 2) parts[1].trim() to parts[0].trim() else s to ""
            val right = SlideStream.W - 40f
            val yTitle = (if (artist.isEmpty()) SlideStream.H - 62f else SlideStream.H - 92f) - dy
            val alpha = (a * 255).toInt().coerceIn(0, 255)
            songTitle.alpha = alpha * 0xF2 / 255; songArtist.alpha = alpha * 0xB3 / 255
            note.color = Look.accentNow().argb.toInt(); note.alpha = alpha
            note.textSize = 30f * noteK
            val t = cut(title, 48)
            c.drawText(t, right, yTitle, songTitle)
            c.drawText("♪", right - songTitle.measureText(t) - 14f, yTitle, note)
            if (artist.isNotEmpty()) c.drawText(cut(artist, 56), right, SlideStream.H - 60f - dy, songArtist)
        }
        return { c ->
            val showClock = shownClock
            val song = track
            if (showClock || credit != null || song != null || prevSong != null) c.drawRect(0f, SlideStream.H * 0.62f, SlideStream.W.toFloat(), SlideStream.H.toFloat(), shade)
            if (showClock) {
                val now = java.util.Date()
                c.drawText(timeFmt.format(now), 96f, SlideStream.H - 150f, time)
                c.drawText(dateFmt.format(now).replaceFirstChar { it.titlecase() }, 100f, SlideStream.H - 92f, date)
            }
            // Changement de morceau : l'ancien titre glisse vers le bas en s'effaçant, le nouveau monte en apparaissant
            // (0,7 s, ralenti en fin de course), et la note bat une fois.
            if (song != shownSong) { prevSong = shownSong; shownSong = song; songAt = System.currentTimeMillis() }
            val age = (System.currentTimeMillis() - songAt).toFloat()
            val tIn = (age / 700f).coerceIn(0f, 1f)
            val tOut = (age / 450f).coerceIn(0f, 1f)
            fun easeOut(t: Float) = 1f - (1f - t) * (1f - t) * (1f - t)
            if (tOut < 1f) prevSong?.let { drawSong(c, it, 1f - tOut, 18f * easeOut(tOut), 1f) }
            shownSong?.let {
                val beat = if (tIn < 1f) 1f + 0.35f * kotlin.math.sin(kotlin.math.PI.toFloat() * tIn) else 1f
                drawSong(c, it, easeOut(tIn), -26f * (1f - easeOut(tIn)), beat)
            }
            credit?.let { c.drawText(it, SlideStream.W - 40f, SlideStream.H - 28f, small) }
        }
    }

    // ------------------------------------------------------------------ photos

    private class Image(val bitmap: Bitmap, val credit: String?)

    /**
     * Source de photos d'un thème : tirées au hasard, sans répétition tant qu'il en reste. « Aléatoire » pioche à chaque
     * photo dans un thème au hasard. Une photo trop proche d'une déjà montrée (le même tableau en deux fichiers) est
     * passée, et une texture trop unie aussi.
     */
    private class Images(val theme: Theme) {
        private val queues = HashMap<Theme, ArrayDeque<String>>()
        private val shown = ArrayDeque<ByteArray>()
        /**
         * « Aléatoire » : les thèmes passent chacun une fois par tour, dans un ordre mélangé (pas deux fois de suite) :
         * même place pour chacun, qu'il ait 40 images (l'espace) ou 300 (les paysages).
         */
        private val bag = ArrayDeque<Theme>()
        private var last: Theme? = null
        private fun nextMixed(): Theme {
            if (bag.isEmpty()) {
                var order = MIXED.shuffled()
                if (order.first() == last && order.size > 1) order = order.drop(1) + order.first()
                bag.addAll(order)
            }
            return bag.removeFirst().also { last = it }
        }

        fun next(): Image? {
            if (theme == Theme.MINE) {
                val q = queues.getOrPut(theme) { ArrayDeque() }
                val mine = Look.photos.value
                if (mine.isEmpty()) return null
                if (q.isEmpty()) q.addAll(mine.map { it.path }.shuffled())
                val path = q.removeFirst()
                return runCatching { BitmapFactory.decodeFile(path)?.let { Image(it, null) } }.getOrNull()
            }
            repeat(8) {
                val th = if (theme == Theme.MIX) nextMixed() else theme
                val q = queues.getOrPut(th) { ArrayDeque() }
                if (q.isEmpty()) q.addAll(themeTitles(th).shuffled())
                if (q.isEmpty()) return@repeat
                val img = commons(q.removeFirst(), th) ?: return@repeat
                val sig = signature(img.bitmap)
                if (shown.any { close(it, sig) }) { img.bitmap.recycle(); return@repeat }
                if (th == Theme.TEXTURES && detail(img.bitmap) < 1.0f) { img.bitmap.recycle(); return@repeat }
                shown.addLast(sig); if (shown.size > 300) shown.removeFirst()
                return img
            }
            return null
        }
    }

    /** Les thèmes où pioche « Aléatoire » (toutes les photos du catalogue, pas les miennes). */
    private val MIXED = listOf(Theme.LANDSCAPES, Theme.MOUNTAINS, Theme.LAKES, Theme.FORESTS, Theme.CITIES, Theme.SPACE, Theme.TEXTURES, Theme.MUSEUM)

    /** Empreinte d'une image (16 × 9 niveaux de gris) : deux fichiers du même tableau se ressemblent à quelques points près. */
    private fun signature(b: Bitmap): ByteArray {
        val s = Bitmap.createScaledBitmap(b, 16, 9, true)
        val out = ByteArray(144) { i -> val c = s.getPixel(i % 16, i / 16); ((android.graphics.Color.red(c) * 3 + android.graphics.Color.green(c) * 6 + android.graphics.Color.blue(c)) / 10).toByte() }
        s.recycle(); return out
    }
    private fun close(a: ByteArray, b: ByteArray): Boolean {
        var d = 0; for (i in a.indices) d += kotlin.math.abs((a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF))
        return d / a.size < 10
    }
    /** Détail fin (écart moyen entre pixels voisins, en 192 × 108) : sous 1, c'est un aplat (peinture unie, enduit blanc…). */
    private fun detail(b: Bitmap): Float {
        val w = 192; val h = 108
        val s = Bitmap.createScaledBitmap(b, w, h, true)
        val px = IntArray(w * h); s.getPixels(px, 0, w, 0, 0, w, h); s.recycle()
        fun l(c: Int) = (((c shr 16) and 0xFF) * 3 + ((c shr 8) and 0xFF) * 6 + (c and 0xFF)) / 10
        var sum = 0L
        for (y in 0 until h - 1) for (x in 0 until w - 1) {
            val v = l(px[y * w + x]); sum += kotlin.math.abs(v - l(px[y * w + x + 1])) + kotlin.math.abs(v - l(px[(y + 1) * w + x]))
        }
        return sum.toFloat() / ((w - 1) * (h - 1) * 2)
    }

    /** Ce qu'on garde d'un thème (tout doit remplir un écran 16/9 et rester net sur une grande télé). */
    private val NOT_ART = Regex("coin|münze|monnaie|obverse|reverse|stater|dinar|aureus|solidus|mouton|ducat|florin|denier|gulden|medal|médaille|\\bmap\\b|carte|atlas|karte", RegexOption.IGNORE_CASE)
    /** Écartées à la main (Guillaume) : la Lune trop petite au-dessus d'éoliennes ou de bureaux. */
    private val SKIP = listOf("Windpark Gollenberg", "Super moon over City of London")
    private fun keep(theme: Theme, title: String, w: Int, h: Int): Boolean {
        val l = title.lowercase()
        if (w <= 0 || h <= 0 || SKIP.any { title.contains(it) }) return false
        return when (theme) {
            // ambientCG : seule la photo de la matière (pas les cartes de relief ou de rugosité) ; très grande, recadrée.
            Theme.TEXTURES -> l.endsWith(" color.png") && minOf(w, h) >= 2000
            // Œuvres : horizontales et grandes (recadrées légèrement pour remplir l'écran), pas de monnaies ni de cartes.
            Theme.MUSEUM -> (l.endsWith(".jpg") || l.endsWith(".jpeg")) && w >= 2400 && w >= h * 1.4 && w <= h * 2.1 && !NOT_ART.containsMatchIn(title)
            else -> (l.endsWith(".jpg") || l.endsWith(".jpeg")) && w >= 2400 && w >= h * 1.4 && w <= h * 2.2 &&
                !NOT_PHOTO.containsMatchIn(l)
        }
    }

    /**
     * Les fichiers d'un thème : ceux de ses catégories (séparées par « | ») ; une catégorie suivie de « /étoile » prend aussi
     * ses sous-catégories (les peintures remarquables sont rangées par pays). Une semaine en cache.
     */
    private fun themeTitles(theme: Theme): List<String> {
        val cats = theme.category!!.split('|')
        val cache = File(app.cacheDir, "ambiance/v2-" + theme.name + ".txt")
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < 7 * 86_400_000L) return cache.readLines().filter { it.isNotBlank() }
        val all = cats.flatMap { c ->
            val list = if (c.endsWith("/*")) c.removeSuffix("/*").let { root -> listOf(root) + subcats(root) } else listOf(c)
            list.flatMap { Thread.sleep(120); files(it, theme) }
                // Textures : autant de chaque matière (sinon le bois, très fourni, prendrait toute la place).
                .let { if (theme == Theme.TEXTURES) it.shuffled().take(12) else it }
        }.distinct()
        if (all.isNotEmpty()) { cache.parentFile?.mkdirs(); cache.writeText(all.joinToString("\n")) }
        return all
    }

    private fun api(params: String): JSONObject {
        val c = Http.open("https://commons.wikimedia.org/w/api.php?format=json&$params", mapOf("User-Agent" to UA), connectTimeout = 8000, readTimeout = 20_000)
        return try { JSONObject(c.inputStream.use { String(it.readBytes()) }) } finally { c.disconnect() }
    }

    private fun subcats(category: String): List<String> = runCatching {
        val a = api("action=query&list=categorymembers&cmtype=subcat&cmlimit=500&cmtitle=" + Http.enc("Category:$category"))
            .getJSONObject("query").getJSONArray("categorymembers")
        (0 until a.length()).map { a.getJSONObject(it).getString("title").removePrefix("Category:") }
    }.getOrDefault(emptyList())

    /** Les fichiers d'une catégorie qui conviennent au thème, d'après leur taille (sans les télécharger). */
    private fun files(category: String, theme: Theme): List<String> = runCatching {
        val out = ArrayList<String>()
        var cont = ""
        do {
            val o = api("action=query&generator=categorymembers&gcmtype=file&gcmlimit=50&prop=imageinfo&iiprop=size&gcmtitle=" +
                Http.enc("Category:$category") + cont)
            o.optJSONObject("query")?.optJSONObject("pages")?.let { pages ->
                for (k in pages.keys()) {
                    val pg = pages.getJSONObject(k)
                    val ii = pg.optJSONArray("imageinfo")?.optJSONObject(0) ?: continue
                    val t = pg.getString("title")
                    if (keep(theme, t, ii.optInt("width"), ii.optInt("height"))) out += t
                }
            }
            val c = o.optJSONObject("continue")
            cont = if (c != null) c.keys().asSequence().joinToString("") { k -> "&" + k + "=" + Http.enc(c.getString(k)) } else ""
            if (cont.isNotEmpty()) Thread.sleep(120)
        } while (cont.isNotEmpty() && out.size < 800)
        out
    }.onFailure { Log.i(TAG, "catégorie $category : ${it.message}") }.getOrDefault(emptyList())

    /** Une image de Commons en 1920 px de large, avec son crédit (et le titre de l'œuvre pour l'art). */
    private fun commons(title: String, theme: Theme): Image? = runCatching {
        val o = api("action=query&prop=imageinfo&iiprop=url|size|extmetadata&iiurlwidth=1920&titles=" + Http.enc(title))
        val pages = o.getJSONObject("query").getJSONObject("pages")
        val info = pages.getJSONObject(pages.keys().next()).getJSONArray("imageinfo").getJSONObject(0)
        if (!keep(theme, title, info.optInt("width"), info.optInt("height"))) return@runCatching null
        val thumb = info.optString("thumburl").ifBlank { return@runCatching null }
        val meta = info.optJSONObject("extmetadata")
        fun field(k: String) = meta?.optJSONObject(k)?.optString("value").orEmpty()
            .replace(HTML_TAG, " ").replace(SPACES, " ").trim()
        val artist = field("Artist").take(60)
        val license = field("LicenseShortName")
        // Titre de l'œuvre, sans les codes Wikidata qui le suivent parfois (« label QS:Lfr,"…" », « title QS:P1476,… »).
        val work = if (theme == Theme.MUSEUM) field("ObjectName").replace(WIKIDATA_CODES, "").trim().take(70) else ""
        val ic = Http.open(thumb, mapOf("User-Agent" to UA), connectTimeout = 8000, readTimeout = 20_000)
        val bytes = try { ic.inputStream.use { it.readBytes() } } finally { ic.disconnect() }
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return@runCatching null
        Image(bmp, listOf(work, artist, license, "Wikimedia Commons").filter { it.isNotBlank() }.joinToString(" · "))
    }.onFailure { Log.i(TAG, "image $title : ${it.message}") }.getOrNull()
}

/** Une radio SomaFM (flux MP3 128 kb/s). */
private fun soma(name: String, id: String) = Radio.Station("SomaFM $name", "https://ice1.somafm.com/$id-128-mp3")
/** Une radio de Radio France (flux MP3 128 kb/s). */
private fun rf(name: String, id: String, meta: Int? = null) = Radio.Station(name, "https://icecast.radiofrance.fr/$id-midfi.mp3", meta = meta)
