#!/usr/bin/env python3
"""Images de la fiche Google Play (téléphone 1080 × 1920 et bannière 1024 × 500), dans le style de l'appli.

    python3 tools/store_captures_play.py

Part des captures brutes Android `store/screenshots/<langue>/` (émulateur, voir store/README.md) et écrit
`store/play/<langue>/featureGraphic.png` + `store/play/<langue>/phoneScreenshots/NN.png` : une image d'accroche,
puis les vraies captures réduites sous une phrase d'accroche (2 lignes, la 2e en ambre), sur le fond nuit de l'appli
avec une lueur ambre ou sarcelle. Même style et mêmes outils que la fiche App Store (store_captures_ios.py).
Dossier prêt pour l'envoi : play_fiche.py images com.rollandostudio.universaltvcast store/play
Standard du studio : ~/Dev/Gestion de projet/standard-fiches-store.md.
"""
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

import store_captures_ios as ios
from store_captures_ios import AMBER, FONT, FONT_TEXT, HERO, MUTED, NIGHT, PILLS, TEAL, WHITE, WORKS

ROOT = Path(__file__).resolve().parent.parent
RAW = ROOT / "store" / "screenshots"
OUT = ROOT / "store" / "play"
W, H = 1080, 1920
LANGS = {"fr": "fr-FR", "en": "en-US", "es": "es-ES", "de": "de-DE", "it": "it-IT", "nl": "nl-NL", "pt-BR": "pt-BR"}
ICON = ROOT / "store" / "icon-512.png"

# (capture brute, lueur, accroche « ligne 1|ligne 2 » par langue), dans l'ordre de la fiche.
SHOTS = [
    # Fiche refaite le 18/12/2026 après l'étude des concurrents et de leurs avis (Gestion de projet/Universal TV Cast/
    # etude-fiche-store-2026-12-18.md), validée par Guillaume : d'abord la polyvalence (tout au même endroit), puis les
    # vidéos des sites (1re attente du marché), puis toutes les télés ; la vidéothèque et l'Ambiance en bonus.
    ("05-bienvenue", AMBER, {
        "fr": "Web, NAS, PC, films libres…|tout au même endroit", "en": "Web, NAS, PC, free films…|all in one place",
        "es": "Web, NAS, PC, películas libres…|todo en un mismo lugar", "de": "Web, NAS, PC, freie Filme …|alles an einem Ort",
        "it": "Web, NAS, PC, film liberi…|tutto in un unico posto", "nl": "Web, NAS, pc, vrije films…|alles op één plek",
        "pt-BR": "Web, NAS, PC, filmes livres…|tudo num só lugar"}),
    ("08-navigateur", TEAL, {
        "fr": "Une vidéo sur un site ?|Un clic, elle est sur la télé", "en": "A video on a website?|One tap, it's on your TV",
        "es": "¿Un vídeo en una web?|Un toque y está en la tele", "de": "Ein Video auf einer Website?|Ein Tipp, und es läuft im TV",
        "it": "Un video su un sito?|Un tocco ed è sulla TV", "nl": "Een video op een site?|Eén tik en hij staat op tv",
        "pt-BR": "Um vídeo num site?|Um toque e está na TV"}),
    ("04-lecture", AMBER, {
        "fr": "Toutes les télés,|même sans Chromecast", "en": "Every TV,|even without Chromecast",
        "es": "Todas las teles,|incluso sin Chromecast", "de": "Jeder Fernseher,|auch ohne Chromecast",
        "it": "Tutte le TV,|anche senza Chromecast", "nl": "Elke tv,|ook zonder Chromecast",
        "pt-BR": "Todas as TVs,|mesmo sem Chromecast"}),
    ("01-accueil", TEAL, {
        "fr": "NAS, PC, films libres…|tout en affiches", "en": "NAS, PC, free films…|all as posters",
        "es": "NAS, PC, películas libres…|todo en carteles", "de": "NAS, PC, freie Filme …|alles als Poster",
        "it": "NAS, PC, film liberi…|tutto in locandine", "nl": "NAS, pc, vrije films…|alles als posters",
        "pt-BR": "NAS, PC, filmes livres…|tudo em pôsteres"}),
    # Retirées : « Une appli à tes couleurs » (12/12/2026) et la recherche (18/12/2026), pas des arguments d'achat.
    ("07-tele-ambiance", AMBER, {
        "fr": "Ta télé devient|un cadre vivant", "en": "Your TV becomes|a living frame",
        "es": "Tu tele se vuelve|un cuadro vivo", "de": "Dein Fernseher wird|zum lebendigen Bild",
        "it": "La tua TV diventa|un quadro vivo", "nl": "Je tv wordt|een levend schilderij",
        "pt-BR": "Sua TV vira|um quadro vivo"}),
]
# Bannière : la promesse sur une ligne, puis ce que l'appli envoie à la télé.
BANNER = {
    "fr": "Vidéos du web, NAS, photos", "en": "Web videos, NAS, photos", "es": "Vídeos web, NAS, fotos",
    "de": "Webvideos, NAS, Fotos", "it": "Video web, NAS, foto", "nl": "Webvideo's, NAS, foto's",
    "pt-BR": "Vídeos da web, NAS, fotos",
}


