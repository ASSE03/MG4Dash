package app.mg4dash.journal

import android.app.AlertDialog
import android.text.InputType
import android.view.Gravity
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.mg4dash.R
import app.mg4dash.car.VehicleState
import app.mg4dash.energy.EnergyMonitor
import app.mg4dash.system.Units
import app.mg4dash.ui.Dock
import app.mg4dash.ui.PageActivity
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Journal — PORTAGE SWI68 : recharges (énergie, coût, lieu) et trajets (distance, consommation).
 * Ouvert depuis la page Énergie.
 */
class JournalActivity : PageActivity() {
    override val pageTitle get() = "JOURNAL"
    override val page = Dock.Page.ENERGY

    private var tab = 0
    private lateinit var selectTab: (Int?) -> Unit
    private lateinit var summary: LinearLayout
    private lateinit var list: LinearLayout
    private val L = Locale.FRANCE
    private val day = SimpleDateFormat("EEE d MMM", L)
    private val hm = SimpleDateFormat("HH:mm", L)

    override fun buildBody() {
        tab = intent.getIntExtra("tab", 0)
        val left = kit.panel()
        val (tabs, sel) = kit.segmented(listOf("RECHARGES", "TRAJETS")) { tab = it; selectTab(it); render() }
        selectTab = sel
        left.addView(tabs, kit.lp(-1, -2))
        summary = kit.column()
        left.addView(ScrollView(this).apply { roomForBar(); addView(summary) }, kit.lp(-1, 0, 1f, t = 12))

        val right = kit.panel()
        list = kit.column()
        right.addView(ScrollView(this).apply { roomForBar(); addView(list) }, kit.lp(-1, -1))

        body.addView(left, kit.lp(0, -1, 1f, r = 6))
        body.addView(right, kit.lp(0, -1, 1.7f, l = 6))
        selectTab(tab)

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(ChargeLog.sessions, ChargeLog.places, TripLog.trips) { _, _, _ -> }.collect { render() }
            }
        }
    }

    override fun render(s: VehicleState) = Unit

    private fun render() { if (tab == 0) renderCharges() else renderTrips() }

    // ── Outils ──

    private fun eur(v: Float) = String.format(L, "%.2f €", v)
    private fun kwh(v: Float) = String.format(L, "%.1f kWh", v)
    private fun dur(min: Int) = if (min >= 60) "${min / 60} h ${"%02d".format(min % 60)}" else "$min min"
    private fun pct(v: Float) = String.format(L, "%.0f %%", v)
    private fun dist(km: Float) = Units.distText(this, km, if (km < 100f) 1 else 0)

    private fun monthStart(monthsBack: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.MONTH, -monthsBack)
    }.timeInMillis

    private fun line(label: String, value: String, valueColor: Int = R.color.text_value): LinearLayout = kit.row().apply {
        setPadding(0, kit.dp(6), 0, kit.dp(6))
        addView(kit.text(label, 17f, R.color.text_sub), kit.lp(0, -2, 1f))
        addView(kit.text(value, 19f, valueColor))
    }

    private fun section(title: String) = summary.addView(kit.title(title), kit.lp(-1, -2, t = 16))

    private fun item(title: String, sub: String, right: String, rightSub: String, onClick: () -> Unit): LinearLayout = kit.row().apply {
        setBackgroundResource(R.drawable.bg_chip)
        setPadding(kit.dp(16), kit.dp(12), kit.dp(16), kit.dp(12))
        isClickable = true; setOnClickListener { onClick() }
        val l = kit.column()
        l.addView(kit.text(title, 18f))
        l.addView(kit.text(sub, 16f, R.color.text_sub).apply { maxLines = 2 }, kit.lp(-1, -2, t = 4))
        addView(l, kit.lp(0, -2, 1f))
        val r = kit.column().apply { gravity = Gravity.END }
        r.addView(kit.text(right, 20f, R.color.accent_action).apply { gravity = Gravity.END })
        r.addView(kit.text(rightSub, 16f, R.color.text_sub).apply { gravity = Gravity.END }, kit.lp(-2, -2, t = 4))
        addView(r, kit.lp(-2, -2, l = 12))
    }

    private fun empty(text: String) = list.addView(kit.text(text, 18f, R.color.text_sub).apply { maxLines = 6 }, kit.lp(-1, -2, t = 8))

    // ── Recharges ──

    private fun renderCharges() {
        summary.removeAllViews(); list.removeAllViews()
        val all = ChargeLog.sessions.value
        fun block(title: String, from: Long, km: Int?) {
            val ss = all.filter { it.end >= from }
            section(title)
            val k = ss.sumOf { it.kwh.toDouble() }.toFloat()
            val cost = ss.sumOf { ChargeLog.costOf(it).toDouble() }.toFloat()
            summary.addView(line("Recharges", "${ss.size}"))
            summary.addView(line("Énergie ajoutée", kwh(k)))
            summary.addView(line("Coût estimé", eur(cost), R.color.accent_action))
            if (km != null && km >= 20 && cost > 0f) summary.addView(line("Coût aux 100 ${Units.distUnit(this)}",
                eur(cost / Units.dist(this, km.toFloat()) * 100f)))
        }
        val months = EnergyMonitor.months.value
        val thisMonth = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())
        block("CE MOIS-CI", monthStart(), months.firstOrNull { it.first == thisMonth }?.second?.km)
        block("12 DERNIERS MOIS", monthStart(11), months.sumOf { it.second.km })

        section("PRIX DU KWH PAR DÉFAUT")
        val priceRow = kit.row()
        val priceTxt = kit.text(String.format(L, "%.3f €", ChargeLog.defaultPrice()), 22f).apply { gravity = Gravity.CENTER }
        priceRow.addView(kit.roundButton(R.drawable.ic_minus, 52) {
            ChargeLog.setDefaultPrice((ChargeLog.defaultPrice() - 0.01f).coerceAtLeast(0f)); render()
        })
        priceRow.addView(priceTxt, kit.lp(0, -2, 1f))
        priceRow.addView(kit.roundButton(R.drawable.ic_plus, 52) {
            ChargeLog.setDefaultPrice(ChargeLog.defaultPrice() + 0.01f); render()
        })
        summary.addView(priceRow, kit.lp(-1, -2, t = 6))
        summary.addView(kit.text("Touchez une recharge pour nommer son lieu (Maison, Travail…) et lui donner son propre prix.",
            15f, R.color.text_title).apply { maxLines = 4 }, kit.lp(-1, -2, t = 10))
        summary.addView(kit.text("Mesure : ${ChargeLog.status}", 14f, R.color.text_title).apply { maxLines = 3 }, kit.lp(-1, -2, t = 10))

        if (all.isEmpty()) {
            empty("Aucune recharge enregistrée pour l'instant.\n\nElles s'ajoutent toutes seules : mesurées si l'écran reste allumé pendant la charge, " +
                "sinon estimées au réveil d'après le pourcentage gagné.")
            return
        }
        all.forEach { s ->
            val place = ChargeLog.placeOf(s)?.name ?: if (s.lat != null) "Lieu sans nom" else "Lieu inconnu"
            val kind = when { s.estimated -> "estimée"; s.dc -> String.format(L, "DC %.0f kW maxi", s.peakKw); s.peakKw > 0f -> String.format(L, "AC %.1f kW maxi", s.peakKw); else -> "AC" }
            val time = if (s.estimated) day.format(Date(s.end)) else "${day.format(Date(s.start))} · ${hm.format(Date(s.start))}–${hm.format(Date(s.end))}"
            val v = item("$time · $place",
                "${pct(s.soc0)} → ${pct(s.soc1)} · ${kwh(s.kwh)}${if (!s.estimated && s.minutes > 0) " · " + dur(s.minutes) else ""} · $kind",
                "≈ " + eur(ChargeLog.costOf(s)), String.format(L, "%.3f €/kWh", ChargeLog.priceOf(s))) { editCharge(s) }
            list.addView(v, kit.lp(-1, -2, b = 10))
        }
    }

    private fun editCharge(s: ChargeLog.Session) {
        val cur = ChargeLog.placeOf(s)
        val box = kit.column().apply { setPadding(kit.dp(24), kit.dp(8), kit.dp(24), 0) }
        val name = EditText(this).apply { hint = "Nom du lieu (ex. Maison)"; setText(cur?.name ?: ""); setSingleLine() }
        val price = EditText(this).apply {
            hint = "Prix du kWh (€)"; inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.4f", cur?.price ?: ChargeLog.defaultPrice()).trimEnd('0').trimEnd('.'))
        }
        box.addView(name); box.addView(price)
        val b = android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("Lieu de la recharge").setView(box)
            .setNegativeButton("Supprimer la recharge") { _, _ ->
                android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setMessage("Supprimer cette recharge du journal ?")
                    .setPositiveButton("Supprimer") { _, _ -> ChargeLog.delete(s) }.setNegativeButton("Annuler", null).show()
            }
            .setNeutralButton("Annuler", null)
        if (s.lat != null) b.setPositiveButton("Enregistrer") { _, _ ->
            val p = price.text.toString().replace(',', '.').toFloatOrNull()
            if (name.text.isNotBlank() && p != null && p in 0f..5f) ChargeLog.setPlace(s, name.text.toString(), p)
        } else name.isEnabled = false
        b.setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }.show()
    }

    // ── Trajets ──

    private fun renderTrips() {
        summary.removeAllViews(); list.removeAllViews()
        val all = TripLog.trips.value
        fun block(title: String, from: Long) {
            val tt = all.filter { it.start >= from }
            section(title)
            val km = tt.sumOf { it.km.toDouble() }.toFloat()
            val net = tt.sumOf { it.netKwh.toDouble() }.toFloat()
            val out = tt.sumOf { it.outKwh.toDouble() }.toFloat()
            val clim = tt.sumOf { it.climKwh.toDouble() }.toFloat()
            summary.addView(line("Trajets", "${tt.size}"))
            summary.addView(line("Distance", dist(km)))
            if (km >= 1f && net > 0f) summary.addView(line("Consommation", "${Units.consText(this, net / km * 100f)} ${Units.consUnit(this)}", R.color.accent_action))
            if (out > 0.1f) summary.addView(line("Part de la clim", pct(clim / out * 100f)))
            // Portage SWI68 (2026-10-24) : score de conduite moyen (pondéré par la distance)
            val scored = tt.filter { it.score != null }
            val skm = scored.sumOf { it.km.toDouble() }
            if (scored.isNotEmpty() && skm > 0) summary.addView(line("Score de conduite", "${Math.round(scored.sumOf { it.score!! * it.km.toDouble() } / skm)}/100", R.color.accent_energy))
        }
        block("CE MOIS-CI", monthStart())
        block("12 DERNIERS MOIS", monthStart(11))
        summary.addView(kit.text("Un trajet se termine après 5 minutes à l'arrêt ou quand l'écran s'éteint. Mesure : ${TripLog.status}",
            14f, R.color.text_title).apply { maxLines = 4 }, kit.lp(-1, -2, t = 14))

        if (all.isEmpty()) { empty("Aucun trajet enregistré pour l'instant : ils s'ajoutent tout seuls dès que la voiture roule."); return }
        all.forEach { t ->
            val sub = listOfNotNull(
                t.score?.let { "score $it/100" },
                dur((t.end - t.start).toInt() / 60_000),
                t.avgKmh?.let { "${Units.speedText(this, it)} moy." },
                if (t.soc0 != null && t.soc1 != null) "${pct(t.soc0)} → ${pct(t.soc1)}" else null,
                t.climShare?.takeIf { it >= 0.05f }?.let { "clim ${pct(it * 100f)}" },
                t.outsideC?.let { String.format(L, "%.0f °C", it) },
                if (t.upM >= 10f || t.downM >= 10f) "+${Math.round(t.upM)} / −${Math.round(t.downM)} m" else null,
            ).joinToString(" · ")
            val v = item("${day.format(Date(t.start))} · ${hm.format(Date(t.start))}–${hm.format(Date(t.end))}", sub,
                dist(t.km), t.per100?.let { "${Units.consText(this, it)} ${Units.consUnit(this)}" } ?: "—") { tripDetails(t) }
            list.addView(v, kit.lp(-1, -2, b = 10))
        }
    }

    private fun tripDetails(t: TripLog.Trip) {
        val msg = listOfNotNull(
            t.score?.let { "Score de conduite : $it/100 (corrigé du dénivelé)" },
            "Distance : ${dist(t.km)}",
            "Durée : ${dur((t.end - t.start).toInt() / 60_000)} (dont ${dur((t.movingMs / 60_000).toInt())} en roulant)",
            t.avgKmh?.let { "Vitesse moyenne : ${Units.speedText(this, it)}" },
            "Vitesse maxi : ${Units.speedText(this, t.maxKmh)}",
            "Énergie consommée : ${kwh(t.outKwh)}",
            "  dont clim ${kwh(t.climKwh)}, accessoires ${kwh(t.accKwh)}",
            "Récupérée au freinage : ${kwh(t.regenKwh)}",
            t.per100?.let { "Consommation nette : ${Units.consText(this, it)} ${Units.consUnit(this)}" },
            if (t.soc0 != null && t.soc1 != null) "Batterie : ${pct(t.soc0)} → ${pct(t.soc1)}" else null,
            t.outsideC?.let { String.format(L, "Température extérieure au départ : %.0f °C", it) },
            if (t.upM > 0f || t.downM > 0f) "Dénivelé : +${Math.round(t.upM)} m / −${Math.round(t.downM)} m" else null,
        ).joinToString("\n")
        android.app.AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("${day.format(Date(t.start))} · ${hm.format(Date(t.start))}").setMessage(msg)
            .setPositiveButton("OK", null)
            .setNegativeButton("Supprimer") { _, _ -> TripLog.delete(t) }
            .setOnDismissListener { app.mg4dash.ui.Fullscreen.apply(this) }
            .show()
    }

    /** 2026-10-29 : la barre de défilement passait sur les valeurs : elle a maintenant sa propre place à droite. */
    private fun ScrollView.roomForBar() {
        scrollBarStyle = android.view.View.SCROLLBARS_OUTSIDE_OVERLAY
        setPadding(paddingLeft, paddingTop, paddingRight + kit.dp(14), paddingBottom)
    }
}
