#!/usr/bin/env python3
"""
Faux NAS (serveur multimédia DLNA) pour tester la vidéothèque de Tivicast sans vrai NAS.

  python3 -I fakenas.py <clip.mp4> [port]

- Annonce « Faux NAS » sur le Wi-Fi (SSDP) : l'appli le trouve toute seule dans Réseau. Sinon, l'ajouter à la main
  avec l'adresse du PC et le port (8200 par défaut).
- Une soixantaine de films (vrais titres, noms de fichiers variés), des séries (dont des dossiers « Saison 1 »),
  des vidéos perso (attendues dans « Autres vidéos »), et des pièges à ignorer (@eaDir, #recycle, sample, trailer).
- Toutes les vidéos renvoient le même clip [clip.mp4] (lecture par morceaux acceptée) ; tailles et durées annoncées
  sont celles de vrais films (pour passer les filtres « vraie vidéo »).
"""
import html, os, random, re, socket, struct, sys, threading, time, urllib.parse
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

CLIP = sys.argv[1]
PORT = int(sys.argv[2]) if len(sys.argv) > 2 else 8200
UUID = "uuid:4f4b2a10-fa4e-4e55-9a5f-7a6b2c1d0e99"
NAME = os.environ.get("FAKE_NAME", "Faux NAS")  # FAKE_NAME : nom affiché (captures des stores)


def lan_ip():
    s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM)
    try:
        s.connect(("192.168.1.1", 9)); return s.getsockname()[0]
    finally:
        s.close()


IP = lan_ip()
BASE = f"http://{IP}:{PORT}"

FILMS = """Inception (2010)|Interstellar.2014.1080p.BluRay.x264|The Dark Knight (2008)|Dune.Part.Two.2024.2160p.WEB-DL.x265
Dune (2021)|Blade Runner 2049 (2017)|Mad.Max.Fury.Road.2015.1080p|Parasite (2019)|Le Fabuleux Destin d'Amélie Poulain (2001)
Intouchables (2011)|La La Land (2016)|Whiplash.2014.720p|The Matrix (1999)|Pulp Fiction (1994)|Fight Club (1999)
Forrest.Gump.1994.MULTi.1080p|The Shawshank Redemption (1994)|Gladiator (2000)|Le Seigneur des anneaux - La Communauté de l'anneau (2001)
The Grand Budapest Hotel (2014)|Spirited.Away.2001.1080p|Le Voyage de Chihiro (2001)|Your Name (2016)|Coco (2017)
Up (2009)|Ratatouille (2007)|WALL-E (2008)|Toy.Story.1995|Inside Out (2015)|The Lion King (1994)|Avatar (2009)
Oppenheimer.2023.2160p.WEB|Barbie (2023)|Everything Everywhere All at Once (2022)|Top Gun Maverick (2022)|Arrival (2016)
The Social Network (2010)|Joker (2019)|Get Out (2017)|Knives.Out.2019.1080p|The Prestige (2006)|Memento (2000)
Gravity (2013)|The Martian (2015)|Alien (1979)|Jurassic Park (1993)|Back.to.the.Future.1985|Indiana Jones and the Last Crusade (1989)
Les Intouchables (2011)|OSS 117 - Le Caire nid d'espions (2006)|Le Dîner de cons (1998)|Bienvenue chez les Ch'tis (2008)
La Haine (1995)|Le Grand Bleu (1988)|Léon (1994)|Drive.2011.1080p|Her (2013)|No Country for Old Men (2007)
The Revenant (2015)|1917 (2019)|Dunkirk (2017)|Heat (1995)""".replace("\n", "|").split("|")

