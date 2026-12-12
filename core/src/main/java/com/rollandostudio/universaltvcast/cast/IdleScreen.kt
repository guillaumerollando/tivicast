package com.rollandostudio.universaltvcast.cast

import android.content.Context
import com.rollandostudio.universaltvcast.core.R
import com.rollandostudio.universaltvcast.data.Look
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import androidx.core.content.res.ResourcesCompat
import java.io.ByteArrayOutputStream

/**
 * Écran d'attente affiché sur la télé entre deux vidéos, à la fin d'une vidéo ou quand on arrête :
 * la télé reste sur le lecteur au lieu de repartir sur sa dernière source (HDMI…), et la vidéo suivante
 * démarre plus vite. Image 1920 × 1080 dessinée sur le téléphone, aux couleurs de l'appli.
 */
object IdleScreen {
    private var cached: Pair<String, ByteArray>? = null // (ce qui est affiché, image)

    /**
     * L'écran d'attente, selon le style choisi (pack soutien) : classique, photo ou message, avec le message perso.
     * Toujours une image fixe (la télé refuse qu'on la remplace pendant qu'elle l'affiche).
     */
    fun jpeg(ctx: Context): ByteArray {
        val look = Look
        val style = look.idleNow()
        val accent = look.accentNow().argb.toInt()
        val custom = look.messageNow()
        val photos = look.photos.value
        // Photo recadrée de l'écran d'attente ; sinon (réglage d'avant) la première photo choisie.
        val photo = if (style == Look.Idle.PHOTO) look.idlePhoto.value ?: photos.firstOrNull() else null
        val line = custom.ifEmpty { ctx.getString(R.string.tv_idle_line) }
        val d = Design(look.theme.value, look.clockBg.value, look.script.value, look.place.value, look.motif.value,
            look.sublineNow(), look.emblem.value?.takeIf { it.exists() })
        val key = "$style|$accent|$line|${photo?.path}|${photo?.lastModified()}|$d|${d.emblem?.lastModified()}"
        cached?.let { (k, b) -> if (k == key) return b }
        val bytes = when {
            // Sans texte choisi : l'exemple proposé dans le champ (« Bienvenue chez nous ! »), plutôt qu'une consigne.
            style == Look.Idle.MESSAGE -> message(ctx, custom.ifEmpty { ctx.getString(R.string.style_message_hint) }, d)
            photo != null -> photo(ctx, photo, accent, custom, d)
            else -> classic(ctx, line, accent)
        }
        cached = key to bytes
        return bytes
    }

    /** Les choix de l'écran « Message » (pack soutien). */
    private data class Design(val theme: Look.Theme, val bg: Look.ClockBg, val script: Look.Script, val place: Look.Place,
                              val motif: Look.Motif, val subline: String, val emblem: java.io.File?)

    /** Police du message : affiche (Inter très grasse), élégant (à empattements), manuscrit (du système). */
    private fun scriptFace(ctx: Context, s: Look.Script): Typeface = when (s) {
        Look.Script.POSTER -> Typeface.create(fonts(ctx).first, Typeface.BOLD)
        Look.Script.ELEGANT -> Typeface.create("serif", Typeface.NORMAL)
        Look.Script.HANDWRITTEN -> Typeface.create("cursive", Typeface.BOLD)
    }

