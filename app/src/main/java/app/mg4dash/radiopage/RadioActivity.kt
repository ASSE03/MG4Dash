package app.mg4dash.radiopage

import android.graphics.Bitmap
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.mg4dash.R
import app.mg4dash.car.VehicleState
import app.mg4dash.media.MediaHub
import app.mg4dash.system.Apps
import app.mg4dash.system.Prefs
import app.mg4dash.ui.Dock
import app.mg4dash.ui.PageActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Page Radio — PORTAGE SWI68. Mise en page à la manière de MG4Radio (Skittle6938), sans remplacer l'appli
 * radio d'origine (2026-11-14) :
 *  - à gauche, onglets DAB / FM / Android Auto puis le lecteur : logo ou diaporama DAB+ en fond, nom en grand,
 *    multiplex ou fréquence, étoile des favoris en haut à droite, ◀ lecture ▶ en bas ;
 *  - à droite, « ★ Favoris | Toutes les stations » et les stations en cartes (logo ou nom, étoile sur chacune) ;
 *  - en FM, le cadran sur toute la largeur en bas, avec les favoris marqués.
 * Toucher un onglet bascule la voiture sur cette source.
 */
class RadioActivity : PageActivity() {
    override val pageTitle get() = getString(R.string.title_radio)
    override val page = Dock.Page.RADIO

    private companion object { const val TAB_DAB = 0; const val TAB_FM = 1; const val TAB_AA = 2; const val COLS = 5 }

    private lateinit var art: ImageView
    private lateinit var scrim: android.view.View
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var detail: TextView
    private lateinit var playBtn: ImageButton
    private lateinit var star: TextView
    private lateinit var selectTab: (Int?) -> Unit
    private lateinit var selectList: (Int?) -> Unit
    private lateinit var listHeader: LinearLayout
    private lateinit var listAction: TextView
    private lateinit var content: LinearLayout
    private lateinit var dialBox: LinearLayout
    private var tab = TAB_FM
    /** Liste de droite : favoris seulement, ou toutes les stations (choix gardé). */
    private var showAll = false
    private var favs: List<SaicRadio.Station> = emptyList()
    private var all: List<SaicRadio.Station> = emptyList()
    private val tiles = mutableListOf<Pair<android.view.View, SaicRadio.Station>>()
    private val tileLogos = mutableListOf<Pair<ImageView, SaicRadio.Station>>()
    private var dial: FmDial? = null
    /** Image du diaporama DAB+ de la station en cours (prioritaire sur le logo). */
    @Volatile private var slide: Bitmap? = null
    private var slideKey: Long = 0L

    /** Fork ASSE03 : la radio est la source de la voiture (MediaHub de MG4Dash, « com.saicmotor.radio »). */
    private fun radioIsSource(): Boolean = MediaHub.currentSource()?.startsWith(Saic68Media.KEY_RADIO) == true

    /** Fork ASSE03 : la voiture passe sur la radio (commande de source de MediaHub), puis [then] une fois la radio prête. */
    private fun activateRadio(then: () -> Unit) {
        MediaHub.switchTo(Saic68Media.KEY_RADIO, play = true)
        lifecycleScope.launch {
            var tries = 0
            while (!radioIsSource() && tries++ < 10) delay(300)
            delay(300)
            withContext(Dispatchers.IO) { then() }
        }
    }

