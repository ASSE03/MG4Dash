package app.mg4dash.system

/**
 * Fork ASSE03 (MG4Dash de Skittle6938 + quelques réglages de son portage SWI68).
 * Ce qui diffère de l'original est marqué « Fork ASSE03 » dans le code.
 */
object Fork {
    /** Home Assistant masqué (réglages, choix des raccourcis, options de la carte Raccourcis). */
    const val HOME_ASSISTANT = false
    /** Dépôt des mises à jour de MG4Dash. */
    const val REPO = "ASSE03/MG4Dash"
    /**
     * Musique Bluetooth redemandée au téléphone 3 s après la fin d'Android Auto (original). Coupé pour essai :
     * depuis le fork, le téléphone perdait son appairage avec la voiture, et le portage SWI68 ne le faisait pas.
     */
    const val BT_MUSIC_AFTER_PROJECTION = false
    /** Au démarrage, la radio passe en DAB si la voiture la relance en FM ou AM (radiopage.DabAtStart). */
    const val DAB_AT_START = true
    /** Source de démarrage « Radio » : prise même quand la voiture reprend Android Auto (StartupSequence). */
    const val RADIO_OVER_PROJECTION = true
}
