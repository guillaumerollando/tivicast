package com.rollandostudio.universaltvcast.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

/**
 * Le style de l'appli et de l'écran d'attente de la télé (pack soutien) : couleur d'accent, fond noir OLED,
 * écran d'attente (classique, photo, horloge), message, écran « vivant », icône de l'appli.
 * Gratuit pour tous : l'ambre, le fond nuit, l'écran d'attente classique, l'icône d'origine.
 */
object Look {
    /** Couleur d'accent : (nom de clé, couleur ARGB). La première est celle d'origine, gratuite. */
    enum class Accent(val argb: Long) {
        AMBER(0xFFFFB86B), CORAL(0xFFFF8F7A), MINT(0xFF7FE0B8), AZURE(0xFF7EB8FF), LAVENDER(0xFFC4A8FF), ROSE(0xFFFF8AC6),
        // Plus vives, toujours lisibles sur le fond sombre.
        FLAME(0xFFFF6E4A), TURQUOISE(0xFF3FD6E0), GOLD(0xFFFFD23F)
    }

    enum class Idle { CLASSIC, PHOTO, MESSAGE }
    /**
     * Écran « Message » : tout se compose à partir de choix guidés, pour qu'aucune combinaison ne rende mal.
     * Fond : une lueur, deux lueurs (comme l'écran classique), un dégradé, ou le noir.
     */
    enum class ClockBg { GLOW, DUO, GRADIENT, BLACK }
    /** Duos de couleurs qui vont ensemble (première : la couleur de l'appli, avec le turquoise de l'écran classique). */
    enum class Theme(val a: Long, val b: Long) {
        APP(0, 0xFF39A89A), SUNSET(0xFFFFA24C, 0xFFFF5E8A), OCEAN(0xFF3A8DFF, 0xFF2FD3C6), FOREST(0xFF46B873, 0xFFE3B341),
        NIGHT(0xFF8A5CFF, 0xFF3A6BFF), EMBER(0xFFFF7A2F, 0xFFE02D3C), SILVER(0xFFE8E8EE, 0xFF8C93A3);
        /** Les deux couleurs, la première suivant la couleur de l'appli pour [APP]. */
        fun colors(): Pair<Int, Int> = (if (this == APP) accentNow().argb.toInt() else a.toInt()) to b.toInt()
    }
    /** Écriture du message : affiche (gras), élégant (à empattements), manuscrit. */
    enum class Script { POSTER, ELEGANT, HANDWRITTEN }
    /** Place du texte : centré, ou en bas à gauche façon affiche. */
    enum class Place { CENTER, CORNER }
    /** Motif discret : les ondes de l'écran classique, des points, ou rien. */
    enum class Motif { WAVES, DOTS, NONE }

    /** Icônes de l'appli (alias du lanceur) : la première est celle d'origine. */
    enum class Icon(val alias: String) {
        NIGHT(".LauncherNight"), OCEAN(".LauncherOcean"), PLUM(".LauncherPlum"), FOREST(".LauncherForest"), BLACK(".LauncherBlack")
    }

