package app.mg4dash.radiopage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import app.mg4dash.system.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Logos des stations radio — PORTAGE SWI68.
 *
 * Ordre de priorité :
 *  1. le logo diffusé par la station en DAB+ (lu par [Saic68Media] sur la station en cours), gardé sur disque ;
 *  2. sinon, recherche en ligne dans l'annuaire libre radio-browser.info (nom de la station, France d'abord),
 *     une seule fois par station : le résultat (ou l'absence de résultat) est gardé sur disque.
 * Sans Internet, seuls les logos déjà connus s'affichent ; un nouvel essai a lieu une heure plus tard.
 */
object StationLogos {
    private const val TAG = "Logos"
    private val MIRRORS = listOf("de1", "nl1", "at1", "fi1")
    /** Préfixe des logos en ligne ; changé quand les règles de recherche changent (nouvelle recherche). */
    private const val HD = "hd3_"
    private const val RETRY_MS = 60 * 60 * 1000L

    private val memory = ConcurrentHashMap<String, Bitmap>()
    private val pending = ConcurrentHashMap.newKeySet<String>()
    private val failedAt = ConcurrentHashMap<String, Long>()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "mg4dash-logos").apply { isDaemon = true } }
    @Volatile private var dir: File? = null

    /** Change à chaque nouveau logo : les écrans qui affichent des logos se redessinent. */
    private val _version = MutableStateFlow(0)
    val version: StateFlow<Int> = _version

    fun init(context: Context) {
        if (dir == null) dir = File(context.applicationContext.filesDir, "station_logos").apply { mkdirs() }
    }

    /** Clé stable : service DAB, sinon nom normalisé, sinon fréquence FM. */
    fun key(band: Int, name: String, sid: Long, khz: Int): String? = when {
        band == SaicRadio.DAB && sid != 0L -> "dab_$sid"
        normalize(name).isNotEmpty() -> "name_" + normalize(name).replace(Regex("[^a-z0-9]+"), "_")
        khz > 0 -> "fm_$khz"
        else -> null
    }

    /**
     * Meilleur logo connu (mémoire ou disque), ou null ; lance la recherche en ligne si besoin.
     * Ordre : logo HD trouvé en ligne (« hd_… »), logo diffusé en DAB+ (souvent petit), ancien logo en ligne.
     */
    fun get(context: Context, band: Int, name: String, sid: Long, khz: Int): Bitmap? {
        init(context)
        val k = key(band, name, sid, khz) ?: return null
        memory[k]?.let { return it }
        val d = dir ?: return null
        val nameKey = key(SaicRadio.FM, name, 0, 0)
        val files = listOfNotNull(nameKey?.let { "$HD$it" }, k, nameKey).distinct()
        var found: Bitmap? = null
        for (kk in files) {
            val f = File(d, "$kk.png")
            if (f.length() > 0) { found = BitmapFactory.decodeFile(f.path)?.let { readable(it) }; if (found != null) break }
        }
        // Pas encore de logo HD : recherche en ligne (une fois par station)
        if (nameKey != null && !File(d, "$HD$nameKey.png").exists() && !noneStill(File(d, "$HD$nameKey.none"))) lookup(nameKey, name)
        if (found != null) memory[k] = found
        return found
    }

    /** Logo diffusé par la station (DAB+) : gardé ; le logo HD en ligne passe devant s'il existe. */
    fun putBroadcast(context: Context, band: Int, name: String, sid: Long, khz: Int, bmp: Bitmap) {
        init(context)
        val k = key(band, name, sid, khz) ?: return
        val d = dir ?: return
        val f = File(d, "$k.png")
        if (f.exists() && f.length() > 0) return
        worker.execute { save(k, bmp); memory.remove(k); _version.value++ }
    }

    /**
     * « Pas de logo en ligne » : définitif s'il a été retiré à la main ; sinon nouvel essai au bout de
     * [NONE_DAYS] jours (portage SWI68, 2026-10-21 : RMC restait sans logo après une recherche ratée).
     */
    private fun noneStill(f: File): Boolean = f.exists() &&
        (System.currentTimeMillis() - f.lastModified() < NONE_DAYS * 86_400_000L || f.readText().startsWith("retiré"))
    private const val NONE_DAYS = 7L

    private fun lookup(nameKey: String, name: String, force: Boolean = false, done: ((Boolean) -> Unit)? = null) {
        val last = failedAt[nameKey]
        if (!force && last != null && System.currentTimeMillis() - last < RETRY_MS) return
        if (!pending.add(nameKey)) { done?.invoke(false); return }
        worker.execute {
            var ok = false
            try {
                val bmp = searchOnline(name)
                if (bmp != null) { save("$HD$nameKey", bmp); memory.clear(); _version.value++; ok = true }
            } finally { pending.remove(nameKey); done?.invoke(ok) }
        }
    }

    /**
     * Retélécharge le logo en ligne de la station (appui long sur le logo, page Radio) : l'ancien logo
     * en ligne et l'éventuel « pas de logo » sont oubliés, puis nouvelle recherche immédiate.
     * [done] est appelé (hors fil principal) avec true si un logo a été trouvé.
     */
    fun redownload(context: Context, name: String, done: (Boolean) -> Unit) {
        init(context)
        val d = dir ?: return done(false)
        val nameKey = key(SaicRadio.FM, name, 0, 0) ?: return done(false)
        File(d, "$HD$nameKey.png").delete()
        File(d, "$HD$nameKey.none").delete()
        failedAt.remove(nameKey)
        memory.clear(); _version.value++
        lookup(nameKey, name, force = true, done = done)
    }

    /**
     * Logo en ligne, radios FRANÇAISES d'abord, en HD d'abord :
     *  1. nom identique, source française (Wikipédia en français, radio-browser.info France), le plus grand ;
     *     300 px ou plus → retenu ;
     *  2. sinon nom identique sur TuneIn (pays inconnu), seulement en HD (300 px et plus) ;
     *  3. sinon le meilleur logo français trouvé en 1, même petit (SD) ;
     *  4. sinon nom identique sur TuneIn, même petit ;
     *  5. sinon nom approchant, sources françaises seulement (jamais « Radio Haná Skyrock » pour « Skyrock »).
     */
    private fun searchOnline(name: String): Bitmap? {
        val q = normalize(name)
        if (q.length < 2) return null
        val nameKey = key(SaicRadio.FM, name, 0, 0) ?: return null
        var reached = false
        data class Cand(val url: String, val exact: Boolean, val french: Boolean)
        val cands = mutableListOf<Cand>()
        // Wikipédia (fr) : titre exact (avec redirections), puis recherche ; image principale = logo de l'infobox
        fun wiki(params: String) {
            try {
                val url = "https://fr.wikipedia.org/w/api.php?action=query&format=json&redirects=1&prop=pageimages&piprop=thumbnail&pithumbsize=600&$params"
                val pages = org.json.JSONObject(fetch(url).toString(Charsets.UTF_8)).optJSONObject("query")?.optJSONObject("pages")
                reached = true
                pages?.keys()?.forEach { k ->
                    val pg = pages.getJSONObject(k)
                    val title = pg.optString("title").replace(Regex("\\s*\\(.*\\)$"), "")
                    val img = pg.optJSONObject("thumbnail")?.optString("source").orEmpty()
                    val sc = score(q, title)
                    if (img.startsWith("http") && sc > 0) cands += Cand(img, sc == 2, true)
                }
            } catch (_: Exception) {}
        }
        val titled = name.trim().lowercase().split(' ').joinToString(" ") { it.replaceFirstChar { c -> c.uppercase() } }
        wiki("titles=" + URLEncoder.encode(listOf(name.trim(), titled, "$titled (radio)").distinct().joinToString("|"), "UTF-8"))
        wiki("generator=search&gsrlimit=5&gsrsearch=" + URLEncoder.encode("$q radio", "UTF-8"))
        // radio-browser.info : stations françaises
        MIRRORS.firstNotNullOfOrNull { m ->
            try {
                val url = "https://$m.api.radio-browser.info/json/stations/search?name=" + URLEncoder.encode(q, "UTF-8") +
                    "&countrycode=FR&hidebroken=true&order=votes&reverse=true&limit=15"
                JSONArray(fetch(url).toString(Charsets.UTF_8)).also { reached = true }
            } catch (e: Exception) { null }
        }?.let { st ->
            (0 until st.length()).map { st.getJSONObject(it) }.filter { it.optString("favicon").startsWith("http") }
                .forEach { val sc = score(q, it.optString("name")); if (sc > 0) cands += Cand(it.optString("favicon"), sc == 2, true) }
        }
        // TuneIn : pays inconnu → nom identique seulement ; « logoq » (145 px) remplacé par « logog » (grand format)
        try {
            val o = org.json.JSONObject(fetch("https://opml.radiotime.com/Search.ashx?render=json&types=station&query=" + URLEncoder.encode(q, "UTF-8")).toString(Charsets.UTF_8))
            reached = true
            val body = o.optJSONArray("body") ?: JSONArray()
            (0 until body.length()).map { body.getJSONObject(it) }
                .filter { it.optString("image").startsWith("http") && it.optString("type") == "audio" && score(q, it.optString("text")) == 2 }
                .take(3).forEach { o ->
                    // Grand format d'abord ; s'il n'existe pas pour cette station (RMC, 2026-10-21), l'image d'origine
                    val img = o.optString("image")
                    listOf(img.replace("logoq.", "logog."), img.replace("logoq.", "logod."), img).distinct()
                        .forEach { cands += Cand(it, true, false) }
                }
        } catch (_: Exception) {}

        val cache = HashMap<String, Bitmap?>()
        var loadFailed = false
        fun load(c: Cand): Bitmap? = cache.getOrPut(c.url) { try { decode(fetch(c.url, 3_000_000)) } catch (_: Exception) { loadFailed = true; null } }
        fun side(b: Bitmap) = minOf(b.width, b.height)
        fun largest(list: List<Cand>): Bitmap? {
            var best: Bitmap? = null
            for (c in list.distinctBy { it.url }.take(5)) {
                val b = load(c) ?: continue
                if (best == null || side(b) > side(best)) best = b
                if (side(b) >= 300) break
            }
            return best
        }
        val frExact = largest(cands.filter { it.exact && it.french })
        val tuneIn = cands.filter { it.exact && !it.french }
        val chosen = frExact?.takeIf { side(it) >= 300 }
            ?: largest(tuneIn)?.takeIf { side(it) >= 300 }
            ?: frExact
            ?: largest(tuneIn)
            ?: largest(cands.filter { !it.exact && it.french })
        if (chosen != null) { Log.i(TAG, "logo « $name » : ${chosen.width}×${chosen.height}"); return chosen }
        // Des logos existent mais leur téléchargement a échoué (4G faible) : nouvel essai, pas de « sans logo »
        if (reached && !loadFailed) {
            dir?.let { File(it, "$HD$nameKey.none").writeText(q) }
            Log.i(TAG, "pas de logo en ligne pour « $name »")
        } else failedAt[nameKey] = System.currentTimeMillis()
        return null
    }

    /**
     * Logo en ligne faux pour cette station : retiré et plus jamais cherché ; le logo diffusé en DAB+
     * (s'il existe) reprend sa place.
     */
    fun forget(context: Context, band: Int, name: String, sid: Long, khz: Int) {
        init(context)
        val d = dir ?: return
        val nameKey = key(SaicRadio.FM, name, 0, 0) ?: return
        File(d, "$HD$nameKey.png").delete()
        File(d, "$nameKey.png").delete()
        File(d, "$HD$nameKey.none").writeText("retiré à la main")
        memory.clear(); _version.value++
    }

    /** 2 = même nom, 1 = l'un contient l'autre, 0 = autre station. */
    private fun score(q: String, candidate: String): Int {
        val c = normalize(candidate)
        return when { c == q -> 2; c.contains(q) || q.contains(c) && c.length >= 3 -> 1; else -> 0 }
    }

    private fun fetch(url: String, max: Int = 1_000_000): ByteArray {
        var u = URL(url)
        repeat(4) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 6000; c.readTimeout = 10000
            c.instanceFollowRedirects = false
            c.setRequestProperty("User-Agent", "MG4Dash-SWI68")
            try {
                val code = c.responseCode
                if (code in 300..399) { u = URL(u, c.getHeaderField("Location") ?: throw Exception("redirection vide")); return@repeat }
                if (code != 200) throw Exception("HTTP $code")
                val out = java.io.ByteArrayOutputStream()
                c.inputStream.use { ins ->
                    val buf = ByteArray(16384)
                    while (true) {
                        val n = ins.read(buf); if (n < 0) break
                        out.write(buf, 0, n); if (out.size() > max) throw Exception("trop gros")
                    }
                }
                return out.toByteArray()
            } finally { c.disconnect() }
        }
        throw Exception("trop de redirections")
    }

    /** Image décodée et ramenée à 600 px au plus ; les icônes minuscules sont refusées. */
    private fun decode(bytes: ByteArray): Bitmap? {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        if (o.outWidth < 48 || o.outHeight < 48) return null
        var sample = 1
        while (o.outWidth / (sample * 2) >= 600 && o.outHeight / (sample * 2) >= 600) sample *= 2
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
    }

    /**
     * Portage SWI68 (2026-10-25) : logo clair sur fond transparent (franceinfo : texte blanc, fait pour
     * un fond sombre) — invisible sur les cases claires. Posé alors sur un fond sombre.
     */
    private fun readable(b: Bitmap): Bitmap {
        if (!b.hasAlpha() || b.width < 8 || b.height < 8) return b
        var clear = 0; var opaque = 0; var lum = 0L
        val step = maxOf(1, minOf(b.width, b.height) / 40)
        var y = 0
        while (y < b.height) {
            var x = 0
            while (x < b.width) {
                val c = b.getPixel(x, y)
                if (android.graphics.Color.alpha(c) < 100) clear++
                else { opaque++; lum += (299 * android.graphics.Color.red(c) + 587 * android.graphics.Color.green(c) + 114 * android.graphics.Color.blue(c)) / 1000 }
                x += step
            }
            y += step
        }
        if (opaque == 0 || clear * 100 / (clear + opaque) < 15 || lum / opaque < 185) return b
        val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
        android.graphics.Canvas(out).apply { drawColor(0xFF1F2A44.toInt()); drawBitmap(b, 0f, 0f, null) }
        return out
    }

    private fun save(k: String, bmp: Bitmap) {
        val d = dir ?: return
        try { File(d, "$k.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) } }
        catch (e: Exception) { Log.w(TAG, "enregistrement $k : ${e.message}") }
    }

    /** « QUI FM dab+ » → « qui fm », « ICI AUVERGNE » → « ici auvergne ». */
    fun normalize(name: String): String = if (Regex("^[0-9., ]+(mhz|khz)?$", RegexOption.IGNORE_CASE).matches(name.trim())) "" else name.lowercase()
        .replace(Regex("\\bdab\\s*\\+?|\\bdab\\b"), " ")
        .replace(Regex("[^\\p{L}\\p{N}' ]+"), " ")
        .replace(Regex("\\s+"), " ").trim()

    fun diagnostics(): String {
        val d = dir
        val files = d?.listFiles().orEmpty()
        val hd = files.count { it.name.startsWith(HD) && it.name.endsWith(".png") }
        val other = files.count { !it.name.startsWith(HD) && it.name.endsWith(".png") }
        val none = files.count { it.name.endsWith(".none") }
        return "$hd logo(s) HD, $other autre(s), $none station(s) sans logo en ligne, ${pending.size} recherche(s) en cours"
    }
}
