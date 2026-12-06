# MG4Dash — fork ASSE03

MG4Dash de [Skittle6938](https://github.com/Skittle6938/MG4Dash), avec quelques réglages repris du portage SWI68 :

- **Mises à jour** depuis les releases de ce dépôt (`ASSE03/MG4Dash`), pas celles de Skittle6938 : même paquet et même
  clé, elles remplaceraient le fork. Version : celle de Skittle suivie de `-fork.N`.
- **Wi-Fi de la voiture** maintenu allumé (Réglages › Général › Wi-Fi, désactivé par défaut).
- **Radio** : « Pause hors READY » activée par défaut ; Android Auto parti en quittant la voiture (plus en READY, ou en P) :
  la source de remplacement ne joue pas.
- **Fond noir pur** et **taille du texte** indépendante du réglage de police de la voiture.
- **Mode soleil** (thème Auto, activé par défaut) : clair du lever au coucher du soleil, sombre la nuit, quels que soient les
  feux ; sans position connue, la règle de MG4Dash (feux).
- **Titres des widgets** : option « Masquer les titres des widgets » (Réglages › Apparence), titres affichés par défaut.
- **Module sur l'écran conducteur** (Réglages › Apparence, désactivé par défaut) : guidage, musique et limitation dans le
  carré de droite du combiné (SWI68). Limitation : celle de la carte Avertisseur, quand elle est sur l'accueil.
- **Page Applis** : glisser l'accueil vers la gauche (favoris, applis de la voiture, applis installées, « Modifier ») ;
  glisser vers la droite pour revenir. Sur un emplacement à plusieurs cartes, un long glissement (un tiers de l'écran). L'appui long sur « Accueil » garde la liste de MG4Dash.
- **Barre latérale** dans l'ordre du portage : Accueil, Véhicule, Clim, Énergie, Téléphone, Android Auto, Réglages.
- **Mini carte** : tuiles Mapbox (jeton du compte Mapbox, saisi ou lu sur la clé USB dans mg4dash_mapbox.txt) et radars fixes
  de France (liste d'Horizon Maps) ; réglages par l'appui long sur la carte › options.
- **Page Radio** (barre, après Téléphone) : DAB, FM avec cadran, Android Auto ; favoris et stations, logos HD.
- **Accueil** : pas de carte Téléphone (contacts favoris) ; icônes de connexion du téléphone masquées par défaut.
- **Journal** (page Énergie › JOURNAL) : recharges (kWh, coût, lieux) et trajets ; **résumé de fin de trajet** avec le score.
- **Touche Retour partout** (Réglages › Général) : bouton flottant ou glisser depuis un bord, par-dessus toutes les applis.
- **Diagnostic envoyé sur GitHub** (Réglages › Système › Diagnostic) : dépôt privé ASSE03/MG4Dash-SWI68, branche diagnostics ;
  jeton GitHub saisi ou lu sur la clé USB (mg4dash_github.txt).
- **Menu de raccourcis** (glisser depuis le haut) : petites tuiles Bluetooth et Wi-Fi (avec le téléphone ou le réseau
  connecté) et Diagnostic (envoi immédiat).
- **Home Assistant** masqué (`Fork.HOME_ASSISTANT`).

Le code modifié est marqué « Fork ASSE03 ». CI : `.github/workflows/build-fork.yml` (voiture + émulateur, clé de test fixe `keys/emulateur-fork.p12`).
