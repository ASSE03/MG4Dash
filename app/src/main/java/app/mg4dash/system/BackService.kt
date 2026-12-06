package app.mg4dash.system

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

/**
 * Fork ASSE03 (repris du portage SWI68) : service d'accessibilité minimal, seulement pour poser la touche Retour
 * partout ([BackKey]) ; il ne lit aucun contenu d'écran et ne reçoit aucune touche.
 */
class BackService : AccessibilityService() {
    override fun onServiceConnected() {
        super.onServiceConnected()
        BackKey.attach(this)
    }

    override fun onUnbind(intent: android.content.Intent?): Boolean { BackKey.detach(); return super.onUnbind(intent) }
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}
    override fun onInterrupt() {}

    companion object {
        private const val TAG = "Retour"

        /** Active le service dans les réglages d'accessibilité (MG4Dash a la permission WRITE_SECURE_SETTINGS sur l'autoradio). */
        fun ensureEnabled(context: Context) {
            try {
                val me = ComponentName(context, BackService::class.java).flattenToString()
                val cr = context.contentResolver
                val list = Settings.Secure.getString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                    .split(':').filter { it.isNotBlank() }
                if (list.none { it.equals(me, true) }) {
                    Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, (list + me).joinToString(":"))
                    Log.i(TAG, "service d'accessibilité de la touche Retour activé")
                }
                if (Settings.Secure.getInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1)
                    Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            } catch (e: Exception) { Log.w(TAG, "activation du service d'accessibilité impossible : ${e.message}") }
        }
    }
}
