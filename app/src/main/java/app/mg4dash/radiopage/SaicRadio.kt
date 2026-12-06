package app.mg4dash.radiopage

import android.content.Context
import android.os.Parcel
import android.os.Parcelable
import app.mg4dash.BuildConfig
import app.mg4dash.system.Log
import java.util.Locale

/**
 * Radio FM / DAB de la page Radio — PORTAGE SWI68.
 *
 * Service com.saicmotor.service.radio (IRadioAppService), numéros de transaction relevés dans le
 * launcher SAIC du firmware SWI68 : getCollectionList 7 (favoris), getRadioList 22 (stations),
 * tune 8 (bande, kHz), tuneDab 9 (index, service, ensemble, service secondaire), seek 10,
 * addCollection 3, radioDabQueryDabStationList 49.
 * Les listes sont des RadioBean (classe du SDK SAIC) : on les lit avec la classe du launcher,
 * chargée comme les gestionnaires de la clim ([SaicSdk]), plutôt qu'en décodant les octets.
 */
object SaicRadio {
    /** Fork ASSE03 : classes du SDK SAIC chargées depuis le launcher d'origine (comme SaicSdk du portage SWI68). */
    @Volatile private var sdkLoader: ClassLoader? = null
    private fun loadSdkClass(context: android.content.Context, name: String): Class<*> {
        try { return Class.forName(name) } catch (_: ClassNotFoundException) { }
        val l = sdkLoader ?: listOf("com.saicmotor.hmi.launcher", "com.saicmotor.launcher").firstNotNullOfOrNull { pkg ->
            try { context.createPackageContext(pkg, android.content.Context.CONTEXT_INCLUDE_CODE or android.content.Context.CONTEXT_IGNORE_SECURITY).classLoader }
            catch (_: Exception) { null }
        }?.also { sdkLoader = it } ?: throw ClassNotFoundException("$name (launcher SAIC introuvable)")
        return l.loadClass(name)
    }

    private const val TAG = "Radio"
    private const val RAD = "com.saicmotor.sdk.radio.IRadioAppService"
    private const val TX_ADD_FAV = 3
    private const val TX_DEL_FAV = 4
    private const val TX_DEL_DAB_FAV = 5
    private const val TX_RANGE = 67
    private const val TX_FAVS = 7
    private const val TX_TUNE = 8
    private const val TX_TUNE_DAB = 9
    private const val TX_SEEK = 10
    private const val TX_CURRENT = 19
    private const val TX_LIST = 22
    private const val TX_DAB_QUERY = 49
    const val FM = Saic68Media.BAND_FM
    const val DAB = Saic68Media.BAND_DAB

    data class Station(
        val band: Int, val khz: Int, val name: String, val ensemble: String,
        val sid: Long, val eid: Int, val secId: Int, val index: Int, val favourite: Boolean,
    ) {
        val mhz: String get() = String.format(Locale.getDefault(), "%.1f", khz / 1000f)
        /** Nom affiché : nom DAB / RDS, sinon la fréquence. */
        val label: String get() = name.ifBlank { if (band == DAB) "DAB" else "$mhz MHz" }
        val detail: String get() = if (band == DAB) ensemble.ifBlank { "DAB+" } else "$mhz MHz"
        fun same(o: Station?) = o != null && o.band == band && (if (band == DAB) o.sid == sid else o.khz == khz)
    }

    @Volatile private var creator: Parcelable.Creator<*>? = null
    @Volatile var lastError: String = "—"; private set

    private fun creator(context: Context): Parcelable.Creator<*>? = creator ?: try {
        loadSdkClass(context, "com.saicmotor.sdk.radio.bean.RadioBean").getField("CREATOR").get(null) as Parcelable.Creator<*>
    } catch (e: Throwable) { lastError = "RadioBean : ${e.message}"; null }?.also { creator = it }

