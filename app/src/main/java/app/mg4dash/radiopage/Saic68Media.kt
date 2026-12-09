package app.mg4dash.radiopage

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.IBinder
import android.os.Parcel
import android.os.SystemClock
import app.mg4dash.system.Log
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Sources audio SAIC de la famille SWI68 (« SAIC 1.0+ ») — PORTAGE SWI68.
 *
 * Sur SWI68, la radio, l'USB, le Bluetooth et la musique en ligne ne publient pas de MediaSession
 * exploitable : on interroge directement leurs services, comme le launcher d'origine.
 *  - com.saicmotor.service.media (MediaService) : source active, USB, Bluetooth, musique en ligne ;
 *  - com.saicmotor.service.radio : station en cours (FM/AM/DAB), logo DAB, pause/reprise, stations ±.
 * Descripteurs et numéros de transaction repris de Mg4-Launcher-SWI68 (MG4 Luxury MY22 R69).
 *
 * Les clés de source réutilisent les noms de paquet attendus par l'interface MG4Dash
 * (puces RADIO / USB-BT), même si ces paquets n'existent pas sous ce nom sur SWI68.
 */
object Saic68Media {
    /** Texte DAB (tableau de caractères C) : coupé au premier \u0000 — le remplissage s'affichait comme des espaces. */
    private fun dabText(c: CharArray): String = String(c).substringBefore('\u0000').replace(Regex("\\p{Cntrl}"), " ").trim()

    private const val TAG = "Media68"

    const val KEY_RADIO = "com.saicmotor.radio"
    const val KEY_USB = "com.saicmotor.media"
    const val KEY_BT = "com.android.bluetooth"
    const val KEY_ONLINE = "com.saicmotor.mediacenter"
    val KEYS = setOf(KEY_RADIO, KEY_USB, KEY_BT, KEY_ONLINE)

    private const val MEDIA_PKG = "com.saicmotor.service.media"
    private const val MEDIA_CLS = "com.saicmotor.service.media.MediaService"
    private const val ST = "com.saicmotor.sdk.media.IPlayStatusBinderInterface"
    private const val ST_GET_PLAYER = 1
    private const val ST_GET_SOURCE = 9
    private const val USB = "com.saicmotor.sdk.media.IMusicPlayerBinderInterface"
    private const val USB_PLAY_OR_PAUSE = 12; private const val USB_PREV = 25; private const val USB_NEXT = 26
    private const val USB_IS_PLAYING = 30; private const val USB_DURATION = 31; private const val USB_CURRENT = 33
    private const val BT = "com.saicmotor.sdk.media.IBtMusicBinderInterface"
    private const val BT_PAUSE = 1; private const val BT_PLAY = 2; private const val BT_PREV = 4; private const val BT_NEXT = 5
    private const val BT_META = 6; private const val BT_STATE = 9
    private const val ONL = "com.saicmotor.sdk.media.IOnlineMusicBinderInterface"
    private const val ONL_PAUSE = 1; private const val ONL_PLAY = 2; private const val ONL_PREV = 3; private const val ONL_NEXT = 4
    private const val ONL_MUSIC = 5; private const val ONL_STATUS = 6

    private const val RADIO_PKG = "com.saicmotor.service.radio"
    private const val RADIO_ACTION = "com.saicmotor.service.radio.radioservice"
    private const val RAD = "com.saicmotor.sdk.radio.IRadioAppService"
    private const val RAD_TUNE = 8; private const val RAD_TUNE_DAB = 9; private const val RAD_NEXT = 13; private const val RAD_PREV = 14
    private const val RAD_IS_SOURCE = 65
    private const val RAD_REQUEST_FOCUS = 64
    private const val RAD_SET_MUTED = 18; private const val RAD_CURRENT = 19; private const val RAD_PLAY = 27; private const val RAD_DAB_LOGO = 52
    const val BAND_AM = 1; const val BAND_FM = 2; const val BAND_DAB = 4

    data class Snapshot(
        val key: String,
        val title: String = "",
        val artist: String = "",
        val album: String = "",
        val playing: Boolean = false,
        val art: Bitmap? = null,
        val durationMs: Long = 0,
    )

    private class Station(val band: Int, val khz: Int, val sid: Long, val eid: Int, val secId: Int, val index: Int)

