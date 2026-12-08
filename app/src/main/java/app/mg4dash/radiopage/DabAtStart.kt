package app.mg4dash.radiopage

import android.content.Context
import app.mg4dash.BuildConfig
import app.mg4dash.media.MediaHub
import app.mg4dash.system.Fork
import app.mg4dash.system.Log
import app.mg4dash.system.Prefs

/**
 * Fork ASSE03 (08/12, repris de la radio automatique du portage SWI68) : au démarrage, quand la voiture reprend
 * la radio, elle reste sur la dernière bande écoutée (souvent FM). Si la radio démarre en FM ou AM, MG4Dash passe
 * sur la dernière station DAB réglée depuis la page Radio, sinon le premier favori DAB, sinon la première station DAB.
 * Une seule fois par démarrage de MG4Dash, et seulement si la séquence de démarrage a gardé la radio.
 */
object DabAtStart {
    private const val TAG = "DabAtStart"
    @Volatile private var done = false
    @Volatile var status = "—"; private set

    fun startupOver(context: Context, source: String?) {
        if (done || !Fork.DAB_AT_START || BuildConfig.MOCK) return
        done = true
        if (source != Saic68Media.KEY_RADIO) { status = "démarrage sur $source : rien à faire"; return }
        val ctx = context.applicationContext
        Thread {
            try { run(ctx) } catch (e: Throwable) { status = "erreur ${e.javaClass.simpleName}: ${e.message}"; Log.w(TAG, status) }
        }.start()
    }

    private fun run(ctx: Context) {
        Saic68Media.start(ctx)
        var tries = 0
        while (Saic68Media.radioBinder() == null && tries++ < 20) Thread.sleep(1_000)
        if (Saic68Media.radioBinder() == null) { status = "service radio non connecté"; Log.w(TAG, status); return }
        Saic68Media.read(Saic68Media.KEY_RADIO)   // met à jour la station en cours
        val cur = Saic68Media.currentStation()
        if (cur?.first == SaicRadio.DAB) { status = "la radio démarre déjà en DAB"; Log.i(TAG, status); return }
        val band = SaicRadio.DAB
        val last = Prefs(ctx).raw.getString("radio_last_$band", null)?.split('|')?.mapNotNull { it.toLongOrNull() }
        val st = if (last != null && last.size == 5)
            SaicRadio.Station(band, last[0].toInt(), "", "", last[1], last[2].toInt(), last[3].toInt(), last[4].toInt(), false)
        else SaicRadio.favourites(ctx, band).firstOrNull() ?: SaicRadio.stations(ctx, band).firstOrNull()
        if (st == null) { status = "aucune station DAB connue"; Log.i(TAG, status); return }
        val ok = SaicRadio.tune(st)
        status = "radio en ${if (cur?.first == SaicRadio.FM) "FM" else "bande ${cur?.first}"} → DAB (${st.label}) : ${if (ok) "réglée" else "refusé"}"
        Log.i(TAG, status)
        if (ok) android.os.Handler(android.os.Looper.getMainLooper()).post { MediaHub.select(Saic68Media.KEY_RADIO) }
    }
}
