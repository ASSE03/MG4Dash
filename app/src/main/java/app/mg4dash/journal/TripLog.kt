package app.mg4dash.journal

import android.content.Context
import app.mg4dash.BuildConfig
import app.mg4dash.car.CarBridge
import app.mg4dash.map.LocationRepo
import app.mg4dash.system.Log
import app.mg4dash.energy.EnergyMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Carnet de trajets — PORTAGE SWI68.
 *
 * Un trajet commence quand la voiture roule et se termine après 5 min à l'arrêt, ou quand l'écran
 * s'éteint (au réveil suivant, le trajet en cours est clos avec ses dernières valeurs).
 * Énergie : celle mesurée par [EnergyMonitor] (sortie, récupération, clim, accessoires) pendant le trajet.
 * Distance : compteur kilométrique ; vitesse moyenne sur le temps de roulage.
 */
object TripLog {
    private const val TAG = "Trajets"
    private const val MAX = 500
    private const val STOP_MS = 5 * 60_000L
    private const val MOVING_KMH = 3f

    data class Trip(
        val start: Long, val end: Long, val km: Float, val movingMs: Long, val maxKmh: Float,
        val outKwh: Float, val regenKwh: Float, val climKwh: Float, val accKwh: Float,
        val soc0: Float?, val soc1: Float?, val outsideC: Float?,
        val lat0: Double?, val lon0: Double?, val lat1: Double?, val lon1: Double?,
        /** Portage SWI68 (2026-10-24) : dénivelé cumulé (m, GPS lissé), montée et descente. */
        val upM: Float = 0f, val downM: Float = 0f,
    ) {
        val netKwh: Float get() = (outKwh - regenKwh).coerceAtLeast(0f)
        val per100: Float? get() = if (km >= 1f && netKwh > 0.05f) netKwh / km * 100f else null
        val avgKmh: Float? get() = if (movingMs > 60_000L) km / (movingMs / 3_600_000f) else null
        val climShare: Float? get() = if (outKwh > 0.1f) climKwh / outKwh else null

        /**
         * Score de conduite (0..100) — PORTAGE SWI68 (2026-10-24). Compare l'énergie de roulage
         * (sortie − récupération, sans clim ni accessoires) à ce qu'une conduite souple consommerait
         * sur le même trajet : base selon la vitesse moyenne et la température extérieure, plus
         * l'énergie pour monter le dénivelé (moins celle récupérable en descente). Une montée ne
         * pénalise donc pas le conducteur, une descente ne lui donne pas de points gratuits.
         * 100 = 20 % de mieux que la référence, 80 = référence, 50 = 30 % de plus.
         */
        val score: Int? get() {
            if (km < 2f) return null
            val v = avgKmh ?: return null
            val drive = outKwh - climKwh - accKwh - regenKwh
            if (drive <= 0.05f && upM <= downM) return null
            val ref = (11.5f + 0.0006f * v * v + (15f - (outsideC ?: 15f)).coerceAtLeast(0f) * 0.08f) * km / 100f
            // Énergie potentielle : m·g·h, voiture ≈ 1 900 kg avec passager ; montée à 90 % de rendement,
            // descente récupérable à 60 % au mieux
            val kwhPerM = 1900f * 9.81f / 3_600_000f
            val elev = upM * kwhPerM / 0.9f - downM * kwhPerM * 0.6f
            val expected = (ref + elev).coerceAtLeast(ref * 0.3f)
            val ratio = drive / expected
            return (100f - (ratio - 0.8f) * 100f).coerceIn(0f, 100f).toInt()
        }

        fun json() = JSONObject().put("s", start).put("e", end).put("km", km.toDouble()).put("mv", movingMs).put("vx", maxKmh.toDouble())
            .put("o", outKwh.toDouble()).put("r", regenKwh.toDouble()).put("c", climKwh.toDouble()).put("a", accKwh.toDouble())
            .apply {
                soc0?.let { put("b0", it.toDouble()) }; soc1?.let { put("b1", it.toDouble()) }; outsideC?.let { put("t", it.toDouble()) }
                if (lat0 != null && lon0 != null) put("la0", lat0).put("lo0", lon0)
                if (lat1 != null && lon1 != null) put("la1", lat1).put("lo1", lon1)
                if (upM > 0f || downM > 0f) put("up", upM.toDouble()).put("dn", downM.toDouble())
            }

        companion object {
            private fun JSONObject.f(k: String) = if (has(k)) getDouble(k).toFloat() else null
            private fun JSONObject.d(k: String) = if (has(k)) getDouble(k) else null
            fun of(o: JSONObject) = Trip(o.getLong("s"), o.getLong("e"), o.getDouble("km").toFloat(), o.getLong("mv"), o.optDouble("vx", 0.0).toFloat(),
                o.getDouble("o").toFloat(), o.getDouble("r").toFloat(), o.getDouble("c").toFloat(), o.getDouble("a").toFloat(),
                o.f("b0"), o.f("b1"), o.f("t"), o.d("la0"), o.d("lo0"), o.d("la1"), o.d("lo1"),
                o.f("up") ?: 0f, o.f("dn") ?: 0f)
        }
    }

