package app.mg4dash.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.BitmapDrawable
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.io.File

/**
 * Fork ASSE03 (repris du portage SWI68) : radars fixes de France sur la mini carte (01/12). Données : la liste quotidienne d'Horizon Maps (radars_fr.json,
 * liste officielle du ministère de l'Intérieur, directions Lufop CC BY-SA et OpenStreetMap), [lat, lon, cap, limite],
 * téléchargée une fois par semaine et gardée dans l'appli. Pas d'alerte sonore : seulement les panneaux sur la carte.
 */
object Radars {
    private const val TAG = "Radars"
    private const val URL = "https://github.com/ASSE03/Horizon-Maps/releases/download/radars/radars_fr.json"
    private const val MAX_AGE_MS = 7 * 86_400_000L
    /** En dessous de ce zoom (vue de toute une région) aucun radar : trop nombreux pour être lisibles. */
    const val MIN_ZOOM = 11.0
    private const val MAX_SHOWN = 80

    @Volatile private var lat = FloatArray(0)
    @Volatile private var lon = FloatArray(0)
    @Volatile private var limit = IntArray(0)
    @Volatile private var loading = false

    val count: Int get() = lat.size

    private fun file(c: Context) = File(c.filesDir, "radars_fr.json")

    /** Lit le fichier gardé, et le retélécharge s'il manque ou a plus d'une semaine (en arrière-plan). */
    fun ensure(c: Context) {
        val appCtx = c.applicationContext
        if (loading) return
        if (lat.isNotEmpty() && System.currentTimeMillis() - file(appCtx).lastModified() < MAX_AGE_MS) return
        loading = true
        Thread {
            try {
                val f = file(appCtx)
                if (lat.isEmpty() && f.exists()) parse(f.readText())
                if (!f.exists() || System.currentTimeMillis() - f.lastModified() > MAX_AGE_MS) {
                    val tmp = File(appCtx.filesDir, "radars_fr.dl")
                    app.mg4dash.system.Download.fetch(appCtx, URL, tmp, 130_000L) { }
                    val text = tmp.readText()
                    parse(text)
                    tmp.renameTo(f)
                    app.mg4dash.system.Log.i(TAG, "$count radars fixes téléchargés")
                }
            } catch (e: Exception) {
                app.mg4dash.system.Log.w(TAG, "radars : ${e.message}")
            } finally { loading = false }
        }.start()
    }

    private fun parse(text: String) {
        val r = org.json.JSONObject(text).getJSONArray("r")
        val la = FloatArray(r.length()); val lo = FloatArray(r.length()); val li = IntArray(r.length())
        for (i in 0 until r.length()) {
            val a = r.getJSONArray(i)
            la[i] = a.getDouble(0).toFloat(); lo[i] = a.getDouble(1).toFloat(); li[i] = a.optInt(3, 0)
        }
        lat = la; lon = lo; limit = li
    }

    /** Les radars d'une carte : panneaux de limitation (cercle rouge) placés sur les radars visibles. */
    class Layer(private val context: Context, private val map: MapView) {
        private val markers = ArrayList<Marker>()
        private val icons = HashMap<Int, BitmapDrawable>()
        private var lastKey = ""

        fun refresh() = try { refreshNow() } catch (e: Exception) {
            // Jamais de plantage de MG4Dash pour les radars (diag du 05/12)
            app.mg4dash.system.Log.w("Radars", "refresh: ${e.message}"); lastKey = ""
        }

        private fun refreshNow() {
            val on = app.mg4dash.system.Prefs(context).mapRadars
            if (on) ensure(context)
            val la = lat; val lo = lon; val li = limit
            // Diag du 05/12 : plantage en créant un repère sur une carte déjà détachée (MG4Dash quitté, la liste
            // des radars arrivée juste après) ; osmdroid y a vidé son dépôt interne
            if (!map.isAttachedToWindow || map.repository == null) return
            if (!on || la.isEmpty() || map.zoomLevelDouble < MIN_ZOOM || map.width == 0) { clear(); return }
            val box = map.boundingBox ?: return
            // Un peu de marge autour de l'écran : la carte tourne (cap en haut)
            val dLat = (box.latNorth - box.latSouth) * .5; val dLon = (box.lonEast - box.lonWest) * .5
            val s = box.latSouth - dLat; val n = box.latNorth + dLat; val w = box.lonWest - dLon; val e = box.lonEast + dLon
            val found = ArrayList<Int>()
            for (i in la.indices) {
                if (la[i] in s..n && lo[i] in w..e) { found += i; if (found.size >= MAX_SHOWN) break }
            }
            val key = found.joinToString(",")
            if (key == lastKey) return
            lastKey = key
            clear(keepKey = true)
            for (i in found) {
                val mk = Marker(map).apply {
                    position = GeoPoint(la[i].toDouble(), lo[i].toDouble())
                    icon = icon(li[i]); setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
                    setInfoWindow(null); setPanToView(false); isDraggable = false
                    setOnMarkerClickListener { _, _ -> false }
                }
                markers += mk
                // Sous le repère de la voiture (premier calque ajouté à la carte)
                map.overlays.add(minOf(1, map.overlays.size), mk)
            }
            map.invalidate()
        }

        private fun clear(keepKey: Boolean = false) {
            if (!keepKey) lastKey = ""
            if (markers.isEmpty()) return
            map.overlays.removeAll(markers.toSet()); markers.clear(); map.invalidate()
        }

        /** Panneau de limitation : disque blanc, bord rouge, la vitesse au milieu (point d'exclamation sans limite). */
        private fun icon(kmh: Int): BitmapDrawable = icons.getOrPut(kmh) {
            val d = context.resources.displayMetrics.density
            val size = (30 * d).toInt()
            val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val cv = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
            val r = size / 2f
            p.color = 0xFFFFFFFF.toInt(); cv.drawCircle(r, r, r - d, p)
            p.style = Paint.Style.STROKE; p.strokeWidth = 3.5f * d; p.color = 0xFFD32F2F.toInt(); cv.drawCircle(r, r, r - 2.5f * d, p)
            p.style = Paint.Style.FILL; p.color = 0xFF111111.toInt(); p.textAlign = Paint.Align.CENTER
            p.typeface = Typeface.create("sans-serif-condensed", Typeface.BOLD)
            val txt = if (kmh > 0) kmh.toString() else "!"
            p.textSize = (if (txt.length >= 3) 11.5f else 13.5f) * d
            cv.drawText(txt, r, r - (p.descent() + p.ascent()) / 2, p)
            BitmapDrawable(context.resources, b)
        }
    }
}
