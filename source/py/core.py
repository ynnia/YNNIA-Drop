"""YNNIA Drop engine: JSON-lines driver around yt-dlp.  serve | download <job.json> | update <dir>"""
import sys, os, json, threading, signal, re, hashlib, time, shutil, traceback

OUT = os.fdopen(os.dup(1), 'w', encoding='utf-8', buffering=1)
os.dup2(2, 1)
_lock = threading.Lock()


def emit(**kw):
    with _lock:
        OUT.write(json.dumps(kw, ensure_ascii=False, default=str) + '\n')
        OUT.flush()


def die(*_):
    # the whole group goes at once, so ffmpeg and QuickJS children never outlive the app
    try:
        os.killpg(os.getpgrp(), signal.SIGKILL)
    finally:
        os._exit(1)


CFG = json.loads(os.environ.get('NZ_CFG') or '{}')
STD = [144, 240, 360, 480, 540, 720, 1080, 1440, 2160, 4320]

ERRORS = [
    ('drm', r'\bDRM\b'),
    ('bot', r'not a bot|captcha|unusual traffic'),
    ('login', r'log ?in|sign in|cookies|authenticat|registered users|empty media response|account|members-only|join this channel'),
    ('private', r'private|followers'),
    ('geo', r'geo.?restrict|not available in your country|your country|in your region|from your location'),
    ('gone', r'unavailable|not available|removed|does not exist|HTTP Error 404|HTTP Error 410|no longer'),
    ('live', r'will begin|premieres|live event|is upcoming|not started'),
    ('space', r'No space left'),
    ('rate', r'HTTP Error 429|rate.?limit|too many requests'),
    ('net', r'resolve|timed? ?out|Connection|unreachable|Network|SSL|getaddrinfo|EOF occurred|IncompleteRead'),
    ('unsupported', r'Unsupported URL|is not a valid URL|No video|no media|no formats|HTTP Error 403'),
]


def classify(msg):
    for code, rx in ERRORS:
        if re.search(rx, msg, re.I):
            return code
    return 'other'


def clean(e):
    s = re.sub(r'\x1b\[[0-9;]*m', '', str(e))
    s = re.sub(r'^(ERROR:\s*)+', '', s)
    return s.split('; please report this issue')[0].strip()[:400]


class Log:
    def debug(self, m): pass
    info = warning = debug

    def error(self, m):
        sys.stderr.write(str(m)[:600] + '\n')


def base_opts(tag):
    o = {
        'logger': Log(), 'noprogress': True, 'quiet': True, 'no_color': True,
        'socket_timeout': 20, 'retries': 8, 'fragment_retries': 12, 'extractor_retries': 2,
        'cachedir': CFG.get('cache'), 'noplaylist': True, 'updatetime': False,
        'format_sort_force': False,
    }
    if CFG.get('proxy'):
        o['proxy'] = CFG['proxy']
    if CFG.get('ffmpeg'):
        o['ffmpeg_location'] = CFG['ffmpeg']
    if CFG.get('qjs'):
        o['js_runtimes'] = {'quickjs': {'path': CFG['qjs']}}
    ck = CFG.get('cookies')
    if ck and os.path.exists(ck):
        mine = f'{ck}.{tag}'          # yt-dlp rewrites the jar, so each process gets its own copy
        shutil.copyfile(ck, mine)
        o['cookiefile'] = mine
    return o


def has(c):
    return c not in (None, 'none')


def vname(c):
    c = (c or '').lower()
    for k, n in (('avc', 'H.264'), ('h264', 'H.264'), ('hev', 'H.265'), ('hvc', 'H.265'), ('h265', 'H.265'),
                 ('bytevc1', 'H.265'), ('av01', 'AV1'), ('vp9', 'VP9'), ('vp09', 'VP9'), ('vp8', 'VP8')):
        if k in c:
            return n
    return '' if c in ('', 'none', 'unknown') else c.split('.')[0].upper()