SERIES = {
    "Breaking Bad": {"Saison 1": [f"Breaking.Bad.S01E{e:02d}.1080p" for e in range(1, 8)],
                     "Saison 2": [f"Breaking.Bad.S02E{e:02d}.1080p" for e in range(1, 4)]},
    "Stranger Things": {"Season 1": [f"Stranger Things S01E{e:02d}" for e in range(1, 6)]},
    "The Office": {"": [f"The.Office.US.S01E{e:02d}" for e in range(1, 7)]},
    "Game of Thrones": {"Saison 1": [f"Game.of.Thrones.S01E{e:02d}.MULTi" for e in range(1, 4)]},
    "Le Bureau des légendes": {"Saison 1": [f"Le.Bureau.des.Legendes.S01E{e:02d}" for e in range(1, 3)]},
    "The Mandalorian": {"Season 1": [f"The Mandalorian S01E{e:02d}" for e in range(1, 4)]},
}
# FAKE_STORE=1 : seulement des films libres (Blender Foundation, CC BY), pour les captures du Play Store : aucune
# marque ni œuvre protégée à l'écran.
if os.environ.get("FAKE_STORE"):
    # Titres que l'annuaire reconnaît sans erreur. Courts (moins de 15 min : l'appli les écarterait comme des extraits) :
    # le NAS n'annonce pas leur durée, l'appli prend celle de l'annuaire.
    STORE_DUR = {"Big Buck Bunny (2008)": "0:09:56", "Sintel (2010)": "0:14:48", "Tears of Steel (2012)": "0:12:14",
                 "Elephants Dream (2006)": "0:10:54", "Cosmos Laundromat (2015)": "0:12:10", "Sprite Fright (2021)": "0:10:29",
                 "Agent 327 Operation Barbershop (2017)": "0:03:51"}
    FILMS = list(STORE_DUR)
    SERIES = {}
# FAKE_STORE=affiches (captures de l'App Store) : plus de films libres, dont des classiques du domaine public, du plus récemment
# ajouté au plus ancien. L'ordre est choisi (genres TMDB) pour que les premières affiches de chaque rangée (ajoutés
# récemment, films, animation, drame, comédie) soient toutes différentes, dans les 7 langues.
# Leurs affiches, libres aussi, sont servies d'ici (affiches/).
if os.environ.get("FAKE_STORE") == "affiches":
    FILMS = ["The Stranger (1946)", "The Most Dangerous Game (1932)", "Please Murder Me! (1956)",
             "White Zombie (1932)", "Cosmos Laundromat (2015)", "Elephants Dream (2006)", "His Girl Friday (1940)",
             "Coffee Run (2020)", "Sintel (2010)", "The Hitch-Hiker (1953)", "Sita Sings the Blues (2008)",
             "Wing It! (2023)", "Sprite Fright (2021)", "The Lost World (1925)", "Carnival of Souls (1962)",
             "Cyrano de Bergerac (1950)", "The General (1926)", "Night of the Living Dead (1968)",
             "Meet John Doe (1941)", "Big Buck Bunny (2008)", "Caminandes Llamigos (2016)",
             "Agent 327 Operation Barbershop (2017)", "Tears of Steel (2012)", "A Star Is Born (1937)",
             "The Phantom of the Opera (1925)", "Abraham Lincoln (1930)", "Glass Half (2015)"]
PERSO = ["Vacances Bretagne 2023", "Anniversaire de Léa", "Mariage Julie et Tom", "Spectacle de fin d'année", "Rando dans les Alpes"]
if os.environ.get("FAKE_STORE"):
    PERSO = []

random.seed(4)
NODES = {}  # id -> (title, parent, kind 'c'|'v', extra)


def add(id_, title, parent, kind, **extra):
    NODES[id_] = (title, parent, kind, extra)


def date(days_ago):
    return time.strftime("%Y-%m-%d", time.localtime(time.time() - days_ago * 86400))


add("0", "root", None, "c")
add("films", "Films", "0", "c")
add("series", "Séries", "0", "c")
add("perso", "Vidéos perso", "0", "c")
add("eadir", "@eaDir", "0", "c")
add("recycle", "#recycle", "0", "c")
n = 0
for i, f in enumerate(FILMS):
    n += 1
    add(f"v{n}", f, "films", "v", size=random.randint(1_400, 9_000) * 1024 * 1024,
        dur=None if os.environ.get("FAKE_STORE") else "1:5%d:00" % random.randint(0, 9),
        date=date(2 + i if os.environ.get("FAKE_STORE") == "affiches" else 2 if i < 4 else random.randint(10, 700)))
n += 1; add(f"v{n}", "Inception.2010.sample", "films", "v", size=30 * 1024 * 1024, dur="0:01:00", date=date(1))
n += 1; add(f"v{n}", "Dune Part Two - Trailer", "films", "v", size=200 * 1024 * 1024, dur="0:02:30", date=date(1))
for s, seasons in SERIES.items():
    sid = "s-" + s
    add(sid, s, "series", "c")
    for season, eps in seasons.items():
        cid = sid if season == "" else sid + "/" + season
        if season:
            add(cid, season, sid, "c")
        for e in eps:
            n += 1
            add(f"v{n}", e, cid, "v", size=random.randint(400, 1_500) * 1024 * 1024, dur="0:4%d:00" % random.randint(0, 9),
                date=date(random.randint(3, 400)))
