package app.mg4dash.journal

import android.content.Context
import app.mg4dash.BuildConfig
import app.mg4dash.car.CarBridge
import app.mg4dash.car.CarProps
import app.mg4dash.car.VehicleState
import app.mg4dash.map.LocationRepo
import app.mg4dash.system.Log
import app.mg4dash.energy.BatteryCapacity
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
 * Journal des recharges — PORTAGE SWI68.
 *
 * Deux cas :
 *  - écran allumé pendant la charge : MG4Dash mesure l'énergie qui entre dans la batterie
 *    (tension × courant chaque seconde), la puissance maxi et la durée ;
 *  - écran éteint pendant la charge (cas courant : voiture verrouillée) : au réveil, le % a monté ;
 *    la recharge est notée « estimée » à partir de la capacité de la batterie et du % gagné.
 * Le lieu vient de la position de la voiture ; un lieu peut être nommé (« Maison ») avec son prix du kWh.
 * Coût = énergie entrée dans la batterie + pertes de charge estimées (AC 10 %, DC 5 %) × prix du kWh.
 */
object ChargeLog {
    private const val TAG = "Recharges"
    private const val MAX = 1000
    private const val PLACE_RADIUS_M = 250f
    private const val DC_KW = 12f          // au-delà, c'est une borne rapide (le chargeur embarqué fait 11 kW au plus)
    private const val CLOSE_AFTER_MS = 15 * 60_000L

    data class Session(
        val start: Long, val end: Long,
        val soc0: Float, val soc1: Float,
        val kwh: Float, val peakKw: Float,
        val lat: Double?, val lon: Double?,
        val estimated: Boolean,
    ) {
        val dc: Boolean get() = peakKw >= DC_KW
        val minutes: Int get() = ((end - start) / 60_000L).toInt()
        /** Énergie payée (pertes comprises). */
        val gridKwh: Float get() = kwh / (if (dc) 0.95f else 0.90f)

        fun json() = JSONObject().put("s", start).put("e", end).put("a", soc0.toDouble()).put("b", soc1.toDouble())
            .put("k", kwh.toDouble()).put("p", peakKw.toDouble()).put("x", estimated)
            .apply { if (lat != null && lon != null) put("lat", lat).put("lon", lon) }

        companion object {
            fun of(o: JSONObject) = Session(o.getLong("s"), o.getLong("e"), o.getDouble("a").toFloat(), o.getDouble("b").toFloat(),
                o.getDouble("k").toFloat(), o.optDouble("p", 0.0).toFloat(),
                if (o.has("lat")) o.getDouble("lat") else null, if (o.has("lon")) o.getDouble("lon") else null, o.optBoolean("x"))
        }
    }

    data class Place(val name: String, val lat: Double, val lon: Double, val price: Float)

    private val _sessions = MutableStateFlow<List<Session>>(emptyList())
    /** Du plus récent au plus ancien. */
    val sessions: StateFlow<List<Session>> = _sessions
    private val _places = MutableStateFlow<List<Place>>(emptyList())
    val places: StateFlow<List<Place>> = _places
    @Volatile var status: String = "—"; private set

    private var file: File? = null
    private var ctx: Context? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Recharge en cours, mesurée écran allumé
    private class Live(val start: Long, val soc0: Float, var kwh: Float = 0f, var peak: Float = 0f, var lastCharging: Long = start, var soc1: Float = soc0,
                       /** Une partie s'est faite écran éteint : énergie complétée par le % gagné. */
                       var partial: Boolean = false)
    private var live: Live? = null
    @Volatile private var bootSoc = -1f
    @Volatile private var bootAt = 0L
    private var lastSoc: Float? = null

