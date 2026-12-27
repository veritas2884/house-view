"""Build only the public demo and browser-local wizard. Never deploy the repo root."""
import base64
import json
import re
from pathlib import Path

ROOT=Path(__file__).resolve().parents[1]
SRC=ROOT/'site'
OUT=ROOT/'build'
WEB=OUT/'public'
PUBLIC={'index.html','view.css','demo.js','sycamore.png','_headers','robots.txt','404.html'}

def between(source,start,end):
    return source[source.index(start):source.index(end,source.index(start))]

def build():
    if OUT.is_symlink() or WEB.is_symlink():raise ValueError('Unsafe output path')
    WEB.mkdir(parents=True,exist_ok=True)
    if any(p.name not in PUBLIC or not p.is_file() or p.is_symlink() for p in WEB.iterdir()):
        raise ValueError('Unexpected file in web output')
    card=(ROOT/'house-view.js').read_text()
    tour=(SRC/'tour.html').read_text()
    art=(SRC/'sycamore.png').read_bytes()
    picture=base64.b64encode(art).decode()
    # Only drawing routines and fictional geometry. No HA client, configuration or gateway.
    surfaces=json.loads(between(tour,'surfaces:[{','};\nfunction show')[9:])
    js='\n'.join(['"use strict";', between(card,'const evSvg =','function validate('),
        between(card,'const W = 1672','// Loading is deliberately'),
        'const sampleSurfaces='+json.dumps(surfaces)+';', (SRC/'card.js').read_text(), (SRC/'ui.js').read_text()])
    if re.search(r"\b(?:hass|fetch|WebSocket|XMLHttpRequest|callService|sendBeacon|fetchWithAuth|localStorage|sessionStorage|Authorization|Bearer)\b|https?://(?!www\.w3\.org/2000/svg)",js,re.I):
        raise ValueError('Network or private application code found in the demo')
    index=(SRC/'index.html').read_text()
    css=(SRC/'view.css').read_text()
    if '</script' in (js+card).lower() or '</style' in css.lower():
        raise ValueError('Unexpected closing tag')
    for html,markers in [(tour,['/* CARD_SOURCE */','FICTIONAL_IMAGE']),
        (index,['<body>','<head>','</body>','src="sycamore.png"','<link rel="stylesheet" href="view.css">','<script src="demo.js" defer></script>','name="robots" content="noindex'])]:
        if any(html.count(marker)!=1 for marker in markers):
            raise ValueError('Template changed, check the generated files')
    for f in ('view.css' ,'_headers','sycamore.png','index.html'):
        (WEB/f).write_bytes((SRC/f).read_bytes())
    (WEB/'demo.js').write_text(js)
    (WEB/'robots.txt').write_text('User-agent: *\nAllow: /\n')
    (WEB/'404.html').write_text('<!doctype html><html lang="en"><meta charset="utf-8"><meta name="robots" content="noindex"><title>Page unavailable</title><a href="/">Open the House View demo</a></html>')
    offline=index.replace('<body>','<body data-offline="true">').replace('src="sycamore.png"','src="data:image/png;base64,'+picture+'"')
    offline=offline.replace('<link rel="stylesheet" href="view.css">','<style>'+css+'</style>')
    offline=offline.replace('<script src="demo.js" defer></script>', '').replace('</body>','<script>'+js+'</script></body>')
    policy="""<meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'; script-src 'unsafe-inline'; base-uri 'none'; form-action 'none'">"""
    (OUT/'Set up House View.html').write_text(offline.replace('<head>','<head>'+policy))
    (OUT/'Try House View.html').write_text(tour.replace('/* CARD_SOURCE */',card).replace('FICTIONAL_IMAGE',picture))
    assert set(p.name for p in WEB.iterdir())==PUBLIC

if __name__=='__main__':build()
