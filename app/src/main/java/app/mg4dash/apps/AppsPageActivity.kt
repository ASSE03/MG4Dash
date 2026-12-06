package app.mg4dash.apps

import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.GridLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import app.mg4dash.R
import app.mg4dash.system.Prefs

/**
 * Page « Applis » — fork ASSE03, reprise du portage SWI68, à la manière de Mg4-Launcher-SWI68 :
 * on y arrive en glissant l'accueil vers la gauche (l'appui long sur « Accueil » garde la liste de MG4Dash, [AppsActivity]),
 * on en sort en glissant vers la droite.
 *  - Applis de la voiture : applis SAIC de la famille SWI68, dans l'ordre du launcher d'origine
 *    (seules celles réellement présentes sur la voiture sont affichées) ;
 *  - Applis installées : applis ajoutées, triées par nom ; « Modifier » choisit celles qui s'affichent.
 */
class AppsPageActivity : AppCompatActivity() {
    /** Grand affichage : cet écran agrandi (BigDisplay), comme les autres pages de MG4Dash. */
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(app.mg4dash.ui.BigDisplay.wrap(newBase))

    /** [glyph] : symbole MG4Dash (applis de la voiture) ; sinon icône d'origine restylée ([IconStyle]). */
    private data class Entry(val label: String, val icon: Drawable, val launch: Intent, val pkg: String, val glyph: Int = 0, val key: String = pkg)

    /** Applis SAIC SWI68 (composants de Mg4-Launcher-SWI68), puis raccourcis Android. */
    private val carComponents = listOf(
        "com.saicmotor.hmi.vehiclesettings/com.saicmotor.hmi.vehiclesettings.vehicleconfig.ui.VehicleSettingsActivity" to R.drawable.ic_app_car,
        "com.saicmotor.hmi.hvac/com.saicmotor.hmi.hvac.HvacActivity" to R.drawable.ic_app_fan,
        "com.saicmotor.hmi.vehiclesettings/com.saicmotor.hmi.vehiclesettings.chargemanagement.ui.ChargeManagementActivity" to R.drawable.ic_app_bolt,
        "com.saicmotor.hmi.vehiclesettings/com.saicmotor.hmi.vehiclesettings.energyconsumption.ui.EnergyConsumptionActivity" to R.drawable.ic_app_chart,
        "com.saicmotor.hmi.btcall/com.saicmotor.hmi.btcall.BtCallActivity" to R.drawable.ic_app_phone,
        "com.saicmotor.hmi.radio/com.saicmotor.hmi.radio.app.RadioHomeActivity" to R.drawable.ic_app_radio,
        "com.saicmotor.hmi.music/com.saicmotor.hmi.music.ui.activity.MusicActivity" to R.drawable.ic_app_music,
        "com.saicmotor.hmi.video/com.saicmotor.hmi.video.ui.activity.UsbVideoActivity" to R.drawable.ic_app_video,
        "com.saicmotor.hmi.aroundview/com.saicmotor.hmi.aroundview.AVMActivity" to R.drawable.ic_app_cam360,
        "com.saicmotor.hmi.systemsettings/com.saicmotor.hmi.systemsettings.SettingsActivity" to R.drawable.ic_app_gear,
        "com.saicmotor.navigation/com.saicmotor.navigation.MainActivity" to R.drawable.ic_app_nav,
        "com.saicmotor.evrouting/com.saicmotor.evrouting.view.MainActivity" to R.drawable.ic_app_route,
        "com.saicmotor.mediacenter/com.saicmotor.mediacenter.spotify.MainActivity" to R.drawable.ic_app_wave,
        "com.saicmotor.weathers/com.saicmotor.weathers.activity.MainActivity" to R.drawable.ic_app_cloud,
        "com.saicmotor.hmi.pdfreader/com.saicmotor.hmi.pdfreader.QRcodeActivity" to R.drawable.ic_app_book,
        "com.saic.saicmaintenance/com.saic.saicmaintenance.module.maintaince.MaintaiceEp21Activity" to R.drawable.ic_app_info,
        "com.saic.avnlogin/com.saic.avnlogin.mvp.login.LoginActivity" to R.drawable.ic_app_user,
        "com.saicmotor.rescuecall/com.saicmotor.rescuecall.module.ICallCenterAct" to R.drawable.ic_app_sos,
        "com.android.settings/com.android.settings.Settings" to R.drawable.ic_app_android,
        "com.android.documentsui/com.android.documentsui.files.FilesActivity" to R.drawable.ic_app_folder,
    )

    /** Applis système masquées de la liste « installées » (déjà dans la liste voiture ou sans intérêt). */
    private val hiddenPrefixes = listOf("com.saicmotor.", "com.saic.", "com.allgo.", "com.android.", "android",
        "com.yfve.", "com.mediatek.", "com.mtk.", "com.google.android.car", "com.telenav.", "com.nng.")

