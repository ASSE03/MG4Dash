package app.mg4dash.apps

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import kotlin.math.sqrt

/**
 * Icônes des applis installées dans le style de la page Applis — PORTAGE SWI68 :
 * un symbole d'une seule couleur (comme les applis de la voiture), à la manière de Mg4-Launcher-SWI68.
 *  1. icône adaptative → son calque de premier plan, en couleur unie ;
 *  2. icône sur fond transparent → sa silhouette, en couleur unie ;
 *  3. icône pleine (symbole sur fond coloré) → ce qui se détache du fond ;
 *  4. sinon → icône d'origine désaturée et arrondie ([Result.glyph] = false : affichée en grand, sans case).
 */
object IconStyle {
    private const val SIZE = 96
    data class Result(val bitmap: Bitmap, val glyph: Boolean)

    private val cache = HashMap<String, Result>()

    @Synchronized
    fun style(key: String, d: Drawable, fg: Int): Result {
        val k = "$key#${Integer.toHexString(fg)}"
        cache[k]?.let { return it }
        val r = try { compute(d, fg) } catch (_: Throwable) { null } ?: Result(desaturated(render(d, 1f)), false)
        cache[k] = r
        return r
    }

    private fun compute(d: Drawable, fg: Int): Result? {
        if (d is AdaptiveIconDrawable) {
            d.foreground?.let { layer ->
                // calque de 108 dp dont seuls les 72 dp centraux sont sûrs : agrandi 1,5 ×
                val g = tint(render(layer, 1.5f), fg)
                if (clean(g)) return Result(g, true)
            }
        }
        val raw = render(d, 1f)
        val g = if (coverage(raw) < 0.55f) tint(raw, fg) else fromBackground(raw, fg)
        return if (g != null && clean(g)) Result(g, true) else null
    }

    private fun render(d: Drawable, scale: Float): Bitmap {
        val b = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val inset = Math.round(SIZE * (1 - scale) / 2f)
        d.setBounds(inset, inset, SIZE - inset, SIZE - inset)
        d.draw(Canvas(b))
        return b
    }

    private fun pixels(b: Bitmap) = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }

    private fun coverage(b: Bitmap): Float = pixels(b).count { Color.alpha(it) > 128 } / (b.width * b.height).toFloat()

    /** Garde la forme (alpha), remplace la couleur. */
    private fun tint(raw: Bitmap, fg: Int): Bitmap {
        val px = pixels(raw)
        for (i in px.indices) px[i] = (Color.alpha(px[i]) shl 24) or (fg and 0x00FFFFFF)
        return Bitmap.createBitmap(px, raw.width, raw.height, Bitmap.Config.ARGB_8888)
    }

    /** Icône pleine : couleur de fond estimée sur un anneau intérieur, le symbole est ce qui s'en écarte. */
    private fun fromBackground(raw: Bitmap, fg: Int): Bitmap? {
        val w = raw.width; val h = raw.height
        val px = pixels(raw)
        var r = 0L; var g = 0L; var b = 0L; var n = 0
        val m = w / 6
        var i = m
        while (i < w - m) {
            for (s in intArrayOf(px[m * w + i], px[(h - 1 - m) * w + i], px[i * w + m], px[i * w + (w - 1 - m)])) {
                if (Color.alpha(s) < 200) continue
                r += Color.red(s); g += Color.green(s); b += Color.blue(s); n++
            }
            i += 2
        }
        if (n == 0) return null
        val br = r / n; val bg = g / n; val bb = b / n
        for (k in px.indices) {
            val p = px[k]; val a = Color.alpha(p)
            if (a < 60) { px[k] = 0; continue }
            val dr = (Color.red(p) - br).toDouble(); val dg = (Color.green(p) - bg).toDouble(); val db = (Color.blue(p) - bb).toDouble()
            val dist = sqrt(dr * dr + dg * dg + db * db)
            val alpha = ((dist - 40) * 3.2).coerceIn(0.0, 255.0).toInt()
            px[k] = ((alpha * a / 255) shl 24) or (fg and 0x00FFFFFF)
        }
        return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
    }

    /** Un symbole est exploitable s'il couvre une part raisonnable de la case. */
    private fun clean(b: Bitmap): Boolean = coverage(b).let { it > 0.03f && it < 0.6f }

    private fun desaturated(raw: Bitmap): Bitmap {
        val s = raw.width
        val out = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.clipPath(Path().apply { addRoundRect(0f, 0f, s.toFloat(), s.toFloat(), s * 0.24f, s * 0.24f, Path.Direction.CW) })
        val p = Paint(Paint.FILTER_BITMAP_FLAG).apply { colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0.15f) }) }
        c.drawBitmap(raw, 0f, 0f, p)
        return out
    }
}