    private val binders = ConcurrentHashMap<String, IBinder>()
    private val diag = java.util.concurrent.ConcurrentSkipListMap<String, String>()
    private var ctx: Context? = null
    @Volatile private var station: Station? = null
    @Volatile private var radioState = -1          // 1 = à l'antenne, 2 = en pause
    @Volatile private var radioPlayingHold = false
    @Volatile private var radioHoldUntil = 0L
    private val logos = ConcurrentHashMap<String, Bitmap>()

    fun start(context: Context) {
        if (ctx != null) return
        ctx = context.applicationContext
        link("status", Intent("com.saicmotor.service.media.PLAY_STATUS_ACTION").setComponent(ComponentName(MEDIA_PKG, MEDIA_CLS)))
        link("usb", Intent("com.saicmotor.service.media.MUSIC_PLAYER_ACTION").setComponent(ComponentName(MEDIA_PKG, MEDIA_CLS)))
        link("bt", Intent("com.saicmotor.service.media.BT_MUSIC_ACTION").setComponent(ComponentName(MEDIA_PKG, MEDIA_CLS)))
        link("online", Intent("com.saicmotor.service.media.ONLINE_MUSIC_ACTION").setComponent(ComponentName(MEDIA_PKG, MEDIA_CLS)))
        link("radio", Intent(RADIO_ACTION).setPackage(RADIO_PKG))
    }

    val connected: Boolean get() = binders.isNotEmpty()

    private fun link(name: String, intent: Intent) {
        val c = ctx ?: return
        val conn = object : ServiceConnection {
            override fun onServiceConnected(cn: ComponentName?, b: IBinder?) {
                if (b != null) binders[name] = b
                diag["$name.état"] = "connecté"
                Log.i(TAG, "service $name connecté")
            }
            override fun onServiceDisconnected(cn: ComponentName?) {
                binders.remove(name)
                diag["$name.état"] = "déconnecté"
            }
        }
        val ok = try { c.bindService(intent, conn, Context.BIND_AUTO_CREATE) } catch (e: Exception) { false }
        diag["$name.bind"] = if (ok) "ok" else "échec"
        if (!ok) Log.w(TAG, "service $name introuvable (${intent.component ?: intent.`package`})")
    }

    private fun b(name: String): IBinder? = binders[name]?.takeIf { it.isBinderAlive }

    /** Service radio SWI68 (pour la page Radio). */
    fun radioBinder(): IBinder? = b("radio")

    /** Station en cours : bande (1 AM, 2 FM, 4 DAB), fréquence kHz, identifiant de service DAB. */
    fun currentStation(): Triple<Int, Int, Long>? = station?.let { Triple(it.band, it.khz, it.sid) }

    private fun <T> call(binder: IBinder?, desc: String, code: Int, write: (Parcel) -> Unit = {}, read: (Parcel) -> T): T? {
        binder ?: return null
        val data = Parcel.obtain(); val reply = Parcel.obtain()
        return try {
            data.writeInterfaceToken(desc); write(data)
            binder.transact(code, data, reply, 0)
            reply.readException()
            read(reply)
        } finally { reply.recycle(); data.recycle() }
    }

    private fun <T> safe(key: String, block: () -> T?): T? = try {
        block().also { if (it != null && it !is Bitmap) diag[key] = it.toString() }
    } catch (e: Exception) {
        diag["$key.erreur"] = "${e.javaClass.simpleName}: ${e.message}"; null
    }

    /** Source active selon le service média : clé de source, ou null (aucune / CarPlay / Android Auto). */
    fun activeKey(): String? {
        val st = b("status") ?: return if (radioState == 1) KEY_RADIO else null
        val source = safe("source") { call(st, ST, ST_GET_SOURCE) { it.readInt() } } ?: 0
        val player = safe("lecteur") { call(st, ST, ST_GET_PLAYER) { it.readInt() } } ?: 0
        return when (source) {
            3 -> KEY_RADIO
            6 -> KEY_USB
            5 -> KEY_BT
            14 -> KEY_ONLINE
            50, 70 -> null                     // CarPlay / Android Auto : géré par MediaHub (MediaSession)
            else -> if (source > 0) null else when (player) { 2 -> KEY_USB; 3 -> KEY_ONLINE; 4 -> KEY_BT; else -> if (radioState == 1) KEY_RADIO else null }
        }
    }

