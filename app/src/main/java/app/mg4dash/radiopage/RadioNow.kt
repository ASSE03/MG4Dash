package app.mg4dash.radiopage

import android.content.Context
import android.os.SystemClock
import app.mg4dash.media.MediaHub

/**
 * Fork ASSE03 (09/12, comme le portage SWI68) : la session média de la radio SAIC ne donne souvent que « RADIO DAB »,
 * sans nom de station ni logo. La carte média de l'accueil (et le module de l'écran conducteur, qui lit la même
 * chose) prend le nom, le texte (ensemble DAB ou texte défilant) et le logo de la station là où la page Radio les lit :
 * service radio SAIC + [StationLogos]. Lu au plus toutes les 3 s, hors du fil principal.
 */
object RadioNow {
    @Volatile private var snap: Saic68Media.Snapshot? = null
    @Volatile private var readAt = 0L
    @Volatile private var busy = false

    fun apply(context: Context?, np: MediaHub.NowPlaying, analog: Boolean, changed: () -> Unit): MediaHub.NowPlaying {
        val ctx = context?.applicationContext ?: return np
        val now = SystemClock.uptimeMillis()
        if (!busy && now - readAt > 3_000) {
            busy = true
            Thread {
                try {
                    Saic68Media.start(ctx)
                    val s = Saic68Media.read(Saic68Media.KEY_RADIO)
                    val before = snap
                    snap = s
                    if (s != null && (before?.title != s.title || before?.artist != s.artist || before?.art !== s.art)) changed()
                } catch (_: Throwable) {
                } finally { readAt = SystemClock.uptimeMillis(); busy = false }
            }.start()
        }
        val s = snap?.takeIf { now - readAt < 20_000 } ?: return np
        val named = s.title.isNotBlank() && s.title != "Radio"
        return np.copy(
            // FM / AM : le nom RDS de la session est gardé s'il y en a un ; DAB : le nom lu au service radio
            title = if (named && (!analog || np.title.isBlank() || np.title == np.artist)) s.title else np.title,
            artist = if (named && !analog && s.artist.isNotBlank()) s.artist else np.artist,
            art = s.art ?: np.art,
        )
    }
}
