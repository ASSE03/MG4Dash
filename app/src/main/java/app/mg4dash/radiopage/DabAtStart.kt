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
        if (done || !Fork.DAB_AT_START || BuildConfig.MOCK) return
        if (early && source != Saic68Media.KEY_RADIO) return
        done = true
        if (source != Saic68Media.KEY_RADIO) { status = "démarrage sur $source : rien à faire"; return }
        val ctx = context.applicationContext
        // Fork ASSE03 (30/12) : radio de Skittle (pont radio installé) : c'est elle qui tient la bande
        if (app.mg4dash.radio.RadioEngine.isTunerActive() || app.mg4dash.radio.bridge.BridgeInstall.isAnyBridgeInstalled(ctx)) {
            integrated(0); return
        }
        Thread {
            try { run(ctx, early) } catch (e: Throwable) { status = "erreur ${e.javaClass.simpleName}: ${e.message}"; Log.w(TAG, status) }
        }.start()
    }

    /**
     * Radio intégrée de Skittle : elle reprend sa dernière bande, et repasse en FM d'elle-même quand le DAB capte mal
     * ou que le module DAB n'est pas encore vu au démarrage. Dès que son tuner est ouvert et le DAB disponible, elle
     * est remise en DAB (sa dernière station DAB, sinon le premier favori DAB). Essayé chaque seconde pendant 30 s.
     */
    private fun integrated(tries: Int) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        main.post {
            try {
                val e = app.mg4dash.radio.RadioEngine
                val dab = app.mg4dash.radio.model.RadioBands.DAB
                val ready = e.isTunerActive() && e.hasDabModule() && dab in e.availableBands()
                when {
                    ready && e.state.value.band == dab -> { status = "radio intégrée : déjà en DAB"; Log.i(TAG, status) }
                    ready -> { e.setBand(dab); status = "radio intégrée : passée en DAB"; Log.i(TAG, status) }
                    tries < 30 -> { status = "radio intégrée : attente du tuner DAB (${tries + 1})"; main.postDelayed({ integrated(tries + 1) }, 1_000) }
                    else -> { status = "radio intégrée : DAB pas disponible après 30 s"; Log.w(TAG, status) }
                }
            } catch (t: Throwable) { status = "radio intégrée : erreur ${t.javaClass.simpleName}: ${t.message}"; Log.w(TAG, status) }
        }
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
