# Tester Universal TV Cast sans la vraie télé

- `faketv.py [durée_s]` : fausse télé Philips Titan OS (port 49152). Reproduit ce qu'on a mesuré sur la vraie :
  HEAD de la vidéo avant de répondre à SetAVTransportURI, « Transport locked » pendant la lecture, 710 si on la
  déplace pendant un déplacement, lecteur qui abandonne si la vidéo n'arrive pas en 10 s (noté « → HDMI »),
  « Stop » noté « → HDMI ». Elle fait elle-même l'`adb forward` vers le relais de Universal TV Cast sur l'émulateur.
- `FAKE_STANDBY=1` : télé en veille réseau (comme la Philips éteinte) : accepte la vidéo, reste « TRANSITIONING », ne lit jamais.
- `FAKE_DROPFIRST=1` : abandonne le tout premier envoi sans lire (la Philips le fait parfois, surtout en quittant l'écran d'attente).
- `fakenas.py <clip.mp4> [port]` : faux NAS (serveur multimédia DLNA, port 8200) annoncé sur le Wi-Fi : une soixantaine
  de films aux noms variés, des séries (dossiers « Saison 1 » ou à plat), des vidéos perso, et des pièges à ignorer
  (@eaDir, #recycle, sample, trailer). Toutes les vidéos renvoient le même clip. Sert à tester la vidéothèque de l'accueil.
  Clip : `ffmpeg -f lavfi -i testsrc2=size=1280x720:rate=25 -f lavfi -i sine=frequency=330 -t 120 -c:v libx264 -c:a aac clip.mp4`.
- `slowsite.py <dossier> <délai_s>` : faux site façon torrent (Referer `https://site.example/` exigé), un morceau
  lointain met `délai` secondes la première fois puis devient immédiat.

Sur l'émulateur, Universal TV Cast trouve la fausse télé tout seul (sondage du réseau 10.0.2.x). Vidéo :
`adb shell am start -a android.intent.action.VIEW -d http://10.0.2.2:8765/film.mp4 -t video/mp4 --esa headers "Referer,https://site.example/" -n com.rollandostudio.universaltvcast/.MainActivity`

## Google Cast sans télé Cast : le vrai récepteur dans Chrome
- `node castcheck.mjs <url.m3u8> [secondes] [shaka 0|1]` : lance le framework récepteur officiel de Google (CAF v3,
  celui du « Default Media Receiver » des télés) dans Chrome sans fenêtre et muet (profil jetable), charge le flux en
  direct et affiche chaque seconde la position, l'image et le **son** décodés. `shaka=1` : son lecteur Shaka (celui
  des récepteurs récents), `0` : son lecteur par défaut. Les deux doivent marcher.
- `DIAG=1` : Shaka de diagnostic dans le récepteur (journal détaillé) ; `PAGE=shaka-diag.html` : Shaka seul.
- Valider le banc sur une chaîne qui marche (M6, 6ter) avant de conclure sur notre flux.
- Ambiance sur l'émulateur sans les écrans : `adb shell setprop log.tag.TvCastAac DEBUG` (chemin Google Cast :
  son AAC, 720p) puis `am start -n com.rollandostudio.universaltvcast/.MainActivity --es addtv 10.0.2.2 --es ambiance HIPHOP`.
  Émulateur : `-gpu swiftshader_indirect` (le rendu matériel plantait pendant les visualiseurs).
