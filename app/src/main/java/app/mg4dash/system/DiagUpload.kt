package app.mg4dash.system

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Fork ASSE03 (repris du portage SWI68) : envoi du diagnostic sur GitHub, dans le dépôt privé ASSE03/MG4Dash-SWI68,
 * branche « diagnostics » (dossier diagnostics/), pour le dépannage à distance au lieu de photos de l'écran.
 * Il faut un jeton GitHub (Contents : Read and write sur ce dépôt), saisi dans Réglages › Système › Diagnostic ou lu
 * sur une clé USB (mg4dash_github.txt). Le dépôt du fork étant public, le diagnostic n'y est jamais déposé.
 */
object DiagUpload {
    private const val API = "https://api.github.com/repos/ASSE03/MG4Dash-SWI68/contents/diagnostics/"
    private const val BRANCH = "diagnostics"

    /** Le texte du diagnostic : versions, journal de MG4Dash (le plus récent d'abord), dernier plantage, journal de MG4Link. */
    fun build(context: Context): String {
        val sb = StringBuilder()
        val pm = context.packageManager
        fun ver(p: String) = try { pm.getPackageInfo(p, 0).versionName } catch (_: Exception) { "absent" }
        sb.append("MG4Dash ${app.mg4dash.BuildConfig.VERSION_NAME} (fork ASSE03) · ${app.mg4dash.BuildConfig.FLAVOR} · ")
            .append(android.os.Build.DISPLAY).append('\n')
        sb.append("firmware = ${Firmware.version} (${Firmware.gen.name})\n")
        sb.append("MG4Link = ${ver("com.allgo.app.androidauto")}\n")
        sb.append("touche retour = ${Prefs(context).backKeyMode} · Wi-Fi auto = ${Prefs(context).wifiAuto} · DAB au démarrage = ${app.mg4dash.radiopage.DabAtStart.status}\n")
        try {
            val logs = Log.folder(context)
            val crash = Log.crashFolder(logs).listFiles()?.filter { it.isFile }?.maxByOrNull { it.lastModified() }
            if (crash != null) sb.append("\n--- Dernier plantage (${crash.name}) ---\n").append(crash.readText().take(12_000)).append('\n')
        } catch (e: Exception) { sb.append("(plantages illisibles : ${e.message})\n") }
        sb.append("\n--- Journal MG4Dash (le plus récent d'abord) ---\n")
        Log.snapshot().take(2500).forEach { sb.append(it).append('\n') }
        sb.append("\n--- Journal MG4Link ---\n").append(mg4linkLog()).append('\n')
        return sb.toString()
    }

    /** Envoie le diagnostic ; hors du fil principal. Renvoie le chemin déposé, ou lève une exception explicite. */
    fun sendNow(context: Context): String = send(context, "mg4dash-fork-diag-${System.currentTimeMillis() / 1000}.txt", build(context))

    /** Jeton GitHub (ghp_… ou github_pat_…) lu dans mg4dash_github.txt à la racine d'une clé USB, ou null. */
    fun tokenFromUsb(context: Context): String? {
        val sm = context.getSystemService(Context.STORAGE_SERVICE) as android.os.storage.StorageManager
        return sm.storageVolumes.filter { it.isRemovable && it.state == android.os.Environment.MEDIA_MOUNTED }
            .mapNotNull { v -> try { v.javaClass.getMethod("getPathFile").invoke(v) as? java.io.File } catch (_: Throwable) { null } }
            .flatMap { dir -> dir.listFiles()?.toList().orEmpty() }
            .firstOrNull { it.isFile && it.name.equals("mg4dash_github.txt", ignoreCase = true) }
            ?.let { f -> try { Regex("""(github_pat_[A-Za-z0-9_]{20,}|gh[pousr]_[A-Za-z0-9]{20,})""").find(f.readText())?.value } catch (_: Exception) { null } }
    }

