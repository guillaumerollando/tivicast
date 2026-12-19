#!/usr/bin/env python3
"""Captures de la fiche App Store (iPhone 6,9", 1320 × 2868), mises en forme dans le style de l'appli.

    python3 tools/store_captures_ios.py <dossier des captures brutes>

Le dossier vient de l'artefact « fiche » du build iOS (mode fiche) : <langue>/<scène>.png.
Écrit store/screenshots-ios/<locale App Store>/NN.png : une image d'accroche, puis les vraies captures réduites sous
une phrase d'accroche (2 lignes, la 2e en ambre), sur le fond nuit de l'appli avec une lueur ambre ou sarcelle.
Standard du studio : ~/Dev/Gestion de projet/standard-fiches-store.md.
"""
import sys
from pathlib import Path

from PIL import Image, ImageChops, ImageDraw, ImageFilter, ImageFont

ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "store" / "screenshots-ios"
W, H = 1320, 2868
NIGHT = (15, 17, 21)
AMBER = (255, 184, 107)
TEAL = (125, 211, 200)
WHITE = (236, 231, 225)
MUTED = (189, 182, 173)
FONT = str(ROOT / "core/src/main/res/font/inter_display_extrabold.otf")
FONT_TEXT = str(ROOT / "core/src/main/res/font/inter_semibold.otf")

# Langue des captures brutes → langue de la fiche App Store.
LOCALES = {"en": "en-US", "fr": "fr-FR", "es": "es-ES", "de": "de-DE", "it": "it", "nl": "nl-NL", "pt-BR": "pt-BR"}

# (scène, lueur, accroche « ligne 1|ligne 2 » par langue)
SHOTS = [
    # Même ordre et mêmes titres que la fiche Google Play validée par Guillaume le 18/12/2026 (etude-fiche-store-2026-12-18.md) :
    # d'abord la polyvalence, puis les vidéos des sites, puis toutes les télés.
    ("0-accueil", AMBER, {
        "fr": "Web, NAS, PC, films libres…|tout au même endroit", "en": "Web, NAS, PC, free films…|all in one place",
        "es": "Web, NAS, PC, películas libres…|todo en un mismo lugar", "de": "Web, NAS, PC, freie Filme …|alles an einem Ort",
        "it": "Web, NAS, PC, film liberi…|tutto in un unico posto", "nl": "Web, NAS, pc, vrije films…|alles op één plek",
        "pt-BR": "Web, NAS, PC, filmes livres…|tudo num só lugar"}),
    ("2-navigateur", TEAL, {
        "fr": "Une vidéo sur un site ?|Un clic, elle est sur la télé", "en": "A video on a website?|One tap, it's on your TV",
        "es": "¿Un vídeo en una web?|Un toque y está en la tele", "de": "Ein Video auf einer Website?|Ein Tipp, und es läuft im TV",
        "it": "Un video su un sito?|Un tocco ed è sulla TV", "nl": "Een video op een site?|Eén tik en hij staat op tv",
        "pt-BR": "Um vídeo num site?|Um toque e está na TV"}),
    ("5-teles", AMBER, {
        "fr": "Toutes les télés,|même sans Chromecast", "en": "Every TV,|even without Chromecast",
        "es": "Todas las teles,|incluso sin Chromecast", "de": "Jeder Fernseher,|auch ohne Chromecast",
        "it": "Tutte le TV,|anche senza Chromecast", "nl": "Elke tv,|ook zonder Chromecast",
        "pt-BR": "Todas as TVs,|mesmo sem Chromecast"}),
    ("4-reseau", TEAL, {
        "en": "Your NAS|on the big screen", "fr": "Ton NAS|sur grand écran",
        "es": "Tu NAS|en pantalla grande", "de": "Dein NAS auf dem|großen Bildschirm",
        "it": "Il tuo NAS|sul grande schermo", "nl": "Je NAS op het|grote scherm",
        "pt-BR": "Seu NAS|na tela grande"}),
    ("1-telecommande", AMBER, {
        "en": "Your phone becomes|the remote", "fr": "Ton téléphone devient|la télécommande",
        "es": "Tu móvil se convierte|en el mando", "de": "Dein Handy wird|zur Fernbedienung",
        "it": "Il telefono diventa|il telecomando", "nl": "Je telefoon wordt|de afstandsbediening",
        "pt-BR": "Seu celular vira|o controle remoto"}),
]

HERO = {
    "en": ("Your TV,|unlocked", "No ads · No account · Open source"),
    "fr": ("Ta télé,|enfin libre", "Sans pub · Sans compte · Open source"),
    "es": ("Tu tele,|por fin libre", "Sin anuncios · Sin cuenta · Código abierto"),
    "de": ("Dein Fernseher,|endlich frei", "Ohne Werbung · Ohne Konto · Open Source"),
    "it": ("La tua TV,|finalmente libera", "Senza pubblicità · Senza account · Open source"),
    "nl": ("Je tv,|eindelijk vrij", "Geen reclame · Geen account · Open source"),
    "pt-BR": ("Sua TV,|enfim livre", "Sem anúncios · Sem conta · Código aberto"),
}
PILLS = {
    "en": ["Web videos", "NAS", "Free films", "Photos"], "fr": ["Vidéos du web", "NAS", "Films libres", "Photos"],
    "es": ["Vídeos web", "NAS", "Películas libres", "Fotos"], "de": ["Webvideos", "NAS", "Freie Filme", "Fotos"],
    "it": ["Video web", "NAS", "Film liberi", "Foto"], "nl": ["Webvideo's", "NAS", "Vrije films", "Foto's"],
    "pt-BR": ["Vídeos da web", "NAS", "Filmes livres", "Fotos"],
}
WORKS = "DLNA · UPnP · Google Cast"