    /** L'image ronde (logo, photo de famille), avec un fin liseré de la couleur [ring]. */
    private fun drawEmblem(c: Canvas, f: java.io.File, cx: Float, cy: Float, r: Float, ring: Int) {
        val src = android.graphics.BitmapFactory.decodeFile(f.path) ?: return
        val p = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        p.color = 0x55000000; c.drawCircle(cx, cy + 10f, r + 8f, p) // ombre légère
        p.shader = android.graphics.BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(android.graphics.Matrix().apply { setScale(2 * r / src.width, 2 * r / src.height); postTranslate(cx - r, cy - r) })
        }
        c.drawCircle(cx, cy, r, p)
        p.shader = null; p.style = Paint.Style.STROKE; p.strokeWidth = 6f; p.color = ring
        c.drawCircle(cx, cy, r + 3f, p)
        src.recycle()
    }

    private fun fonts(ctx: Context): Pair<Typeface, Typeface> =
        (runCatching { ResourcesCompat.getFont(ctx, R.font.inter_display_extrabold) }.getOrNull() ?: Typeface.DEFAULT_BOLD) to
            (runCatching { ResourcesCompat.getFont(ctx, R.font.inter_regular) }.getOrNull() ?: Typeface.DEFAULT)

    private fun encode(bmp: Bitmap): ByteArray {
        val out = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 92, out)
        bmp.recycle()
        return out.toByteArray()
    }

    private fun alpha(c: Int, a: Int) = (c and 0x00FFFFFF) or (a shl 24)

    /**
     * Message (pack soutien) : le texte choisi en grand, composé à partir de choix guidés (thème de deux couleurs, fond,
     * écriture, place, motif, petite ligne, image ronde) : toutes les combinaisons restent lisibles et soignées.
     * Une image fixe : elle dit ce qu'elle montre. Pas de signature du studio : c'est l'écran de ceux qui ont soutenu l'appli.
     */
    private fun message(ctx: Context, text: String, d: Design): ByteArray {
        val w = 1920; val h = 1080
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val (ca, cb) = d.theme.colors()
        val wf = w.toFloat(); val hf = h.toFloat()
        when (d.bg) {
            Look.ClockBg.BLACK -> c.drawColor(0xFF000000.toInt())
            Look.ClockBg.GRADIENT -> {
                p.shader = LinearGradient(0f, 0f, wf, hf, intArrayOf(mix(ca, 0xFF0B0C0F.toInt(), 0.5f), 0xFF0B0C0F.toInt(), mix(cb, 0xFF0B0C0F.toInt(), 0.55f)),
                    floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, wf, hf, p)
            }
            Look.ClockBg.GLOW -> {
                c.drawColor(0xFF0B0C0F.toInt())
                val cx = if (d.place == Look.Place.CORNER) w * 0.3f else w / 2f
                p.shader = RadialGradient(cx, h * 0.5f, 1100f, intArrayOf(alpha(ca, 0x60), alpha(ca, 0)), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, wf, hf, p)
            }
            Look.ClockBg.DUO -> {
                // Comme l'écran classique : une lueur en haut à gauche, l'autre couleur en bas à droite.
                c.drawColor(0xFF0F1115.toInt())
                p.shader = RadialGradient(260f, 120f, 1150f, intArrayOf(alpha(ca, 0x6A), alpha(ca, 0)), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, wf, hf, p)
                p.shader = RadialGradient(1700f, 1000f, 1050f, intArrayOf(alpha(cb, 0x5A), alpha(cb, 0)), null, Shader.TileMode.CLAMP)
                c.drawRect(0f, 0f, wf, hf, p)
            }
        }
        p.shader = null
        // Motif discret.
        when (d.motif) {
            Look.Motif.WAVES -> {
                p.style = Paint.Style.STROKE; p.strokeWidth = 14f; p.color = 0x14FFFFFF
                for (i in 1..4) { val r = 260f * i; c.drawArc(RectF(w + 60f - r, h + 60f - r, w + 60f + r, h + 60f + r), 180f, 90f, false, p) }
                p.style = Paint.Style.FILL
            }
            Look.Motif.DOTS -> {
                // Une trame de points qui s'efface vers le centre (le texte reste net).
                p.style = Paint.Style.FILL
                var y = 40f
                while (y < h) {
                    var x = 40f
                    while (x < w) {
                        val dx = (x - w / 2f) / (w / 2f); val dy = (y - h / 2f) / (h / 2f)
                        val e = ((kotlin.math.sqrt(dx * dx + dy * dy) - 0.55f) / 0.6f).coerceIn(0f, 1f)
                        if (e > 0.02f) { p.color = alpha(0xFFFFFFFF.toInt(), (e * 0x22).toInt()); c.drawCircle(x, y, 3.2f, p) }
                        x += 56f
                    }
                    y += 56f
                }
            }
            Look.Motif.NONE -> {}
        }
        // Le texte : le plus grand corps qui tienne en trois lignes au plus.
        val corner = d.place == Look.Place.CORNER
        val tp = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = scriptFace(ctx, d.script); color = 0xFFFFFFFF.toInt()
            letterSpacing = if (d.script == Look.Script.POSTER) -0.01f else 0f
        }
        val maxW = (w * if (corner) 0.62f else 0.8f).toInt()
        val big = if (d.script == Look.Script.HANDWRITTEN) 210f else 190f
        var size = if (corner) big * 0.8f else big
        var layout: android.text.StaticLayout
        while (true) {
            tp.textSize = size
            layout = android.text.StaticLayout.Builder.obtain(text, 0, text.length, tp, maxW)
                .setAlignment(if (corner) android.text.Layout.Alignment.ALIGN_NORMAL else android.text.Layout.Alignment.ALIGN_CENTER)
                .setLineSpacing(0f, 1.05f).build()
            if ((layout.lineCount <= 3 && layout.height < h * (if (d.emblem != null) 0.45f else 0.55f)) || size <= 70f) break
            size -= 10f
        }
        val (_, regular) = fonts(ctx)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = regular; textSize = 54f; letterSpacing = 0.04f; color = mix(0xFFFFFFFF.toInt(), ca, 0.3f)
            textAlign = if (corner) Paint.Align.LEFT else Paint.Align.CENTER
        }
        val er = 120f // rayon de l'image ronde
        val emblemH = if (d.emblem != null) er * 2 + 60f else 0f
        val subH = if (d.subline.isNotEmpty()) 110f else 0f
        val barH = 70f
        if (!corner) {
            val total = emblemH + layout.height + barH + subH
            var y = (h - total) / 2f
            d.emblem?.let { drawEmblem(c, it, w / 2f, y + er, er, ca); y += emblemH }
            c.save(); c.translate((w - maxW) / 2f, y); layout.draw(c); c.restore()
            y += layout.height + 50f
            p.color = ca; p.strokeWidth = 8f; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(w / 2f - 70f, y, w / 2f + 70f, y, p)
            if (d.subline.isNotEmpty()) c.drawText(d.subline, w / 2f, y + 100f, sp)
        } else {
            // En bas à gauche, façon affiche : trait de couleur, message, petite ligne ; l'image au-dessus.
            val left = 150f
            var y = h - 140f - subH - layout.height
            d.emblem?.let { drawEmblem(c, it, left + er, y - 60f - er - 70f, er, ca) }
            p.color = ca; p.strokeWidth = 10f; p.strokeCap = Paint.Cap.ROUND
            c.drawLine(left, y - 40f, left + 120f, y - 40f, p)
            c.save(); c.translate(left, y); layout.draw(c); c.restore()
            y += layout.height
            if (d.subline.isNotEmpty()) c.drawText(d.subline, left, y + 90f, sp)
        }
        return encode(bmp)
    }

    /** Mélange [a] avec [b] ([t] = part de [b]). */
    private fun mix(a: Int, b: Int, t: Float): Int {
        fun ch(x: Int, sh: Int) = (x shr sh) and 0xFF
        fun m(sh: Int) = (ch(a, sh) * (1 - t) + ch(b, sh) * t).toInt()
        return (0xFF shl 24) or (m(16) shl 16) or (m(8) shl 8) or m(0)
    }

    /** Une photo du téléphone en plein écran, assombrie en bas pour le message. */
    private fun photo(ctx: Context, f: java.io.File, accent: Int, message: String, d: Design): ByteArray {
        val w = 1920; val h = 1080
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF000000.toInt())
        val src = android.graphics.BitmapFactory.decodeFile(f.path)
        if (src != null) {
            // Remplit l'écran (recadrage au centre).
            val scale = maxOf(w.toFloat() / src.width, h.toFloat() / src.height)
            val dw = src.width * scale; val dh = src.height * scale
            c.drawBitmap(src, null, RectF((w - dw) / 2, (h - dh) / 2, (w + dw) / 2, (h + dh) / 2), Paint(Paint.FILTER_BITMAP_FLAG))
            src.recycle()
        }
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, h * 0.55f, 0f, h.toFloat(), 0x00000000, 0xCC000000.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        // Le message dans l'écriture choisie, la petite ligne dessous, l'image ronde à gauche.
        val (_, regular) = fonts(ctx)
        var x = 90f
        d.emblem?.let { drawEmblem(c, it, x + 70f, h - 160f, 70f, accent); x += 180f }
        var y = h - 90f
        if (d.subline.isNotEmpty()) {
            p.typeface = regular; p.textSize = 44f; p.letterSpacing = 0.04f; p.color = 0xDDFFFFFF.toInt()
            c.drawText(d.subline, x, y, p); y -= 70f; p.letterSpacing = 0f
        } else if (d.emblem != null) y -= 30f
        if (message.isNotEmpty()) {
            p.typeface = scriptFace(ctx, d.script); p.textSize = if (d.script == Look.Script.HANDWRITTEN) 92f else 80f; p.color = 0xFFFFFFFF.toInt()
            c.drawText(message, x, y, p)
        }
        // Petite marque de l'appli, en bas à droite, à la couleur d'accent.
        val logo = ResourcesCompat.getDrawable(ctx.resources, R.drawable.ic_logo, null)?.mutate()
        logo?.let { it.setTint(accent); it.alpha = 210; it.setBounds(w - 150, h - 150, w - 80, h - 80); it.draw(c) }
        return encode(bmp)
    }

    /** L'écran d'origine (lueurs, logo, « Universal TV Cast »), à la couleur d'accent. */
    private fun classic(ctx: Context, line: String, accent: Int): ByteArray {
        val w = 1920
        val h = 1080
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF0F1115.toInt())
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        // Lueurs de la couleur d'accent (haut gauche) et turquoise (bas droite), comme la carte d'accueil.
        p.shader = RadialGradient(260f, 120f, 1100f, intArrayOf(alpha(accent, 0x66), alpha(accent, 0)), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = RadialGradient(1700f, 1000f, 1000f, intArrayOf(0x5539A89A, 0x0039A89A), null, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        // Ondes de diffusion discrètes en bas à droite.
        p.style = Paint.Style.STROKE
        p.strokeWidth = 14f
        p.color = 0x14FFFFFF
        for (i in 1..4) {
            val r = 260f * i
            c.drawArc(RectF(w + 60f - r, h + 60f - r, w + 60f + r, h + 60f + r), 180f, 90f, false, p)
        }
        p.style = Paint.Style.FILL

        // Logo.
        val logo = ResourcesCompat.getDrawable(ctx.resources, R.drawable.ic_logo, null)?.mutate()
        val cx = w / 2f
        logo?.let {
            it.setTint(accent)
            it.setBounds((cx - 90).toInt(), 250, (cx + 90).toInt(), 430)
            it.draw(c)
        }
        val display = runCatching { ResourcesCompat.getFont(ctx, R.font.inter_display_extrabold) }.getOrNull() ?: Typeface.DEFAULT_BOLD
        val regular = runCatching { ResourcesCompat.getFont(ctx, R.font.inter_regular) }.getOrNull() ?: Typeface.DEFAULT
        p.textAlign = Paint.Align.CENTER
        p.typeface = Typeface.create(display, Typeface.BOLD)
        p.textSize = 40f
        p.letterSpacing = 0.35f
        p.color = accent
        c.drawText("UNIVERSAL", cx + 7f, 520f, p)
        p.letterSpacing = -0.02f
        p.textSize = 150f
        p.shader = LinearGradient(0f, 560f, 0f, 700f, 0xFFFFFFFF.toInt(), 0xFFECE7E1.toInt(), Shader.TileMode.CLAMP)
        c.drawText("TV Cast", cx, 680f, p)
        p.shader = null
        p.typeface = regular
        p.textSize = 44f
        p.letterSpacing = 0.01f
        p.color = 0xFFBDB6AD.toInt()
        c.drawText(line, cx, 800f, p)
        // Signature du studio en bas, petite et discrète (le logo, à défaut le nom).
        val studio = runCatching { android.graphics.BitmapFactory.decodeResource(ctx.resources, R.drawable.rollando_studio) }.getOrNull()
        if (studio != null) {
            val lw = 180f
            val lh = lw * studio.height / studio.width
            val sp = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply { alpha = 150 }
            // « by » devant le logo, posé sur la ligne de « Rollando. » ; l'ensemble est centré.
            p.textSize = 30f
            p.textAlign = Paint.Align.LEFT
            p.color = Color.argb(150, 255, 255, 255)
            val byW = p.measureText("by")
            val gap = 14f
            val left = cx - (byW + gap + lw) / 2
            val top = h - 60f - lh
            c.drawText("by", left, top + lh * 0.6f, p)
            c.drawBitmap(studio, null, RectF(left + byW + gap, top, left + byW + gap + lw, h - 60f), sp)
            studio.recycle()
        } else {
            p.textSize = 30f
            p.color = Color.argb(110, 255, 255, 255)
            c.drawText("by Rollando Studio", cx, h - 70f, p)
        }

        return encode(bmp)
    }
}