    private val _trips = MutableStateFlow<List<Trip>>(emptyList())
    /** Du plus récent au plus ancien. */
    val trips: StateFlow<List<Trip>> = _trips
    @Volatile var status: String = "—"; private set

    /**
     * Portage SWI68 (2026-10-22) : résumé du trajet, publié à l'arrêt (rapport P ou frein de parking,
     * sinon après 60 s immobile si la voiture ne les donne pas), effacé dès que la voiture repart.
     */
    private val _summary = MutableStateFlow<Trip?>(null)
    val summary: StateFlow<Trip?> = _summary
    @Volatile private var summaryDismissed = false
    private var stillSince = 0L
    fun dismissSummary() { summaryDismissed = true; _summary.value = null }

    /** true = garée (P ou frein de parking), false = rapport engagé, null = illisible. */
    private fun parked(): Boolean? {
        // SWI68 : rapport lu par le SDK SAIC (comme la fermeture des vitres) ; VHAL en secours
        app.mg4dash.car.ReadyState.inPark()?.let { return it }
        val gear = app.mg4dash.car.CarProps.readIntArea(GEAR_SELECTION, 0) ?: app.mg4dash.car.CarProps.readIntArea(CURRENT_GEAR, 0)
        val epb = app.mg4dash.car.CarProps.readAny(PARKING_BRAKE_ON).let { if (it == "true" || it == "1") true else if (it == "false" || it == "0") false else null }
        return when {
            gear == GEAR_PARK || epb == true -> true
            gear != null -> false
            else -> epb
        }
    }
    private const val GEAR_SELECTION = 0x11400400
    private const val CURRENT_GEAR = 0x11400401
    private const val PARKING_BRAKE_ON = 0x11200402
    private const val GEAR_PARK = 4

    private var file: File? = null
    private var ctx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** Trajet en cours (sauvegardé toutes les 30 s pour survivre à l'extinction de l'écran). */
    @Volatile private var cur: Trip? = null
    private var odo0 = -1
    /** Altitude GPS lissée et dernier palier compté (le dénivelé ne compte que par pas de 4 m). */
    private var altSmooth = Double.NaN
    private var altAnchor = Double.NaN
    private var lastMoving = 0L