def aname(c):
    c = (c or '').lower()
    for k, n in (('mp4a', 'AAC'), ('aac', 'AAC'), ('opus', 'Opus'), ('vorbis', 'Vorbis'), ('mp3', 'MP3'),
                 ('ec-3', 'E-AC3'), ('ac-3', 'AC3'), ('flac', 'FLAC')):
        if k in c:
            return n
    return '' if c in ('', 'none', 'unknown') else c.split('.')[0].upper()


def res_of(f):
    w, h = f.get('width'), f.get('height')
    if not h:
        m = re.search(r'(\d{3,4})p', f"{f.get('format_note') or ''} {f.get('format_id') or ''}")
        return int(m.group(1)) if m else 0
    if not w:
        return int(h)
    short, long_ = min(w, h), max(w, h)
    r = max(short, long_ * 9 / 16)
    near = min(STD, key=lambda s: abs(s - r))
    return near if abs(near - r) <= near * 0.07 else int(r)


def size_of(f, dur):
    if f.get('filesize'):
        return int(f['filesize']), False
    if f.get('filesize_approx'):
        return int(f['filesize_approx']), True
    br = f.get('tbr') or ((f.get('vbr') or 0) + (f.get('abr') or 0))
    if br and dur:
        return int(br * 1000 / 8 * dur), True
    return 0, True


def probe_sizes(ydl, formats):
    """Sites such as Instagram or TikTok often omit sizes: ask the media server directly."""
    from concurrent.futures import ThreadPoolExecutor
    from yt_dlp.networking import HEADRequest
    todo = [f for f in formats if not f.get('filesize') and (f.get('protocol') or '') in ('http', 'https')][:14]
    if not todo:
        return

    def one(f):
        try:
            r = ydl.urlopen(HEADRequest(f['url'], headers=f.get('http_headers') or {}, extensions={'timeout': 5}))
            n = int(r.headers.get('Content-Length') or 0)
            if n > 2048 and 'text/' not in (r.headers.get('Content-Type') or ''):
                f['filesize'] = n
        except Exception:
            pass
    ex = ThreadPoolExecutor(8)
    futs = [ex.submit(one, f) for f in todo]
    end = time.time() + 6
    for x in futs:
        try:
            x.result(max(0.01, end - time.time()))
        except Exception:
            pass
    ex.shutdown(wait=False)


def probe_media(info):
    """Direct links and bare streams carry no resolution or duration: read them with ffprobe."""
    import subprocess
    fs = [f for f in info.get('formats') or [] if f.get('url') and f.get('vcodec') != 'none' and not f.get('has_drm')]
    need = [f for f in fs if not res_of(f)][:4] or (fs[:1] if fs and not info.get('duration') and not info.get('is_live') else [])
    if not need or not CFG.get('ffmpeg'):
        return
    exe = CFG['ffmpeg'].replace('ffmpeg.so', 'ffprobe.so')

    def one(f):
        try:
            hd = ''.join(f'{k}: {v}\r\n' for k, v in (f.get('http_headers') or {}).items())
            r = subprocess.run([exe, '-v', 'error', '-headers', hd, '-show_entries',
                                'stream=codec_type,codec_name,width,height,r_frame_rate:format=duration', '-of', 'json',
                                f.get('manifest_url') or f['url']], capture_output=True, timeout=8, stdin=subprocess.DEVNULL)
            d = json.loads(r.stdout or b'{}')
            dur = float((d.get('format') or {}).get('duration') or 0)
            if dur and not info.get('duration'):
                info['duration'] = dur
            if f.get('manifest_url') and res_of(f):
                return
            kinds = set()
            for x in d.get('streams') or []:
                kinds.add(x.get('codec_type'))
                if x.get('codec_type') == 'video' and x.get('height'):
                    f['width'], f['height'], f['vcodec'] = x['width'], x['height'], x.get('codec_name')
                    n, m = (x.get('r_frame_rate') or '0/1').split('/')
                    f['fps'] = round(int(n) / max(1, int(m)))
                elif x.get('codec_type') == 'audio':
                    f['acodec'] = x.get('codec_name')
            if kinds == {'audio'}:
                f['vcodec'] = 'none'
        except Exception:
            pass
    ts = [threading.Thread(target=one, args=(f,), daemon=True) for f in need]
    [t.start() for t in ts]
    [t.join(9) for t in ts]


