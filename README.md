# Mes Projets

Une seule app Android qui regroupe les apps de tous les projets. L'accueil affiche une carte par
projet ; un appui ouvre l'app du projet, avec son tableau de bord et sa mise à jour du firmware,
exactement comme l'app d'origine.

## Projets inclus

| Dossier | Projet | Dépôt d'origine |
|---|---|---|
| `projets/guirlande` | Guirlande de Noël | Meudo31/ESP32-Anneaux-NeoPixels |
| `projets/intercom` | Intercom moto | Meudo31/ESP32-Intercom-Moto |
| `projets/jarvis` | Jarvis | Meudo31/jarvis-esp32c3 |
| `projets/looper` | Pédale looper | Meudo31/ESP32-Looper-Guitare |
| `projets/maps` | Indicateur Maps | Meudo31/ESP32-Indicateur-MAPs |
| `projets/moto4g` | Moto 4G | Meudo31/ESP32-S3-A7670E-4G |

Le détail (branche d'origine, package) est dans `projets/<dossier>/ORIGINE.txt`.

## Ajouter ou mettre à jour un projet

```bash
python3 outils/importer_app.py <id> <chemin/vers/le/dossier/app> "Titre" "Description courte" --source "Meudo31/Depot@branche"
# mise à jour d'un projet déjà présent : ajouter --remplacer
```

Le script copie l'app, préfixe ses ressources (`<id>_…`) pour éviter les conflits entre projets,
la transforme en module et l'inscrit dans l'accueil. Il n'y a rien d'autre à modifier : Gradle
inclut tout dossier de `projets/` qui a un `build.gradle.kts`, et l'accueil liste tout écran qui
déclare l'action `fr.meudo.mesprojets.PROJET`. Penser à augmenter `versionCode`/`versionName`
dans `app/build.gradle.kts`.

## Compilation

GitHub Actions compile l'APK à chaque envoi (`.github/workflows/build.yml`). L'APK est signé avec
une clé de test fixe (`app/cle-de-test.keystore`) : chaque version s'installe par-dessus la précédente.