def fit(draw, text, size, width, path=FONT):
    while draw.textlength(text, font=ImageFont.truetype(path, size)) > width:
        size -= 2
    return ImageFont.truetype(path, size)


def glow(img, box, color, strength=0.55, blur=200):
    halo = Image.new("RGB", (W, H), (0, 0, 0))
    ImageDraw.Draw(halo).ellipse(box, fill=tuple(round(c * strength) for c in color))
    return ImageChops.add(img, halo.filter(ImageFilter.GaussianBlur(blur)))


def headline(img, text, y0=150, size=118):
    draw = ImageDraw.Draw(img)
    first, second = text.split("|")
    for t, y, c in ((first, y0, WHITE), (second, y0 + size * 1.18, AMBER)):
        draw.text((W / 2, y), t, font=fit(draw, t, size, W - 140), fill=c, anchor="mt")


def compose(raw: Path, color, text) -> Image.Image:
    img = Image.new("RGB", (W, H), NIGHT)
    img = glow(img, (120, 900, W - 120, 2500), color)
    headline(img, text)
    shot = Image.open(raw).convert("RGB")
    sh = H - 560
    sw = round(shot.width * sh / shot.height)
    shot = shot.resize((sw, sh), Image.LANCZOS)
    x, y = (W - sw) // 2, 500
    r = 90
    shadow = Image.new("L", (W, H), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((x, y + 24, x + sw, y + sh + 24), radius=r, fill=210)
    img.paste(Image.new("RGB", (W, H), (0, 0, 0)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(36)))
    mask = Image.new("L", (sw, sh), 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, sw - 1, sh - 1), radius=r, fill=255)
    img.paste(shot, (x, y), mask)
    ImageDraw.Draw(img).rounded_rectangle((x, y, x + sw - 1, y + sh - 1), radius=r, outline=(58, 62, 70), width=4)
    return img


def pill(img, cx, cy, text, dot, size=50):
    draw = ImageDraw.Draw(img)
    font = ImageFont.truetype(FONT_TEXT, size)
    w = draw.textlength(text, font=font) + size * 1.9
    h = size * 1.9
    x0, y0 = cx - w / 2, cy - h / 2
    draw.rounded_rectangle((x0, y0, x0 + w, y0 + h), radius=h / 2, fill=(26, 29, 35), outline=(58, 62, 70), width=3)
    rr = size * 0.22
    draw.ellipse((x0 + size * 0.7 - rr, cy - rr, x0 + size * 0.7 + rr, cy + rr), fill=dot)
    draw.text((x0 + size * 1.2, cy), text, font=font, fill=WHITE, anchor="lm")
    return w


def hero(lang) -> Image.Image:
    title, free = HERO[lang]
    img = Image.new("RGB", (W, H), NIGHT)
    img = glow(img, (160, 900, W - 160, 2000), AMBER, 0.45, 220)
    img = glow(img, (300, 1300, W - 300, 2100), TEAL, 0.25, 220)
    headline(img, title, y0=260, size=150)
    # L'icône de l'appli, en grand, au centre.
    icon = Image.open(ROOT / "ios/TVCast/Assets.xcassets/AppIcon.appiconset/icon-1024.png").convert("RGB").resize((620, 620), Image.LANCZOS)
    mask = Image.new("L", icon.size, 0)
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, 619, 619), radius=140, fill=255)
    ix, iy = (W - 620) // 2, 860
    shadow = Image.new("L", (W, H), 0)
    ImageDraw.Draw(shadow).rounded_rectangle((ix, iy + 30, ix + 620, iy + 650), radius=140, fill=220)
    img.paste(Image.new("RGB", (W, H), (0, 0, 0)), (0, 0), shadow.filter(ImageFilter.GaussianBlur(40)))
    img.paste(icon, (ix, iy), mask)
    # Les points forts, en pastilles sur deux rangées.
    pills = PILLS[lang]
    draw = ImageDraw.Draw(img)
    for row, items in enumerate((pills[:2], pills[2:])):
        widths = [draw.textlength(t, font=ImageFont.truetype(FONT_TEXT, 50)) + 50 * 1.9 for t in items]
        gap = 30
        x = (W - sum(widths) - gap * (len(widths) - 1)) / 2
        for i, (t, w) in enumerate(zip(items, widths)):
            pill(img, round(x + w / 2), 1700 + row * 150, t, TEAL if (row + i) % 2 else AMBER)
            x += w + gap
    draw = ImageDraw.Draw(img)
    draw.text((W / 2, 2080), WORKS, font=fit(draw, WORKS, 52, W - 160, FONT_TEXT), fill=MUTED, anchor="mt")
    draw.text((W / 2, 2330), free, font=fit(draw, free, 60, W - 140, FONT_TEXT), fill=WHITE, anchor="mt")
    return img


def main():
    src = Path(sys.argv[1])
    for lang, locale in LOCALES.items():
        out = OUT / locale
        out.mkdir(parents=True, exist_ok=True)
        for old in out.glob("*.png"):
            old.unlink()
        hero(lang).save(out / "01.png", optimize=True)
        for n, (scene, color, texts) in enumerate(SHOTS, start=2):
            raw = src / lang / f"{scene}.png"
            if raw.exists():
                compose(raw, color, texts[lang]).save(out / f"0{n}.png", optimize=True)
        print(locale, len(list(out.glob("*.png"))), "images")


if __name__ == "__main__":
    main()
