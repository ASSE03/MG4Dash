package app.mg4dash.map

import android.content.Context
import android.os.Handler
import android.os.Looper
import app.mg4dash.system.Prefs
import org.osmdroid.tileprovider.tilesource.ITileSource
import org.osmdroid.tileprovider.tilesource.OnlineTileSourceBase
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.util.MapTileIndex
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fork ASSE03 (repris du portage SWI68) : source des tuiles de la carte, OpenStreetMap ou Mapbox (jeton du compte Mapbox de
 * l'utilisateur, tuiles raster des styles Mapbox). Sans jeton, la carte reste sur OpenStreetMap.
 */
object MapTiles {
    /** Styles proposés ; "auto" = navigation jour / nuit selon le thème de la carte. */
    val STYLES = listOf("auto", "navigation-day-v1", "navigation-night-v1", "streets-v12", "light-v11", "dark-v11",
        "outdoors-v12", "satellite-streets-v12")

    private val OSM: ITileSource = XYTileSource("OSM", 0, 19, 256, ".png",
        arrayOf("https://tile.openstreetmap.org/"), "© OpenStreetMap contributors")

    fun mapbox(context: Context): Boolean = Prefs(context).let { it.mapSource == 1 && it.mapboxToken.isNotBlank() }

    /** Style Mapbox réellement affiché pour ce thème. */
    fun style(context: Context, dark: Boolean): String = when (val s = Prefs(context).mapboxStyle) {
        "auto", "" -> if (dark) "navigation-night-v1" else "navigation-day-v1"
        else -> s
    }

    fun source(context: Context, dark: Boolean): ITileSource =
        if (mapbox(context)) MapboxSource(style(context, dark), Prefs(context).mapboxToken.trim()) else OSM

    /** Ce qui change les tuiles : source, style, jeton et, en auto, le thème. */
    fun signature(context: Context, dark: Boolean): String =
        if (mapbox(context)) "mapbox:${style(context, dark)}:${Prefs(context).mapboxToken.trim().hashCode()}" else "osm"

    /**
     * Tuiles 256 px, même grille et même classe que celles d'OpenStreetMap (XYTileSource, qui fonctionne) : le jeton
     * est mis dans la fin d'adresse. Le nom (donc le cache) dépend du style ; le jeton n'est pas écrit dans le cache.
     */
    private fun MapboxSource(style: String, token: String): ITileSource = XYTileSource(
        "MapboxXY-$style", 0, 20, 256, "?access_token=$token",
        arrayOf("https://api.mapbox.com/styles/v1/mapbox/$style/tiles/256/"), "© Mapbox © OpenStreetMap",
    )

    /**
     * Diagnostic : une tuile Mapbox téléchargée avec l'adresse exacte de la carte (zoom 14 à la dernière position),
     * code HTTP, type, taille, décodage ; puis ce que le cache d'osmdroid contient par source. Hors fil principal.
     */
    fun probe(context: Context): String {
        if (!mapbox(context)) return "Mapbox inactif"
        val out = StringBuilder()
        try {
            val loc = try { LocationRepo.location.value } catch (_: Throwable) { null }
            val lat = loc?.latitude ?: 48.85; val lon = loc?.longitude ?: 2.35
            val z = 14
            val n = 1 shl z
            val x = ((lon + 180.0) / 360.0 * n).toInt()
            val r = Math.toRadians(lat)
            val y = ((1.0 - Math.log(Math.tan(r) + 1.0 / Math.cos(r)) / Math.PI) / 2.0 * n).toInt()
            val src = source(context, app.mg4dash.ui.Themes.isNight(context)) as OnlineTileSourceBase
            val url = src.getTileURLString(MapTileIndex.getTileIndex(z, x, y))
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 8000; c.readTimeout = 8000
            c.setRequestProperty("User-Agent", org.osmdroid.config.Configuration.getInstance().userAgentValue)
            val code = c.responseCode
            val type = c.contentType
            val bytes = try { (if (code in 200..299) c.inputStream else c.errorStream)?.readBytes() } catch (_: Exception) { null }
            c.disconnect()
            val bmp = bytes?.let { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size) }
            out.append("tuile ${src.name()} $z/$x/$y : HTTP $code, $type, ${bytes?.size ?: 0} o, ")
            out.append(if (bmp != null) "image ${bmp.width}x${bmp.height}" else "non décodable")
            if (code !in 200..299 && bytes != null) out.append(" · ").append(String(bytes).take(160).replace("\n", " "))
        } catch (e: Exception) { out.append("tuile : ${e.javaClass.simpleName}: ${e.message}") }
        try {
            val db = java.io.File(context.cacheDir, "osmdroid-tiles/cache.db")
            if (db.exists()) {
                val d = android.database.sqlite.SQLiteDatabase.openDatabase(db.path, null, android.database.sqlite.SQLiteDatabase.OPEN_READONLY)
                d.rawQuery("SELECT provider, count(*) FROM tiles GROUP BY provider", null).use { cur ->
                    val parts = mutableListOf<String>()
                    while (cur.moveToNext()) parts += "${cur.getString(0)}=${cur.getInt(1)}"
                    out.append("\n  cache osmdroid : ").append(parts.joinToString().ifEmpty { "vide" })
                }
                d.close()
            } else out.append("\n  cache osmdroid : pas de cache.db")
        } catch (e: Exception) { out.append("\n  cache osmdroid : ${e.javaClass.simpleName}: ${e.message}") }
        return out.toString()
    }

    /** Jeton Mapbox (pk.…) lu dans mg4dash_mapbox.txt à la racine d'une clé USB, ou null. */
    fun tokenFromUsb(context: Context): String? {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
        return sm.storageVolumes.filter { it.isRemovable && it.state == android.os.Environment.MEDIA_MOUNTED }
            .mapNotNull { v -> try { v.javaClass.getMethod("getPathFile").invoke(v) as? java.io.File } catch (_: Throwable) { null } }
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .firstOrNull { it.isFile && it.name.equals("mg4dash_mapbox.txt", ignoreCase = true) }
            ?.let { f -> try { Regex("""[ps]k\.[A-Za-z0-9._-]{20,}""").find(f.readText())?.value } catch (_: Exception) { null } }
    }

    /** Essai du jeton : une tuile du monde entier ; [done] reçoit le code HTTP (0 = pas de réseau), sur le fil principal. */
    fun test(token: String, done: (Int) -> Unit) {
        Thread {
            val code = try {
                val c = URL("https://api.mapbox.com/styles/v1/mapbox/streets-v12/tiles/256/0/0/0?access_token=${token.trim()}")
                    .openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                c.responseCode.also { c.disconnect() }
            } catch (_: Exception) { 0 }
            Handler(Looper.getMainLooper()).post { done(code) }
        }.start()
    }
}