for p in PERSO:
    n += 1
    add(f"v{n}", p, "perso", "v", size=random.randint(300, 900) * 1024 * 1024, dur="0:2%d:00" % random.randint(0, 9), date=date(random.randint(5, 300)))
n += 1; add(f"v{n}", "SYNOPHOTO_THUMB_XL", "eadir", "v", size=900 * 1024 * 1024, dur="1:30:00", date=date(1))
n += 1; add(f"v{n}", "Film supprimé (2019)", "recycle", "v", size=2_000 * 1024 * 1024, dur="1:40:00", date=date(1))


def children(pid):
    return [(k, v) for k, v in NODES.items() if v[1] == pid]


def didl(pid):
    out = ['<DIDL-Lite xmlns="urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/" xmlns:dc="http://purl.org/dc/elements/1.1/" '
           'xmlns:upnp="urn:schemas-upnp-org:metadata-1-0/upnp/">']
    for k, (title, parent, kind, ex) in children(pid):
        t = html.escape(title)
        if kind == "c":
            out.append(f'<container id="{html.escape(k)}" parentID="{html.escape(pid)}" restricted="1" childCount="{len(children(k))}">'
                       f'<dc:title>{t}</dc:title><upnp:class>object.container.storageFolder</upnp:class></container>')
        else:
            out.append(f'<item id="{k}" parentID="{html.escape(pid)}" restricted="1"><dc:title>{t}</dc:title>'
                       f'<upnp:class>object.item.videoItem</upnp:class><dc:date>{ex["date"]}</dc:date>'
                       f'<res protocolInfo="http-get:*:video/mp4:*" size="{ex["size"]}"{f' duration="{ex["dur"]}.000"' if ex["dur"] else ""}>{BASE}/media/{k}.mp4</res></item>')
    out.append("</DIDL-Lite>")
    return "".join(out)


DESC = f"""<?xml version="1.0"?><root xmlns="urn:schemas-upnp-org:device-1-0"><specVersion><major>1</major><minor>0</minor></specVersion>
<device><deviceType>urn:schemas-upnp-org:device:MediaServer:1</deviceType><friendlyName>{NAME}</friendlyName>
<manufacturer>Rollando Studio</manufacturer><modelName>Test</modelName><UDN>{UUID}</UDN>
<serviceList><service><serviceType>urn:schemas-upnp-org:service:ContentDirectory:1</serviceType>
<serviceId>urn:upnp-org:serviceId:ContentDirectory</serviceId><SCPDURL>/cd.xml</SCPDURL>
<controlURL>/cd/control</controlURL><eventSubURL>/cd/event</eventSubURL></service></serviceList></device></root>"""


