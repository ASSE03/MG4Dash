package app.mg4dash.system

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import app.mg4dash.car.CarProps
import app.mg4dash.map.NavRepo
import app.mg4dash.radar.RadarRepo
import app.mg4dash.media.MediaHub
import app.mg4dash.ui.NavArrowView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Module MG4Dash sur l'écran conducteur (combiné) — fork ASSE03, repris du portage SWI68 (2026-10-19).
 *
 * Fork ASSE03 (06/12) : la limitation vient de l'avertisseur de MG4Dash ([RadarRepo], quand sa carte est placée sur
 * l'accueil) ; le guidage de MG4Link (ou de toute appli Android Auto) par [NavRepo].
 *
 * Écrit pour MG4Dash, d'après la méthode décrite par MG4Control 2.6.9 : sur SWI68/133/165, la zone
 * centrale du combiné est un écran Android à part (n° 1, 800 × 480 px) où tourne l'appli SAIC du
 * combiné. Une fenêtre superposée posée sur cet écran, à la place du carré de droite de cette appli
 * (260 px, marges 424 à gauche et 32 en haut), s'y affiche.
 *
 * Contenu, selon l'onglet choisi au volant (propriété IPK_CLUSTER_TAB_BTN_STS, 1 navigation,
 * 2 musique) :
 *  - Navigation : guidage du téléphone (flèche, distance, rue) ; sans guidage, la limitation seule ;
 *  - Musique : pochette, titre et artiste du lecteur en cours ;
 *  - autres onglets : rien, la page d'origine du combiné reste visible.
 * La limitation de vitesse (OpenStreetMap) est posée en pastille dans le coin, sur les deux onglets.
 * Si l'onglet est illisible, le guidage passe avant la musique.
 */
object ClusterModule {
    private const val TAG = "Combiné"
    private const val PROP_TAB = 0x21407b18
    private const val TAB_NAV = 1
    private const val TAB_MEDIA = 2

    @Volatile var status: String = "désactivé"; private set
    @Volatile private var content = "—"
    @Volatile private var raised = 0
    private var lp: WindowManager.LayoutParams? = null

    /** Ligne du Diagnostic : fenêtre, ce qu'elle montre, et remises au premier plan. */
    fun diagnostics(): String = "$status · contenu $content · remise au premier plan $raised fois"

    /**
     * Portage SWI68 (2026-10-22, « l'affichage sur l'écran conducteur n'est pas apparu ») : quand
     * l'appli du combiné (re)crée sa fenêtre après la nôtre, elle passe devant. La fenêtre est donc
     * retirée puis remise (au-dessus) au changement d'onglet, quand l'écran change d'état, et quelques
     * fois après le démarrage.
     */
    private fun raise(why: String) {
        val v = root ?: return; val m = wm ?: return; val p = lp ?: return
        try { m.removeViewImmediate(v); m.addView(v, p); raised++; Log.i(TAG, "remise au premier plan ($why)") }
        catch (e: Throwable) { Log.w(TAG, "remise au premier plan impossible : ${e.message}") }
    }

    private val main = Handler(Looper.getMainLooper())
    private val reader: Handler by lazy { Handler(HandlerThread("mg4dash-combine").also { it.start() }.looper) }
    private var appCtx: Context? = null
    private var scope: CoroutineScope? = null
    private var wm: WindowManager? = null
    private var root: FrameLayout? = null
    private var displayId: Int? = null
    private var listening = false
    @Volatile private var tab: Int? = null
    @Volatile private var polling = false

    // Vues
    private lateinit var navBox: LinearLayout
    private lateinit var arrow: NavArrowView
    private lateinit var navDist: TextView
    private lateinit var navRoad: TextView
    private lateinit var mediaBox: LinearLayout
    private lateinit var art: ImageView
    private lateinit var miniNav: LinearLayout
    private lateinit var miniArrow: NavArrowView
    private lateinit var miniDist: TextView
    private lateinit var title: TextView
    private lateinit var artist: TextView
    private lateinit var limitSign: TextView
    private lateinit var card: FrameLayout

    /** Applique le réglage (démarrage de l'appli, interrupteur des réglages). */
    fun apply(context: Context) {
        val ctx = context.applicationContext
        appCtx = ctx
        if (Prefs(ctx).clusterModule) start(ctx) else stop()
    }

    private fun start(ctx: Context) {
        if (!listening) {
            (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).registerDisplayListener(displays, main)
            listening = true
        }
        attach()
    }

    fun stop() {
        appCtx?.let { c -> if (listening) (c.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).unregisterDisplayListener(displays) }
        listening = false
        detach()
        status = "désactivé"
    }

