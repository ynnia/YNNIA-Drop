"""Draws every YNNIA Drop mark from the YNNIA logo geometry (same coordinates as the original artwork)."""
import re, os, base64
from playwright.sync_api import sync_playwright
A, O = '/home/claude/app/', '/home/claude/out/'
L, D, M = '#86B965', '#0E6240', '#3D8C4A'
P = [('l', [(190,47),(225,67),(190,87),(155,67)]),
     ('d', [(84,112),(121,133),(121,250),(84,229)]), ('m', [(296,112),(259,133),(259,250),(296,229)]),
     ('l', [(84,108),(121,88),(190,127),(259,88),(296,108),(190,168)]),
     ('d', [(167,161),(190,174),(190,292),(134,235),(134,221),(167,221)]), ('m', [(213,161),(190,174),(190,292),(246,235),(246,221),(213,221)])]
def svg(c, shapes=P, f=lambda x, y: (x, y)):
    return ''.join('<path fill="%s" stroke="%s" stroke-width="3" stroke-linejoin="round" d="M%sZ"/>' % (c[k], c[k], 'L'.join('%g %g' % f(*p) for p in q)) for k, q in shapes)
C = {'l': L, 'd': D, 'm': M}
def vec(c, s, size, cx, cy):
    g = lambda q: 'L'.join('%.2f,%.2f' % ((x-190)*s+cx, (y-169.5)*s+cy) for x, y in q)
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="{size}dp" android:height="{size}dp" android:viewportWidth="{size}" android:viewportHeight="{size}">\n'
            + ''.join(f'    <path android:fillColor="{c[k]}" android:pathData="M{g(q)}Z"/>\n' for k, q in P) + '</vector>\n')
open(A+'res/drawable/ic_fg.xml', 'w').write(vec(C, .235, 108, 54, 54))
W = dict.fromkeys('ldm', '#FFFFFF')
open(A+'res/drawable/ic_n.xml', 'w').write(vec(W, .089, 24, 12, 12))
x = open(A+'res/mipmap-anydpi-v26/ic.xml').read().replace('@color/bg', '@color/icbg'); open(A+'res/mipmap-anydpi-v26/ic.xml', 'w').write(x)
v = open(A+'res/values/v.xml').read()
if 'icbg' not in v: open(A+'res/values/v.xml', 'w').write(v.replace('    <style name="Main"', '    <color name="icbg">#F5F8F5</color>\n    <style name="Main"'))
h = open(A+'assets/ui/index.html').read()
h = re.sub(r'<div class="brand"><svg.*?</svg>', '<div class="brand"><svg viewBox="80 42 220 254" aria-hidden="true">' + svg({'l': 'var(--l1)', 'd': 'var(--l2)', 'm': 'var(--l3)'}) + '</svg>', h, flags=re.S)
h = h.replace('.brand svg{width:22px;height:29px;stroke:none;stroke-linecap:butt}', '.brand svg{width:34px;height:39px}')
if '--l1' not in h.split('</style>')[0]: h = h.replace(':root{', ':root{--l1:#9ccb7c;--l2:#1f8458;--l3:#4ea45c;').replace('.light{', f'.light{{--l1:{L};--l2:{D};--l3:{M};')
open(A+'assets/ui/index.html', 'w').write(h)

# --- lettering as outlines, so the name sits inside the cube everywhere without needing a font ---
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
F = TTFont('/tmp/slab/package/files/roboto-slab-latin-800-normal.woff2')
def word(t, x0, x1, base, cap, fill, gap=0):
    gs, cm, hm = F.getGlyphSet(), F.getBestCmap(), F['hmtx']
    adv = [hm[cm[ord(c)]][0] for c in t]
    lsb, g = hm[cm[ord(t[0])]][1], F['glyf']
    rsb = adv[-1] - g[cm[ord(t[-1])]].xMax
    w = sum(adv) - lsb - rsb + gap * (len(t)-1)
    sx, sy, x, d = (x1-x0)/w, cap/F['OS/2'].sCapHeight, -lsb, ''
    for c, a in zip(t, adv):
        pen = SVGPathPen(gs, ntos=lambda v: '%.2f' % v); gs[cm[ord(c)]].draw(TransformPen(pen, (sx, 0, 0, -sy, x0+x*sx, base))); d += pen.getCommands(); x += a + gap
    return f'<path fill="{fill}" d="{d}"/>'