    fun start(context: Context) {
        if (ctx != null) return
        ctx = context.applicationContext
        file = File(context.filesDir, "trips.json")
        load()
        if (BuildConfig.MOCK) { mock(); _summary.value = _trips.value.firstOrNull(); return }
        val sp = app.mg4dash.system.Prefs(context).raw
        // Trajet resté ouvert à l'extinction : clos tel quel
        // (redémarrage de MG4Dash en roulant : le trajet reprend)
        sp.getString("trip_open", null)?.let { j ->
            try {
                val t = Trip.of(JSONObject(j))
                if (System.currentTimeMillis() - t.end < STOP_MS) { cur = t; odo0 = sp.getInt("trip_odo0", -1); lastMoving = t.end; return@let }
                finish(t)
            } catch (_: Exception) {}
            sp.edit().remove("trip_open").remove("trip_odo0").apply()
        }
        EnergyMonitor.onIncrement = { o, r, c, a ->
            cur?.let { t -> cur = t.copy(outKwh = t.outKwh + o, regenKwh = t.regenKwh + r, climKwh = t.climKwh + c, accKwh = t.accKwh + a) }
        }
        scope.launch {
            delay(10_000)
            var last = System.currentTimeMillis()
            var tick = 0
            while (true) {
                val now = System.currentTimeMillis()
                val dt = (now - last).coerceAtMost(10_000L)
                last = now
                val s = CarBridge.state.value
                val loc = LocationRepo.location.value
                // Portage SWI68 (2026-10-23) : la vitesse de la voiture est souvent indisponible sur ce
                // firmware (aucun trajet n'était enregistré) → vitesse GPS récente en secours
                val gps = loc?.takeIf { it.hasSpeed() && System.currentTimeMillis() - it.time < 10_000L }?.speed?.times(3.6f)
                val kmh = s.speedKmh ?: gps ?: 0f
                val moving = kmh >= MOVING_KMH
                val soc = s.socPrecise ?: s.batteryPercent?.toFloat()
                val odo = s.odometerKm

                var t = cur
                if (t == null && moving) {
                    t = Trip(now, now, 0f, 0L, 0f, 0f, 0f, 0f, 0f, soc, soc, s.outsideTemp, loc?.latitude, loc?.longitude, loc?.latitude, loc?.longitude)
                    odo0 = odo ?: -1
                    altSmooth = Double.NaN; altAnchor = Double.NaN
                    sp.edit().putInt("trip_odo0", odo0).apply()
                    Log.i(TAG, "trajet commencé (compteur $odo0)")
                }
                if (t != null) {
                    if (moving) lastMoving = now
                    val km = if (odo != null && odo0 >= 0 && odo >= odo0) (odo - odo0).toFloat().coerceAtLeast(t.km)
                        else t.km + kmh * dt / 3_600_000f   // sans compteur : vitesse intégrée
                    t = t.copy(
                        end = if (moving) now else t.end, km = km,
                        movingMs = t.movingMs + if (moving) dt else 0L, maxKmh = maxOf(t.maxKmh, kmh),
                        soc1 = soc ?: t.soc1, lat1 = loc?.latitude ?: t.lat1, lon1 = loc?.longitude ?: t.lon1,
                    )
                    // Dénivelé : altitude GPS (précise à quelques mètres) lissée, comptée par paliers de 4 m
                    val l = loc?.takeIf { it.hasAltitude() && it.provider == "gps" && (!it.hasAccuracy() || it.accuracy <= 25f) &&
                        System.currentTimeMillis() - it.time < 10_000L }
                    if (l != null) {
                        altSmooth = if (altSmooth.isNaN()) l.altitude else altSmooth + (l.altitude - altSmooth) * 0.25
                        if (altAnchor.isNaN()) altAnchor = altSmooth
                        val d = altSmooth - altAnchor
                        if (d >= 4.0) { t = t.copy(upM = t.upM + d.toFloat()); altAnchor = altSmooth }
                        else if (d <= -4.0) { t = t.copy(downM = t.downM - d.toFloat()); altAnchor = altSmooth }
                    }
                    cur = t
                    // Résumé de trajet à l'arrêt
                    if (moving) { stillSince = 0L; summaryDismissed = false; if (_summary.value != null) _summary.value = null }
                    else {
                        if (stillSince == 0L) stillSince = now
                        val p = if (t.km >= 0.5f && !summaryDismissed) parked() else false
                        if (t.km >= 0.5f && !summaryDismissed && (p == true || (p == null && now - stillSince > 60_000L))) _summary.value = t
                    }
                    if (!moving && now - lastMoving > STOP_MS) {
                        finish(t); cur = null
                        sp.edit().remove("trip_open").remove("trip_odo0").apply()
                    } else if (++tick % 15 == 0) sp.edit().putString("trip_open", t.json().toString()).apply()
                }
                status = cur?.let { "en cours : ${"%.1f".format(it.km)} km" } ?: "${_trips.value.size} trajet(s) enregistré(s)"
                delay(2000)
            }
        }
    }

    private fun finish(t: Trip) {
        if (t.km < 0.5f) return
        _trips.value = (listOf(t) + _trips.value).take(MAX)
        Log.i(TAG, "trajet terminé : ${"%.1f".format(t.km)} km, ${t.per100?.let { "%.1f".format(it) } ?: "—"} kWh/100 km")
        save()
    }

    fun delete(t: Trip) { _trips.value = _trips.value.filterNot { it == t }; save() }

    private fun load() {
        try {
            val f = file ?: return
            if (!f.exists()) return
            val arr = JSONArray(f.readText())
            _trips.value = (0 until arr.length()).map { Trip.of(arr.getJSONObject(it)) }
        } catch (e: Exception) { Log.w(TAG, "lecture : ${e.message}") }
    }

    private fun save() {
        val f = file ?: return
        val txt = JSONArray().apply { _trips.value.forEach { put(it.json()) } }.toString()
        scope.launch(Dispatchers.IO) {
            try { val tmp = File(f.path + ".tmp"); tmp.writeText(txt); tmp.renameTo(f) } catch (e: Exception) { Log.w(TAG, "écriture : ${e.message}") }
        }
    }

    private fun mock() {
        val h = 3600_000L; val now = System.currentTimeMillis()
        _trips.value = listOf(
            Trip(now - 2 * h, now - 2 * h + 28 * 60_000L, 23.4f, 26 * 60_000L, 92f, 4.2f, 0.7f, 0.5f, 0.2f, 80f, 73f, 11f, null, null, null, null, 184f, 62f),
            Trip(now - 26 * h, now - 26 * h + 12 * 60_000L, 8.1f, 11 * 60_000L, 70f, 1.6f, 0.3f, 0.3f, 0.1f, 86f, 83f, 9f, null, null, null, null),
        )
    }
}