def thumb_of(i):
    if i.get('thumbnail'):
        return i['thumbnail']
    t = [x for x in i.get('thumbnails') or [] if x.get('url')]
    return t[-1]['url'] if t else None


def subs_of(i):
    out, seen = [], set()
    for lang, v in (i.get('subtitles') or {}).items():
        if lang in ('live_chat', 'danmaku', 'rechat'):
            continue
        seen.add(lang)
        out.append({'lang': lang, 'name': (v[-1].get('name') if v else None) or lang, 'auto': False})
    auto = i.get('automatic_captions') or {}
    orig = [k for k in auto if k.endswith('-orig')]
    for lang in ['ar', 'en', *orig]:
        if lang in auto and lang not in seen:
            out.append({'lang': lang, 'name': (auto[lang][-1].get('name') if auto[lang] else None) or lang, 'auto': True})
    return out[:60]


def describe(i):
    dur = i.get('duration') or 0
    fs = [f for f in i.get('formats') or [] if f.get('url') and f.get('ext') != 'mhtml'
          and not f.get('has_drm') and (f.get('vcodec') != 'none' or f.get('acodec') != 'none')]
    auds = [f for f in fs if f.get('vcodec') == 'none']
    vids = [f for f in fs if f.get('vcodec') != 'none']

    def apick(pred):      # formats arrive sorted worst -> best
        c = [a for a in auds if pred(a) and 'drc' not in str(a.get('format_id'))]
        c = c or [a for a in auds if pred(a)]
        if not c:
            return None
        top = max((a.get('language_preference') or -1) for a in c)
        return [a for a in c if (a.get('language_preference') or -1) == top][-1]
    m4a = apick(lambda a: aname(a.get('acodec')) == 'AAC' or a.get('ext') == 'm4a')
    best = apick(lambda a: True)
    mix = m4a or best

    tracks = {}
    for a in auds:
        if a.get('language') and 'drc' not in str(a['format_id']) and (aname(a.get('acodec')) == aname((mix or {}).get('acodec'))):
            tracks[a['language']] = {'id': a['format_id'], 'lang': a['language'],
                                     'main': bool(mix and a.get('language') == mix.get('language'))}

    rows, every = {}, []
    for f in vids:
        r, fps = res_of(f), int(round(f.get('fps') or 0))
        muxed = f.get('acodec') != 'none'
        sz, ap = size_of(f, dur)
        aid = None
        if not muxed and mix:
            s2, ap2 = size_of(mix, dur)
            aid, ap = mix['format_id'], ap or ap2
            sz = sz + s2 if sz and s2 else sz
        hdr = (f.get('dynamic_range') or 'SDR') != 'SDR'
        row = {'id': f['format_id'], 'aid': aid, 'res': r, 'fps': fps, 'hdr': hdr, 'codec': vname(f.get('vcodec')),
               'size': sz, 'approx': ap, 'w': f.get('width'), 'h': f.get('height'), 'tbr': round(f.get('tbr') or 0),
               'ext': 'mp4' if (aid and aid == (m4a or {}).get('format_id')) or 'm3u8' in (f.get('protocol') or '') else (f.get('ext') or 'mp4'),
               'mute': not muxed and not mix}
        every.append(row)
        key = (r, fps > 30, hdr)
        old = rows.get(key)

        def score(x):     # H.264 plays everywhere up to 1080p; above that the site's own best wins
            return (1 if x['codec'] == 'H.264' and x['res'] <= 1080 else 0, 1 if x['size'] else 0)
        if old is None or score(row) >= score(old):
            rows[key] = row
    order = lambda x: (-x['res'], -x['fps'], not x['hdr'], -(x['size'] or 0))
    video = sorted(rows.values(), key=order)

    audio = []
    if auds or any(has(v.get('acodec')) or v.get('acodec') is None for v in vids):
        for a, why in ((best, 'orig'), (m4a, 'orig')):
            if a and all(x.get('id') != a['format_id'] for x in audio):
                sz, ap = size_of(a, dur)
                audio.append({'id': a['format_id'], 'codec': aname(a.get('acodec')) or (a.get('ext') or '').upper(),
                              'abr': round(a.get('abr') or a.get('tbr') or 0), 'size': sz, 'approx': ap, 'conv': None})
        if not auds:
            audio.append({'id': None, 'codec': 'M4A', 'abr': 0, 'size': 0, 'approx': True, 'conv': 'best'})
        for k in (320, 192, 128):
            audio.append({'id': None, 'codec': 'MP3', 'abr': k, 'size': int(k * 125 * dur), 'approx': True, 'conv': 'mp3'})
    chaps = [{'t': c.get('title') or '', 's': c.get('start_time') or 0, 'e': c.get('end_time') or 0} for c in i.get('chapters') or []][:200]
    return {'chapters': chaps, 'video': video, 'all': sorted(every, key=order), 'audio': audio, 'subs': subs_of(i),
            'tracks': list(tracks.values()) if len(tracks) > 1 else []}


