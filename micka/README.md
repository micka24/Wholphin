# Wholphin Micka

Version perso de Wholphin : la dernière version officielle + les modifications de `micka/patches/`.

- La page Découvrir affiche les rangées perso créées dans Seerr (Découvrir > Customize Discover > Create New Slider) : plateformes de streaming pour la France (Netflix, Prime Video, Ciné+ OCS, HBO Max…), genres, mots-clés, studios, chaînes, recherches. Elles apparaissent après « Tendances », dans l'ordre réglé dans Seerr.
- L'appli s'appelle « Wholphin Micka » et a son propre identifiant : elle s'installe à côté du Wholphin officiel.

## Compilation

Le workflow `.github/workflows/micka.yml` compile à chaque modification de la branche `micka` (ou à la main : Actions > Wholphin Micka build > Run workflow). L'APK est publié dans la release « micka-latest » : installer `Wholphin-Micka-universal.apk` sur la box.

Signature : le secret `MICKA_KEYSTORE_PASSWORD` (Settings > Secrets and variables > Actions) protège la clé `micka/signing/wholphin-micka.p12`, créée automatiquement à la première compilation. Ne pas changer ce secret ni supprimer la clé : sinon il faudra désinstaller l'appli avant d'installer la version suivante.

Téléchargement direct (appli Downloader sur la box) :
https://github.com/micka24/Wholphin/releases/download/micka-latest/Wholphin-Micka-universal.apk

## Nouvelle version officielle de Wholphin

Relancer le workflow : il repart de la dernière version officielle et réapplique les patchs.