def glow(img, box, color, strength=0.55, blur=170):
    halo = Image.new("RGB", img.size, (0, 0, 0))
    ImageDraw.Draw(halo).ellipse(box, fill=tuple(round(c * strength) for c in color))
    return ImageChops.add(img, halo.filter(ImageFilter.GaussianBlur(blur)))


def headline(img, text, y0=110, size=92):
    draw = ImageDraw.Draw(img)
    first, second = text.split("|")
    for t, y, c in ((first, y0, WHITE), (second, y0 + size * 1.18, AMBER)):
        draw.text((W / 2, y), t, font=ios.fit(draw, t, size, W - 110), fill=c, anchor="mt")


def framed(img, shot, x, y, sw, sh, r):
    """Colle la capture aux coins arrondis, avec une ombre et un liseré."""
    shot = shot.resize((sw, sh), Image.LANCZOS)
    shadow = Image.new("L", img.size, 0)
    ImageDraw.Draw(shadow).rounded_rectangle((x, y + 20, x + sw, y + sh + 20), radius=r, fill=210)
    img.paste(Image.new("RGB", img.size, (0, 0, 0)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(30)))
    mask = Image.new("L", (sw, sh), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, sw - 1, sh - 1), radius=r, fill=255)
    img.paste(shot, (x, y), mask)
    ImageDraw.Draw(img).rounded_rectangle((x, y, x + sw - 1, y + sh - 1), radius=r, outline=(58, 62, 70), width=3)


def compose(raw: Path, color, text) -> Image.Image:
    img = Image.new("RGB", (W, H), NIGHT)
    shot = Image.open(raw).convert("RGB")
    if shot.width > shot.height:
        # L'écran de la télé (paysage) : grand, au milieu, posé sur un pied comme une télé.
        img = glow(img, (40, 650, W - 40, 1550), color, 0.6)
        headline(img, text)
        sw = W - 80
        sh = round(shot.height * sw / shot.width)
        x, y = 40, 380 + (H - 380 - sh - 60) // 2
        framed(img, shot, x, y, sw, sh, 22)
        draw = ImageDraw.Draw(img)
        draw.rounded_rectangle((W / 2 - 150, y + sh + 34, W / 2 + 150, y + sh + 50), radius=8, fill=(58, 62, 70))
        return img
    img = glow(img, (100, 650, W - 100, 1750), color)
    headline(img, text)
    sh = H - 420
    sw = round(shot.width * sh / shot.height)
    framed(img, shot, (W - sw) // 2, 380, sw, sh, 60)
    return img


def icon_tile(size):
    icon = Image.open(ICON).convert("RGB").resize((size, size), Image.LANCZOS)
    mask = Image.new("L", icon.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, size - 1, size - 1), radius=round(size * 0.22), fill=255)
    return icon, mask


def pill(img, cx, cy, text, dot, size=40):
    draw = ImageDraw.Draw(img)
    font = ImageFont.truetype(FONT_TEXT, size)
    w = draw.textlength(text, font=font) + size * 1.9
    h = size * 1.9
    x0, y0 = cx - w / 2, cy - h / 2
    draw.rounded_rectangle((x0, y0, x0 + w, y0 + h), radius=h / 2, fill=(26, 29, 35), outline=(58, 62, 70), width=3)
    rr = size * 0.22
    draw.ellipse((x0 + size * 0.7 - rr, cy - rr, x0 + size * 0.7 + rr, cy + rr), fill=dot)
    draw.text((x0 + size * 1.2, cy), text, font=font, fill=WHITE, anchor="lm")