    private const val PREFS = "look"
    /** Photos de l'écran d'attente et de l'ambiance (« Mes photos »). */
    const val MAX_PHOTOS = 30
    private lateinit var app: Context
    private val prefs get() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private val _accent = MutableStateFlow(Accent.AMBER)
    val accent: StateFlow<Accent> = _accent
    private val _oled = MutableStateFlow(false)
    val oled: StateFlow<Boolean> = _oled
    /** Date du dernier choix de couleur ou de noir intégral (ms), ici ou sur un PC relié (PcLook) ; 0 : jamais. */
    private val _lookAt = MutableStateFlow(0L)
    val lookAt: StateFlow<Long> = _lookAt
    private val _idle = MutableStateFlow(Idle.CLASSIC)
    val idle: StateFlow<Idle> = _idle
    private val _message = MutableStateFlow("")
    val message: StateFlow<String> = _message
    private val _icon = MutableStateFlow(Icon.NIGHT)
    val icon: StateFlow<Icon> = _icon
    private val _clockBg = MutableStateFlow(ClockBg.DUO)
    val clockBg: StateFlow<ClockBg> = _clockBg
    private val _theme = MutableStateFlow(Theme.APP)
    val theme: StateFlow<Theme> = _theme
    private val _script = MutableStateFlow(Script.POSTER)
    val script: StateFlow<Script> = _script
    private val _place = MutableStateFlow(Place.CENTER)
    val place: StateFlow<Place> = _place
    private val _motif = MutableStateFlow(Motif.WAVES)
    val motif: StateFlow<Motif> = _motif
    private val _subline = MutableStateFlow("")
    val subline: StateFlow<String> = _subline
    /** Image ronde (logo, photo de famille) posée près du message ; null : aucune. */
    private val _emblem = MutableStateFlow<File?>(null)
    val emblem: StateFlow<File?> = _emblem
    /**
     * Photo de l'écran d'attente : une seule, recadrée au format de la télé (1920 × 1080), à part des photos de
     * l'Ambiance (« Mes photos »). L'original réduit est gardé pour recadrer plus tard.
     */
    private val _idlePhoto = MutableStateFlow<File?>(null)
    val idlePhoto: StateFlow<File?> = _idlePhoto
    private fun idleDir() = File(app.filesDir, "attente").apply { mkdirs() }
    fun idleOriginal(): File = File(idleDir(), "original.jpg")