    private val displays = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) { attach() }
        override fun onDisplayChanged(id: Int) { if (id == displayId) main.postDelayed({ raise("écran du combiné changé") }, 1500) }
        override fun onDisplayRemoved(id: Int) { if (id == displayId) { detach(); status = "écran du combiné disparu, en attente" } }
    }

    /** Écran du combiné : le premier écran autre que l'écran central (n° 1 relevé par MG4Control). */
    private fun clusterDisplay(ctx: Context): Display? {
        val all = (ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager).displays
        return all.firstOrNull { it.displayId == 1 } ?: all.firstOrNull { it.displayId != Display.DEFAULT_DISPLAY }
    }

    private fun attach() {
        val ctx = appCtx ?: return
        if (root != null || !Prefs(ctx).clusterModule) return
        val d = clusterDisplay(ctx) ?: run { status = "aucun écran de combiné vu par Android, en attente"; return }
        try {
            val m = android.util.DisplayMetrics(); @Suppress("DEPRECATION") d.getRealMetrics(m)
            val w = m.widthPixels; val h = m.heightPixels
            val side = minOf(260, w, h)
            val x = if (w >= 424 + side) 424 + (w - 424 - side) / 2 else (w - side) / 2
            val y = if (h >= 32 + side) 32 + (h - 32 - side) / 2 else (h - side) / 2
            val dctx = ctx.createDisplayContext(d)
            val manager = dctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
            val view = build(dctx, side)
            val params = WindowManager.LayoutParams(side, side,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                android.graphics.PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START; this.x = x; this.y = y; title = "MG4Dash combiné"
            }
            manager.addView(view, params)
            lp = params
            // L'appli du combiné peut créer sa fenêtre après nous au démarrage : on repasse devant
            for (s in longArrayOf(10_000, 30_000, 90_000)) main.postDelayed({ raise("${s / 1000} s après l'affichage") }, s)
            wm = manager; root = view; displayId = d.displayId
            status = "affiché sur l'écran #${d.displayId} (${w}x$h), carré ${side}px en ($x,$y)"
            Log.i(TAG, status)
            observe()
        } catch (e: Throwable) {
            status = "refusé sur l'écran #${d.displayId} : ${e.javaClass.simpleName} ${e.message}"
            Log.w(TAG, status)
        }
    }

    private fun detach() {
        polling = false
        scope?.cancel(); scope = null
        root?.let { v -> try { wm?.removeViewImmediate(v) } catch (_: Throwable) {} }
        root = null; wm = null; displayId = null
    }

    // ── Mise en page (pixels de l'écran du combiné) ──

    private fun tv(ctx: Context, px: Float, color: Int, bold: Boolean = false, lines: Int = 1) = TextView(ctx).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, px); setTextColor(color); maxLines = lines
        ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    /**
     * Texte centré s'il tient dans la largeur ; trop long, il défile horizontalement (la fenêtre n'a
     * pas le focus, d'où isSelected). Le défilement n'est activé que si nécessaire : avec lui, le
     * centrage n'est pas garanti (relevé le 2026-10-21, « SKYROCK » décalé).
     */
    private fun setLine(t: TextView, raw: String) {
        val s = raw.replace(Regex("[\\p{Cntrl}\u00A0]"), " ").trim()
        if (t.text.toString() == s && t.tag == true) return
        t.text = s
        fun apply() {
            val avail = t.width - t.paddingLeft - t.paddingRight
            val tooLong = avail > 0 && t.paint.measureText(s) > avail
            if (tooLong) {
                t.isSingleLine = true; t.ellipsize = TextUtils.TruncateAt.MARQUEE; t.marqueeRepeatLimit = -1
                t.isSelected = true
            } else {
                t.isSelected = false; t.setHorizontallyScrolling(false); t.ellipsize = null; t.maxLines = 1
            }
            t.gravity = Gravity.CENTER
            t.tag = true
        }
        if (t.width > 0) apply() else { t.tag = false; t.post { apply() } }
    }

    private fun build(ctx: Context, side: Int): FrameLayout {
        val outer = FrameLayout(ctx)
        card = FrameLayout(ctx).apply {
            background = GradientDrawable().apply { cornerRadius = 26f; setColor(0xFF141B26.toInt()) }
            visibility = View.GONE
        }
        outer.addView(card, FrameLayout.LayoutParams(side, side))

        // Navigation
        navBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(14, 18, 14, 14) }
        arrow = NavArrowView(ctx)
        navBox.addView(arrow, LinearLayout.LayoutParams(110, 110))
        navDist = tv(ctx, 44f, Color.WHITE, bold = true)
        navRoad = tv(ctx, 22f, 0xFFB0BEC5.toInt(), lines = 2)
        navBox.addView(navDist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 6 })
        navBox.addView(navRoad, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 2 })
        card.addView(navBox, FrameLayout.LayoutParams(-1, -1))

        // Musique
        mediaBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER; setPadding(16, 16, 16, 14) }
        art = ImageView(ctx).apply {
            // Logos de station souvent plus larges que hauts : affichés en entier dans la case
            scaleType = ImageView.ScaleType.FIT_CENTER; clipToOutline = true; setPadding(6, 6, 6, 6)
            background = GradientDrawable().apply { cornerRadius = 16f; setColor(0xFF263238.toInt()) }
        }
        // Portage SWI68 (2026-10-22) : prochaine indication en petit au-dessus de la pochette quand
        // une navigation est en cours et que le combiné est sur l'onglet média
        // Calée à gauche (2026-10-23), la pastille de limitation occupe le coin droit
        miniNav = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.START or Gravity.CENTER_VERTICAL; visibility = View.GONE }
        miniArrow = NavArrowView(ctx)
        miniNav.addView(miniArrow, LinearLayout.LayoutParams(58, 58))
        miniDist = tv(ctx, 28f, Color.WHITE, bold = true).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        miniNav.addView(miniDist, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = 10; rightMargin = 64 })
        mediaBox.addView(miniNav, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 2 })
        mediaBox.addView(art, LinearLayout.LayoutParams(150, 150))
        title = tv(ctx, 24f, Color.WHITE, bold = true)
        artist = tv(ctx, 20f, 0xFFB0BEC5.toInt())
        mediaBox.addView(title, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10 })
        mediaBox.addView(artist, LinearLayout.LayoutParams(-1, -2))
        card.addView(mediaBox, FrameLayout.LayoutParams(-1, -1))

        // Limitation (pastille en haut à droite ; seule au centre si rien d'autre)
        limitSign = TextView(ctx).apply {
            gravity = Gravity.CENTER; setTextColor(Color.BLACK)
            // 06/12 : « 130 » débordait du rond (texte trop large pour 3 chiffres) : chiffres serrés, sans marge de police
            typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD); includeFontPadding = false
            setPadding(0, 0, 0, 0); isSingleLine = true; letterSpacing = -0.04f
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(Color.WHITE); setStroke(8, 0xFFD32F2F.toInt()) }
        }
        card.addView(limitSign, FrameLayout.LayoutParams(66, 66, Gravity.TOP or Gravity.END).apply { topMargin = 10; rightMargin = 10 })
        return outer
    }

    // ── Données ──

    private fun observe() {
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
        s.launch {
            combine(NavRepo.nav, MediaHub.now, RadarRepo.state) { n, p, s -> Triple(n, p, s.limit) }
                .collect { (n, p, l) -> render(n, p, l) }
        }
        polling = true
        main.removeCallbacks(blink); main.post(blink)
        reader.post(object : Runnable {
            override fun run() {
                if (!polling) return
                val t = CarProps.readIntArea(PROP_TAB, 0x1000000) ?: CarProps.readIntArea(PROP_TAB, 0)
                if (t != tab) {
                    val first = tab == null && t == null
                    tab = t
                    Log.i(TAG, "onglet du combiné = ${t ?: "illisible"}")
                    main.post { if (!first) raise("onglet $t"); render(NavRepo.nav.value, MediaHub.now.value, RadarRepo.state.value.limit) }
                }
                reader.postDelayed(this, 700)
            }
        })
    }

    private var lastArt: Bitmap? = null

    /**
     * Portage SWI68 (2026-10-24) : pastille de limitation qui clignote (rouge plein / normal) en excès
     * de vitesse. Vitesse de la voiture, sinon GPS récent (la voiture ne la donne pas toujours).
     * Début au-delà de limitation + 2 km/h, fin dès qu'on repasse à la limitation ou en dessous.
     */
    @Volatile private var over = false
    private var blinkOn = false
    private val blink = object : Runnable {
        override fun run() {
            if (!polling) return
            try {
                val lim = RadarRepo.state.value.limit
                val gps = app.mg4dash.map.LocationRepo.location.value
                    ?.takeIf { it.hasSpeed() && System.currentTimeMillis() - it.time < 5_000L }?.speed?.times(3.6f)
                val kmh = app.mg4dash.car.CarBridge.state.value.speedKmh ?: gps
                over = when {
                    lim == null || kmh == null || appCtx?.let { app.mg4dash.system.Prefs(it).clusterLimitBlink } != true -> false
                    kmh > lim + 2f -> true
                    kmh <= lim -> false
                    else -> over
                }
                blinkOn = over && !blinkOn
                paintLimit()
            } catch (_: Exception) {}
            main.postDelayed(this, 450)
        }
    }

    private fun paintLimit() {
        if (!::limitSign.isInitialized) return
        val big = (limitSign.layoutParams as? FrameLayout.LayoutParams)?.width == 170
        val bg = limitSign.background as? GradientDrawable ?: return
        if (blinkOn) { bg.setColor(0xFFD32F2F.toInt()); limitSign.setTextColor(Color.WHITE) }
        else { bg.setColor(Color.WHITE); limitSign.setTextColor(Color.BLACK) }
        bg.setStroke(if (big) 18 else 8, 0xFFD32F2F.toInt())
    }

    private fun render(n: NavRepo.Nav?, p: MediaHub.NowPlaying, limit: Int?) {
        if (root == null) return
        val t = tab
        val media = p.available && (p.title.isNotBlank() || p.art != null)
        val show = when (t) {
            TAB_NAV -> if (n != null) "nav" else if (limit != null) "limit" else null
            TAB_MEDIA -> if (media) "media" else if (limit != null) "limit" else null
            null -> when { n != null -> "nav"; media -> "media"; limit != null -> "limit"; else -> null }
            else -> null   // ordinateur de bord, pneus, réglages : page d'origine
        }
        content = "${show ?: "rien"} (onglet ${t ?: "?"})"
        card.visibility = if (show == null) View.GONE else View.VISIBLE
        navBox.visibility = if (show == "nav") View.VISIBLE else View.GONE
        mediaBox.visibility = if (show == "media") View.VISIBLE else View.GONE
        if (show == "nav" && n != null) {
            arrow.set(n)
            navDist.text = n.distanceMeters?.takeIf { it > 0 }?.let { dist(it) } ?: ""
            navRoad.text = n.road.ifBlank { n.actionText }
        }
        if (show == "media") {
            val withNav = n != null
            miniNav.visibility = if (withNav) View.VISIBLE else View.GONE
            if (n != null) {
                miniArrow.set(n)
                miniDist.text = n.distanceMeters?.takeIf { it > 0 }?.let { dist(it) } ?: n.road.ifBlank { n.actionText }
            }
            (art.layoutParams as LinearLayout.LayoutParams).let { lpa ->
                // Avec le guidage, pochette et marges réduites : la dernière ligne était coupée
                val s = if (withNav) 80 else 150
                if (lpa.width != s) { lpa.width = s; lpa.height = s; art.layoutParams = lpa }
            }
            (title.layoutParams as LinearLayout.LayoutParams).let { lpt ->
                val m = if (withNav) 4 else 10
                if (lpt.topMargin != m) { lpt.topMargin = m; title.layoutParams = lpt }
            }
            if (withNav) mediaBox.setPadding(16, 8, 16, 8) else mediaBox.setPadding(16, 16, 16, 14)
            if (p.art !== lastArt) { lastArt = p.art; art.setImageBitmap(p.art) }
            art.visibility = if (p.art != null) View.VISIBLE else View.GONE
            // Noms DAB complétés par des caractères nuls : nettoyés, sinon le nom n'était pas centré
            setLine(title, p.title)
            setLine(artist, p.artist.ifBlank { p.album })
        }
        // Pastille : en coin avec le guidage ou la musique, en grand au centre si elle est seule
        limitSign.visibility = if (limit != null && show != null) View.VISIBLE else View.GONE
        limitSign.text = limit?.toString() ?: ""
        val big = show == "limit"
        (limitSign.layoutParams as FrameLayout.LayoutParams).apply {
            width = if (big) 170 else 66; height = width
            gravity = if (big) Gravity.CENTER else Gravity.TOP or Gravity.END
            topMargin = if (big) 0 else 10; rightMargin = if (big) 0 else 10
        }
        // 3 chiffres (110, 130) plus petits que 2, pour tenir dans le rond rouge
        val three = (limit ?: 0) >= 100
        limitSign.setTextSize(TypedValue.COMPLEX_UNIT_PX, if (big) (if (three) 62f else 76f) else (if (three) 24f else 30f))
        (limitSign.background as GradientDrawable).setStroke(if (big) 18 else 8, 0xFFD32F2F.toInt())
        limitSign.requestLayout()
    }

    private fun dist(m: Int): String = when {
        m >= 10_000 -> "${Math.round(m / 1000f)} km"
        m >= 1000 -> String.format(Locale.getDefault(), "%.1f km", m / 1000f)
        m >= 100 -> "${(m / 50) * 50} m"
        else -> "${(m / 10) * 10} m"
    }
}