class H(BaseHTTPRequestHandler):
    def log_message(self, *a):
        pass

    def send(self, code, body, ctype="text/xml; charset=utf-8"):
        b = body.encode() if isinstance(body, str) else body
        self.send_response(code); self.send_header("Content-Type", ctype); self.send_header("Content-Length", str(len(b))); self.end_headers()
        if self.command != "HEAD":
            self.wfile.write(b)

    def do_GET(self):
        if self.path in ("/rootDesc.xml", "/desc.xml"):
            return self.send(200, DESC)
        if self.path == "/cd.xml":
            return self.send(200, '<?xml version="1.0"?><scpd xmlns="urn:schemas-upnp-org:service-1-0"></scpd>')
        if self.path.startswith("/affiche/"):
            name = re.sub(r"\W+", "_", urllib.parse.unquote(self.path[len("/affiche/"):])).strip("_")
            f = os.path.join(os.path.dirname(os.path.abspath(__file__)), "affiches", name + ".jpg")
            return self.send(200, open(f, "rb").read(), "image/jpeg") if os.path.exists(f) else self.send(404, "")
        if self.path.startswith("/media/"):
            return self.media()
        self.send(404, "")

    do_HEAD = do_GET

    def media(self):
        size = os.path.getsize(CLIP)
        start, end = 0, size - 1
        rng = self.headers.get("Range")
        if rng and rng.startswith("bytes="):
            a, _, b = rng[6:].partition("-")
            start = int(a or 0); end = int(b) if b else size - 1
            end = min(end, size - 1)
            if start >= size:
                self.send_response(416); self.send_header("Content-Range", f"bytes */{size}"); self.end_headers(); return
        self.send_response(206 if rng else 200)
        self.send_header("Content-Type", "video/mp4"); self.send_header("Accept-Ranges", "bytes")
        self.send_header("Content-Length", str(end - start + 1))
        if rng:
            self.send_header("Content-Range", f"bytes {start}-{end}/{size}")
        self.end_headers()
        if self.command == "HEAD":
            return
        with open(CLIP, "rb") as f:
            f.seek(start); left = end - start + 1
            try:
                while left > 0:
                    chunk = f.read(min(65536, left))
                    if not chunk:
                        break
                    self.wfile.write(chunk); left -= len(chunk)
            except (BrokenPipeError, ConnectionResetError):
                pass

    def do_POST(self):
        body = self.rfile.read(int(self.headers.get("Content-Length", 0))).decode("utf-8", "replace")
        oid = (re.search(r"<ObjectID>(.*?)</ObjectID>", body) or re.search(r"<ContainerID>(.*?)</ContainerID>", body))
        oid = html.unescape(oid.group(1)) if oid else "0"
        start = int((re.search(r"<StartingIndex>(\d+)</StartingIndex>", body) or [0, 0])[1])
        count = int((re.search(r"<RequestedCount>(\d+)</RequestedCount>", body) or [0, 500])[1]) or 500
        kids = children(oid)
        page = kids[start:start + count]
        global_children = children
        # DIDL de la seule page demandée
        saved = {k: NODES[k] for k, _ in page}
        res = didl_page(oid, page)
        print(time.strftime("%H:%M:%S"), "Browse", oid, f"{start}+{len(page)}/{len(kids)}", flush=True)
        soap = ('<?xml version="1.0"?><s:Envelope xmlns:s="http://schemas.xmlsoap.org/soap/envelope/" '
                's:encodingStyle="http://schemas.xmlsoap.org/soap/encoding/"><s:Body>'
                '<u:BrowseResponse xmlns:u="urn:schemas-upnp-org:service:ContentDirectory:1">'
                f'<Result>{html.escape(res)}</Result><NumberReturned>{len(page)}</NumberReturned>'
                f'<TotalMatches>{len(kids)}</TotalMatches><UpdateID>1</UpdateID></u:BrowseResponse></s:Body></s:Envelope>')
        self.send(200, soap)


def didl_page(pid, page):
    keep = dict(page)
    out = didl(pid)
    if len(page) == len(children(pid)):
        return out
    # Pagination : on refait le DIDL avec les seuls éléments de la page.
    global NODES
    full = NODES
    NODES = {k: v for k, v in full.items() if k in keep or v[1] != pid}
    try:
        return didl(pid)
    finally:
        NODES = full


def ssdp():
    sock = socket.socket(socket.AF_INET, socket.SOCK_DGRAM, socket.IPPROTO_UDP)
    sock.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
    sock.bind(("", 1900))
    sock.setsockopt(socket.IPPROTO_IP, socket.IP_ADD_MEMBERSHIP, struct.pack("4s4s", socket.inet_aton("239.255.255.250"), socket.inet_aton(IP)))
    while True:
        data, addr = sock.recvfrom(4096)
        msg = data.decode("utf-8", "replace")
        if not msg.startswith("M-SEARCH"):
            continue
        st = next((l.split(":", 1)[1].strip() for l in msg.split("\r\n") if l.lower().startswith("st:")), "")
        if st not in ("ssdp:all", "upnp:rootdevice", "urn:schemas-upnp-org:device:MediaServer:1", "urn:schemas-upnp-org:service:ContentDirectory:1"):
            continue
        resp = (f"HTTP/1.1 200 OK\r\nCACHE-CONTROL: max-age=1800\r\nEXT:\r\nLOCATION: {BASE}/rootDesc.xml\r\n"
                f"SERVER: Linux/6 UPnP/1.0 FauxNAS/1.0\r\nST: {st}\r\nUSN: {UUID}::{st}\r\n\r\n")
        sock.sendto(resp.encode(), addr)
        print(time.strftime("%H:%M:%S"), "SSDP", addr[0], st, flush=True)


if __name__ == "__main__":
    threading.Thread(target=ssdp, daemon=True).start()
    print(f"{NAME} : {BASE}/rootDesc.xml — {sum(1 for v in NODES.values() if v[2] == 'v')} vidéos", flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), H).serve_forever()