    private lateinit var prefs: Prefs
    private lateinit var content: LinearLayout
    private var downX = 0f
    private var downY = 0f


    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        app.mg4dash.ui.Themes.apply(this)
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(76), dp(24), dp(24))   // haut : zone antibrouillards
        }
        setContentView(ScrollView(this).apply { addView(content) })
        build()
    }

    private fun build() {
        content.removeAllViews()
        val pm = packageManager

        val car = carComponents.mapNotNull { (flat, glyph) ->
            val cn = ComponentName.unflattenFromString(flat) ?: return@mapNotNull null
            val ai: ActivityInfo = try { pm.getActivityInfo(cn, 0) } catch (_: PackageManager.NameNotFoundException) { return@mapNotNull null }
            if (!ai.exported && ai.packageName != packageName) return@mapNotNull null
            Entry(labelFor(cn.packageName, ai.loadLabel(pm).toString()), ai.loadIcon(pm),
                Intent(Intent.ACTION_MAIN).setComponent(cn), cn.packageName, glyph, key = flat)
        }
        val installed = installedApps()

        // ── Favoris (2026-11-14, à la place des applis ouvertes) : choisis par « Modifier » ou un appui long ──
        val byKey = (car + installed).associateBy { it.key }
        val favs = prefs.favoriteApps.mapNotNull { byKey[it] }
        header(getString(R.string.apps_favorites), getString(R.string.apps_edit)) { editFavorites(car + installed) }
        if (favs.isEmpty()) content.addView(TextView(this).apply {
            setText(R.string.apps_fav_none)
            setTextColor(app.mg4dash.ui.Themes.color(this@AppsPageActivity, R.color.text_title))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            setPadding(dp(6), dp(4), 0, dp(8))
        }) else grid(favs)

        // ── Applis de la voiture ──
        header(getString(R.string.apps_car), null)
        grid(car)

        // ── Applis installées ──
        val hidden = prefs.hiddenApps
        header(getString(R.string.apps_installed), getString(R.string.apps_edit)) { editInstalled(installed) }
        grid(installed.filter { it.pkg !in hidden })
        content.addView(TextView(this).apply {
            text = getString(R.string.apps_hint)
            setTextColor(app.mg4dash.ui.Themes.color(this@AppsPageActivity, R.color.text_title))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        })
    }

    /** Paramètres d'Android renommés pour ne pas les confondre avec ceux de la voiture. */
    private fun labelFor(pkg: String, label: String): String =
        if (pkg == ANDROID_SETTINGS) getString(R.string.apps_android_settings) else label

    private fun installedApps(): List<Entry> {
        val pm = packageManager
        return pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .filter { ri -> ri.activityInfo.packageName != packageName && hiddenPrefixes.none { ri.activityInfo.packageName.startsWith(it) } }
            .map { ri ->
                Entry(labelFor(ri.activityInfo.packageName, ri.loadLabel(pm).toString()), ri.loadIcon(pm),
                    Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                        .setClassName(ri.activityInfo.packageName, ri.activityInfo.name), ri.activityInfo.packageName)
            }
            .distinctBy { it.pkg }
            .sortedBy { it.label.lowercase() }
    }

    private fun header(title: String, action: String?, onAction: (() -> Unit)? = null) {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        row.addView(TextView(this).apply {
            text = title
            setTextColor(app.mg4dash.ui.Themes.color(this@AppsPageActivity, R.color.text_title))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            letterSpacing = 0.08f
        }, LinearLayout.LayoutParams(0, -2, 1f))
        if (action != null && onAction != null) {
            row.addView(TextView(this).apply {
                text = action
                setTextColor(app.mg4dash.ui.Themes.color(this@AppsPageActivity, R.color.accent_action))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                setPadding(dp(16), dp(8), dp(16), dp(8))
                setBackgroundResource(R.drawable.bg_dock_item)
                setOnClickListener { onAction() }
            })
        }
        content.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12); bottomMargin = dp(6) })
    }

    private val main = android.os.Handler(android.os.Looper.getMainLooper())

    /** Grille dans le style de Mg4-Launcher-SWI68 : case arrondie, symbole blanc au trait, nom dessous. */
    private fun grid(items: List<Entry>, onClose: ((Entry) -> Unit)? = null) {
        // 2026-11-02 : autant de colonnes que la largeur en permet (9 sur l'écran 1920 px de la voiture, au lieu de 8)
        val cols = ((resources.displayMetrics.widthPixels - dp(48)) / dp(204)).coerceIn(6, 12)
        val grid = GridLayout(this).apply { columnCount = cols }
        val fg = app.mg4dash.ui.Themes.color(this, R.color.text_value)
        val boxBg = app.mg4dash.ui.Themes.color(this, R.color.button_idle)
        items.forEach { e ->
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                setPadding(dp(4), dp(10), dp(4), dp(10))
                isClickable = true; isFocusable = true
                background = android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(0x33FFFFFF), null,
                    android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(20).toFloat(); setColor(0xFFFFFFFF.toInt()) })
                setOnClickListener {
                    try {
                        startActivity(Intent(e.launch).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
                    } catch (ex: Exception) {
                        app.mg4dash.system.Log.w("Applis", "${e.label} : ${ex.message}")
                    }
                }
                // Appui long : ajoute aux favoris ou en retire
                setOnLongClickListener {
                    val f = prefs.favoriteApps
                    val on = e.key !in f
                    prefs.favoriteApps = if (on) f + e.key else f - e.key
                    app.mg4dash.ui.Toasts.show(this@AppsPageActivity, if (on) R.string.apps_fav_added else R.string.apps_fav_removed)
                    build(); true
                }
            }
            val box = android.widget.FrameLayout(this).apply {
                background = android.graphics.drawable.GradientDrawable().apply { cornerRadius = dp(22).toFloat(); setColor(boxBg) }
            }
            val iv = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
            if (e.glyph != 0) {
                iv.setImageResource(e.glyph); iv.setColorFilter(fg)
                box.addView(iv, android.widget.FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER))
            } else {
                box.addView(iv, android.widget.FrameLayout.LayoutParams(dp(40), dp(40), Gravity.CENTER))
                // Icône restylée en arrière-plan (quelques millisecondes par appli)
                Thread({
                    val r = IconStyle.style(e.pkg, e.icon, fg)
                    main.post {
                        iv.setImageBitmap(r.bitmap)
                        if (!r.glyph) {   // pas de symbole exploitable : icône désaturée, en grand, sans case
                            box.background = null
                            iv.layoutParams = android.widget.FrameLayout.LayoutParams(dp(72), dp(72), Gravity.CENTER)
                        }
                    }
                }, "mg4dash-icone").start()
            }
            cell.addView(box, LinearLayout.LayoutParams(dp(76), dp(76)))
            cell.addView(TextView(this).apply {
                text = e.label; maxLines = 2; gravity = Gravity.CENTER
                setTextColor(fg)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) })
            val tile: View = if (onClose == null) cell else android.widget.FrameLayout(this).apply {
                addView(cell, android.widget.FrameLayout.LayoutParams(-1, -1))
                addView(TextView(this@AppsPageActivity).apply {
                    text = "✕"; gravity = Gravity.CENTER; setTextColor(fg); setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                    background = android.graphics.drawable.GradientDrawable().apply { shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(boxBg) }
                    setOnClickListener { onClose(e) }
                }, android.widget.FrameLayout.LayoutParams(dp(44), dp(44), Gravity.TOP or Gravity.END).apply { topMargin = dp(2); rightMargin = dp(2) })
            }
            grid.addView(tile, GridLayout.LayoutParams().apply {
                width = dp(196); height = dp(150)
                setMargins(dp(4), dp(4), dp(4), dp(4))
            })
        }
        content.addView(grid)
    }

    /** « Modifier » des favoris : cocher les applis (voiture et installées) ; l'ordre de la liste est gardé. */
    private fun editFavorites(all: List<Entry>) {
        val list = all.distinctBy { it.key }
        val chosen = prefs.favoriteApps.toMutableList()
        val labels = list.map { it.label }.toTypedArray()
        val checked = list.map { it.key in chosen }.toBooleanArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.apps_fav_title)
            .setMultiChoiceItems(labels, checked) { _, i, on -> val k = list[i].key; if (on) { if (k !in chosen) chosen.add(k) } else chosen.remove(k) }
            .setPositiveButton(android.R.string.ok) { _, _ -> prefs.favoriteApps = chosen; build() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** « Modifier » : cocher les applis installées à afficher. */
    private fun editInstalled(all: List<Entry>) {
        val hidden = prefs.hiddenApps.toMutableSet()
        val labels = all.map { it.label }.toTypedArray()
        val checked = all.map { it.pkg !in hidden }.toBooleanArray()
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(R.string.apps_edit_title)
            .setMultiChoiceItems(labels, checked) { _, i, on -> if (on) hidden.remove(all[i].pkg) else hidden.add(all[i].pkg) }
            .setPositiveButton(android.R.string.ok) { _, _ -> prefs.hiddenApps = hidden; build() }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    /** Glisser vers la droite : retour à l'accueil. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { downX = ev.rawX; downY = ev.rawY }
            MotionEvent.ACTION_UP -> {
                val dx = ev.rawX - downX; val dy = ev.rawY - downY
                if (dx > resources.displayMetrics.widthPixels * 0.18f && Math.abs(dy) < dx / 2) { close(); return true }
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onBackPressed() = close()

    private fun close() {
        finish()
        overridePendingTransition(R.anim.slide_in_left_page, R.anim.slide_out_right_page)
    }

    override fun onResume() {
        super.onResume()
        app.mg4dash.ui.Fullscreen.apply(this)
        if (::content.isInitialized && content.childCount > 0) build()   // applis ouvertes à jour
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val ANDROID_SETTINGS = "com.android.settings"
        /** Ouvre la page Applis en la faisant glisser depuis la droite. */
        fun open(from: android.app.Activity) {
            from.startActivity(Intent(from, AppsPageActivity::class.java))
            from.overridePendingTransition(R.anim.slide_in_right_page, R.anim.slide_out_left_page)
        }
    }
}