def analyze(req):
    import yt_dlp
    url = req['url'].strip()
    tag = f"a{req['id']}"
    o = base_opts(tag)
    o.update(extract_flat='in_playlist', ignore_no_formats_error=False, playlistend=500,
             noplaylist=not req.get('playlist'))
    if not re.match(r'https?://', url):
        url = f'ytsearch20:{url}'
    if re.match(r'https?://(www\.|m\.)?youtube\.com/(@[^/?#]+|(channel|c|user)/[^/?#]+)/?([?#].*)?$', url):
        url = re.sub(r'[?#].*$', '', url).rstrip('/') + '/videos'      # a bare channel link lists its tabs, not its videos
    try:
        with yt_dlp.YoutubeDL(o) as ydl:
            info = ydl.extract_info(url, download=False)
            if not info:
                raise Exception('No video found')
            head = {'url': req['url'], 'title': info.get('title') or info.get('id') or '', 'site': info.get('extractor_key') or '',
                    'uploader': info.get('uploader') or info.get('channel') or '', 'thumb': thumb_of(info)}
            if info.get('_type') in ('playlist', 'multi_video'):
                ents = [e for e in info.get('entries') or []]
                real = [(n, e) for n, e in enumerate(ents, 1) if e]
                if len(real) == 1 and real[0][1].get('formats'):
                    info = real[0][1]
                    head.update(title=info.get('title') or head['title'], thumb=thumb_of(info) or head['thumb'])
                else:
                    items = []
                    for n, e in real:
                        flat = e.get('_type') in ('url', 'url_transparent')
                        items.append({'n': n, 'title': e.get('title') or f"{head['title']} {n}", 'dur': e.get('duration'),
                                      'thumb': thumb_of(e) or head['thumb'], 'uploader': e.get('uploader') or e.get('channel') or '',
                                      'url': e.get('url') if flat else req['url'], 'index': None if flat else n})
                    if not items:
                        raise Exception('No video found')
                    emit(t='info', id=req['id'], info={**head, 'type': 'search' if url.startswith('ytsearch') else 'list',
                                                       'thumb': head['thumb'] or items[0]['thumb'], 'items': items,
                                                       'count': info.get('playlist_count') or len(items)})
                    return
            if req.get('index') is None:
                probe_sizes(ydl, info.get('formats') or [])
                probe_media(info)
            os.makedirs(CFG['cache'], exist_ok=True)
            fn = os.path.join(CFG['cache'], 'i' + hashlib.md5(url.encode()).hexdigest()[:16] + '.json')
            with open(fn, 'w', encoding='utf-8') as fh:
                json.dump(ydl.sanitize_info(info), fh)
            emit(t='info', id=req['id'], info={
                **head, 'type': 'video', 'dur': info.get('duration') or 0, 'file': fn, 'live': bool(info.get('is_live')),
                'views': info.get('view_count'), 'date': info.get('upload_date'),
                'page': info.get('webpage_url') or req['url'],
                'inlist': bool(re.search(r'[?&]list=(?!RD|WL|LL)', url)), **describe(info)})
    except BaseException as e:
        traceback.print_exc()
        m = clean(e)
        emit(t='fail', id=req['id'], code=classify(m), msg=m)
    finally:
        if CFG.get('cookies'):
            try:
                os.remove(f"{CFG['cookies']}.{tag}")
            except OSError:
                pass


