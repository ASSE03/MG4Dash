package app.mg4dash.system

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Touche Retour partout — fork ASSE03, reprise du portage SWI68 (2026-10-24).
 *
 * Posée par le service d'accessibilité [BackService] dans une fenêtre d'accessibilité,
 * au-dessus de toutes les applis (DiAuto, réglages SAIC, Waze…), même quand MG4Dash n'est pas affiché.
 * Le retour est l'action système « Retour » (performGlobalAction), comme la touche d'un téléphone.
 *
 * Modes (réglage) : 0 = aucun, 1 = bouton flottant (toucher = retour, appui long = accueil MG4Dash,
 * glisser = déplacer, position gardée), 2 = glisser depuis le bord gauche, 3 = depuis le bord droit
 * (bande de 14 dp le long du bord ; glisser d'au moins 70 dp vers l'intérieur = retour).
 */
object BackKey {
    private const val TAG = "Retour"
    @Volatile private var service: AccessibilityService? = null
    private var view: View? = null
    private var shownMode = 0

    fun attach(s: AccessibilityService) { service = s; apply(s) }
    fun detach() { remove(); service = null }

    /** (Re)pose la touche selon le réglage ; appelée au démarrage du service et quand le réglage change. */
    fun apply(context: Context) {
        val s = service ?: return
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            val mode = Prefs(context).backKeyMode
            if (mode == shownMode && (view != null || mode == 0)) return@post
            remove()
            shownMode = mode
            try {
                when (mode) {
                    1 -> addButton(s)
                    2, 3 -> addEdge(s, left = mode == 2)
                }
                if (mode != 0) Log.i(TAG, "touche retour posée (mode $mode)")
            } catch (e: Exception) { Log.w(TAG, "pose impossible : ${e.message}") }
        }
    }

    private fun remove() {
        val v = view ?: return
        try { (v.context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) } catch (_: Exception) {}
        view = null; shownMode = 0
    }

    private fun back() { service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
    private fun home() { service?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME) }

    private fun params(w: Int, h: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    )

    // ── Bouton flottant ──

    @SuppressLint("ClickableViewAccessibility")
    private fun addButton(s: AccessibilityService) {
        val d = s.resources.displayMetrics.density
        val size = (64 * d).toInt()
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val sp = Prefs(s).raw
        val lp = params(size, size).apply {
            gravity = Gravity.TOP or Gravity.START
            x = sp.getInt("back_key_x", s.resources.displayMetrics.widthPixels - size - (24 * d).toInt())
            y = sp.getInt("back_key_y", (s.resources.displayMetrics.heightPixels - size) / 2)
        }
        val v = ArrowView(s, button = true)
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0; var moved = false
        val longPress = Runnable { if (!moved) { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); home(); moved = true } }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y; moved = false
                    v.down = true; v.invalidate(); v.postDelayed(longPress, 600)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!moved && hypot(e.rawX - downX, e.rawY - downY) > 12 * d) { moved = true; v.removeCallbacks(longPress) }
                    if (moved) {
                        val m = s.resources.displayMetrics
                        lp.x = (startX + (e.rawX - downX)).toInt().coerceIn(0, m.widthPixels - size)
                        lp.y = (startY + (e.rawY - downY)).toInt().coerceIn(0, m.heightPixels - size)
                        try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(longPress); v.down = false; v.invalidate()
                    if (moved) sp.edit().putInt("back_key_x", lp.x).putInt("back_key_y", lp.y).apply()
                    else if (e.actionMasked == MotionEvent.ACTION_UP) back()
                }
            }
            true
        }
        wm.addView(v, lp); view = v
    }

    // ── Glissement depuis le bord ──

    @SuppressLint("ClickableViewAccessibility")
    private fun addEdge(s: AccessibilityService, left: Boolean) {
        val d = s.resources.displayMetrics.density
        val strip = (14 * d).toInt(); val wide = (140 * d).toInt(); val trigger = 70 * d
        val wm = s.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val lp = params(strip, WindowManager.LayoutParams.MATCH_PARENT).apply {
            gravity = (if (left) Gravity.START else Gravity.END) or Gravity.TOP
        }
        val v = ArrowView(s, button = false, fromLeft = left)
        var downX = 0f; var fired = false
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; fired = false
                    // Fenêtre élargie le temps du geste, pour dessiner la flèche qui suit le doigt
                    lp.width = wide; try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
                    v.pull = 0f; v.touchY = e.rawY; v.invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = if (left) e.rawX - downX else downX - e.rawX
                    v.pull = (dx / trigger).coerceIn(0f, 1f); v.touchY = e.rawY; v.invalidate()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val dx = if (left) e.rawX - downX else downX - e.rawX
                    if (e.actionMasked == MotionEvent.ACTION_UP && dx >= trigger && !fired && abs(dx) < 2000) { fired = true; back() }
                    v.pull = 0f; v.invalidate()
                    lp.width = strip; try { wm.updateViewLayout(v, lp) } catch (_: Exception) {}
                }
            }
            true
        }
        wm.addView(v, lp); view = v
    }

    /** Dessin : rond avec flèche (bouton), ou flèche qui sort du bord en suivant le doigt (geste). */
    private class ArrowView(context: Context, val button: Boolean, val fromLeft: Boolean = true) : View(context) {
        var down = false
        var pull = 0f
        var touchY = 0f
        private val d = resources.displayMetrics.density
        private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; style = Paint.Style.STROKE; strokeWidth = 4.5f * d
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }

        override fun onDraw(c: Canvas) {
            if (button) {
                val r = width / 2f
                fill.color = if (down) 0xCC2979FF.toInt() else 0x99202633.toInt()
                c.drawCircle(r, r, r - 2 * d, fill)
                fill.color = 0x40FFFFFF; fill.style = Paint.Style.STROKE; fill.strokeWidth = 1.5f * d
                c.drawCircle(r, r, r - 2 * d, fill); fill.style = Paint.Style.FILL
                arrow(c, r - 2 * d, r, 11 * d)
                return
            }
            if (pull <= 0f) return
            val r = 28 * d
            val loc = IntArray(2).also { getLocationOnScreen(it) }
            val y = (touchY - loc[1]).coerceIn(r, height - r)
            val x = if (fromLeft) -r + pull * (r * 2.6f) else width + r - pull * (r * 2.6f)
            fill.color = if (pull >= 1f) 0xE62979FF.toInt() else 0xB3202633.toInt()
            c.drawCircle(x, y, r, fill)
            arrow(c, x, y, 9 * d)
        }

        private fun arrow(c: Canvas, cx: Float, cy: Float, s: Float, flip: Boolean = false) {
            val dir = if (flip) -1 else 1
            val p = Path().apply { moveTo(cx + dir * s * 0.5f, cy - s); lineTo(cx - dir * s * 0.5f, cy); lineTo(cx + dir * s * 0.5f, cy + s) }
            c.drawPath(p, line)
        }
    }
}
