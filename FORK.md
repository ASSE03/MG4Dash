# MG4Dash — fork ASSE03

MG4Dash de [Skittle6938](https://github.com/Skittle6938/MG4Dash) (qui gère SWI68), avec les réglages repris du portage
SWI68 d'ASSE03. Version actuelle : **1.9.2-beta11-fork.1** (basée sur MG4Dash 1.9.2-beta11).

## Installer

- **Voiture** : `MG4Dash-<version>.apk` de la [dernière release](https://github.com/ASSE03/MG4Dash/releases/latest).
  La première fois par ADB (`adb install -r MG4Dash-<version>.apk`), puis Réglages › Système › *Remplacer l'accueil SAIC*.
  Ensuite, les mises à jour se font depuis l'appli.
- **Émulateur du PC** : `MG4Dash-<version>-emulateur.apk` de la pré-release [emulateur](https://github.com/ASSE03/MG4Dash/releases/tag/emulateur)
  (`app.mg4dash.emu`, données simulées). Signée avec une clé de test fixe : chaque version s'installe par-dessus la précédente.
- Le paquet est celui de l'original (`app.mg4dash`) : MG4Link le reconnaît (carte supplémentaire dans la carte Android Auto,
  choix *Autre appli*). La MG4Dash d'origine de Skittle ne peut pas être installée à côté.

## Captures (émulateur, données simulées)

| Page Radio | Journal des recharges et des trajets |
|---|---|
| ![Page Radio](docs/fork/radio.png) | ![Journal](docs/fork/journal.png) |
| **Résumé de fin de trajet** | **Menu de raccourcis** (Bluetooth, Wi-Fi, Diagnostic) |
| ![Résumé de fin de trajet](docs/fork/resume-trajet.png) | ![Menu de raccourcis](docs/fork/raccourcis.png) |
| **Page Applis** | **Mini carte Mapbox et radars fixes** (style Navigation, jour) |
| ![Page Applis](docs/fork/applis.png) | ![Mini carte Mapbox](docs/fork/mini-carte.png) |

## Ce qui change par rapport à l'original

**Mises à jour** depuis les releases de ce dépôt, pas celles de Skittle6938 (même paquet et même clé : elles remplaceraient
le fork). Version : celle de Skittle suivie de `-fork.N`. Seules les 5 dernières versions sont gardées.

**Accueil**
- Pas de carte Téléphone (contacts favoris) ; icônes de connexion du téléphone masquées par défaut.
- Titres des widgets : option *Masquer les titres des widgets* (Réglages › Apparence), titres affichés par défaut.
- **Page Applis** : glisser l'accueil vers la gauche (favoris, applis de la voiture, applis installées, *Modifier*) ; glisser
  vers la droite pour revenir. Sur un emplacement à plusieurs cartes, un long glissement (un tiers de l'écran).
- **Mini carte** : tuiles Mapbox (jeton du compte Mapbox, saisi ou lu sur la clé USB dans `mg4dash_mapbox.txt`) et radars fixes
  de France (liste d'Horizon Maps) ; réglages par l'appui long sur la carte › options.
- **Résumé de fin de trajet** avec le score de conduite, sur l'accueil et toutes les pages.

**Barre et pages**
- Barre latérale : Accueil, Véhicule (icône Wi-Fi quand la voiture est connectée), Clim, Énergie, Téléphone, Radio,
  Android Auto, Réglages.
- **Page Radio** : DAB, FM avec cadran, Android Auto ; favoris et stations, logos HD, diaporama DAB+.
- **Page Téléphone** : pendant un appel, le bouton Appeler devient Raccrocher.
- **Recherche de contact** : le clavier se referme avec « Rechercher » / OK, en touchant un contact ou en faisant défiler la liste.
- **Bluetooth** : MG4Dash ne redemande plus la musique Bluetooth au téléphone à la fin d'Android Auto (essai : appairage perdu).
- **Radio DAB au démarrage** : avec la source de démarrage « Radio », MG4Dash prend la radio même si la voiture reprend Android Auto, et passe en DAB (dernière station de la page Radio, sinon 1er favori DAB).
- **Radio sur l'accueil** : nom, texte et logo de la station dans la carte média (et le module de l'écran conducteur), lus comme la page Radio.
- **Journal** (page Énergie › JOURNAL) : recharges (kWh, coût, lieux) et trajets.
- **Menu de raccourcis** (glisser depuis le haut) : petites tuiles Bluetooth et Wi-Fi (téléphone ou réseau connecté) et
  Diagnostic (envoi immédiat).

**Affichage**
- Fond noir pur ; taille du texte indépendante du réglage de police de la voiture.
- **Mode soleil** (thème Auto, activé par défaut) : clair du lever au coucher du soleil, sombre la nuit, quels que soient les
  feux ; sans position connue, la règle de MG4Dash (feux). La carte (style Mapbox *Navigation, jour / nuit*) suit.
- **Module sur l'écran conducteur** (Réglages › Apparence, désactivé par défaut) : guidage, musique et limitation dans le
  carré de droite du combiné (SWI68). Limitation : celle de la carte Avertisseur, quand elle est sur l'accueil.

**Voiture**
- Radio : *Pause hors READY* activée par défaut ; Android Auto parti en quittant la voiture (plus en READY, ou en P) :
  la source de remplacement ne joue pas.
- Wi-Fi de la voiture maintenu allumé (Réglages › Général › Wi-Fi, désactivé par défaut ; à laisser désactivé si MG4Link
  gère le Wi-Fi).
- **Touche Retour partout** (Réglages › Général) : bouton flottant ou glisser depuis un bord, par-dessus toutes les applis.
- Home Assistant masqué (`Fork.HOME_ASSISTANT`).

**Diagnostic** (Réglages › Système › Diagnostic, ou tuile du menu de raccourcis) : envoyé dans le dépôt **privé**
ASSE03/MG4Dash-SWI68, branche `diagnostics` (jamais dans ce dépôt public). Jeton GitHub *fine-grained* avec
*Contents : Read and write* sur ce dépôt, saisi ou lu sur la clé USB (`mg4dash_github.txt`).

**Émulateur** : jamais de mode Entretien (après 3 plantages, les pages ne se referment plus).

## Pour le code

Le code modifié est marqué « Fork ASSE03 ». Paquets ajoutés : `app.mg4dash.radiopage` (page Radio), `app.mg4dash.journal`
(journal et résumé de trajet), `apps/AppsPageActivity`, `system/{Fork, Hotspot, ClusterModule, BackKey, BackService, DiagUpload}`,
`map/{MapTiles, Radars}`. CI : `.github/workflows/build-fork.yml` (voiture signée clé plateforme AOSP + émulateur, publication,
5 dernières versions gardées).