def unique(folder, stem, ext):
    p, n = os.path.join(folder, f'{stem}.{ext}'), 1
    while os.path.exists(p):
        n += 1
        p = os.path.join(folder, f'{stem} ({n}).{ext}')
    return p


def place(src, dst):
    try:
        os.rename(src, dst)
    except OSError:
        with open(src, 'rb') as a, open(dst, 'wb') as b:
            shutil.copyfileobj(a, b, 4 << 20)
        os.remove(src)


def fmt_for(job):
    f, p = job.get('fmt') or {}, job.get('preset') or ''
    if job['kind'] == 'audio':
        if f.get('id'):
            return f"{f['id']}/ba/b", {}
        return ('ba/b', {}) if f.get('conv') == 'mp3' else ('ba[ext=m4a]/ba/b', {})
    h = f.get('res') or (int(p[1:]) if re.fullmatch(r'v\d+', p) else 0)
    sort = []
    if h:
        sort.append(f'res:{h}')
    if h and h <= 1080:
        sort.append('vcodec:h264')
    sort.append('acodec:aac')
    spec = 'bv*+ba/b'
    if f.get('id'):
        spec = (f"{f['id']}+{f['aid']}/{f['id']}+ba/" if f.get('aid') else f"{f['id']}/") + spec
    return spec, {'format_sort': sort}


def ff(*a):
    import subprocess
    r = subprocess.run([CFG['ffmpeg'], '-y', '-v', 'error', *a], stdin=subprocess.DEVNULL, capture_output=True)
    if r.returncode:
        raise Exception('ffmpeg: ' + r.stderr.decode(errors='replace')[-300:])


def convert(job):
    """Turns a finished video on the phone into an MP3 next to it."""
    try:
        os.makedirs(job['tmp'], exist_ok=True)
        emit(t='stage', s='ExtractAudio')
        t = os.path.join(job['tmp'], 'a.mp3')
        ff('-i', job['src'], '-vn', '-c:a', 'libmp3lame', '-b:a', '192k', t)
        stem = re.sub(r'( \[\d+p\])?\.\w+$', '', os.path.basename(job['src']))
        dst = unique(job['out'], stem, 'mp3')
        size = os.path.getsize(t)
        place(t, dst)
        shutil.rmtree(job['tmp'], ignore_errors=True)
        emit(t='done', path=dst, size=size, ext='mp3')
    except BaseException as e:
        traceback.print_exc()
        emit(t='err', code=classify(clean(e)), msg=clean(e))


def stem_for(job, i, s):
    from yt_dlp.utils import sanitize_filename
    title = job.get('title') or i.get('title') or 'media'
    who = i.get('uploader') or i.get('channel')
    if s.get('tpl') == 'ch' and who and not title.startswith(who):
        title = f'{who} - {title}'
    title = sanitize_filename(title).replace('\n', ' ').strip(' .')
    while len(title.encode()) > 170:
        title = title[:-1]
    return title or 'media'


def folder_for(job, i, s):
    out = job['out']
    if s.get('bysite') and i.get('extractor_key'):
        out = os.path.join(out, re.sub(r'\W', '', i['extractor_key']) or 'Other')
    os.makedirs(out, exist_ok=True)
    return out