    /** Garde une copie réduite (3000 px au plus) de la photo choisie, à recadrer ensuite. */
    fun setIdleOriginal(uri: Uri) {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
        var k = 1
        while (maxOf(o.outWidth, o.outHeight) / (k * 2) >= 3000) k *= 2
        val bmp = app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = k }) }
            ?: throw java.io.IOException("photo illisible")
        val rotated = rotateFromExif(uri, bmp)
        idleOriginal().outputStream().use { rotated.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        if (rotated !== bmp) bmp.recycle()
        rotated.recycle()
    }

    /** Photos prises de travers (indication EXIF) : remises droites, comme dans la galerie. */
    private fun rotateFromExif(uri: Uri, b: Bitmap): Bitmap {
        val deg = runCatching {
            app.contentResolver.openInputStream(uri)?.use { s ->
                when (android.media.ExifInterface(s).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            } ?: 0f
        }.getOrDefault(0f)
        if (deg == 0f) return b
        val m = android.graphics.Matrix().apply { postRotate(deg) }
        return Bitmap.createBitmap(b, 0, 0, b.width, b.height, m, true)
    }

    /**
     * Recadre l'original : [l], [t], [r], [b] en fraction de l'image (0 à 1), au format 16:9. Écrit l'image de l'écran
     * d'attente (1920 × 1080) et passe l'écran d'attente sur « Photo ».
     */
    fun cropIdle(l: Float, t: Float, r: Float, b: Float) {
        val src = BitmapFactory.decodeFile(idleOriginal().path) ?: throw java.io.IOException("original absent")
        val rect = android.graphics.Rect((l * src.width).toInt(), (t * src.height).toInt(), (r * src.width).toInt(), (b * src.height).toInt())
        val out = Bitmap.createBitmap(1920, 1080, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).drawBitmap(src, rect, android.graphics.Rect(0, 0, 1920, 1080), android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG))
        src.recycle()
        val f = File(idleDir(), "ecran.jpg")
        f.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        out.recycle()
        _idlePhoto.value = null
        _idlePhoto.value = f
    }

    private val _photos = MutableStateFlow<List<File>>(emptyList())
    val photos: StateFlow<List<File>> = _photos

    fun init(ctx: Context) {
        app = ctx.applicationContext
        val p = prefs
        _accent.value = runCatching { Accent.valueOf(p.getString("accent", "AMBER")!!) }.getOrDefault(Accent.AMBER)
        _oled.value = p.getBoolean("oled", false)
        _lookAt.value = p.getLong("look_at", 0L)
        // « Horloge » (CLOCK) est devenue « Message » : l'écran d'attente est une image fixe, l'heure s'y figeait.
        _idle.value = runCatching { Idle.valueOf(p.getString("idle", "CLASSIC")!!.replace("CLOCK", "MESSAGE")) }.getOrDefault(Idle.CLASSIC)
        _message.value = p.getString("message", "").orEmpty()
        _clockBg.value = runCatching { ClockBg.valueOf(p.getString("clock_bg", "DUO")!!) }.getOrDefault(ClockBg.DUO)
        _theme.value = runCatching { Theme.valueOf(p.getString("theme", "APP")!!) }.getOrDefault(Theme.APP)
        _script.value = runCatching { Script.valueOf(p.getString("script", "POSTER")!!) }.getOrDefault(Script.POSTER)
        _place.value = runCatching { Place.valueOf(p.getString("place", "CENTER")!!) }.getOrDefault(Place.CENTER)
        _motif.value = runCatching { Motif.valueOf(p.getString("motif", "WAVES")!!) }.getOrDefault(Motif.WAVES)
        _subline.value = p.getString("subline", "").orEmpty()
        _emblem.value = emblemFile().takeIf { it.exists() }
        _icon.value = runCatching { Icon.valueOf(p.getString("icon", "NIGHT")!!) }.getOrDefault(Icon.NIGHT)
        _photos.value = photoDir().listFiles()?.filter { it.extension == "jpg" }?.sortedBy { it.name }.orEmpty()
        _idlePhoto.value = File(app.filesDir, "attente/ecran.jpg").takeIf { it.exists() }
    }

    /** Les réglages du pack ne valent que pour qui l'a (sinon : le style d'origine, sans rien effacer). */
    private fun pack() = Supporter.unlocked.value

    /** Ce qui s'applique vraiment (le choix enregistré, ou l'origine sans le pack). */
    fun accentNow() = if (pack()) accent.value else Accent.AMBER
    fun idleNow() = if (pack()) idle.value else Idle.CLASSIC
    fun messageNow() = if (pack()) message.value.trim() else ""

    fun setAccent(a: Accent) { _accent.value = a; prefs.edit().putString("accent", a.name).apply(); chosen() }
    fun setOled(on: Boolean) { _oled.value = on; prefs.edit().putBoolean("oled", on).apply(); chosen() }
    /** Un choix fait ici : sa date passe après toutes celles déjà vues, pour qu'il gagne aussi sur le PC relié. */
    private fun chosen() {
        _lookAt.value = maxOf(System.currentTimeMillis(), _lookAt.value + 1)
        prefs.edit().putLong("look_at", _lookAt.value).apply()
    }

    /** Choisis sur un PC relié, plus récents qu'ici : repris tels quels, avec leur date ([accent] null : garder la nôtre). */
    fun fromPc(accent: Accent?, oled: Boolean, at: Long) {
        if (at <= _lookAt.value) return
        val e = prefs.edit()
        accent?.let { _accent.value = it; e.putString("accent", it.name) }
        _oled.value = oled; e.putBoolean("oled", oled)
        _lookAt.value = at; e.putLong("look_at", at)
        e.apply()
    }
    fun setIdle(i: Idle) { _idle.value = i; prefs.edit().putString("idle", i.name).apply() }
    fun setMessage(m: String) { _message.value = m.take(60); prefs.edit().putString("message", m.take(60)).apply() }
    fun setClockBg(b: ClockBg) { _clockBg.value = b; prefs.edit().putString("clock_bg", b.name).apply() }
    fun setTheme(t: Theme) { _theme.value = t; prefs.edit().putString("theme", t.name).apply() }
    fun setScript(s: Script) { _script.value = s; prefs.edit().putString("script", s.name).apply() }
    fun setPlace(pl: Place) { _place.value = pl; prefs.edit().putString("place", pl.name).apply() }
    fun setMotif(m: Motif) { _motif.value = m; prefs.edit().putString("motif", m.name).apply() }
    fun setSubline(t: String) { _subline.value = t.take(40); prefs.edit().putString("subline", t.take(40)).apply() }
    fun sublineNow() = if (pack()) subline.value.trim() else ""

    private fun emblemFile() = File(app.filesDir, "emblem.png")
    /** L'image ronde : recadrée au carré au centre, 512 px (à appeler hors du fil principal). */
    fun setEmblem(uri: Uri?) {
        val f = emblemFile()
        if (uri == null) { f.delete(); _emblem.value = null; return }
        // ImageDecoder tient compte de l'orientation de la photo (sinon une photo prise en portrait arrive couchée).
        val src = runCatching {
            if (android.os.Build.VERSION.SDK_INT >= 28) android.graphics.ImageDecoder.decodeBitmap(android.graphics.ImageDecoder.createSource(app.contentResolver, uri)) { d, info, _ ->
                d.allocator = android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
                val m = minOf(info.size.width, info.size.height)
                if (m > 1536) d.setTargetSampleSize(m / 1024)
            } else app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        }.getOrNull() ?: return
        val side = minOf(src.width, src.height)
        val sq = Bitmap.createBitmap(src, (src.width - side) / 2, (src.height - side) / 2, side, side)
        val out = Bitmap.createScaledBitmap(sq, 512, 512, true)
        f.outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        if (sq !== src) sq.recycle(); src.recycle(); out.recycle()
        // Nouvel objet : l'aperçu et l'image de la télé se refont.
        _emblem.value = null; _emblem.value = File(f.path)
    }

    /**
     * Choisit l'icône de l'écran d'accueil (un alias du lanceur). Elle n'est posée qu'en quittant l'appli ([applyIcon]) :
     * éteindre l'alias qui a lancé l'appli ferme sa tâche, ce qui la ferait disparaître sous les doigts.
     */
    fun setIcon(i: Icon) { _icon.value = i; prefs.edit().putString("icon", i.name).apply() }

    /** Pose l'icône choisie (rien si elle l'est déjà). Sans le pack : l'icône d'origine. */
    fun applyIcon() {
        if (!::app.isInitialized) return
        val want = if (pack()) icon.value else Icon.NIGHT
        val pm = app.packageManager
        fun cn(i: Icon) = android.content.ComponentName(app.packageName, app.packageName + i.alias)
        val on = android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        val off = android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        val current = runCatching { pm.getComponentEnabledSetting(cn(want)) }.getOrNull()
        // NIGHT est allumée par défaut dans le manifeste ; les autres éteintes par défaut.
        val alreadyOn = current == on || (current == android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT && want == Icon.NIGHT)
        if (alreadyOn && Icon.entries.none { it != want && runCatching { pm.getComponentEnabledSetting(cn(it)) }.getOrNull() == on }) return
        runCatching { pm.setComponentEnabledSetting(cn(want), on, android.content.pm.PackageManager.DONT_KILL_APP) }
        Icon.entries.filter { it != want }.forEach {
            runCatching { pm.setComponentEnabledSetting(cn(it), off, android.content.pm.PackageManager.DONT_KILL_APP) }
        }
    }

    // ------------------------------------------------------------------ photos de l'écran d'attente

    private fun photoDir() = File(app.filesDir, "idle").apply { mkdirs() }

    /**
     * Garde une copie réduite (1920 px, JPEG) des photos choisies : elles restent même si l'original bouge, et ne
     * pèsent que quelques centaines de Ko chacune. 12 au plus ; les nouvelles remplacent les anciennes.
     */
    fun setPhotos(uris: List<Uri>) {
        val dir = photoDir()
        dir.listFiles()?.forEach { it.delete() }
        val out = uris.take(MAX_PHOTOS).mapIndexedNotNull { i, u ->
            runCatching {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                app.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
                var k = 1
                while (maxOf(o.outWidth, o.outHeight) / (k * 2) >= 1920) k *= 2
                val bmp = app.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = k }) }
                    ?: return@runCatching null
                val f = File(dir, "%02d.jpg".format(i))
                f.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 86, it) }
                bmp.recycle()
                f
            }.getOrNull()
        }
        _photos.value = out
    }
}
