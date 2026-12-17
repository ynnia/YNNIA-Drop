"""Builds rt.zip for one ABI: Python, FFmpeg libraries and yt-dlp, all byte-compiled."""
import sys, os, zipfile, stat, shutil, compileall, py_compile, glob, tempfile
lib, whl, abi, out = sys.argv[1:]
if os.path.exists(out) and os.path.getmtime(out) > max(os.path.getmtime('py/core.py'), os.path.getmtime('pack.py')):
    sys.exit()
rt, links = tempfile.mkdtemp(), []
DROP = ('/test/', '/tests/', '/idlelib/', '/tkinter/', '/turtledemo/', '/ensurepip/', '/lib2to3/', '/pydoc_data/', '/share/',
        '/include/', '/pkgconfig/', '/config-3.12')
for mod, d, name in (('library', 'py', 'libpython.zip.so'), ('ffmpeg', 'ff', 'libffmpeg.zip.so')):
    z = zipfile.ZipFile(f'{lib}/{mod}/src/main/jniLibs/{abi}/{name}')
    for i in z.infolist():
        if i.is_dir() or any(x in '/' + i.filename for x in DROP):
            continue
        if stat.S_ISLNK(i.external_attr >> 16):
            links.append(f'{d}/{i.filename}\t{z.read(i).decode()}')
        else:
            z.extract(i, f'{rt}/{d}')
for w in glob.glob(f'{whl}/yt_dlp*.whl'):
    z = zipfile.ZipFile(w)
    z.extractall(f'{rt}/pk', [n for n in z.namelist() if '.data/' not in n])
shutil.copy('py/core.py', f'{rt}/core.py')
for d in (f'{rt}/pk', f'{rt}/py/usr/lib/python3.12'):
    compileall.compile_dir(d, quiet=2, stripdir=rt, invalidation_mode=py_compile.PycInvalidationMode.UNCHECKED_HASH)
with open(f'{rt}/links.txt', 'w') as f:
    f.write('\n'.join(links) + '\n')
with zipfile.ZipFile(out, 'w', zipfile.ZIP_DEFLATED, compresslevel=6) as z:
    for p, _, fs in os.walk(rt):
        for f in sorted(fs):
            z.write(os.path.join(p, f), os.path.relpath(os.path.join(p, f), rt))
