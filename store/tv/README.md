# Fiche Play Store de la version télé (Android TV / Google TV)

Même appli, même fiche et même identifiant (`com.rollandostudio.universaltvcast`) que la version téléphone, publiée
dans la piste Android TV de la Play Console.

## Dans ce dossier

- `tv-banner-1280x720.png` : la bannière télé de la fiche (exigée pour les télés), mêmes couleurs et police que l'appli ;
  source : `banner.html` (rendu par Chrome sans fenêtre, 1280 × 720). La bannière de l'appli elle-même
  (`tv/src/main/res/drawable-xhdpi/tv_banner.png`, 640 × 360) a déjà le nom de l'appli écrit, comme Google le demande.
- `fr-FR/`, `en-US/` : 5 captures télé 1920 × 1080 chacune : accueil (bandeau cinéma), fiche d’un film, recherche, grille
  d'Ambiance, une ambiance sur la télé. Les autres langues reprennent `en-US`.
  Faites sur l'émulateur Google TV avec le faux NAS en mode films libres (`FAKE_STORE=1 tools/test-tele/fakenas.py`) :
  seulement des films de la Blender Foundation (CC BY), aucune marque ni œuvre protégée, comme les captures téléphone.
