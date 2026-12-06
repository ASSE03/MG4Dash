package app.mg4dash.journal

import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.mg4dash.R
import app.mg4dash.system.Prefs
import app.mg4dash.ui.*
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Résumé de fin de trajet — PORTAGE SWI68 (2026-10-22). Posé en haut de l'accueil quand la voiture
 * est garée après un trajet : distance, durée, consommation, énergie, récupération et coût estimé.
 * Toucher = page Énergie (carnet de trajets) ; ✕ = fermer jusqu'au prochain trajet.
 */
object TripSummaryCard {
    /** Carte et sa mise à jour par trajet ; [onClose] pour ✕, [onTap] pour un appui sur la carte. */
    private class Card(val view: LinearLayout, val bind: (TripLog.Trip) -> Unit)

    private fun build(ctx: android.content.Context, onClose: () -> Unit, onTap: () -> Unit): Card {
        val kit = Kit(ctx)
        val card = kit.row().apply {
            setBackgroundResource(R.drawable.bg_panel)
            elevation = kit.dp(12).toFloat()
            setPadding(kit.dp(22), kit.dp(14), kit.dp(10), kit.dp(14))
            gravity = Gravity.CENTER_VERTICAL
        }
        val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        // Portage SWI68 (2026-10-24) : textes plus grands, score de conduite à gauche
        val title = kit.text("", 26f)
        val detail = kit.text("", 21f, R.color.text_sub)
        val elev = kit.text("", 19f, R.color.text_title)
        col.addView(title)
        col.addView(detail, LinearLayout.LayoutParams(-2, -2).apply { topMargin = kit.dp(6) })
        col.addView(elev, LinearLayout.LayoutParams(-2, -2).apply { topMargin = kit.dp(4) })
        val close = kit.text("✕", 28f, R.color.text_sub).apply { setPadding(kit.dp(22), kit.dp(10), kit.dp(14), kit.dp(10)) }
        val scoreBox = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        val scoreNum = kit.text("", 44f).apply { typeface = android.graphics.Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER_HORIZONTAL }
        val scoreLbl = kit.text(ctx.getString(R.string.trip_score), 15f, R.color.text_title).apply { gravity = Gravity.CENTER_HORIZONTAL }
        scoreBox.addView(scoreNum); scoreBox.addView(scoreLbl)
        val flag = kit.text("⚑", 32f, R.color.accent_energy)
        card.addView(flag, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = kit.dp(16) })
        card.addView(scoreBox, LinearLayout.LayoutParams(-2, -2).apply { rightMargin = kit.dp(20) })
        card.addView(col)
        card.addView(close)
        close.setOnClickListener { onClose() }
        card.setOnClickListener { onTap() }
        return Card(card) { t ->
            val fr = Locale.FRANCE
            val min = ((t.end - t.start) / 60_000L).coerceAtLeast(1)
            val dur = if (min >= 60) String.format(fr, "%d h %02d", min / 60, min % 60) else "$min min"
            title.text = ctx.getString(R.string.trip_summary_title, String.format(fr, "%.1f km", t.km), dur)
            val parts = mutableListOf<String>()
            t.per100?.let { parts += String.format(fr, "%.1f kWh/100", it) }
            if (t.netKwh > 0.05f) parts += String.format(fr, "%.1f kWh", t.netKwh)
            if (t.regenKwh > 0.05f) parts += ctx.getString(R.string.trip_summary_regen, String.format(fr, "%.1f", t.regenKwh))
            val price = Prefs(ctx).kwhPrice
            if (price > 0f && t.netKwh > 0.05f) parts += String.format(fr, "≈ %.2f €", t.netKwh * price)
            detail.text = parts.joinToString(" · ")
            val sc = t.score
            scoreBox.visibility = if (sc != null) View.VISIBLE else View.GONE
            flag.visibility = if (sc != null) View.GONE else View.VISIBLE
            if (sc != null) {
                scoreNum.text = sc.toString()
                scoreNum.setTextColor(kit.color(when { sc >= 80 -> R.color.accent_energy; sc >= 60 -> R.color.accent_heat; else -> R.color.accent_danger }))
            }
            val up = Math.round(t.upM); val dn = Math.round(t.downM)
            elev.visibility = if (up >= 10 || dn >= 10) View.VISIBLE else View.GONE
            elev.text = ctx.getString(R.string.trip_elev, up, dn) +
                (if (sc != null) "  ·  " + ctx.getString(R.string.trip_score_note) else "")
        }
    }

    fun attach(activity: AppCompatActivity) {
        val kit = Kit(activity)
        val c = build(activity, { TripLog.dismissSummary() }) {
            activity.startActivity(Intent(activity, JournalActivity::class.java))
        }
        val card = c.view
        card.visibility = View.GONE
        activity.addContentView(card, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = kit.dp(16)
        })
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.STARTED) {
                TripLog.summary.collect { t ->
                    card.visibility = if (t == null) View.GONE else View.VISIBLE
                    if (t != null) c.bind(t)
                }
            }
        }
    }

}