    override fun buildBody() {
        Saic68Media.start(applicationContext)   // Fork ASSE03 : services média et radio SAIC de la page
        showAll = Prefs(this).raw.getBoolean("radio_show_all", false)
        val root = kit.column()
        val top = kit.row().apply { isBaselineAligned = false; gravity = Gravity.NO_GRAVITY }

        // ── Gauche : onglets et lecteur ──
        val left = kit.column()
        val (tabs, sel) = kit.segmented(listOf("DAB", "FM", "ANDROID AUTO")) { pickTab(it, switch = true) }
        selectTab = sel
        left.addView(tabs, kit.lp(-1, -2))
        val player = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_panel)
            elevation = kit.dp(6).toFloat()
            clipToOutline = true
        }
        art = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        art.setOnLongClickListener { forgetLogo(); true }   // retirer / retélécharger un logo faux
        player.addView(art, android.widget.FrameLayout.LayoutParams(-1, -1))
        scrim = android.view.View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x8C000000.toInt(), 0x33000000, 0xB3000000.toInt()))
        }
        player.addView(scrim, android.widget.FrameLayout.LayoutParams(-1, -1))
        val inner = kit.column().apply { setPadding(kit.dp(28), kit.dp(24), kit.dp(28), kit.dp(20)) }
        detail = kit.text("", 17f, R.color.text_title).apply { letterSpacing = 0.12f }
        title = kit.text("", 46f).apply { maxLines = 2 }
        subtitle = kit.text("", 21f, R.color.text_sub).apply { maxLines = 3 }
        inner.addView(detail, kit.lp(-1, -2, r = 80))
        inner.addView(title, kit.lp(-1, -2, t = 14, r = 70))
        inner.addView(subtitle, kit.lp(-1, -2, t = 12))
        inner.addView(android.view.View(this), kit.lp(-1, 0, 1f))
        val controls = kit.row().apply { gravity = Gravity.CENTER }
        controls.addView(kit.roundButton(R.drawable.ic_prev, 84) { MediaHub.previous() })
        playBtn = ImageButton(this).apply {
            setImageResource(R.drawable.ic_play); scaleType = ImageView.ScaleType.CENTER_INSIDE
            background = GradientDrawable().apply { cornerRadius = kit.dp(48).toFloat(); setColor(kit.color(R.color.accent_action)) }
            setColorFilter(android.graphics.Color.WHITE)
            setOnClickListener { MediaHub.playPause() }
        }
        controls.addView(playBtn, kit.lp(kit.dp(200), kit.dp(96), l = 36, r = 36))
        controls.addView(kit.roundButton(R.drawable.ic_next, 84) { MediaHub.next() })
        inner.addView(controls, kit.lp(-1, -2))
        player.addView(inner, android.widget.FrameLayout.LayoutParams(-1, -1))
        star = TextView(this).apply {
            text = "☆"; gravity = Gravity.CENTER; textSize = 38f
            setBackgroundResource(R.drawable.bg_button)
            setOnClickListener { toggleCurrentFavourite() }
        }
        player.addView(star, android.widget.FrameLayout.LayoutParams(kit.dp(76), kit.dp(76), Gravity.TOP or Gravity.END).apply { topMargin = kit.dp(18); rightMargin = kit.dp(18) })
        left.addView(player, kit.lp(-1, 0, 1f, t = 12))

        // ── Droite : favoris / toutes les stations ──
        val right = kit.panel()
        listHeader = kit.row()
        val (lists, lsel) = kit.segmented(listOf(getString(R.string.rd_tab_fav), getString(R.string.rd_tab_all))) { i ->
            showAll = i == 1
            if (!showAll) { scanJob?.cancel(); scanJob = null }
            Prefs(this).raw.edit().putBoolean("radio_show_all", showAll).apply()
            selectList(i); render(); updateAction()
        }
        selectList = lsel
        lsel(if (showAll) 1 else 0)
        listHeader.addView(lists, kit.lp(kit.dp(520), -2))
        listHeader.addView(android.view.View(this), kit.lp(0, 1, 1f))
        listAction = kit.toggleTile("") { onListAction() }
        listHeader.addView(listAction, kit.lp(kit.dp(220), kit.dp(52)))
        right.addView(listHeader, kit.lp(-1, -2))
        content = kit.column()
        right.addView(ScrollView(this).apply { isVerticalScrollBarEnabled = true; addView(content) }, kit.lp(-1, 0, 1f, t = 12))

        top.addView(left, kit.lp(0, -1, 1f, r = 6))
        top.addView(right, kit.lp(0, -1, 1.55f, l = 6))
        root.addView(top, kit.lp(-1, 0, 1f))

        // ── Bas : cadran FM sur toute la largeur ──
        dialBox = kit.panel().apply { setPadding(kit.dp(24), kit.dp(8), kit.dp(24), kit.dp(8)) }
        root.addView(dialBox, kit.lp(-1, -2, t = 12))
        body.addView(root, kit.lp(0, -1, 1f))

        // Onglet de départ : la source en cours (sans rien changer à ce qui joue)
        val src = MediaHub.currentSource()
        tab = when {
            MediaHub.isAndroidAuto(src) -> TAB_AA
            Saic68Media.currentStation()?.first == SaicRadio.DAB -> TAB_DAB
            else -> TAB_FM
        }
        pickTab(tab, switch = false)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { MediaHub.now.collect { showNow(it) } }
        }
        // Fork ASSE03 : la station en cours relue chaque seconde au service radio (dans le portage, MediaHub le faisait)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    radioSnap = withContext(Dispatchers.IO) { try { Saic68Media.read(Saic68Media.KEY_RADIO) } catch (_: Throwable) { null } }
                    showNow(MediaHub.now.value)
                    delay(1000)
                }
            }
        }
        // Diaporama DAB+ : relu toutes les 8 s tant que la page est ouverte
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val cur = Saic68Media.currentStation()
                    if (cur?.first == SaicRadio.DAB && radioIsSource()) {
                        if (cur.third != slideKey) { slide = null; slideKey = cur.third }
                        val b = withContext(Dispatchers.IO) { try { SaicRadio.slideshow(this@RadioActivity) } catch (_: Throwable) { null } }
                        if (b != null && b !== slide) { slide = b; showNow(MediaHub.now.value) }
                    } else slide = null
                    delay(8000)
                }
            }
        }
        // Logos arrivés (diffusés en DAB+ ou trouvés en ligne) : cartes mises à jour
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) { StationLogos.version.collect { refreshLogos() } }
        }
    }

    override fun render(s: VehicleState) = Unit

    /** Fork ASSE03 : la station lue au service radio SAIC (nom, texte DAB, logo), MediaHub de MG4Dash n'en a pas sur SWI68. */
    @Volatile private var radioSnap: Saic68Media.Snapshot? = null

    private fun showNow(n: MediaHub.NowPlaying) {
        if (!::title.isInitialized) return
        val aa = MediaHub.isAndroidAuto(n.packageName)
        val r = radioSnap?.takeIf { !aa && radioIsSource() }
        val cur = Saic68Media.currentStation()
        val fm = !aa && cur?.first == SaicRadio.FM
        detail.text = when {
            !n.available -> ""
            aa -> "ANDROID AUTO"
            fm -> getString(R.string.rd_radio_fm)
            else -> (r?.album ?: n.album).ifBlank { MediaHub.sourceLabel(n.packageName) }.uppercase()
        }
        title.text = (r?.title ?: n.title).ifBlank { if (tab == TAB_AA && !MediaHub.androidAutoAvailable()) getString(R.string.rd_aa_off) else "—" }
        val freq = if (fm && cur != null && cur.second > 0) String.format(java.util.Locale.getDefault(), "%.2f MHz", cur.second / 1000f) else ""
        subtitle.text = listOf(freq, r?.artist ?: n.artist, if (aa) n.album else "").filter { it.isNotBlank() }.joinToString(" · ")
        val sl = if (!aa) slide else null
        setArt(sl ?: r?.art ?: n.art, photo = sl != null)
        playBtn.setImageResource(if (r?.playing ?: n.playing) R.drawable.ic_pause else R.drawable.ic_play)
        markCurrent()
    }

    /**
     * Image du lecteur, textes blancs par-dessus ; sans image : couleurs du thème.
     * [photo] (diaporama DAB+) : en fond sur tout le lecteur. Logo ou pochette (2026-11-15 : un logo recadré en plein
     * fond était coupé et passait sous le titre) : entier, entre le titre et les boutons, sur un fond de sa couleur.
     */
    private fun setArt(b: Bitmap?, photo: Boolean = false) {
        val has = b != null
        if (has) {
            art.setImageBitmap(b); art.visibility = android.view.View.VISIBLE
            if (photo) {
                art.scaleType = ImageView.ScaleType.CENTER_CROP
                art.setPadding(0, 0, 0, 0); art.background = null
            } else {
                art.scaleType = ImageView.ScaleType.FIT_CENTER
                art.setPadding(kit.dp(40), kit.dp(150), kit.dp(40), kit.dp(140))
                val avg = try { Bitmap.createScaledBitmap(b!!, 1, 1, true).getPixel(0, 0) } catch (_: Exception) { 0xFF202020.toInt() }
                art.setBackgroundColor(androidx.core.graphics.ColorUtils.blendARGB(avg or 0xFF000000.toInt(), 0xFF000000.toInt(), 0.45f))
            }
        } else { art.setImageDrawable(null); art.visibility = android.view.View.GONE }
        scrim.visibility = if (has) android.view.View.VISIBLE else android.view.View.GONE
        val white = android.graphics.Color.WHITE
        title.setTextColor(if (has) white else kit.color(R.color.text_value))
        detail.setTextColor(if (has) 0xCCFFFFFF.toInt() else kit.color(R.color.text_title))
        subtitle.setTextColor(if (has) 0xE6FFFFFF.toInt() else kit.color(R.color.accent_action))
    }

    /** Onglet choisi ; [switch] = la voiture passe sur cette source (toucher de l'utilisateur). */
    private fun pickTab(t: Int, switch: Boolean) {
        tab = t
        if (t != TAB_FM) { scanJob?.cancel(); scanJob = null }
        selectTab(t)
        content.removeAllViews(); tiles.clear(); tileLogos.clear()
        dialBox.removeAllViews(); dial = null
        dialBox.visibility = if (t == TAB_FM) android.view.View.VISIBLE else android.view.View.GONE
        listHeader.visibility = if (t == TAB_AA) android.view.View.GONE else android.view.View.VISIBLE
        star.visibility = if (t == TAB_AA) android.view.View.GONE else android.view.View.VISIBLE
        updateAction()
        if (t == TAB_AA) { showAndroidAuto(switch); return }
        val band = if (t == TAB_DAB) SaicRadio.DAB else SaicRadio.FM
        if (band == SaicRadio.FM) {
            val d = FmDial(this).apply {
                onPreview = { k -> subtitle.text = FmDial.label(k) }
                onTune = { k -> tune(SaicRadio.Station(SaicRadio.FM, k, "", "", 0, 0, 0, 0, false)) }
            }
            dial = d
            dialBox.addView(d, kit.lp(-1, kit.dp(84)))
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { SaicRadio.fmRange() }
                d.minKhz = r.first; d.maxKhz = r.second; d.invalidate()
            }
        }
        content.addView(kit.text(getString(R.string.rd_loading), 17f, R.color.text_sub), kit.lp(-1, -2, t = 16))
        lifecycleScope.launch {
            if (switch) withContext(Dispatchers.IO) { switchToBand(band) }
            load(band)
        }
    }

    /**
     * Bouton à droite de l'en-tête : DAB = rechercher les stations ; FM avec ★ Favoris = station suivante reçue ;
     * FM avec Toutes les stations = balayage de la bande (2026-11-15, comme le Scan de MG4Radio).
     */
    private fun updateAction() {
        listAction.text = when {
            tab == TAB_DAB -> getString(R.string.rd_refresh)
            tab == TAB_FM && scanJob != null -> getString(R.string.rd_scan_stop, scanFound)
            tab == TAB_FM && showAll -> getString(R.string.rd_scan)
            tab == TAB_FM -> "▶▶  " + getString(R.string.rd_seek)
            else -> ""
        }
    }

    private fun onListAction() {
        when {
            tab == TAB_DAB -> lifecycleScope.launch { withContext(Dispatchers.IO) { SaicRadio.refreshDab() }; delay(4000); load(SaicRadio.DAB) }
            tab == TAB_FM && scanJob != null -> { scanJob?.cancel(); scanJob = null; updateAction() }
            tab == TAB_FM && showAll -> startScan()
            tab == TAB_FM -> lifecycleScope.launch(Dispatchers.IO) { SaicRadio.seek(SaicRadio.FM, up = true) }
        }
    }

    // ── Balayage FM : recherche ▶▶ depuis le bas de la bande ; à chaque arrêt, écoute [SCAN_LISTEN_MS] (le nom RDS
    //    arrive en quelques secondes), note fréquence et nom ; fin au retour au début de la bande ──
    private var scanJob: kotlinx.coroutines.Job? = null
    private var scanFound = 0
    private val SCAN_LISTEN_MS = 5_000L

    private fun startScan() {
        if (!radioIsSource()) activateRadio { }
        scanFound = 0
        scanJob = lifecycleScope.launch {
            val found = LinkedHashMap<Int, String>()
            val (minK, maxK) = withContext(Dispatchers.IO) { SaicRadio.fmRange() }
            withContext(Dispatchers.IO) { SaicRadio.tune(SaicRadio.Station(SaicRadio.FM, minK, "", "", 0, 0, 0, 0, false)) }
            delay(1500)
            var last = minK
            var steps = 0
            while (steps++ < 60) {
                withContext(Dispatchers.IO) { SaicRadio.seek(SaicRadio.FM, up = true) }
                // Attend l'arrêt sur une nouvelle fréquence (8 s au plus)
                var k = last
                for (i in 0 until 40) {
                    delay(200)
                    k = Saic68Media.currentStation()?.takeIf { it.first == SaicRadio.FM }?.second ?: k
                    if (k != last) break
                }
                if (k == last || k < last) break   // rien de plus, ou retour au début de la bande
                last = k
                if (k > maxK) break
                subtitle.text = String.format(java.util.Locale.getDefault(), "%.1f MHz…", k / 1000f)
                delay(SCAN_LISTEN_MS)
                val name = MediaHub.now.value.title.trim().takeIf { t -> t.isNotEmpty() && !t.any { it.isDigit() && t.contains("MHz") } } ?: ""
                found[k] = name
                scanFound = found.size; updateAction()
            }
            Prefs(this@RadioActivity).raw.edit().putString("radio_fm_scan", found.entries.joinToString(";") { "${it.key}|${it.value.replace(";", " ").replace("|", " ")}" }).apply()
            android.widget.Toast.makeText(this@RadioActivity, getString(R.string.rd_scan_done, found.size), android.widget.Toast.LENGTH_LONG).show()
            scanJob = null; updateAction()
            load(SaicRadio.FM)
        }
        updateAction()
    }

    /** Stations trouvées par le dernier balayage. */
    private fun scanned(): List<SaicRadio.Station> =
        (Prefs(this).raw.getString("radio_fm_scan", "") ?: "").split(';').mapNotNull { e ->
            val p = e.split('|'); val k = p.getOrNull(0)?.toIntOrNull() ?: return@mapNotNull null
            SaicRadio.Station(SaicRadio.FM, k, p.getOrNull(1).orEmpty(), "", 0, 0, 0, 0, false)
        }

    // ── Ordre des favoris (2026-11-15) : gardé par MG4Dash, la voiture ne sait pas réordonner ──
    private fun favKey(st: SaicRadio.Station) = if (st.band == SaicRadio.DAB) "d${st.sid}" else "f${st.khz}"
    private fun favOrder(band: Int): List<String> = (Prefs(this).raw.getString("radio_fav_order_$band", "") ?: "").split(',').filter { it.isNotBlank() }
    private fun ordered(list: List<SaicRadio.Station>, band: Int): List<SaicRadio.Station> {
        val order = favOrder(band)
        return list.sortedBy { st -> order.indexOf(favKey(st)).let { if (it < 0) Int.MAX_VALUE else it } }
    }
    private fun moveFav(st: SaicRadio.Station, dir: Int) {
        val keys = favs.map { favKey(it) }.toMutableList()
        val i = keys.indexOf(favKey(st)); val j = i + dir
        if (i < 0 || j !in keys.indices) return
        java.util.Collections.swap(keys, i, j)
        Prefs(this).raw.edit().putString("radio_fav_order_${st.band}", keys.joinToString(",")).apply()
        favs = ordered(favs, st.band); dial?.favourites = favs.map { it.khz }; render()
    }

    /** Appui long sur un favori : le déplacer ou le retirer. */
    private fun favMenu(st: SaicRadio.Station) {
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(st.label.trim())
            .setItems(arrayOf(getString(R.string.rd_move_left), getString(R.string.rd_move_right), getString(R.string.rd_remove_fav))) { _, which ->
                when (which) { 0 -> moveFav(st, -1); 1 -> moveFav(st, 1); else -> confirmRemove(st) }
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }
            .show()
    }

    private suspend fun load(band: Int) {
        val (f, a) = withContext(Dispatchers.IO) { SaicRadio.favourites(this@RadioActivity, band) to SaicRadio.stations(this@RadioActivity, band) }
        if (tab != (if (band == SaicRadio.DAB) TAB_DAB else TAB_FM) || isFinishing) return
        favs = ordered(f, band)
        // Toutes les stations : DAB par ordre alphabétique, FM par fréquence ; favoris absents de la liste gardés ;
        // en FM, les stations du dernier balayage aussi
        val extra = if (band == SaicRadio.FM) scanned() else emptyList()
        val base = a.map { st -> if (st.band == SaicRadio.FM && st.name.isBlank()) extra.firstOrNull { it.same(st) && it.name.isNotBlank() } ?: st else st }
        val known = base + extra.filter { e -> base.none { it.same(e) } }
        all = (known + f.filter { fv -> known.none { it.same(fv) } }).let { l ->
            if (band == SaicRadio.DAB) l.sortedBy { it.label.trim().lowercase() } else l.sortedBy { it.khz }
        }
        dial?.favourites = f.map { it.khz }
        render()
    }

    /** Cartes de la liste choisie. */
    private fun render() {
        if (tab == TAB_AA) return
        content.removeAllViews(); tiles.clear(); tileLogos.clear()
        val list = if (showAll) all else favs
        if (list.isEmpty()) {
            content.addView(kit.text(if (showAll) getString(R.string.rd_no_station, SaicRadio.lastError) else getString(R.string.rd_no_fav), 17f, R.color.text_sub)
                .apply { maxLines = 3 }, kit.lp(-1, -2, t = 16))
            return
        }
        list.chunked(COLS).forEach { rowList ->
            val r = kit.row()
            rowList.forEachIndexed { i, st ->
                val card = stationCard(st, fav = favs.any { it.same(st) })
                tiles += card to st
                r.addView(card, kit.lp(0, kit.dp(186), 1f, l = if (i > 0) 12 else 0))
            }
            repeat(COLS - rowList.size) { r.addView(android.view.View(this), kit.lp(0, kit.dp(186), 1f, l = 12)) }
            content.addView(r, kit.lp(-1, -2, t = if (content.childCount == 0) 0 else 12))
        }
        markCurrent()
    }

    /** Carte de station : logo (DAB) ou nom en grand, nom / fréquence dessous, étoile en haut à droite. */
    private fun stationCard(st: SaicRadio.Station, fav: Boolean): android.view.View {
        val frame = android.widget.FrameLayout(this).apply {
            setBackgroundResource(R.drawable.bg_chip)
            isClickable = true; isFocusable = true
            setOnClickListener { tune(st) }
            if (fav) setOnLongClickListener { favMenu(st); true }
        }
        val col = kit.column().apply { gravity = Gravity.CENTER; setPadding(kit.dp(10), kit.dp(14), kit.dp(10), kit.dp(10)) }
        val logo = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            clipToOutline = true
            background = GradientDrawable().apply { cornerRadius = kit.dp(12).toFloat(); setColor(android.graphics.Color.WHITE) }
        }
        val big = TextView(this).apply {
            gravity = Gravity.CENTER; maxLines = 2; textSize = 26f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(androidx.core.content.ContextCompat.getColorStateList(this@RadioActivity, R.color.chip_text))
            isDuplicateParentStateEnabled = true
        }
        val small = TextView(this).apply {
            gravity = Gravity.CENTER; maxLines = 1; textSize = 16f
            setTextColor(androidx.core.content.ContextCompat.getColorStateList(this@RadioActivity, R.color.chip_text))
            isDuplicateParentStateEnabled = true; alpha = 0.85f
        }
        col.addView(logo, kit.lp(kit.dp(110), kit.dp(110)))
        col.addView(big, kit.lp(-1, 0, 1f))
        col.addView(small, kit.lp(-1, -2, t = 6))
        frame.addView(col, android.widget.FrameLayout.LayoutParams(-1, -1))
        tileLogos += logo to st
        fillCard(logo, big, small, st)
        // Étoile : pastille sombre, étoile accent pour un favori ; toucher = ajouter / retirer
        val badge = TextView(this).apply {
            text = if (fav) "★" else ""; gravity = Gravity.CENTER; textSize = 22f
            setTextColor(kit.color(R.color.accent_action))
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x66000000) }
            setOnClickListener { if (fav) confirmRemove(st) else confirmAdd(st) }
        }
        frame.addView(badge, android.widget.FrameLayout.LayoutParams(kit.dp(46), kit.dp(46), Gravity.TOP or Gravity.END).apply { topMargin = kit.dp(8); rightMargin = kit.dp(8) })
        return frame
    }

    /** DAB avec logo : logo + nom dessous ; sinon le nom (ou la fréquence) en grand, la fréquence / multiplex dessous. */
    private fun fillCard(logo: ImageView, big: TextView, small: TextView, st: SaicRadio.Station) {
        val b = StationLogos.get(this, st.band, st.name, st.sid, st.khz)
        if (b != null) {
            logo.setImageBitmap(b); logo.visibility = android.view.View.VISIBLE
            big.visibility = android.view.View.GONE
            small.text = st.label.trim()
            small.textSize = 17f
        } else {
            logo.visibility = android.view.View.GONE
            big.visibility = android.view.View.VISIBLE
            big.text = st.label.trim()
            small.text = if (st.band == SaicRadio.FM && st.name.isBlank()) "" else st.detail
        }
    }

    private fun refreshLogos() {
        tileLogos.forEach { (logo, st) ->
            val col = logo.parent as? LinearLayout ?: return@forEach
            fillCard(logo, col.getChildAt(1) as TextView, col.getChildAt(2) as TextView, st)
        }
    }

    /** Étoile du lecteur : la station en cours devient favorite, ou ne l'est plus. */
    private fun toggleCurrentFavourite() {
        val cur = Saic68Media.currentStation() ?: return
        val now = SaicRadio.Station(cur.first, cur.second, "", "", cur.third, 0, 0, 0, false)
        val f = favs.firstOrNull { it.same(now) }
        if (f != null) confirmRemove(f) else addFavourite(cur.first)
    }

    /** Étoile d'une carte qui n'est pas favorite : la station est réglée puis ajoutée (la voiture n'ajoute que celle qui joue). */
    private fun confirmAdd(st: SaicRadio.Station) {
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setMessage(getString(R.string.rd_fav_add_q, st.label.trim()))
            .setPositiveButton(R.string.rd_add) { _, _ ->
                tune(st)
                lifecycleScope.launch { delay(2500); addFavourite(st.band) }
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }
            .show()
    }

    /** Étoile du lecteur pleine si la station en cours est favorite ; carte de la station en cours surlignée ; cadran FM. */
    private fun markCurrent() {
        val cur = Saic68Media.currentStation()
        val onRadio = radioIsSource()
        val now = cur?.let { SaicRadio.Station(it.first, it.second, "", "", it.third, 0, 0, 0, false) }
        tiles.forEach { (v, st) -> v.isSelected = onRadio && st.same(now) }
        if (cur != null && cur.first == SaicRadio.FM && cur.second > 0) dial?.currentKhz = cur.second
        val isFav = now != null && favs.any { it.same(now) }
        star.text = if (isFav) "★" else "☆"
        star.setTextColor(if (isFav) kit.color(R.color.accent_action) else kit.color(R.color.text_value))
    }

    private fun confirmRemove(st: SaicRadio.Station) {
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setMessage("Retirer ${st.label} des favoris ?")
            .setPositiveButton("Retirer") { _, _ ->
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { SaicRadio.removeFavourite(st) }
                    delay(800)
                    val still = withContext(Dispatchers.IO) { SaicRadio.favourites(this@RadioActivity, st.band) }.any { it.same(st) }
                    if (still) android.widget.Toast.makeText(this@RadioActivity, "La voiture n'a pas retiré ce favori", android.widget.Toast.LENGTH_SHORT).show()
                    load(st.band)
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }
            .show()
    }

    private fun forgetLogo() {
        val cur = Saic68Media.currentStation() ?: return
        val name = MediaHub.now.value.title.trim()   // les noms DAB sont complétés par des espaces
        // Portage SWI68 (2026-10-21) : retélécharger le logo (nouvelle recherche en ligne) ou le retirer ;
        // une liste plutôt que trois boutons (libellés coupés et collés sur l'écran de la voiture)
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Logo de $name")
            .setItems(arrayOf("Retélécharger le logo", "Retirer le logo (logo faux)")) { _, which ->
                if (which == 0) {
                    android.widget.Toast.makeText(this, "Recherche du logo de $name…", android.widget.Toast.LENGTH_SHORT).show()
                    StationLogos.redownload(this, name) { ok ->
                        runOnUiThread {
                            android.widget.Toast.makeText(this, if (ok) "Logo de $name trouvé" else "Aucun logo trouvé pour $name (connexion ?)", android.widget.Toast.LENGTH_LONG).show()
                            refreshLogos()
                        }
                    }
                } else StationLogos.forget(this, cur.first, name, cur.third, cur.second)
            }
            .setNegativeButton(R.string.cancel, null)
            .setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }
            .show()
    }

    private fun tune(st: SaicRadio.Station) {
        Prefs(this).raw.edit().putString("radio_last_${st.band}", "${st.khz}|${st.sid}|${st.eid}|${st.secId}|${st.index}").apply()
        // Android Auto (ou une autre source) joue : la radio reprend d'abord la source audio
        if (!radioIsSource()) activateRadio { SaicRadio.tune(st) }
        else lifecycleScope.launch {
            withContext(Dispatchers.IO) { SaicRadio.tune(st) }
            MediaHub.select(Saic68Media.KEY_RADIO)
        }
    }

    /** Toucher l'onglet FM / DAB : la radio passe sur cette bande (dernière station, sinon 1er favori). */
    private fun switchToBand(band: Int) {
        val cur = Saic68Media.currentStation()
        val onRadio = radioIsSource()
        if (onRadio && cur?.first == band) { MediaHub.select(Saic68Media.KEY_RADIO); return }
        val last = Prefs(this).raw.getString("radio_last_$band", null)?.split('|')?.mapNotNull { it.toLongOrNull() }
        val st = if (last != null && last.size == 5) SaicRadio.Station(band, last[0].toInt(), "", "", last[1], last[2].toInt(), last[3].toInt(), last[4].toInt(), false)
            else SaicRadio.favourites(this, band).firstOrNull() ?: SaicRadio.stations(this, band).firstOrNull()
        if (onRadio) { if (st != null) SaicRadio.tune(st); MediaHub.select(Saic68Media.KEY_RADIO) }
        else activateRadio { if (st != null) SaicRadio.tune(st) }
    }

    private fun addFavourite(band: Int) {
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) { SaicRadio.addCurrentToFavourites(this@RadioActivity) }
            android.widget.Toast.makeText(this@RadioActivity, if (ok) R.string.rd_fav_added else R.string.rd_fav_failed, android.widget.Toast.LENGTH_SHORT).show()
            delay(800); load(band)
        }
    }

    private fun showAndroidAuto(switch: Boolean) {
        if (switch) MediaHub.selectAndroidAuto()
        val on = MediaHub.androidAutoAvailable()
        content.addView(kit.text(getString(if (on) R.string.rd_aa_on else R.string.rd_aa_off), 20f).apply { maxLines = 3 }, kit.lp(-1, -2, t = 16))
        content.addView(kit.text(getString(R.string.rd_aa_hint), 16f, R.color.text_sub).apply { maxLines = 4 }, kit.lp(-1, -2, t = 10))
        content.addView(kit.toggleTile(getString(R.string.rd_aa_open)) {
            Dock.openProjection(this)
        }, kit.lp(-1, kit.dp(64), t = 18))
    }

}