    /** Pour le diagnostic : état, % relevé avant le lancement et maintenant. */
    fun diag(): String {
        val f = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.FRANCE)
        val boot = if (bootSoc >= 0f) "${"%.1f".format(bootSoc)} % le ${f.format(java.util.Date(bootAt))}" else "pris en compte"
        val last = _sessions.value.firstOrNull()?.let { "${f.format(java.util.Date(it.start))} ${it.soc0.toInt()} → ${it.soc1.toInt()} %" } ?: "aucune"
        return "$status · % avant le lancement : $boot · % actuel : ${lastSoc?.let { "%.1f".format(it) } ?: "?"} · dernière : $last"
    }

    fun start(context: Context) {
        if (ctx != null) return
        ctx = context.applicationContext
        file = File(context.filesDir, "charge_log.json")
        load()
        if (BuildConfig.MOCK) { mock(); return }
        val sp = app.mg4dash.system.Prefs(context).raw
        // 2026-11-17 : % relevé avant l'arrêt de MG4Dash, lu une seule fois. Au lancement, la voiture peut donner
        // d'abord un % ancien (celui d'avant la recharge) : il remplaçait le dernier relevé, et quand le vrai % arrivait
        // quelques secondes plus tard, il n'avait « monté » que depuis 5 s : aucune recharge notée (10 et 13/11).
        bootSoc = sp.getFloat("cl_soc", -1f); bootAt = sp.getLong("cl_at", 0L)
        scope.launch {
            delay(15_000)   // laisser les valeurs de la voiture arriver
            var last = System.currentTimeMillis()
            val launchedAt = last
            restoreLive(sp)
            while (true) {
                val now = System.currentTimeMillis()
                val s = CarBridge.state.value
                val soc = soc(s)
                val charging = VehicleState.isCharging(s.chargeStatus)
                val plugged = VehicleState.isPlugged(s.chargeStatus) && !VehicleState.isDischargeMode(s.chargeStatus)

                // Réveil après une veille : le % a monté pendant que l'écran était éteint
                val gap = now - last > 5 * 60_000L
                val seenSoc = sp.getFloat("cl_soc", -1f)
                val seenAt = sp.getLong("cl_at", 0L)
                if (soc != null && seenSoc >= 0f && soc >= seenSoc + 2f && (gap || live == null && now - seenAt > 5 * 60_000L)) {
                    val l = live
                    if (l != null) {
                        // Recharge commencée écran allumé, terminée écran éteint
                        l.soc1 = soc
                        close(l, now, estimatedEnd = true)
                        live = null
                    } else if (!charging) {
                        add(Session(seenAt.takeIf { it > 0 } ?: now, now, seenSoc, soc, kwhFor(seenSoc, soc), 0f,
                            loc()?.first, loc()?.second, estimated = true))
                        Log.i(TAG, "recharge estimée pendant la veille : $seenSoc → $soc %")
                        bootSoc = -1f
                    } else {
                        // Toujours en charge au réveil : la recharge a commencé écran éteint
                        live = Live(seenAt.takeIf { it > 0 } ?: now, seenSoc, kwh = kwhFor(seenSoc, soc), partial = true)
                    }
                }

                // Même règle, comparée au % d'avant l'arrêt, pendant les 10 premières minutes
                if (soc != null && bootSoc >= 0f && live == null && !charging && now - launchedAt < 10 * 60_000L &&
                    soc >= bootSoc + 2f && now - bootAt > 5 * 60_000L) {
                    add(Session(bootAt.takeIf { it > 0 } ?: now, now, bootSoc, soc, kwhFor(bootSoc, soc), 0f,
                        loc()?.first, loc()?.second, estimated = true))
                    Log.i(TAG, "recharge estimée pendant la veille (depuis le lancement) : $bootSoc → $soc %")
                    bootSoc = -1f
                }
                if (charging && soc != null) {
                    val l = live ?: Live(now, soc).also { live = it; Log.i(TAG, "recharge commencée à $soc %") }
                    val v = CarProps.getFloat(CarProps.BMS_PACK_VOL)
                    val i = CarProps.getFloat(CarProps.BMS_PACK_CRNT)
                    if (v != null && i != null && v in 100f..900f) {
                        val kw = kotlin.math.abs(v * i) / 1000f
                        if (kw < 400f) {
                            l.kwh += kw * ((now - last).coerceAtMost(10_000L)) / 3_600_000f
                            if (kw > l.peak) l.peak = kw
                        }
                    }
                    l.soc1 = maxOf(l.soc1, soc)
                    l.lastCharging = now
                } else {
                    val l = live
                    if (l != null && (!plugged || now - l.lastCharging > CLOSE_AFTER_MS)) { close(l, l.lastCharging, false); live = null }
                }
                status = live?.let { "en cours depuis ${(now - it.start) / 60_000} min, ${"%.1f".format(it.kwh)} kWh mesurés" }
                    ?: "${_sessions.value.size} recharge(s) enregistrée(s)"

                lastSoc = soc
                if (soc != null) sp.edit().putFloat("cl_soc", soc).putLong("cl_at", now).apply()
                saveLive(sp)
                last = now
                delay(5000)
            }
        }
    }

    /**
     * Recharge en cours gardée sur disque (2026-11-14) : la voiture réveille l'écran pendant une charge de nuit, la
     * mesure démarre, puis l'écran se rendort et MG4Dash est arrêté ; la recharge, gardée en mémoire seulement, était
     * perdue, et au matin le % n'avait plus « monté » depuis le dernier relevé : rien n'était noté.
     */
    private fun saveLive(sp: android.content.SharedPreferences) {
        val l = live
        if (l == null) { if (sp.contains("cl_live_start")) sp.edit().remove("cl_live_start").remove("cl_live_soc0").remove("cl_live_kwh").remove("cl_live_peak").remove("cl_live_last").apply(); return }
        sp.edit().putLong("cl_live_start", l.start).putFloat("cl_live_soc0", l.soc0).putFloat("cl_live_kwh", l.kwh)
            .putFloat("cl_live_peak", l.peak).putLong("cl_live_last", l.lastCharging).apply()
    }

    /** Au lancement : une recharge commencée avant l'arrêt de MG4Dash reprend, ou est notée si elle est finie. */
    private fun restoreLive(sp: android.content.SharedPreferences) {
        val start = sp.getLong("cl_live_start", 0L).takeIf { it > 0 } ?: return
        val l = Live(start, sp.getFloat("cl_live_soc0", 0f), kwh = sp.getFloat("cl_live_kwh", 0f), peak = sp.getFloat("cl_live_peak", 0f),
            lastCharging = sp.getLong("cl_live_last", start), soc1 = sp.getFloat("cl_soc", 0f), partial = true)
        val s = CarBridge.state.value
        val socNow = soc(s)
        if (socNow != null) l.soc1 = maxOf(l.soc1, socNow)
        if (VehicleState.isCharging(s.chargeStatus)) {
            live = l; Log.i(TAG, "recharge reprise après un arrêt de MG4Dash (${l.soc0} → ${l.soc1} %)")
        } else {
            close(l, if (socNow != null && socNow > sp.getFloat("cl_soc", 0f) + 0.5f) System.currentTimeMillis() else l.lastCharging, estimatedEnd = true)
            Log.i(TAG, "recharge commencée avant un arrêt de MG4Dash, notée au lancement")
        }
        // Le % relevé suit : la règle « le % a monté pendant la veille » ne la compte pas une seconde fois
        socNow?.let { sp.edit().putFloat("cl_soc", it).putLong("cl_at", System.currentTimeMillis()).apply() }
        saveLive(sp)
    }

    private fun soc(s: VehicleState): Float? =
        s.socPrecise?.takeIf { p -> s.batteryPercent == null || kotlin.math.abs(p - s.batteryPercent) < 1.5f } ?: s.batteryPercent?.toFloat()

    private fun capacity(): Float {
        val c = ctx ?: return 49f
        return BatteryCapacity.estimate(c)?.first ?: BatteryCapacity.nominal(c)
    }

    private fun kwhFor(soc0: Float, soc1: Float) = (soc1 - soc0).coerceAtLeast(0f) / 100f * capacity()

    private fun loc(): Pair<Double, Double>? = LocationRepo.location.value?.let { it.latitude to it.longitude }

    private fun close(l: Live, end: Long, estimatedEnd: Boolean) {
        if (l.soc1 - l.soc0 < 1f && l.kwh < 0.5f) return   // branchée sans vraiment charger
        // La mesure écran allumé peut manquer une partie (veille) : on garde la plus grande des deux
        val bySoc = kwhFor(l.soc0, l.soc1)
        val kwh = if (estimatedEnd || l.partial) maxOf(l.kwh, bySoc) else if (l.kwh > 0.3f) l.kwh else bySoc
        add(Session(l.start, end, l.soc0, l.soc1, kwh, l.peak, loc()?.first, loc()?.second, estimated = estimatedEnd || l.partial || l.kwh <= 0.3f))
        Log.i(TAG, "recharge terminée : ${l.soc0} → ${l.soc1} %, ${"%.1f".format(kwh)} kWh, pic ${"%.1f".format(l.peak)} kW")
    }

    private fun add(s: Session) {
        _sessions.value = (listOf(s) + _sessions.value).take(MAX)
        save()
    }

    fun delete(s: Session) { _sessions.value = _sessions.value.filterNot { it == s }; save() }

    // ── Lieux et prix ──

    fun placeOf(s: Session): Place? {
        if (s.lat == null || s.lon == null) return null
        val r = FloatArray(1)
        return _places.value.minByOrNull { p -> android.location.Location.distanceBetween(s.lat, s.lon, p.lat, p.lon, r); r[0] }
            ?.takeIf { p -> android.location.Location.distanceBetween(s.lat, s.lon, p.lat, p.lon, r); r[0] <= PLACE_RADIUS_M }
    }

    /** Nomme le lieu d'une recharge (et toutes celles faites à moins de 250 m) avec son prix du kWh. */
    fun setPlace(s: Session, name: String, price: Float) {
        if (s.lat == null || s.lon == null) return
        val old = placeOf(s)
        _places.value = _places.value.filterNot { it == old } + Place(name.trim(), old?.lat ?: s.lat, old?.lon ?: s.lon, price)
        save()
    }

    fun defaultPrice(): Float = ctx?.let { app.mg4dash.system.Prefs(it).raw.getFloat("kwh_price", 0.20f) } ?: 0.20f
    fun setDefaultPrice(p: Float) { ctx?.let { app.mg4dash.system.Prefs(it).raw.edit().putFloat("kwh_price", p).apply() } }

    fun priceOf(s: Session): Float = placeOf(s)?.price ?: defaultPrice()
    fun costOf(s: Session): Float = s.gridKwh * priceOf(s)

    // ── Stockage ──

    private fun load() {
        try {
            val f = file ?: return
            if (!f.exists()) return
            val o = JSONObject(f.readText())
            val arr = o.optJSONArray("sessions") ?: JSONArray()
            _sessions.value = (0 until arr.length()).map { Session.of(arr.getJSONObject(it)) }
            val pl = o.optJSONArray("places") ?: JSONArray()
            _places.value = (0 until pl.length()).map { pl.getJSONObject(it) }
                .map { Place(it.getString("n"), it.getDouble("lat"), it.getDouble("lon"), it.getDouble("pr").toFloat()) }
        } catch (e: Exception) { Log.w(TAG, "lecture : ${e.message}") }
    }

    private fun save() {
        val f = file ?: return
        val o = JSONObject()
            .put("sessions", JSONArray().apply { _sessions.value.forEach { put(it.json()) } })
            .put("places", JSONArray().apply { _places.value.forEach { put(JSONObject().put("n", it.name).put("lat", it.lat).put("lon", it.lon).put("pr", it.price.toDouble())) } })
        scope.launch(Dispatchers.IO) {
            try { val tmp = File(f.path + ".tmp"); tmp.writeText(o.toString()); tmp.renameTo(f) } catch (e: Exception) { Log.w(TAG, "écriture : ${e.message}") }
        }
    }

    private fun mock() {
        val d = 24 * 3600_000L; val now = System.currentTimeMillis()
        _sessions.value = listOf(
            Session(now - d, now - d + 4 * 3600_000L, 32f, 80f, 24.1f, 7.3f, 48.85, 2.29, false),
            Session(now - 3 * d, now - 3 * d + 35 * 60_000L, 18f, 72f, 27.0f, 92f, 48.9, 2.3, false),
            Session(now - 6 * d, now - 6 * d + 9 * 3600_000L, 41f, 90f, 24.5f, 0f, 48.85, 2.29, true),
        )
        _places.value = listOf(Place("Maison", 48.85, 2.29, 0.2016f))
    }
}