def extras(job):
    """Only the cover picture, or only the subtitles."""
    import yt_dlp
    o, s, tmp = base_opts('d' + str(job['id'])), job.get('opts') or {}, job['tmp']
    os.makedirs(tmp, exist_ok=True)
    try:
        if job['kind'] == 'subs':
            o.update(skip_download=True, writesubtitles=True, writeautomaticsub=True, subtitleslangs=job['subs'], subtitlesformat='srt/vtt/best',
                     outtmpl={'default': os.path.join(tmp, 'media.%(ext)s')}, ignore_no_formats_error=True)
        with yt_dlp.YoutubeDL(o) as ydl:
            i = ydl.extract_info(job['url'], download=job['kind'] == 'subs')
            emit(t='meta', title=i.get('title') or '', thumb=thumb_of(i), dur=0, res=0)
            if job['kind'] == 'thumb':
                raw = os.path.join(tmp, 'media.raw')
                with open(raw, 'wb') as f:
                    f.write(ydl.urlopen(job.get('thumb') or thumb_of(i)).read())
        c = [x for x in os.listdir(tmp) if x.startswith('media.') and not x.endswith('.srt')]
        want = 'jpg' if job['kind'] == 'thumb' else 'srt'
        for x in c:
            ff('-i', os.path.join(tmp, x), *(['-q:v', '2'] if want == 'jpg' else []), os.path.join(tmp, 'media.x.' + want))
        c = [x for x in os.listdir(tmp) if x.endswith('.' + want)]
        if not c:
            raise Exception('No video found')
        src = os.path.join(tmp, c[0])
        dst, size = unique(folder_for(job, i, s), stem_for(job, i, s), want), os.path.getsize(src)
        place(src, dst)
        shutil.rmtree(tmp, ignore_errors=True)
        emit(t='done', path=dst, size=size, ext=want)
    except BaseException as e:
        traceback.print_exc()
        emit(t='err', code=classify(clean(e)), msg=clean(e))


