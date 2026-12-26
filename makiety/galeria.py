#!/usr/bin/env python3
"""Składa makiety do oglądania bez internetu: python3 makiety/galeria.py katalog-z-oryginałami

Oryginały to pliki .dc.html i canvas.json z projektu makiet. Powstają ekrany/*.html, obrazy/*.png i index.html.
"""
import html, json, os, re, subprocess, sys, tempfile
from concurrent.futures import ThreadPoolExecutor

HERE = os.path.dirname(os.path.abspath(__file__))
FONT = "<style>@font-face{font-family:Figtree;src:url(../czcionka/figtree_400.ttf)}@font-face{font-family:Figtree;font-weight:700;src:url(../czcionka/figtree_700.ttf)}</style>"


def standalone(text):
    text = text.replace('<script src="./support.js"></script>', "")
    # Przełączniki w makietach działają dzięki małemu podglad.js; reszta ekranów nie potrzebuje skryptu.
    live = r'<script src="../podglad.js"></script><script>\1\nuruchom(Component);</script>' if "{{" in text else ""
    text = re.sub(r'<script type="text/x-dc"[^>]*>(.*?)</script>', live, text, flags=re.S)
    text = re.sub(r'<link rel="stylesheet" href="https://fonts\.googleapis\.com/css2\?family=Figtree[^>]*>', FONT, text)
    return text.replace(".dc.html", ".html")


def shot(name, w, h):
    # Chrome nie robi okien węższych niż 500 px, więc telefon przycinamy.
    png = f"{HERE}/obrazy/{name}.png"
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["google-chrome", "--headless", "--no-sandbox", "--disable-gpu", "--hide-scrollbars", f"--user-data-dir={tmp}", f"--window-size={max(w, 500)},{h}",
                        f"--screenshot={png}", f"file://{HERE}/ekrany/{name}.html"], check=True, capture_output=True)
    if w < 500:
        subprocess.run(["convert", png, "-crop", f"{w}x{h}+0+0", "+repage", png], check=True)


def main(src):
    canvas = json.load(open(f"{src}/canvas.json"))
    pages = {p["id"]: [] for p in canvas["pages"]}
    for file, b in canvas["boards"].items():
        name = file.removesuffix(".dc.html")
        with open(f"{HERE}/ekrany/{name}.html", "w") as out:
            out.write(standalone(open(f"{src}/{file}").read()))
        pages[b["page"]].append((name, b))
    with ThreadPoolExecutor(3) as pool:
        list(pool.map(lambda x: shot(x[0], x[1]["w"], x[1]["h"]), (x for l in pages.values() for x in l)))
    body = []
    for p in canvas["pages"]:
        body.append(f"<h2>{html.escape(p['name'])}</h2><div>")
        for name, b in sorted(pages[p["id"]], key=lambda x: (x[1]["y"], x[1]["x"])):
            t = html.escape(b["title"]) + (", ciemny" if name.endswith("Ciemny") and "ciemny" not in b["title"] else "")
            body.append(f'<a href="ekrany/{name}.html"><img loading="lazy" src="obrazy/{name}.png" alt="" height="300"><span>{t}</span></a>')
        body.append("</div>")
    open(f"{HERE}/index.html", "w").write("""<!doctype html><html lang="pl"><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>SyncPhone: makiety</title>
<style>:root{color-scheme:light dark}body{font:16px/1.4 system-ui,sans-serif;margin:32px}div{display:flex;flex-wrap:wrap;gap:24px}a{color:inherit;text-decoration:none;display:grid;gap:6px;max-width:100%}img{border:1px solid #8885;border-radius:8px;max-width:100%;object-fit:contain}h2{margin:40px 0 16px}</style>
<h1>SyncPhone: makiety</h1><p>Kliknij obrazek, żeby otworzyć ekran. Najnowsze są na górze.</p>""" + "\n".join(body) + "</html>\n")


main(sys.argv[1])
