# Batterie pas à pas

Une appli pour apprendre la batterie sur un kit électronique : rythmes, rudiments,
breaks, séance guidée du jour, mesure du placement, profils et mode enfant.

Le programme se règle (niveau de départ, durée, priorité) et la séance du jour applique
des principes établis des sciences de l'apprentissage : rappel de mémoire grille cachée,
révisions espacées, acquis entrelacés, tempo qui s'ajuste à la réussite, micro-pauses.

- **En ligne** : https://remy-live.github.io/batterie/ (une fois GitHub Pages activé)
- **Android** : [`batterie.apk`](batterie.apk) à installer sur le téléphone ou la tablette.
  Elle lit la batterie branchée en USB (MIDI) et fonctionne hors ligne.

## Contenu

| Fichier | Rôle |
| --- | --- |
| `index.html` | Toute l'appli : page, styles, sons synthétisés et leçons |
| `batterie.html` | La même appli en **un seul fichier**, bibliothèques et polices incluses : à copier sur n'importe quel appareil et à ouvrir dans le navigateur, sans connexion |
| `tools/onefile.py` | Fabrique `batterie.html` à partir de `index.html` (`python3 tools/onefile.py`) |
| `android/` | Enveloppe Android : WebView et pont MIDI USB |
| `batterie.apk` | L'APK construite et signée |

## Construire l'APK

Il faut un JDK et le SDK Android avec `platforms;android-34` et `build-tools;35.0.0`.

```sh
ANDROID_HOME=/chemin/vers/sdk KEYSTORE=/chemin/vers/batterie.jks sh android/build.sh
```

Le résultat est dans `android/out/batterie.apk`. Signe toujours avec le même
fichier de clé : sinon Android refuse d'installer la mise à jour par-dessus la
version déjà installée. La clé n'est pas dans ce dépôt, qui est public.

Pensez à augmenter `versionCode` et `versionName` dans `android/AndroidManifest.xml`
à chaque nouvelle version.