def download(job):
    if job['kind'] == 'conv':
        return convert(job)
    if job['kind'] in ('thumb', 'subs'):
        return extras(job)
    import yt_dlp
    from yt_dlp.utils import sanitize_filename, download_range_func
    o = base_opts('d' + str(job['id']))
    tmp = job['tmp']
    os.makedirs(tmp, exist_ok=True)
    os.makedirs(job['out'], exist_ok=True)
    spec, extra = fmt_for(job)
    s, st = job.get('opts') or {}, {'done': 0, 'cur': None, 'last': 0, 'total': 0, 'final': None, 'info': {}}

    def hook(d):
        i = d.get('info_dict') or {}
        if d['status'] == 'finished':
            st['done'] += d.get('downloaded_bytes') or d.get('total_bytes') or 0
            return
        if d['status'] != 'downloading' or time.time() - st['last'] < 0.4:
            return
        st['last'] = time.time()
        got = st['done'] + (d.get('downloaded_bytes') or 0)
        stage = st['done'] + (d.get('total_bytes') or d.get('total_bytes_estimate') or 0)
        total = max(st['total'] or 0, stage) if stage else st['total']
        sp = d.get('speed') or 0
        emit(t='prog', got=int(got), total=int(total or 0), speed=int(sp),
             eta=int((total - got) / sp) if sp and total and total > got else 0,
             frag=[d.get('fragment_index'), d.get('fragment_count')] if d.get('fragment_count') else None)

    def pp(d):
        i = d.get('info_dict') or {}
        if d['status'] == 'started' and d.get('postprocessor') not in ('MoveFiles',):
            emit(t='stage', s=d.get('postprocessor'))
        if i.get('filepath'):
            st['final'] = i['filepath']
            st['info'] = i

    class Y(yt_dlp.YoutubeDL):
        def process_info(self, i):
            st['total'] = sum((size_of(f, i.get('duration') or 0)[0]) for f in i.get('requested_formats') or [i])
            if job.get('trim'):
                st['total'] = 0
            emit(t='meta', title=i.get('title') or '', thumb=thumb_of(i), dur=i.get('duration') or 0,
                 res=res_of(i) if job['kind'] == 'video' else 0, site=i.get('extractor_key'))
            return super().process_info(i)

    pps = []
    if job['kind'] == 'audio':
        conv = (job.get('fmt') or {}).get('conv')
        pps.append({'key': 'FFmpegExtractAudio', 'preferredcodec': 'mp3' if conv == 'mp3' else 'best',
                    'preferredquality': str((job['fmt'].get('abr') or 192)) if conv == 'mp3' else None})
    if s.get('sponsor'):
        cats = ['sponsor', 'selfpromo', 'interaction']
        pps.insert(0, {'key': 'SponsorBlock', 'categories': cats, 'when': 'after_filter'})
        pps.append({'key': 'ModifyChapters', 'remove_sponsor_segments': cats})
    subs = job.get('subs') or []
    if subs and job['kind'] == 'video':
        o.update(writesubtitles=True, writeautomaticsub=True, subtitleslangs=subs, subtitlesformat='vtt/srt/best')
        if s.get('srt'):
            pps.append({'key': 'FFmpegSubtitlesConvertor', 'format': 'srt', 'when': 'before_dl'})
        pps.append({'key': 'FFmpegEmbedSubtitle', 'already_have_subtitle': bool(s.get('srt'))})
    if s.get('meta', True):
        pps.append({'key': 'FFmpegMetadata', 'add_metadata': True, 'add_chapters': True})
    if s.get('cover', True) and job['kind'] == 'audio':
        o['writethumbnail'] = True
        pps.append({'key': 'FFmpegThumbnailsConvertor', 'format': 'jpg', 'when': 'before_dl'})
        pps.append({'key': 'EmbedThumbnail', 'already_have_thumbnail': False})
    if job.get('split'):
        pps.append({'key': 'FFmpegSplitChapters', 'force_keyframes': False})
    o.update(extra, format=spec, outtmpl={'default': os.path.join(tmp, 'media.%(ext)s'),
                                          'chapter': os.path.join(tmp, 'ch', '%(section_number)03d - %(section_title).90B.%(ext)s')}, postprocessors=pps,
             progress_hooks=[hook], postprocessor_hooks=[pp], continuedl=True, overwrites=None,
             merge_output_format='mp4/mkv' if job['kind'] == 'video' else None,
             concurrent_fragment_downloads=int(s.get('frag') or 4), ignoreerrors=False)
    if s.get('rate'):
        o['ratelimit'] = int(s['rate']) * 1024
    if job.get('trim'):
        a, b = job['trim']
        o['download_ranges'] = download_range_func(None, [(float(a), float(b) if b else float('inf'))])
    if job.get('index'):
        o['playlist_items'] = str(job['index'])
        o['noplaylist'] = False
    f = job.get('file')
    fresh = bool(f and os.path.exists(f) and time.time() - os.path.getmtime(f) < 3600 and not job.get('retry'))

    def run(ydl):
        if fresh:
            with open(f, encoding='utf-8') as fh:
                info = ydl.sanitize_info(json.load(fh), True)
            try:
                ydl.process_ie_result(info, download=True)
                return
            except yt_dlp.utils.DownloadError as e:
                if classify(clean(e)) == 'space':
                    raise
                st.update(done=0)
        ydl.extract_info(job['url'], download=True)

    try:
        with Y(o) as ydl:
            run(ydl)
        src = st['final']
        if not src or not os.path.exists(src):
            c = [os.path.join(tmp, x) for x in os.listdir(tmp) if x.startswith('media.') and not re.search(r'\.(part|ytdl|jpg|webp|png|vtt|srt|json)$', x)]
            if not c:
                raise Exception('No video found')
            src = max(c, key=os.path.getsize)
        i = st['info']
        title, out = stem_for(job, i, s), folder_for(job, i, s)
        chd = os.path.join(tmp, 'ch')
        if os.path.isdir(chd) and os.listdir(chd):
            names, folder = sorted(os.listdir(chd)), os.path.join(out, title)
            os.makedirs(folder, exist_ok=True)
            files, size = [], 0
            for x in names:
                size += os.path.getsize(os.path.join(chd, x))
                stem, ext = os.path.splitext(x)
                files.append(unique(folder, stem, ext[1:]))
                place(os.path.join(chd, x), files[-1])
            shutil.rmtree(tmp, ignore_errors=True)
            emit(t='done', path=files[0], files=files, size=size, ext=files[0].rsplit('.', 1)[-1])
            return
        tagq = ''
        if job['kind'] == 'video' and res_of(i):
            tagq = f' [{res_of(i)}p]'
        ext = src.rsplit('.', 1)[-1]
        dst = unique(out, title + tagq + (' (clip)' if job.get('trim') else ''), ext)
        size = os.path.getsize(src)
        place(src, dst)
        if s.get('srt'):
            for x in sorted(os.listdir(tmp)):
                if x.endswith('.srt'):
                    place(os.path.join(tmp, x), dst.rsplit('.', 1)[0] + x[len('media'):])
        shutil.rmtree(tmp, ignore_errors=True)
        emit(t='done', path=dst, size=size, ext=ext)
    except BaseException as e:
        traceback.print_exc()
        m = clean(e)
        emit(t='err', code=classify(m), msg=m)
    finally:
        if o.get('cookiefile'):
            try:
                os.remove(o['cookiefile'])
            except OSError:
                pass