def hero(lang) -> Image.Image:
    title, free = HERO[lang]
    img = Image.new("RGB", (W, H), NIGHT)
    img = glow(img, (130, 560, W - 130, 1350), AMBER, 0.45, 190)
    img = glow(img, (240, 900, W - 240, 1450), TEAL, 0.25, 190)
    headline(img, title, y0=170, size=124)
    s = 480
    icon, mask = icon_tile(s)
    ix, iy = (W - s) // 2, 560
    shadow = Image.new("L", (W, H), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((ix, iy + 24, ix + s, iy + s + 24), radius=round(s * 0.22), fill=220)
    img.paste(Image.new("RGB", (W, H), (0, 0, 0)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(34)))
    img.paste(icon, (ix, iy), mask)
    pills = PILLS[lang]
    draw = ImageDraw.Draw(img)
    for row, items in enumerate((pills[:2], pills[2:])):
        widths = [draw.textlength(t, font=ImageFont.truetype(FONT_TEXT, 40)) + 40 * 1.9 for t in items]
        gap = 24
        x = (W - sum(widths) - gap * (len(widths) - 1)) / 2
        for i, (t, w) in enumerate(zip(items, widths)):
            pill(img, round(x + w / 2), 1190 + row * 120, t, TEAL if (row + i) % 2 else AMBER)
            x += w + gap
    draw = ImageDraw.Draw(img)
    draw.text((W / 2, 1490), WORKS, font=ios.fit(draw, WORKS, 42, W - 130, FONT_TEXT), fill=MUTED, anchor="mt")
    draw.text((W / 2, 1700), free, font=ios.fit(draw, free, 48, W - 110, FONT_TEXT), fill=WHITE, anchor="mt")
    return img


def banner(lang) -> Image.Image:
    bw, bh = 1024, 500
    img = Image.new("RGB", (bw, bh), NIGHT)
    img = glow(img, (40, 60, 420, 440), AMBER, 0.5, 90)
    img = glow(img, (600, 120, 1100, 520), TEAL, 0.22, 110)
    draw = ImageDraw.Draw(img)
    # Les ondes du logo, en grand, comme sur la bannière d'origine.
    for r in (250, 350, 450):
        draw.arc((1010 - r, 560 - r, 1010 + r, 560 + r), 180, 270, fill=(40, 52, 56), width=10)
    s = 250
    icon, mask = icon_tile(s)
    sx, sy = 70, (bh - s) // 2
    shadow = Image.new("L", (bw, bh), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((sx, sy + 16, sx + s, sy + s + 16), radius=55, fill=220)
    img.paste(Image.new("RGB", (bw, bh), (0, 0, 0)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(22)))
    img.paste(icon, (sx, sy), mask)
    draw = ImageDraw.Draw(img)
    x = 370
    width = bw - x - 40
    nom = ImageFont.truetype(FONT, 124)
    draw.text((x - 4, 118), "Tivi", font=nom, fill=WHITE)
    draw.text((x - 4 + draw.textlength("Tivi", font=nom), 118), "cast", font=nom, fill=AMBER)
    title = HERO[lang][0].replace("|", " ")
    draw.text((x, 282), title, font=ios.fit(draw, title, 52, width), fill=AMBER)
    sub = BANNER[lang]
    draw.text((x, 356), sub, font=ios.fit(draw, sub, 36, width, FONT_TEXT), fill=WHITE)
    draw.text((x, 410), WORKS, font=ios.fit(draw, WORKS, 28, width, FONT_TEXT), fill=MUTED)
    return img


def main():
    for lang, locale in LANGS.items():
        out = OUT / locale / "phoneScreenshots"
        out.mkdir(parents=True, exist_ok=True)
        for old in out.glob("*.png"):
            old.unlink()
        banner(lang).save(OUT / locale / "featureGraphic.png", optimize=True)
        hero(lang).save(out / "01.png", optimize=True)
        n = 1
        for scene, color, texts in SHOTS:
            raw = RAW / locale / f"{scene}.png"
            if not raw.exists():
                print(f"  {locale} : capture manquante {raw.name}")
                continue
            n += 1
            compose(raw, color, texts[lang]).save(out / f"{n:02d}.png", optimize=True)
        print(locale, n, "captures + bannière")


if __name__ == "__main__":
    main()
