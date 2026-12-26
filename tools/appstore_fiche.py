#!/usr/bin/env python3
"""Fiche App Store de Tivicast par l'API App Store Connect (clé dans ~/Dev/Utils/apple/).

  python3 tools/appstore_fiche.py textes      # store/metadata/ios/<langue>/ → nom, sous-titre, description, mots-clés…
  python3 tools/appstore_fiche.py reglages    # version, catégories, copyright, classification, prix gratuit, pays
  python3 tools/appstore_fiche.py captures    # store/screenshots-ios/<locale>/ → captures iPhone 6,9"
  python3 tools/appstore_fiche.py build 8     # rattache ce build (déjà traité par Apple) à la version modifiable
  python3 tools/appstore_fiche.py revue       # store/metadata/ios/review_notes.txt → notes pour l'examinateur
  python3 tools/appstore_fiche.py annule      # annule une version acceptée mais jamais sortie
  python3 tools/appstore_fiche.py envoi       # version + achats prêts → examen d'Apple (sortie manuelle)
  python3 tools/appstore_fiche.py etat        # ce qui est rempli

Les fichiers texte suivent le format de fastlane deliver : name, subtitle, promotional_text, description, keywords.
"""
import json, os, sys, time, urllib.error, urllib.request

import jwt  # PyJWT

APP_ID = "6844310720"
VERSION = "1.2.2"  # même numéro qu'Android ; remplace la 1.0.0 acceptée le 09/12, jamais sortie
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
META = os.path.join(ROOT, "store", "metadata", "ios")
SITE = "https://rollandostudio.com/universal-tv-cast/"
PRIVACY = {"fr-FR": SITE + "confidentialite"}

env = {}
for line in open(os.path.expanduser("~/Dev/Utils/apple/app-store-connect-api.env")):
    if "=" in line and not line.startswith("#"):
        k, v = line.strip().split("=", 1)
        env[k] = v
KEY = open(os.path.expanduser(env["ASC_KEY_PATH"])).read()


def call(method, path, body=None):
    now = int(time.time())
    tok = jwt.encode({"iss": env["ASC_ISSUER_ID"], "iat": now, "exp": now + 600, "aud": "appstoreconnect-v1"},
                     KEY, algorithm="ES256", headers={"kid": env["ASC_KEY_ID"], "typ": "JWT"})
    req = urllib.request.Request("https://api.appstoreconnect.apple.com" + path, method=method,
                                 data=json.dumps(body).encode() if body is not None else None,
                                 headers={"Authorization": "Bearer " + tok, "Content-Type": "application/json"})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        detail = e.read().decode()
        raise SystemExit(f"{method} {path} → {e.code}\n{detail[:1500]}")


def read(loc, name):
    p = os.path.join(META, loc, name)
    return open(p, encoding="utf-8").read().strip() if os.path.exists(p) else None


def app_info():
    return call("GET", f"/v1/apps/{APP_ID}/appInfos")["data"][0]["id"]


def version():
    vs = call("GET", f"/v1/apps/{APP_ID}/appStoreVersions?filter[platform]=IOS")["data"]
    editable = [v for v in vs if v["attributes"]["appStoreState"] in ("PREPARE_FOR_SUBMISSION", "DEVELOPER_REJECTED", "REJECTED", "METADATA_REJECTED")]
    return editable[0]


def deja_sortie():
    vs = call("GET", f"/v1/apps/{APP_ID}/appStoreVersions?filter[platform]=IOS")["data"]
    return any(v["attributes"]["appStoreState"] in ("READY_FOR_SALE", "REMOVED_FROM_SALE", "DEVELOPER_REMOVED_FROM_SALE",
               "REPLACED_WITH_NEW_VERSION") for v in vs)


def build(numero):
    v = version()
    bs = call("GET", f"/v1/builds?filter[app]={APP_ID}&filter[version]={numero}&filter[preReleaseVersion.version]={VERSION}")["data"]
    if not bs:
        raise SystemExit(f"build {numero} de la {VERSION} introuvable")
    b = bs[0]
    if b["attributes"]["processingState"] != "VALID":
        raise SystemExit(f"build {numero} : {b['attributes']['processingState']}")
    call("PATCH", f"/v1/appStoreVersions/{v['id']}/relationships/build", {"data": {"type": "builds", "id": b["id"]}})
    print("version", v["attributes"]["versionString"], "← build", numero)


def revue():
    v = version()
    notes = read("", "review_notes.txt")
    d = call("GET", f"/v1/appStoreVersions/{v['id']}/appStoreReviewDetail")
    if d.get("data"):
        call("PATCH", f"/v1/appStoreReviewDetails/{d['data']['id']}", {"data": {"type": "appStoreReviewDetails",
             "id": d["data"]["id"], "attributes": {"notes": notes, "demoAccountRequired": False}}})
    else:
        raise SystemExit("pas de coordonnées de revue sur cette version : les remplir une fois sur le web")
    print("notes de revue :", len(notes), "caractères")


