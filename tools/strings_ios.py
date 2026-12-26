#!/usr/bin/env python3
"""Génère ios/TVCast/Localizable.xcstrings (appli iPhone) depuis les mêmes textes que l'appli Android.

Sources : le tableau S / PLURALS de tools/strings.py (7 langues), tools/i18n/*.json (16 autres langues), et
tools/i18n-ios.json pour les quelques textes propres à l'iPhone. Seules les clés utilisées par le code Swift
(tr("clé") ou trp("clé", n)) sont écrites. Ne pas modifier le fichier généré à la main.
"""
import glob, json, os, re

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..")

# Tableau des textes Android, sans lancer l'écriture des strings.xml.
src = open(os.path.join(HERE, "strings.py"), encoding="utf-8").read()
ns = {}
exec(src[: src.index("def esc")], ns)
S, PLURALS, LANGS = ns["S"], ns["PLURALS"], ns["LANGS"]

# Qualificatifs Android → langues Apple.
APPLE = {"pt-rBR": "pt-BR", "in": "id", "zh-rCN": "zh-Hans", "zh-rTW": "zh-Hant"}
def apple(q):
    return APPLE.get(q, q)

def fmt(s):
    """Formats Android → iOS : %1$s → %1$@, %s → %@ ; apostrophes échappées d'Android retirées."""
    s = re.sub(r"%(\d+\$)?s", lambda m: "%" + (m.group(1) or "") + "@", s)
    return s.replace("\\'", "'").replace('\\"', '"')

# Clés utilisées par le code Swift.
used = set()
for f in [f for f in glob.glob(os.path.join(ROOT, "ios", "**", "*.swift"), recursive=True) if "/.build/" not in f]:
    used |= set(re.findall(r'\btrp?\(\s*"([a-z0-9_]+)"', open(f, encoding="utf-8").read()))

strings = {}  # clé → {langue: texte}
plurals = {}  # clé → {langue: {quantité: texte}}
for i, lang in enumerate(LANGS):
    a = apple(lang)
    for k, v in S.items():
        strings.setdefault(k, {})[a] = fmt(v[i])
    for k, v in PLURALS.items():
        one, other = v[i]
        plurals.setdefault(k, {})[a] = {"one": fmt(one), "other": fmt(other)}
for f in sorted(glob.glob(os.path.join(HERE, "i18n", "*.json"))):
    q = os.path.basename(f)[:-5]
    if q == "source":
        continue
    data = json.load(open(f, encoding="utf-8"))
    for k, t in data.get("strings", {}).items():
        if t and k in S:
            strings[k][apple(q)] = fmt(t)
    for k, qs in data.get("plurals", {}).items():
        if qs and k in PLURALS:
            plurals[k][apple(q)] = {qq: fmt(tt) for qq, tt in qs.items()}
# Textes propres à l'iPhone (7 langues ; les autres retombent sur l'anglais) et textes de l'Info.plist.
ios_extra = json.load(open(os.path.join(HERE, "i18n-ios.json"), encoding="utf-8"))
for k, by_lang in ios_extra.get("strings", {}).items():
    strings[k] = {apple(l): fmt(t) for l, t in by_lang.items()}

missing = sorted(k for k in used if k not in strings and k not in plurals)
# Familles de textes dont la clé est composée dans le code (« viz_ » + nom du visualiseur) : toutes reprises.
used |= {k for k in list(strings) + list(plurals) if k.startswith(("viz_",))}
# Clés choisies par une condition (tr(on ? "a" : "b")) ou rangées dans une liste : toute chaîne du code Swift qui est
# une clé de texte connue est gardée aussi.
for f in [f for f in glob.glob(os.path.join(ROOT, "ios", "**", "*.swift"), recursive=True) if "/.build/" not in f]:
    for k in re.findall(r'"([a-z][a-z0-9_]+)"', open(f, encoding="utf-8").read()):
        if k in strings or k in plurals:
            used.add(k)
if missing:
    raise SystemExit("Clés utilisées par l'iPhone mais absentes des textes : " + ", ".join(missing))

ALL = sorted({l for v in strings.values() for l in v})
out = {"sourceLanguage": "en", "version": "1.0", "strings": {}}
for k in sorted(used):
    locs = {}
    if k in plurals:
        for lang, qs in plurals[k].items():
            locs[lang] = {"variations": {"plural": {q: {"stringUnit": {"state": "translated", "value": t}} for q, t in qs.items()}}}
    else:
        # Langue sans traduction : l'anglais (sinon l'iPhone afficherait le nom de la clé).
        for lang, t in {**{l: strings[k]["en"] for l in ALL}, **strings[k]}.items():
            locs[lang] = {"stringUnit": {"state": "translated", "value": t}}
    out["strings"][k] = {"extractionState": "manual", "localizations": locs}

dest = os.path.join(ROOT, "ios", "TVCast", "Localizable.xcstrings")
with open(dest, "w", encoding="utf-8") as fh:
    json.dump(out, fh, ensure_ascii=False, indent=2, sort_keys=True)
    fh.write("\n")
plist = {"sourceLanguage": "en", "version": "1.0", "strings": {}}
for k, by_lang in ios_extra.get("infoplist", {}).items():
    plist["strings"][k] = {"extractionState": "manual", "localizations": {
        apple(l): {"stringUnit": {"state": "translated", "value": t}} for l, t in by_lang.items()}}
with open(os.path.join(ROOT, "ios", "TVCast", "InfoPlist.xcstrings"), "w", encoding="utf-8") as fh:
    json.dump(plist, fh, ensure_ascii=False, indent=2, sort_keys=True)
    fh.write("\n")
langs = {l for v in out["strings"].values() for l in v["localizations"]}
print(f"{len(out['strings'])} textes x {len(langs)} langues → ios/TVCast/Localizable.xcstrings")
