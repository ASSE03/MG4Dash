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

    /** [early] : appelé dès que la séquence de démarrage passe sur la radio (fork.6 : FM entendue 7 s sinon). */
    fun startupOver(context: Context, source: String?, early: Boolean = false) {
        if (done || !Fork.DAB_AT_START || BuildConfig.MOCK || app.mg4dash.radio.RadioEngine.isTunerActive()) return   // le pont radio de MG4Dash gère sa propre bande
        if (early && source != Saic68Media.KEY_RADIO) return
        done = true
        if (source != Saic68Media.KEY_RADIO) { status = "démarrage sur $source : rien à faire"; return }
        val ctx = context.applicationContext
        Thread {
            try { run(ctx, early) } catch (e: Throwable) { status = "erreur ${e.javaClass.simpleName}: ${e.message}"; Log.w(TAG, status) }
        }.start()
    }

    private fun run(ctx: Context, early: Boolean) {
        Saic68Media.start(ctx)
        var tries = 0
        while (Saic68Media.radioBinder() == null && tries++ < 20) Thread.sleep(1_000)
        if (Saic68Media.radioBinder() == null) { status = "service radio non connecté"; Log.w(TAG, status); return }
        if (early) {
            // La voiture d'abord sur la radio (elle y reprend sa dernière station), puis la station DAB par-dessus
            tries = 0
            while (MediaHub.currentSource()?.startsWith(Saic68Media.KEY_RADIO) != true && tries++ < 30) Thread.sleep(200)
            Thread.sleep(500)
        }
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
        if (!ok) return
        if (!early) { android.os.Handler(android.os.Looper.getMainLooper()).post { MediaHub.select(Saic68Media.KEY_RADIO) }; return }
        // Tôt : la voiture peut encore remettre sa station FM juste après ; vérifié une fois 2 s plus tard
        Thread.sleep(2_000)
        Saic68Media.read(Saic68Media.KEY_RADIO)
        if (Saic68Media.currentStation()?.first != SaicRadio.DAB) {
            val again = SaicRadio.tune(st)
            status += " · repassée en DAB : ${if (again) "oui" else "refusé"}"
            Log.i(TAG, status)
        }
    }
}