    /**
     * 06/12 : dernières lignes du journal de MG4Link (Skittle6938), quand son journal est activé dans ses réglages :
     * fichiers HUR_Log_*.txt dans Android/data/com.allgo.app.androidauto/files (ou son dossier Download/OpenHeadunitLogs).
     * Son journal de diagnostic interne (files/diagnostics) n'est pas lisible par une autre appli.
     */
    fun mg4linkLog(maxLines: Int = 1500): String = try {
        val sd = android.os.Environment.getExternalStorageDirectory()
        val base = java.io.File(sd, "Android/data/com.allgo.app.androidauto/files")
        // 06/12 : aussi ses exports (Réglages de MG4Link > Aide > Journaux > Exporter), dans Download, lisibles par tous
        val dirs = listOf(base, java.io.File(base, "Download/OpenHeadunitLogs"), java.io.File(base, "Download"), java.io.File(sd, "Download")) +
            // Export de MG4Link sur une clé USB (/mnt/media_rw/XXXX, lisible ici sous /storage/XXXX), à la racine ou dans un dossier
            (java.io.File("/storage").listFiles()?.filter { it.isDirectory && it.name.contains('-') }.orEmpty()
                .flatMap { listOf(it) + (it.listFiles()?.filter { d -> d.isDirectory }.orEmpty()) })
        val notes = ArrayList<String>()
        val files = dirs.flatMap { d ->
            val l = d.listFiles { f -> f.isFile && (f.name.startsWith("HUR_Log_") || f.name.startsWith("MG4Link-")) }
            if (l == null && d.exists()) notes += "(dossier illisible : ${d.path})"
            l?.toList().orEmpty()
        }.filter { System.currentTimeMillis() - it.lastModified() < 6 * 3_600_000L }
            // 06/12 : les copies exportées ont toutes l'heure de l'export ; c'est leur nom (HUR_Log_aaaaMMjj_hhmmss) qui les date
            .sortedWith(compareBy({ it.name.substringAfter("HUR_Log_", "") }, { it.lastModified() }))
        val lines = ArrayList<String>(notes)
        for (f in files.takeLast(2)) { lines += "## ${f.name}"; lines += f.readLines().takeLast(maxLines) }
        val cat = logcatLink(400)
        (if (files.isEmpty()) notes.joinToString("\n") + "\n(aucun fichier de journal récent)" else lines.takeLast(maxLines).joinToString("\n")) +
            "\n\n" + cat
    } catch (e: Exception) { "(journal MG4Link illisible : ${e.message})" }

    private fun logcatLink(maxLines: Int): String = try {
        val p = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "-v", "time",
            "OPENHU:V", "MG4LinkCluster:V", "ProjectionTile:V", "ClusterSink:V", "*:S"))
        val out = p.inputStream.bufferedReader().readLines()
        p.waitFor()
        if (out.isEmpty()) "(aucune ligne de MG4Link dans le logcat)" else "(logcat)\n" + out.takeLast(maxLines).joinToString("\n")
    } catch (e: Exception) { "(logcat illisible : ${e.message})" }

    
    fun send(context: Context, name: String, text: String): String = put(context, name, text, null, "Diagnostic ${name.removeSuffix(".txt")}")

    /** Contenu et identifiant (sha) d'un fichier de la branche, ou null s'il n'existe pas. */
    fun get(context: Context, name: String): Pair<String, String>? {
        val token = token(context)
        val c = URL(API + name + "?ref=" + BRANCH).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 30_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("User-Agent", "MG4Dash-SWI68")
            when (val code = c.responseCode) {
                200 -> {
                    val o = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                    val text = String(Base64.decode(o.optString("content"), Base64.DEFAULT), Charsets.UTF_8)
                    return text to o.optString("sha")
                }
                404 -> return null
                401 -> throw IllegalStateException("jeton GitHub refusé (expiré ?)")
                else -> throw IllegalStateException("HTTP $code")
            }
        } finally { c.disconnect() }
    }

    /** Dépose (ou remplace, avec [sha]) un fichier dans la branche « diagnostics ». */
    fun put(context: Context, name: String, text: String, sha: String?, message: String): String {
        val token = token(context)
        val c = URL(API + name).openConnection() as HttpURLConnection
        try {
            c.requestMethod = "PUT"; c.doOutput = true
            c.connectTimeout = 10_000; c.readTimeout = 30_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("Authorization", "Bearer $token")
            c.setRequestProperty("User-Agent", "MG4Dash-SWI68")
            c.setRequestProperty("Content-Type", "application/json")
            val body = JSONObject()
                .put("message", message)
                .put("branch", BRANCH)
                .put("content", Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP))
            if (sha != null) body.put("sha", sha)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            when (val code = c.responseCode) {
                200, 201 -> return "diagnostics/$name"
                401 -> throw IllegalStateException("jeton GitHub refusé (expiré ?)")
                403, 404 -> throw IllegalStateException("le jeton n'a pas le droit d'écriture (« Contents : Read and write ») — HTTP $code")
                else -> throw IllegalStateException("HTTP $code")
            }
        } finally { c.disconnect() }
    }

    private fun token(context: Context): String = Prefs(context).githubToken.ifEmpty {
        throw IllegalStateException("jeton GitHub absent (Réglages › Système › Diagnostic)")
    }
}