    // Morceau SAIC (AudioBean) : seuls titre, artiste, album, durée sont utiles.
    private class Audio(val duration: Long, val name: String, val artist: String, val album: String)

    private fun readAudio(p: Parcel): Audio? {
        if (p.readInt() == 0) return null
        p.readLong()                       // id
        val duration = p.readLong()
        val name = p.readString().orEmpty()
        p.readString(); p.readString()     // cover, path
        val artist = p.readString().orEmpty()
        p.readString(); p.readString()     // userId, avatar
        val album = p.readString().orEmpty()
        return Audio(duration, name.trim(), artist.trim(), album.trim())
    }

    /** État de la source donnée (lecture binder synchrone : à appeler hors du fil principal). */
    @Synchronized fun read(key: String): Snapshot? = when (key) {
        KEY_USB -> b("usb")?.let { u ->
            val a = safe("usb.morceau") { call(u, USB, USB_CURRENT) { readAudio(it) } }
            val playing = safe("usb.lecture") { call(u, USB, USB_IS_PLAYING) { it.readInt() != 0 } } ?: false
            val dur = safe("usb.durée") { call(u, USB, USB_DURATION) { it.readLong() } } ?: a?.duration ?: 0
            Snapshot(key, a?.name ?: "", a?.artist ?: "", a?.album ?: "", playing, durationMs = dur)
        }
        KEY_BT -> b("bt")?.let { bt ->
            val a = safe("bt.morceau") { call(bt, BT, BT_META) { readAudio(it) } }
            val playing = safe("bt.lecture") { call(bt, BT, BT_STATE) { it.readInt() != 0 } } ?: false
            Snapshot(key, a?.name ?: "", a?.artist ?: "", a?.album ?: "", playing, durationMs = a?.duration ?: 0)
        }
        KEY_ONLINE -> b("online")?.let { o ->
            val a = safe("enLigne.morceau") { call(o, ONL, ONL_MUSIC) { readAudio(it) } }
            val st = safe("enLigne.état") { call(o, ONL, ONL_STATUS) { it.readInt() } } ?: 0
            Snapshot(key, a?.name ?: "", a?.artist ?: "", "Spotify", st == 1, durationMs = a?.duration ?: 0)
        }
        KEY_RADIO -> b("radio")?.let { readRadio(it) }
        else -> null
    }

    private fun readRadio(r: IBinder): Snapshot {
        var title = ""; var sub = ""; var album = ""; var key = ""; var band = BAND_FM
        safe("radio.station") {
            call(r, RAD, RAD_CURRENT) { q ->
                if (q.readInt() == 0) return@call null
                q.readInt()                            // enable
                val name = q.readString().orEmpty().trim()
                q.readInt()                            // isRds
                q.readString()                         // cover
                val khz = q.readInt()
                val type = q.readInt()
                val state = q.readInt()                // 1 = à l'antenne, 2 = en pause
                q.readInt()                            // isCollection
                val subName = q.readString().orEmpty().trim()
                val rssi = q.readInt()                 // rssi (force du signal)
                noteRssi(type, rssi, q.dataPosition())
                val eid = q.readInt()
                val sid = q.readLong()
                q.readInt()                            // pty
                val secId = q.readInt()
                val fIndex = q.readInt()
                val service = q.createCharArray()?.let { dabText(it) }.orEmpty()
                val ensemble = q.createCharArray()?.let { dabText(it) }.orEmpty()
                q.createCharArray()                    // dlPlus
                val dls = q.createCharArray()?.let { dabText(it) }.orEmpty()
                station = Station(type, khz, sid, eid, secId, fIndex)
                radioState = state
                band = type
                when (type) {
                    BAND_DAB -> { title = service.ifEmpty { name }; album = "DAB+ · $ensemble".trimEnd(' ', '·') }
                    BAND_AM -> { title = name.ifEmpty { "$khz kHz" }; album = "AM · $khz kHz" }
                    else -> {
                        val mhz = String.format(Locale.getDefault(), "%.1f", khz / 1000f)
                        title = name.ifEmpty { "$mhz MHz" }; album = "FM · $mhz MHz"
                    }
                }
                sub = dls.ifEmpty { subName }
                key = "$type:$sid:$khz"
                "bande $type, $khz kHz, $title, état $state"
            }
        }
        var art = logos[key]
        if (band == BAND_DAB && art == null && key.isNotEmpty()) {
            art = safe("radio.logo") { call(r, RAD, RAD_DAB_LOGO) { p -> if (p.readInt() != 0) Bitmap.CREATOR.createFromParcel(p) else null } }
            if (art != null) logos[key] = art
        }
        // Logo diffusé gardé pour les tuiles ; sinon logo connu ou cherché en ligne (StationLogos)
        val st = station
        val c = ctx
        if (c != null && st != null) {
            if (art != null) StationLogos.putBroadcast(c, st.band, title, st.sid, st.khz, art)
            // Logo HD trouvé en ligne prioritaire sur le logo diffusé (souvent 128 px ou moins : flou en grand)
            art = StationLogos.get(c, st.band, title, st.sid, st.khz) ?: art
        }
        val playing = if (SystemClock.uptimeMillis() < radioHoldUntil) radioPlayingHold else radioState == 1
        return Snapshot(KEY_RADIO, title.ifEmpty { "Radio" }, sub, album, playing, art)
    }