def textes():
    info = app_info()
    v = version()
    have_info = {l["attributes"]["locale"]: l["id"] for l in call("GET", f"/v1/appInfos/{info}/appInfoLocalizations")["data"]}
    have_ver = {l["attributes"]["locale"]: l["id"] for l in call("GET", f"/v1/appStoreVersions/{v['id']}/appStoreVersionLocalizations")["data"]}
    for loc in sorted(os.listdir(META)):
        if not os.path.isdir(os.path.join(META, loc)):
            continue  # review_notes.txt
        a = {"name": read(loc, "name.txt"), "subtitle": read(loc, "subtitle.txt"),
             "privacyPolicyUrl": PRIVACY.get(loc, SITE + "privacy")}
        if loc in have_info:
            call("PATCH", f"/v1/appInfoLocalizations/{have_info[loc]}",
                 {"data": {"type": "appInfoLocalizations", "id": have_info[loc], "attributes": a}})
        else:
            call("POST", "/v1/appInfoLocalizations", {"data": {"type": "appInfoLocalizations",
                 "attributes": dict(a, locale=loc),
                 "relationships": {"appInfo": {"data": {"type": "appInfos", "id": info}}}}})
        # Une nouvelle langue de l'appli crée aussi celle de la version : on relit.
        if loc not in have_ver:
            have_ver = {l["attributes"]["locale"]: l["id"] for l in call("GET", f"/v1/appStoreVersions/{v['id']}/appStoreVersionLocalizations")["data"]}
        b = {"description": read(loc, "description.txt"), "keywords": read(loc, "keywords.txt"),
             "promotionalText": read(loc, "promotional_text.txt"), "supportUrl": SITE, "marketingUrl": SITE}
        # « Nouveautés » : refusé par Apple sur la toute première version publiée (la 1.0.0 n'est jamais sortie).
        if read(loc, "release_notes.txt") and deja_sortie():
            b["whatsNew"] = read(loc, "release_notes.txt")
        if loc in have_ver:
            call("PATCH", f"/v1/appStoreVersionLocalizations/{have_ver[loc]}",
                 {"data": {"type": "appStoreVersionLocalizations", "id": have_ver[loc], "attributes": b}})
        else:
            call("POST", "/v1/appStoreVersionLocalizations", {"data": {"type": "appStoreVersionLocalizations",
                 "attributes": dict(b, locale=loc),
                 "relationships": {"appStoreVersion": {"data": {"type": "appStoreVersions", "id": v["id"]}}}}})
        print("textes", loc, "ok")


def reglages():
    info = app_info()
    v = version()
    call("PATCH", f"/v1/appStoreVersions/{v['id']}", {"data": {"type": "appStoreVersions", "id": v["id"],
         "attributes": {"versionString": VERSION, "copyright": "2026 Rollando Studio"}}})
    call("PATCH", f"/v1/appInfos/{info}", {"data": {"type": "appInfos", "id": info, "relationships": {
        "primaryCategory": {"data": {"type": "appCategories", "id": "PHOTO_AND_VIDEO"}},
        "secondaryCategory": {"data": {"type": "appCategories", "id": "ENTERTAINMENT"}}}}})
    print("version", VERSION, "catégories, copyright ok")


def captures():
    """store/screenshots-ios/<locale>/NN.png → captures iPhone 6,9" de la fiche (remplace celles déjà en ligne)."""
    import hashlib
    v = version()
    locs = {l["attributes"]["locale"]: l["id"] for l in call("GET", f"/v1/appStoreVersions/{v['id']}/appStoreVersionLocalizations")["data"]}
    src = os.path.join(ROOT, "store", "screenshots-ios")
    for loc in sorted(os.listdir(src)):
        if loc not in locs:
            continue
        sets = call("GET", f"/v1/appStoreVersionLocalizations/{locs[loc]}/appScreenshotSets")["data"]
        s = next((x for x in sets if x["attributes"]["screenshotDisplayType"] == "APP_IPHONE_67"), None)
        if s is None:
            s = call("POST", "/v1/appScreenshotSets", {"data": {"type": "appScreenshotSets",
                     "attributes": {"screenshotDisplayType": "APP_IPHONE_67"},
                     "relationships": {"appStoreVersionLocalization": {"data": {"type": "appStoreVersionLocalizations", "id": locs[loc]}}}}})["data"]
        for old in call("GET", f"/v1/appScreenshotSets/{s['id']}/appScreenshots")["data"]:
            call("DELETE", f"/v1/appScreenshots/{old['id']}")
        for name in sorted(os.listdir(os.path.join(src, loc))):
            path = os.path.join(src, loc, name)
            data = open(path, "rb").read()
            shot = call("POST", "/v1/appScreenshots", {"data": {"type": "appScreenshots",
                        "attributes": {"fileName": name, "fileSize": len(data)},
                        "relationships": {"appScreenshotSet": {"data": {"type": "appScreenshotSets", "id": s["id"]}}}}})["data"]
            for op in shot["attributes"]["uploadOperations"]:
                part = data[op["offset"]:op["offset"] + op["length"]]
                req = urllib.request.Request(op["url"], data=part, method=op["method"],
                                             headers={h["name"]: h["value"] for h in op["requestHeaders"]})
                urllib.request.urlopen(req, timeout=120).read()
            call("PATCH", f"/v1/appScreenshots/{shot['id']}", {"data": {"type": "appScreenshots", "id": shot["id"],
                 "attributes": {"uploaded": True, "sourceFileChecksum": hashlib.md5(data).hexdigest()}}})
        print("captures", loc, len(os.listdir(os.path.join(src, loc))))


