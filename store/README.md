# Publication sur Google Play

Tout ce qu'il faut pour la fiche Play Store de **Tivicast** (même nom dans toutes les langues).

## Contenu de ce dossier

- `metadata/android/<langue>/` : titre (≤ 30 car.), description courte (≤ 80) et longue (≤ 4000) au format fastlane
  `supply` (`title.txt`, `short_description.txt`, `full_description.txt`), en **24 langues** : les 23 de l'appli, plus
  `es-419` (espagnol d'Amérique latine). Référence : `fr-FR` et `en-US` ; les autres sont traduites depuis `en-US`
  avec les mots de l'appli (« Reprendre », « Ambiance », « Pack soutien »…).
- `screenshots/<langue>/` : captures brutes téléphone 1080 × 2400 dans les **7 langues** du studio (fr-FR, en-US,
  es-ES, de-DE, it-IT, nl-NL, pt-BR), refaites le 2026-12-08 sur l'interface actuelle, dans la langue de l'appli :
  1. accueil (télé choisie, Reprendre avec avancement, rangées en affiches) ; 2. fiche d'un film ; 3. onglet Rechercher
  (mur d'affiches) ; 4. lecture sur la télé (télécommande) ; 5. page d'accueil d'un nouveau venu (façons de caster) ;
  6. Personnalisation (pack soutien) ; 7. l'image que la télé reçoit en Ambiance (1920 × 1080, date dans la langue).
  8. le navigateur sur la page Wikimedia Commons de Big Buck Bunny (`?uselang=<langue>`), feuille « Vidéos de la page »
  ouverte (ajoutée le 2026-12-18 ; la barre d'onglets doit être escamotée, sinon elle cache le bouton « 1 vidéo »).
- `play/<langue>/` : les images de la fiche Google Play, mises en forme par `tools/store_captures_play.py` (standard du
  studio : bannière `featureGraphic.png` 1024 × 500, puis `phoneScreenshots/01.png` image d'accroche et 02 à 08 les
  vraies captures sous une accroche de 2 lignes, 1080 × 1920). Ordre (18/12/2026, après l'étude des concurrents) : tout au même
  endroit, vidéo d'un site, toutes les télés, affiches, Ambiance. Envoi :
  `play_fiche.py images com.rollandostudio.universaltvcast store/play`. `play/planche-fr-FR.png` : planche de relecture.
- `icon-512.png` : icône haute résolution (512 × 512) ; `feature-graphic.png` : ancienne bannière sans texte (remplacée
  sur Play par `play/<langue>/featureGraphic.png`).

## Comment les captures ont été faites

Émulateur (barre d'état en mode démo, 20:30), APK `assemblePlayRelease -PtestUnlock=true` (pack soutien ouvert d'un
clic), fausse télé DLNA `tools/test-tele/faketv.py` (copie avec le nom « TV du salon » / « Living Room » dans la
description, port 49153) et le faux NAS en mode films libres (`FAKE_STORE=1 tools/test-tele/fakenas.py`, ajouté dans
Réseau › Ajouter un ordinateur, puis « Afficher sur l'accueil ») : seulement des **films libres de la Blender
Foundation** (Big Buck Bunny, Sintel, Tears of Steel, Elephants Dream, Cosmos Laundromat, Sprite Fright, Agent 327),
affiches et résumés venus de l'annuaire. « Reprendre » : trois films lancés sur la télé puis arrêtés en cours.
Aucune marque ni contenu protégé à l'écran. Le faux NAS n'a pas de série en mode films libres : pas de rangée Séries.

Langue de l'appli seule : `adb shell cmd locale set-app-locales com.rollandostudio.universaltvcast --locales de-DE`,
fausse télé relancée avec un nom dans la langue (`FAKE_NAME`, ex. « Wohnzimmer », « Salotto ») et ajoutée par adresse
IP (10.0.2.2). L'image d'Ambiance est une image du flux `…/s/live.ts` que l'appli envoie à la fausse télé (ffmpeg),
sans musique.

## Crédits des images visibles

- Affiches des films : Blender Foundation (durian / mango / gooseberry / spring / sprite fright…), licences
  CC BY 3.0 et CC BY 4.0, via Wikimedia Commons.
- Photos de l'Ambiance (capture de la télé, en dernier, une par langue) : paysages de Wikimedia Commons choisis par
  l'appli (Basile Morin, Jörg Braukmann, David Marcu…, CC BY-SA 4.0 ou CC0) — le crédit est affiché sur l'image par l'appli.