    // ── Commandes (lecture / pause, piste ou station suivante) ──────────────

    fun playPause(key: String, playing: Boolean) {
        try {
            when (key) {
                KEY_USB -> call(b("usb"), USB, USB_PLAY_OR_PAUSE) { }
                KEY_BT -> call(b("bt"), BT, if (playing) BT_PAUSE else BT_PLAY) { it.readInt() }
                KEY_ONLINE -> call(b("online"), ONL, if (playing) ONL_PAUSE else ONL_PLAY) { it.readInt() }
                KEY_RADIO -> if (playing) radioPause() else radioResume()
            }
            Log.i(TAG, "lecture/pause $key (était ${if (playing) "en lecture" else "en pause"})")
        } catch (e: Exception) {
            Log.w(TAG, "lecture/pause $key : ${e.message}")
        }
    }

    fun skip(key: String, forward: Boolean) {
        try {
            when (key) {
                KEY_USB -> call(b("usb"), USB, if (forward) USB_NEXT else USB_PREV) { }
                KEY_BT -> call(b("bt"), BT, if (forward) BT_NEXT else BT_PREV) { it.readInt() }
                KEY_ONLINE -> call(b("online"), ONL, if (forward) ONL_NEXT else ONL_PREV) { it.readInt() }
                KEY_RADIO -> {
                    val band = station?.band?.takeIf { it > 0 } ?: BAND_FM
                    call(b("radio"), RAD, if (forward) RAD_NEXT else RAD_PREV, { it.writeInt(band) }) { it.readInt() }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "suivant/précédent $key : ${e.message}")
        }
    }

    @Volatile var lastTake: String = "—"; private set

    /** La radio prend la source audio de la voiture (srcPlayRadio), puis vérifie avec isRadioSource. */
    /**
     * La radio prend la source audio de la voiture : srcPlayRadio, puis requestAudioFocus du service
     * radio si la voiture refuse ; vérifié par isRadioSource. Relevé le 2026-10-18 : après DiAuto,
     * srcPlayRadio seul laisse la source à 70 (Android Auto), radio muette. Rend true si la radio est la source.
     */
    fun takeRadioSource(): Boolean {
        // Relevé le 2026-10-18 : srcPlayRadio suffit (la radio se fait entendre) même si isRadioSource
        // répond 0 ; les essais suivants (nouvel envoi, focus audio) la remettaient en pause au bout de 2 s.
        val r = b("radio") ?: run { lastTake = "service radio absent"; return false }
        return try {
            call(r, RAD, RAD_PLAY) { it.readInt() }
            Thread.sleep(800)
            val src = call(r, RAD, RAD_IS_SOURCE) { it.readInt() }
            lastTake = "srcPlayRadio envoyé (isRadioSource = ${src ?: "?"}, indicatif)"
            Log.i(TAG, lastTake)
            true
        } catch (e: Exception) { lastTake = "erreur : ${e.message}"; Log.w(TAG, lastTake); false }
    }

    /** Après la bascule : si la radio ne joue pas, reprise de la station en cours. */
    fun ensureRadioPlaying() {
        try {
            safe("radio.relecture") { b("radio")?.let { readRadio(it) } }
            if (radioState != 1) { radioResume(); lastTake += " · reprise de la station" }
            radioPlayingHold = true; radioHoldUntil = SystemClock.uptimeMillis() + 3000
        } catch (_: Exception) {}
    }

    fun noteTake(extra: String) { lastTake += extra }
    /** La radio est à l'antenne (état du service radio). */
    // ── Portage SWI68 (2026-10-25) : force du signal relevée pour le passage DAB → FM ──
    // Première étape : on ne fait que relever les valeurs (inconnues sur ce firmware) pour régler
    // ensuite le seuil de bascule. Historique des changements, visible dans le diagnostic.
    private val rssiLog = java.util.ArrayDeque<String>()
    private var lastRssi = Int.MIN_VALUE; private var lastRssiBand = -1
    private var rssiMin = Int.MAX_VALUE; private var rssiMax = Int.MIN_VALUE
    @Volatile var radioRssi: Int? = null; private set
    private fun noteRssi(band: Int, rssi: Int, @Suppress("UNUSED_PARAMETER") pos: Int) {
        radioRssi = rssi
        if (rssi == lastRssi && band == lastRssiBand) return
        lastRssi = rssi; lastRssiBand = band
        rssiMin = minOf(rssiMin, rssi); rssiMax = maxOf(rssiMax, rssi)
        val t = java.text.SimpleDateFormat("HH:mm:ss", Locale.FRANCE).format(java.util.Date())
        synchronized(rssiLog) {
            rssiLog.addLast("$t ${if (band == BAND_DAB) "DAB" else if (band == BAND_AM) "AM" else "FM"} $rssi")
            while (rssiLog.size > 120) rssiLog.removeFirst()
            diag["radio.rssi"] = "dernier $rssi (bande $band), mini $rssiMin, maxi $rssiMax · " + rssiLog.joinToString(" | ")
        }
    }

    fun radioOnAir(): Boolean = radioState == 1
    fun putDiag(key: String, value: String) { diag[key] = value }

    /** Type de source voiture de la bande en cours (1 AM, 2 FM, 3 DAB — comme getLastSource). */
    fun radioCarType(): Int = when (station?.band) { BAND_AM -> 1; BAND_DAB -> 3; else -> 2 }

    /** Pause radio : setMuted(false, bande), la commande du launcher d'origine. */
    /** Pause demandée par l'utilisateur (à ne pas « réparer »). */
    @Volatile var userPausedAt = 0L; private set

    /** La radio vient-elle de se mettre en pause toute seule ? (relecture du service) */
    fun radioStoppedBySomeoneElse(): Boolean {
        if (SystemClock.uptimeMillis() - userPausedAt < 20_000) return false
        safe("radio.relecture") { b("radio")?.let { readRadio(it) } }
        return radioState == 2
    }

    private fun radioPause() {
        userPausedAt = SystemClock.uptimeMillis()
        val band = station?.band ?: BAND_FM
        call(b("radio"), RAD, RAD_SET_MUTED, { it.writeInt(0); it.writeInt(band) }) { }
        radioPlayingHold = false; radioHoldUntil = SystemClock.uptimeMillis() + 3000
    }

    /** Reprise radio : on resyntonise la station en cours (FM/AM par fréquence, DAB par service). */
    private fun radioResume() {
        val r = b("radio")
        val st = station
        when {
            st != null && st.band == BAND_DAB && st.sid != 0L ->
                call(r, RAD, RAD_TUNE_DAB, { it.writeInt(st.index); it.writeLong(st.sid); it.writeInt(st.eid); it.writeInt(st.secId) }) { }
            st != null && st.khz > 0 -> call(r, RAD, RAD_TUNE, { it.writeInt(st.band); it.writeInt(st.khz) }) { }
            else -> call(r, RAD, RAD_PLAY) { it.readInt() }
        }
        radioPlayingHold = true; radioHoldUntil = SystemClock.uptimeMillis() + 3000
    }

    fun diagnostics(): String = diag.entries.joinToString("\n") { "media.${it.key} = ${it.value}" } + "\nmedia.radio.source = $lastTake"
}