def annule():
    """Annule une version acceptée mais jamais sortie (PENDING_DEVELOPER_RELEASE) ; elle redevient modifiable. Définitif."""
    vs = call("GET", f"/v1/apps/{APP_ID}/appStoreVersions?filter[platform]=IOS")["data"]
    v = next(v for v in vs if v["attributes"]["appStoreState"] == "PENDING_DEVELOPER_RELEASE")
    call("DELETE", f"/v1/appStoreVersionSubmissions/{v['id']}")
    print("annulée :", v["attributes"]["versionString"])


def envoi():
    """Version et achats prêts → examen d'Apple, en un seul envoi. La sortie reste manuelle."""
    v = version()
    if v["attributes"]["releaseType"] != "MANUAL":
        raise SystemExit("la sortie n'est pas manuelle : à régler avant l'envoi")
    items = [("appStoreVersion", "appStoreVersions", v["id"])]
    for p in call("GET", f"/v1/apps/{APP_ID}/inAppPurchasesV2")["data"]:
        if p["attributes"]["state"] == "READY_TO_SUBMIT":
            for x in call("GET", f"/v2/inAppPurchases/{p['id']}/versions")["data"]:
                if x["attributes"]["state"] == "PREPARE_FOR_SUBMISSION":
                    items.append(("inAppPurchaseVersion", "inAppPurchaseVersions", x["id"]))
    old = call("GET", f"/v1/reviewSubmissions?filter[app]={APP_ID}&filter[platform]=IOS&filter[state]=READY_FOR_REVIEW")["data"]
    s = old[0] if old else call("POST", "/v1/reviewSubmissions", {"data": {"type": "reviewSubmissions",
        "attributes": {"platform": "IOS"}, "relationships": {"app": {"data": {"type": "apps", "id": APP_ID}}}}})["data"]
    if old and call("GET", f"/v1/reviewSubmissions/{s['id']}/items")["data"]:
        raise SystemExit(f"un envoi déjà commencé contient des éléments : {s['id']}")
    for rel, typ, i in items:
        call("POST", "/v1/reviewSubmissionItems", {"data": {"type": "reviewSubmissionItems", "relationships": {
            "reviewSubmission": {"data": {"type": "reviewSubmissions", "id": s["id"]}}, rel: {"data": {"type": typ, "id": i}}}}})
        print("ajouté :", rel)
    r = call("PATCH", f"/v1/reviewSubmissions/{s['id']}", {"data": {"type": "reviewSubmissions", "id": s["id"], "attributes": {"submitted": True}}})
    print("envoyé :", r["data"]["attributes"]["state"])


def etat():
    info = app_info()
    v = version()
    print("version", v["attributes"]["versionString"], v["attributes"]["appStoreState"])
    for l in call("GET", f"/v1/appInfos/{info}/appInfoLocalizations")["data"]:
        a = l["attributes"]
        print(" info", a["locale"], "|", a["name"], "|", a["subtitle"], "|", a["privacyPolicyUrl"])
    for l in call("GET", f"/v1/appStoreVersions/{v['id']}/appStoreVersionLocalizations")["data"]:
        a = l["attributes"]
        print(" version", a["locale"], len(a["description"] or ""), "car.,", a["keywords"])


if __name__ == "__main__":
    {"textes": textes, "reglages": reglages, "captures": captures, "etat": etat, "build": build, "revue": revue,
     "annule": annule, "envoi": envoi}[
        sys.argv[1] if len(sys.argv) > 1 else "etat"](*sys.argv[2:])
