package app.mg4dash.system

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper

/**
 * Wi-Fi de la voiture — fork ASSE03 (repris du portage SWI68).
 *
 * Option : quand MG4Dash tourne, le Wi-Fi de l'autoradio est allumé (et rallumé s'il a été coupé,
 * vérification chaque minute), pour qu'il se connecte aux réseaux enregistrés dans les paramètres
 * de la voiture (box de la maison, partage de connexion du téléphone…).
 * WifiManager.setWifiEnabled : permis à une appli ciblant Android 9 avec CHANGE_WIFI_STATE.
 */
object Hotspot {
    private const val TAG = "WiFi"
    private const val CHECK_MS = 60_000L

    private val main = Handler(Looper.getMainLooper())
    private var ctx: Context? = null
    @Volatile var lastResult = "—"; private set

    fun start(context: Context) {
        if (ctx != null) return
        ctx = context.applicationContext
        main.postDelayed(check, 5_000)   // laisse le système de la voiture démarrer
    }

    private val check = object : Runnable {
        override fun run() {
            ctx?.let { c -> if (Prefs(c).wifiAuto) ensureOn(c) }
            main.postDelayed(this, CHECK_MS)
        }
    }

    private fun wm(c: Context) = c.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager

    fun isOn(c: Context): Boolean = try { wm(c).isWifiEnabled } catch (_: Throwable) { false }

    @Suppress("DEPRECATION")
    fun ensureOn(c: Context) {
        if (isOn(c)) return
        lastResult = try {
            if (wm(c).setWifiEnabled(true)) "allumé" else "refusé"
        } catch (e: Throwable) { "erreur ${e.javaClass.simpleName}: ${e.message}" }
        Log.i(TAG, "allumage du Wi-Fi : $lastResult")
    }

    @Suppress("DEPRECATION")
    fun diagnostics(c: Context): String {
        val info = try { wm(c).connectionInfo?.ssid?.trim('"')?.takeIf { it != "<unknown ssid>" } } catch (_: Throwable) { null }
        return "wifi.option = ${if (Prefs(c).wifiAuto) "oui" else "non"} · Wi-Fi ${if (isOn(c)) "allumé" else "éteint"}" +
            (info?.let { " · connecté à $it" } ?: "") + " · dernier essai : $lastResult"
    }
}