    private fun <T> call(code: Int, write: (Parcel) -> Unit = {}, read: (Parcel) -> T): T? {
        val b = Saic68Media.radioBinder() ?: run { lastError = "service radio non connecté"; return null }
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(RAD); write(data)
            b.transact(code, data, reply, 0)
            reply.readException()
            read(reply)
        } catch (e: Exception) {
            lastError = "transaction $code : ${e.javaClass.simpleName} ${e.message}"; Log.w(TAG, lastError); null
        } finally { reply.recycle(); data.recycle() }
    }

    private fun field(o: Any, name: String): Any? = try {
        var c: Class<*>? = o.javaClass
        var f: java.lang.reflect.Field? = null
        while (c != null && f == null) { f = try { c.getDeclaredField(name) } catch (_: NoSuchFieldException) { null }; c = c.superclass }
        f?.apply { isAccessible = true }?.get(o)
    } catch (_: Throwable) { null }

    private fun str(o: Any, name: String): String = when (val v = field(o, name)) {
        is String -> v.trim()
        is CharArray -> String(v).trim { it <= ' ' }
        else -> ""
    }

    private fun toStation(o: Any): Station? {
        val band = (field(o, "mRadioType") as? Int) ?: return null
        val service = str(o, "mServiceName")
        val name = if (band == DAB) service.ifBlank { str(o, "mRadioName") } else str(o, "mRadioName")
        return Station(
            band = band, khz = (field(o, "mFrequencyKhz") as? Int) ?: 0, name = name, ensemble = str(o, "mEnsembleName"),
            sid = (field(o, "mServiceId") as? Long) ?: 0L, eid = (field(o, "mEnsembleId") as? Int) ?: 0,
            secId = (field(o, "mSecondaryServiceId") as? Int) ?: 0, index = (field(o, "mFrequencyIndex") as? Int) ?: 0,
            favourite = (field(o, "mIsCollection") as? Boolean) ?: false,
        )
    }

    private fun list(context: Context, code: Int, band: Int): List<Station> {
        if (BuildConfig.MOCK) return mock(band, code == TX_FAVS)
        val cr = creator(context) ?: return emptyList()
        return call(code, { it.writeInt(band) }) { p ->
            @Suppress("UNCHECKED_CAST")
            (p.createTypedArrayList(cr as Parcelable.Creator<Any>) ?: arrayListOf<Any>()).mapNotNull { toStation(it) }
        }.orEmpty().filter { it.band == band && (it.khz > 0 || it.sid != 0L) }
    }

    /** Favoris de la voiture pour cette bande (bloquant : hors du fil principal). */
    fun favourites(context: Context, band: Int) = list(context, TX_FAVS, band)

    /** Stations trouvées par la voiture pour cette bande (bloquant). */
    fun stations(context: Context, band: Int) = list(context, TX_LIST, band).distinctBy { if (it.band == DAB) it.sid else it.khz.toLong() }

    /** Règle une station (FM par fréquence, DAB par service), comme l'appli radio d'origine. */
    fun tune(st: Station): Boolean {
        Log.i(TAG, "réglage ${st.label} (${st.detail})")
        if (BuildConfig.MOCK) return true
        return if (st.band == DAB) call(TX_TUNE_DAB, { it.writeInt(st.index); it.writeLong(st.sid); it.writeInt(st.eid); it.writeInt(st.secId) }) { true } == true
        else call(TX_TUNE, { it.writeInt(st.band); it.writeInt(st.khz) }) { true } == true
    }

    /** Recherche FM de la station suivante / précédente. */
    fun seek(band: Int, up: Boolean) {
        if (BuildConfig.MOCK) return
        call(TX_SEEK, { it.writeInt(band); it.writeInt(if (up) 1 else 0); it.writeInt(1) }) { }
    }

    /** Ajoute la station en cours aux favoris de la voiture. */
    fun addCurrentToFavourites(context: Context): Boolean {
        if (BuildConfig.MOCK) return true
        val cr = creator(context) ?: return false
        val bean = call(TX_CURRENT) { p -> if (p.readInt() != 0) cr.createFromParcel(p) else null } ?: return false
        return call(TX_ADD_FAV, { d -> d.writeInt(1); (bean as Parcelable).writeToParcel(d, 0) }) { true } == true
    }

    /**
     * Retire une station des favoris de la voiture : cancelCollection(bande, kHz) en FM,
     * cancelDabCollection(service, ensemble) en DAB. Vérifié ensuite par l'appelant (liste relue).
     */
    fun removeFavourite(st: Station): Boolean {
        Log.i(TAG, "retrait du favori ${st.label}")
        if (BuildConfig.MOCK) return true
        return if (st.band == DAB) call(TX_DEL_DAB_FAV, { it.writeInt(st.sid.toInt()); it.writeInt(st.eid) }) { true } == true
        else call(TX_DEL_FAV, { it.writeInt(st.band); it.writeInt(st.khz) }) { true } == true
    }

    /** Plage FM de la voiture (kHz), sinon 87,5–108 MHz. */
    fun fmRange(): Pair<Int, Int> {
        if (BuildConfig.MOCK) return 87_500 to 108_000
        val r = call(TX_RANGE, { it.writeInt(FM) }) { it.createIntArray() }
        val a = r?.filter { it > 0 }?.sorted()
        return if (a != null && a.size >= 2 && a.first() in 60_000..90_000 && a.last() in 100_000..110_000) a.first() to a.last() else 87_500 to 108_000
    }

    /**
     * Diaporama DAB+ (pochette du morceau, photo de l'émission) de la station en cours : liste
     * mDabSlideShow du RadioBean ; chaque image est cherchée par réflexion (Bitmap, octets ou chemin).
     */
    fun slideshow(context: Context): android.graphics.Bitmap? {
        if (BuildConfig.MOCK) return null
        val cr = creator(context) ?: return null
        val bean = call(TX_CURRENT) { p -> if (p.readInt() != 0) cr.createFromParcel(p) else null } ?: return null
        val list = field(bean, "mDabSlideShow") as? List<*> ?: return null
        for (item in list.asReversed()) {
            item ?: continue
            var c: Class<*>? = item.javaClass
            while (c != null && c != Any::class.java) {
                for (f in c.declaredFields) {
                    f.isAccessible = true
                    val v = try { f.get(item) } catch (_: Throwable) { null }
                    val bmp = when (v) {
                        is android.graphics.Bitmap -> v
                        is ByteArray -> if (v.size > 100) android.graphics.BitmapFactory.decodeByteArray(v, 0, v.size) else null
                        is String -> if (v.startsWith("/") && java.io.File(v).canRead()) android.graphics.BitmapFactory.decodeFile(v) else null
                        else -> null
                    }
                    if (bmp != null && bmp.width >= 64) return bmp
                }
                c = c.superclass
            }
        }
        return null
    }

    /** Relance la recherche des stations DAB (la liste se remplit ensuite). */
    fun refreshDab() { if (!BuildConfig.MOCK) call(TX_DAB_QUERY) { } }

    private fun mock(band: Int, favs: Boolean): List<Station> = if (band == DAB)
        listOf("FIP", "France Inter", "franceinfo", "Nostalgie", "RTL2").take(if (favs) 3 else 5)
            .mapIndexed { i, n -> Station(DAB, 0, n, "Lyon 6C", 1000L + i, 1, 0, i, favs) }
    else listOf(87800 to "France Inter", 95700 to "FIP", 105500 to "franceinfo", 98400 to "Nostalgie").take(if (favs) 3 else 4)
        .map { (k, n) -> Station(FM, k, n, "", 0, 0, 0, 0, favs) }
}