N = [0]
def lock(c, ink, drop):
    """Original lock-up: emblem cut by a band that carries the full name."""
    N[0] += 1; i = N[0]
    return (f'<clipPath id="t{i}"><path d="M0 0H380V124H0z"/></clipPath><clipPath id="b{i}"><path d="M0 222H380V330H0z"/></clipPath>'
            f'<g clip-path="url(#t{i})">{svg(c)}</g><g clip-path="url(#b{i})">{svg(c)}</g>' + word('YNNIA', 62, 318, 184, 51, ink)
            + word('DROP', 141, 239, 213, 20, drop, 160) + f'<path stroke="{drop}" stroke-width="3" d="M66 203h60M254 203h60"/>')
INK = '#2B3030'; DK = dict(l='#9CCB7C', d='#1F8458', m='#4EA45C')
full = lambda bg='', c=C, ink=INK, drop=M, vb='40 30 300 280': f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{vb}">{bg}{lock(c, ink, drop)}</svg>'
def icon(pad, r, s=1.2):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 360 360"><rect x="{pad}" y="{pad}" width="{360-2*pad}" height="{360-2*pad}" rx="{r}" fill="#F5F8F5"/>'
            f'<g transform="translate(180 180) scale({s}) translate(-190 -169.5)">{lock(C, INK, M)}</g></svg>')
open(O+'YNNIA-Drop-icon.svg', 'w').write(icon(0, 0)); open(O+'YNNIA-Drop-logo.svg', 'w').write(full())
h = open(A+'assets/ui/index.html').read()
V = {'l': 'var(--l1)', 'd': 'var(--l2)', 'm': 'var(--l3)'}
h = re.sub(r'<div class="brand">.*?</div>', lambda m: '<div class="brand">' + full(c=V, ink='currentColor', drop='var(--ac2)').replace('<svg ', '<svg role="img" aria-label="YNNIA Drop" ') + '</div>', h, flags=re.S)
h = re.sub(r'\.brand\{.*?\n', '.brand{margin:4px 0 14px}.brand svg{width:168px;height:157px;margin:0 auto;stroke:none}\n', h)
open(A+'assets/ui/index.html', 'w').write(h)
x = open(A+'res/mipmap-anydpi-v26/ic.xml').read().replace('@drawable/ic_fg', '@drawable/ic_full'); open(A+'res/mipmap-anydpi-v26/ic.xml', 'w').write(x)
with sync_playwright() as q:
    b = q.chromium.launch()
    def shot(html, w, hh, out):
        g = b.new_page(viewport={'width': w, 'height': hh}); g.set_content('<style>*{margin:0}svg{display:block;width:100%;height:100%}body{width:100vw;height:100vh}</style>'+html); g.wait_for_timeout(100); g.screenshot(path=out, omit_background=True); g.close()
    for n, z in (('mdpi',48),('hdpi',72),('xhdpi',96),('xxhdpi',144),('xxxhdpi',192)): shot(icon(8, 84, 1.2), z, z, f'{A}res/mipmap-{n}/ic.png')
    fg = f'<svg viewBox="0 0 108 108"><g transform="translate(54 54) scale(.25) translate(-190 -169.5)">{lock(C, INK, M)}</g></svg>'
    shot(fg, 432, 432, A+'res/drawable-xxxhdpi/ic_full.png')
    shot(icon(0, 0), 1024, 1024, O+'YNNIA-Drop-icon-1024.png')
    shot(full(), 1500, 1400, O+'YNNIA-Drop-logo.png'); shot(full(c=DK, ink='#E9EFEC', drop='#9CCB7C'), 1500, 1400, O+'YNNIA-Drop-logo-dark.png')
    circ = lambda z: f'<div style="width:{z}px;height:{z}px;border-radius:50%;overflow:hidden;background:#F5F8F5"><div style="width:150%;height:150%;margin:-25%">{fg}</div></div>'
    shot('<div style="display:flex;gap:16px;align-items:center;padding:16px;background:#567">' + circ(168) + circ(144) + f'<div style="width:144px;height:144px">{icon(8,84)}</div><div style="width:72px;height:72px">{icon(8,84)}</div></div>', 640, 210, '/tmp/sizes.png')
