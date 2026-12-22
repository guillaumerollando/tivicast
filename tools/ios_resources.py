#!/usr/bin/env python3
"""Prépare les ressources du navigateur de l'appli iPhone depuis celles de l'appli Android (une seule source).

- ios/TVCast/Generated/sniffer.js : le script de repérage des vidéos de VideoSniffer.kt (SCRIPT et NUDGE), précédé d'un
  pont « TvCastBridge » vers WebKit (window.webkit.messageHandlers.tvcast), et suivi d'un ajout propre à l'iPhone :
  WebKit ne montre pas les requêtes réseau de la page, on lit donc la liste des ressources chargées (Performance API).
- ios/TVCast/Generated/adblock.json : la liste anti-pub (régies écrites dans VideoSniffer.kt + assets/adblock-hosts.txt.gz)
  au format des bloqueurs de contenu de WebKit, seulement pour ce qui vient d'un autre site que la page.

Lancé par le build iOS (.github/workflows/ios.yml) ; les fichiers produits ne sont pas suivis par git.
"""
import gzip, json, os, re

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.join(HERE, "..")
KT = os.path.join(ROOT, "core/src/main/java/com/rollandostudio/universaltvcast/browser/VideoSniffer.kt")
OUT = os.path.join(ROOT, "ios/TVCast/Generated")
os.makedirs(OUT, exist_ok=True)
kt = open(KT, encoding="utf-8").read()

def const(name):
    m = re.search(r'const val ' + name + r' = """(.*?)"""', kt, re.S)
    if not m:
        raise SystemExit(f"{name} introuvable dans VideoSniffer.kt")
    return m.group(1)

BRIDGE = r"""
(function(){
  if (window.TvCastBridge) return;
  function post(t, a){ try { window.webkit.messageHandlers.tvcast.postMessage({t: t, a: a}); } catch(e){} }
  window.TvCastBridge = {
    found: function(u, d){ post('found', [u, d || 0]); },
    hls: function(u){ post('hls', [u]); },
    track: function(u, label, lang){ post('track', [u, label, lang]); },
    pageImage: function(u){ post('image', [u]); },
    siteName: function(s){ post('site', [s]); },
    nextEpisode: function(u){ post('next', [u]); },
    drm: function(){ post('drm', []); },
    played: function(d){ post('played', [d || 0]); },
    videoPress: function(){ post('press', []); },
    inlineHls: function(t, f){ post('inline', [t, f]); },
    inlineKey: function(h){ post('key', [h]); }
  };
})();
"""

# Ajout iPhone : adresses de vidéos et de listes chargées par la page ou ses lecteurs (balises, fetch, XHR).
RESOURCES = r"""
(function(){
  if (window.__tvcastRes) return; window.__tvcastRes = true;
  var seen = {}, MEDIA = /\.(m3u8|mpd|mp4|m4v|webm|mov|mkv|ts)(\?|#|$)/i, SEG = /(seg|chunk|frag|init)[-_]?\d*\.(ts|m4s|mp4)(\?|$)|\/\d+\.ts(\?|$)/i;
  function check(u){ try { if (!u || seen[u] || u.indexOf('http') !== 0) return; seen[u] = 1;
    var p = u.split('?')[0]; if (!MEDIA.test(p) || SEG.test(u)) return;
    if (/\.(m3u8|mpd)$/i.test(p)) TvCastBridge.hls(u); else TvCastBridge.found(u, 0); } catch(e){} }
  function sweep(){ try { performance.getEntriesByType('resource').forEach(function(e){ check(e.name); }); } catch(e){} }
  try { new PerformanceObserver(function(l){ l.getEntries().forEach(function(e){ check(e.name); }); }).observe({type: 'resource', buffered: true}); } catch(e){}
  setInterval(sweep, 2000); sweep();
})();
"""

script = BRIDGE + const("SCRIPT") + "\n" + RESOURCES
open(os.path.join(OUT, "sniffer.js"), "w", encoding="utf-8").write(script)
open(os.path.join(OUT, "nudge.js"), "w", encoding="utf-8").write(const("NUDGE"))

hosts = set(re.findall(r'"([a-z0-9.-]+\.[a-z]{2,})"', re.search(r"private val hosts = setOf\((.*?)\n    \)", kt, re.S).group(1)))
with gzip.open(os.path.join(ROOT, "core/src/main/assets/adblock-hosts.txt.gz"), "rt", encoding="utf-8") as fh:
    hosts |= {l.strip().lower() for l in fh if l.strip() and not l.startswith("#")}
paths = re.findall(r'"(/[^"]+)"', re.search(r"private val paths = listOf\((.*?)\)", kt, re.S).group(1))

rules = []
for h in sorted(hosts):
    if not re.fullmatch(r"[a-z0-9.-]+", h):
        continue
    rules.append({"trigger": {"url-filter": r"^https?://([^/]+\.)?" + re.escape(h).replace(r"\-", "-") + r"[:/]",
                              "load-type": ["third-party"]}, "action": {"type": "block"}})
for p in paths:
    rules.append({"trigger": {"url-filter": re.escape(p).replace(r"\-", "-").replace("/", r"\/"), "url-filter-is-case-sensitive": False,
                              "load-type": ["third-party"]}, "action": {"type": "block"}})
json.dump(rules, open(os.path.join(OUT, "adblock.json"), "w"), separators=(",", ":"))
print(f"sniffer.js ({len(script)} car.), adblock.json ({len(rules)} règles) → ios/TVCast/Generated/")