def update(root, current):
    """Fetch the newest yt-dlp wheel from PyPI, verify its hash, test it, then report the new folder."""
    import urllib.request, io, zipfile, subprocess, compileall, py_compile
    idx = CFG.get('pypi') or 'https://pypi.org/pypi'

    def meta(p):
        return json.load(urllib.request.urlopen(f'{idx}/{p}/json', timeout=25))

    def wheel(m, into):
        u = next(x for x in m['urls'] if x['packagetype'] == 'bdist_wheel')
        data = urllib.request.urlopen(u['url'], timeout=90).read()
        if hashlib.sha256(data).hexdigest() != u['digests']['sha256']:
            raise Exception('hash mismatch')
        with zipfile.ZipFile(io.BytesIO(data)) as z:
            for n in z.namelist():
                if '..' not in n and not n.startswith('/') and '.data/' not in n:
                    z.extract(n, into)
    new = None
    try:
        m = meta('yt-dlp')
        ver = m['info']['version']
        if ver == current:
            emit(t='upd', state='same', ver=ver)
            return
        r = re.search(r'>=\s*3\.(\d+)', m['info'].get('requires_python') or '')
        if r and int(r.group(1)) > sys.version_info[1]:
            emit(t='upd', state='old', ver=ver)
            return
        emit(t='upd', state='get', ver=ver)
        new = os.path.join(root, 'y-' + ver)
        shutil.rmtree(new, ignore_errors=True)
        wheel(m, new)
        pin = next((re.search(r'==\s*([\w.]+)', d).group(1) for d in m['info'].get('requires_dist') or []
                    if d.startswith('yt-dlp-ejs==')), None)
        wheel(meta(f'yt-dlp-ejs/{pin}' if pin else 'yt-dlp-ejs'), new)
        compileall.compile_dir(new, quiet=2, invalidation_mode=py_compile.PycInvalidationMode.UNCHECKED_HASH)
        t = subprocess.run([sys.executable or CFG['python'], '-c',
                            'import yt_dlp,yt_dlp.extractor,yt_dlp_ejs;yt_dlp.YoutubeDL({"quiet":True})'],
                           env={**os.environ, 'PYTHONPATH': new}, capture_output=True, timeout=120)
        if t.returncode:
            raise Exception('self-test failed: ' + t.stderr.decode(errors='replace')[-200:])
        emit(t='upd', state='ok', ver=ver, dir=new)
    except BaseException as e:
        if new:
            shutil.rmtree(new, ignore_errors=True)
        emit(t='upd', state='fail', code=classify(clean(e)), msg=clean(e))


def watch_stdin():
    try:
        while sys.stdin.buffer.read(1):
            pass
    finally:
        die()


def main():
    try:
        os.setpgrp()
    except OSError:
        pass
    signal.signal(signal.SIGTERM, die)
    cmd = sys.argv[1]
    if cmd == 'serve':
        import yt_dlp, yt_dlp.extractor
        try:
            base_opts('warm') and yt_dlp.YoutubeDL({'quiet': True, 'logger': Log()}).get_info_extractor('Youtube')
        except Exception:
            pass
        emit(t='ready', ver=yt_dlp.version.__version__)
        for line in sys.stdin:
            if line.strip():
                threading.Thread(target=analyze, args=(json.loads(line),), daemon=True).start()
        die()
    threading.Thread(target=watch_stdin, daemon=True).start()
    if cmd == 'download':
        with open(sys.argv[2], encoding='utf-8') as fh:
            download(json.load(fh))
    elif cmd == 'update':
        update(sys.argv[2], sys.argv[3] if len(sys.argv) > 3 else '')
    OUT.flush()
    os._exit(0)


main()
