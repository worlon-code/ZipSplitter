"""Uses the finished app on a running emulator the way a person would, then compares what it saved with the original zip."""
import collections, hashlib, html, os, random, re, subprocess, sys, time, zipfile

APK, OUT, OLD = sys.argv[1:4]
os.makedirs(OUT, exist_ok=True)
shots = 0


def adb(*a, check=True, binary=False):
    r = subprocess.run(['adb', *a], capture_output=True, timeout=600)
    if check and r.returncode: raise SystemExit(f'adb {a} failed: {r.stdout[-500:]!r} {r.stderr[-500:]!r}')
    return r.stdout if binary else r.stdout.decode(errors='replace')


def sh(cmd, **k): return adb('shell', cmd, **k)


def nodes():
    for _ in range(8):
        out = sh('uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && cat /sdcard/ui.xml', check=False)
        if '<node' in out: break
        time.sleep(1)
    found = []
    for m in re.finditer(r'<node [^>]*>', out):
        a = {k: html.unescape(v) for k, v in re.findall(r'([\w-]+)="([^"]*)"', m[0])}
        a['box'] = list(map(int, re.findall(r'\d+', a.get('bounds', '0 0 0 0'))))[:4]
        found.append(a)
    return found


def shot(name):
    global shots
    shots += 1
    open(f'{OUT}/{shots:02}-{name}.png', 'wb').write(adb('exec-out', 'screencap', '-p', binary=True))


def find(what, wait=20, by='text', optional=False):
    end = time.time() + wait
    while True:
        for n in nodes():
            if re.fullmatch(what, n.get(by, ''), re.S) or (by == 'text' and re.fullmatch(what, n.get('content-desc', ''), re.S)): return n
        if time.time() > end:
            if optional: return None
            shot('FAILED')
            open(f'{OUT}/ui.txt', 'w').write('\n'.join(str(n) for n in nodes()))
            open(f'{OUT}/log.txt', 'w').write(adb('logcat', '-d', '-t', '3000'))
            raise SystemExit(f'Never saw {what!r}. On screen: {[n["text"] for n in nodes() if n.get("text")]}')


def tap(n, long=False):
    x, y = (n['box'][0] + n['box'][2]) // 2, (n['box'][1] + n['box'][3]) // 2
    sh(f'input swipe {x} {y} {x} {y} 900' if long else f'input tap {x} {y}')
    time.sleep(1)


def scroll(up=False): sh('input swipe 500 %d 500 %d 400' % ((700, 1700) if up else (1700, 700))); time.sleep(1)


def seek(what, up=False):
    """Scroll until it shows, whole and clear of the phone's own buttons at the bottom."""
    last = None
    for _ in range(14):
        n = find(what, 1, optional=True)
        if n and n['box'][3] - n['box'][1] > 40 and (n['box'][3] < tall - 170 or n['box'] == last): return n
        last = n and n['box']
        scroll(up and not n)
    return find(what, 1)


def digest(z):
    return [(i.filename, hashlib.sha256(z.read(i)).hexdigest(), i.date_time, i.compress_type) for i in z.infolist()]


def make(path, files):
    with zipfile.ZipFile(path, 'w', zipfile.ZIP_DEFLATED) as z:
        for n, b in files: z.writestr(n, b)


def compare(src, folder, limit):
    want, got, pieces, sizes = collections.Counter(digest(zipfile.ZipFile(src))), collections.Counter(), {}, []
    for f in sorted(os.listdir(folder)):
        p = f'{folder}/{f}'
        sizes.append(os.path.getsize(p))
        z = zipfile.ZipFile(p)
        assert z.testzip() is None and sizes[-1] < limit, f
        for n in z.namelist():
            m = re.match(r'(.*)\.zip\.(\d+)$', n)
            if m: pieces.setdefault(m[1], []).append((m[2], z.read(n)))
        if not re.search(rb'zip-splitter piece', z.comment): got.update(digest(z))
    for name, l in pieces.items():
        open('joined.zip', 'wb').write(b''.join(b for _, b in sorted(l)))
        got.update(digest(zipfile.ZipFile('joined.zip')))
    assert got == want, (len(want - got), len(got - want))
    print(f'MATCH: {sum(want.values())} files in {len(sizes)} zips, biggest {max(sizes)}, pieces { {k: len(v) for k, v in pieces.items()} }')


def back():
    """Back out of another app until the zip splitter is in front again."""
    for _ in range(6):
        sh('input keyevent 4'); time.sleep(1.5)
        if any(n.get('package') == 'app.zipsplitter' for n in nodes()): return
    raise SystemExit('Back never returned to the app')


def press_stop():
    """The screen can't be read while the progress bar moves, so go to Stop with the Tab key and press Enter."""
    end = time.time() + 25
    while time.time() < end:
        line = next((l for l in sh('dumpsys activity app.zipsplitter').splitlines() if ':id/stop' in l), '')
        if re.search(r'\{\w+ \S+ .F', line): sh('input keyevent 66'); return
        sh('input keyevent 61')
    raise SystemExit('Tab never reached Stop')


def pull(name):
    adb('pull', f'/sdcard/Download/Zip splitter/{name}', '.')
    return name


def choose(name):
    n = find(re.escape(name), 12, optional=True)
    if not n: # go to Downloads by the side menu
        tap(find('Show roots'))
        tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
        n = find(re.escape(name))
    tap(n)


sdk = int(sh('getprop ro.build.version.sdk'))
tall = int(re.findall(r'\d+x(\d+)', sh('wm size'))[-1])
rnd = random.Random(7)
make('Trip.zip', [('Trip/', b''), ('Trip/empty.txt', b'')] + [(f'Trip/फ़ोटो {i}.jpg', rnd.randbytes(rnd.randint(50_000, 400_000))) for i in range(50)]
     + [('Trip/తిరుపతి video.mp4', rnd.randbytes(8_000_000)), ('Trip/notes.txt', b'hello ' * 90_000)])
with zipfile.ZipFile('Backup.zip', 'w', zipfile.ZIP_STORED) as z:
    for i in range(120): z.writestr(f'Backup/video {i}.mp4', rnd.randbytes(9_990_000 + i))
for _ in range(60): # storage can come up a little after the phone does
    if 'ok' in sh('echo ok > /sdcard/Download/ready.txt && cat /sdcard/Download/ready.txt && rm /sdcard/Download/ready.txt', check=False): break
    time.sleep(2)
for f in ('Trip.zip', 'Backup.zip'):
    adb('push', f, '/sdcard/Download/' + f)
    sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{f}')
adb('install', APK)
print('Permissions asked for:', [l.strip() for l in sh('dumpsys package app.zipsplitter').splitlines() if 'android.permission' in l] or 'none')
sh('settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; svc power stayon true')


def offline(): sh('cmd connectivity airplane-mode enable' if sdk >= 30 else 'svc wifi disable; svc data disable', check=False); time.sleep(3)


def save():
    """Press Save, and allow notifications the first time Android asks."""
    tap(seek(r'Save (the zip|(all|the other) \d+ zips)'))
    if sdk >= 33 and 'POST_NOTIFICATIONS: granted=true' not in sh('dumpsys package app.zipsplitter'):
        n = find('Allow', 6, optional=True)
        if n: shot('may-notify'); tap(n)


def notes(): return sh('dumpsys notification --noredact')


def split():
    print('1. Split Trip.zip at 3 MB, with no internet')
    offline()
    sh('am start -W -n app.zipsplitter/.MainActivity')
    find('Choose a zip'); shot('first')
    tap(find(r'.*:id/size', by='resource-id')); sh('input text 3'); shot('typing'); sh('input keyevent 66')
    tap(find('Choose a zip')); time.sleep(2); shot('picker'); choose('Trip.zip')
    find('Choose another zip'); shot('split-top')
    seek(r'Trip\.zip becomes \d+ zips'); shot('split')
    save()
    find(r'Saved in Download/Zip splitter/Trip', 60); shot('saved')
    compare('Trip.zip', pull('Trip'), 3_000_000)
    tap(seek('Share all')); time.sleep(3); shot('share'); back()
    tap(seek('Show the folder')); time.sleep(3); shot('folder'); back()
    scroll(); shot('list')


def rejoin():
    print('2. Rejoin the cut file')
    tap(seek('Choose the pieces')); time.sleep(3); shot('pieces-picker')
    if not find(r'Trip-part\d+\.zip', 3, optional=True):
        tap(find('Show roots')); tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
        for d in ('Zip splitter', 'Trip'):
            n = find(d, 6, optional=True)
            if n: tap(n)
    holds = [f for f in sorted(os.listdir('Trip')) if b'piece' in zipfile.ZipFile('Trip/' + f).comment]
    for k, f in enumerate(holds): tap(seek(re.escape(f)), long=k == 0)
    shot('pieces-chosen')
    tap(find('(?i)select|open'))
    for _ in range(3): scroll(up=True)
    seek('“.* video.mp4” is whole again.*'); shot('rejoined')
    adb('pull', '/sdcard/Download/Zip splitter/', 'all')
    j = [f'{d}/{f}' for d, _, fs in os.walk('all') for f in fs if 'rejoined' in f]
    assert digest(zipfile.ZipFile(j[0]))[0] == [d for d in digest(zipfile.ZipFile('Trip.zip')) if d[0].endswith('.mp4')][0]
    print('MATCH: the rejoined file')


def names():
    print('3. A size of their own, choosing files, sharing one by one and past splits')
    seek('Add your own', up=True); tap(find('Add your own'))
    tap(find(r'.*:id/own_name', by='resource-id')); sh('input text Work'); tap(find(r'.*:id/own_mb', by='resource-id')); sh('input text 10'); shot('own-size')
    sh('input keyevent 66'); time.sleep(1); n = find('Work.10.MB'); assert n['selected'] == 'true'; shot('own-size-chosen')
    tap(seek('Choose which files')); find('Choose files'); shot('files'); tap(find('Tick none')); assert find('Tick a file')['enabled'] == 'false'
    want = ['फ़ोटो 3.jpg', 'notes.txt']
    for f in want: tap(seek(re.escape(f)))
    shot('files-ticked'); tap(find('Use 2 of 53 files')); seek('2 files fit in one zip'); shot('files-chosen')
    save(); seek(r'Saved in Download/Zip splitter/Trip \(2\)'); pull('Trip (2)')
    got = [d for f in os.listdir('Trip (2)') for d in digest(zipfile.ZipFile('Trip (2)/' + f)) if not d[0].endswith('/')]
    assert sorted(got) == sorted(d for d in digest(zipfile.ZipFile('Trip.zip')) if d[0][5:] in want), got
    print('MATCH: only the 2 ticked files are in the zip')
    tap(seek('See past splits')); find('They take up .* MB.'); shot('past')
    tap(find('Trip')); n = find(r'Share zip 1 of \d+'); shot('past-open'); tap(n); time.sleep(3); shot('share-one')
    apps = [n for n in nodes() if n.get('text') and n.get('package') != 'app.zipsplitter']
    print('To share with:', [n['text'] for n in apps]); assert not any(n['text'] == 'Split this zip' for n in apps), 'it offers itself'
    tap(next(n for n in apps if re.fullmatch(r'Bluetooth|Messages|Messaging|Gmail|Drive|Save to Drive|Quick Share|Nearby Share|Chrome|Print', n['text']))); time.sleep(3); shot('app-picked')
    if not find(r'Share zip 2 of \d+', 3, optional=True): back()
    find(r'Share zip 2 of \d+'); find('Shared'); shot('one-shared'); print('The first zip is marked as shared, and the button goes on to the second')
    tap(find(r'Share zip 2 of \d+')); time.sleep(6); shot('share-second'); print('The second time:', [n['text'] for n in nodes() if n.get('text')][:4]); back(); find(r'Share zip 2 of \d+')
    sh('input keyevent 4'); find(r'Open Trip, .* 1 shared')
    tap(find(re.escape('Trip (2)'))); tap(find('Delete')); find('Delete this zip\\?'); shot('delete'); tap(find('(?i)delete')); find('They take up .* MB.'); time.sleep(1)
    left = sh('ls "/sdcard/Download/Zip splitter"').split('\n'); assert 'Trip' in left, left
    if sdk == 29: assert not sh('ls "/sdcard/Download/Zip splitter/Trip (2)"').strip(); print('Android 10 keeps the empty folder') # an app can't delete a folder there
    else: assert 'Trip (2)' not in left, left
    assert not find('Open Trip .2.,.*', 2, optional=True); shot('deleted'); print('Deleted from the phone:', left)
    sh('input keyevent 4'); find('Save the zip'); shot('after-delete')


def widget():
    print('4. The widget')
    tap(seek('Add the widget')); time.sleep(3); shot('pin')
    print('Asked to place it:', [n['text'] for n in nodes() if n.get('text')])
    n = find('(?i)add automatically|add', 6, optional=True) or find('(?i)add to home screen', 6, optional=True)
    if n: tap(n)
    time.sleep(3); sh('input keyevent 3'); time.sleep(3); shot('home')
    print('Home screen:', [n['text'] or n['content-desc'] for n in nodes() if n.get('text') or n.get('content-desc')])
    if find('Zips under.*', 5, optional=True):
        tap(find('50|50 MB|Zips under .*change to 50 MB')); time.sleep(2)
        find('Zips under 50 MB|50 MB'); shot('home-50')
        tap(find('Choose a zip')); time.sleep(3); shot('widget-picker')
        choose('Backup.zip')
        print('The widget set 50 MB and opened the picker')
    else:
        print('NOT TESTED: this launcher did not place the widget by itself')
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.MainActivity'); choose('Backup.zip')


def big():
    print('5. A 1.2 GB zip at 30 MB')
    if not find(r'Backup\.zip.*', 5, optional=True): # the widget part didn't get this far
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.MainActivity'); time.sleep(2); choose('Backup.zip')
    find(r'Backup\.zip becomes \d+ zips', 60); shot('backup-top')
    for _ in range(6): scroll(up=True)
    find('Choose another zip')
    tap(find('Gmail.18.MB')); time.sleep(1); shot('gmail'); seek(r'Backup\.zip becomes \d+ zips')
    for _ in range(6): scroll(up=True)
    tap(find('30')); time.sleep(1)
    seek(r'Backup\.zip becomes \d+ zips'); t = time.time()
    save(); shot('saving')
    sh('input keyevent 3'); time.sleep(1)
    said = notes(); assert re.search(r'Saving zip \d+ of 40', said), 'no notification while saving'
    assert 'isForeground=true' in sh('dumpsys activity services app.zipsplitter'), 'not saving as a foreground service'
    sh('cmd statusbar expand-notifications'); time.sleep(2); shot('notification'); sh('cmd statusbar collapse')
    where = lambda: [
        (m[1], t[1]) for m in re.finditer(r'(?:Stack|RootTask) id=(\d+)[^\n]*\n((?:(?!Stack id=|RootTask id=)[^\n]*\n?)*)', sh('am stack list') + '\n')
        for t in [re.search(r'taskId=(\d+): app\.zipsplitter/', m[2])] if t]
    before = where(); assert before, 'the app is not among the open apps'
    sh(f'am stack remove {before[0][0] if sdk < 31 else before[0][1]}'); time.sleep(1)
    assert not where(), 'the app is still among the open apps'
    print('Taken off the list of open apps while it saves')
    sh('input keyevent 223'); end = time.time() + 400 # the screen is off from here
    while 'All 40 zips are saved' not in notes():
        assert time.time() < end, 'no notification at the end'
        time.sleep(2)
    print(f'Saved in the background, with the screen off, in about {time.time() - t:.0f} s')
    sh('input keyevent 224; wm dismiss-keyguard'); time.sleep(2)
    assert 'isForeground=true' not in sh('dumpsys activity services app.zipsplitter'), 'the service stayed'
    sh('cmd statusbar expand-notifications'); time.sleep(2); shot('notification-done')
    tap(find('All 40 zips are saved')); seek('Saved in Download/Zip splitter/Backup'); shot('back-in-app'); print('The notification opens the result')
    print(sh('dumpsys meminfo app.zipsplitter | grep -E "TOTAL PSS|TOTAL "', check=False).strip()[:120])
    compare('Backup.zip', pull('Backup'), 30_000_000)


def trouble():
    print('6. A file that is no zip, stopping, turning, large text and dark mode')
    open('Bad.zip', 'wb').write(b'x' * 5000); adb('push', 'Bad.zip', '/sdcard/Download/Bad.zip')
    sh('am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/Bad.zip')
    sh('cmd uimode night yes'); time.sleep(2)
    seek('Choose another zip', up=True); shot('dark')
    sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.MainActivity'); time.sleep(2); choose('Bad.zip')
    seek('This isn’t a complete zip.*'); shot('bad')
    sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.MainActivity'); time.sleep(2); choose('Backup.zip')
    seek(r'Backup\.zip becomes \d+ zips'); save(); press_stop()
    find('Stopped.', 20); left = seek(r'Save the other \d+ zips|Save all \d+ zips'); shot('stopped'); print('Stopped, then:', left['text'])
    sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(3); shot('turned')
    sh('settings put system user_rotation 0; settings put system font_scale 1.5; cmd uimode night no'); time.sleep(3)
    for _ in range(6): scroll(up=True)
    shot('large-text'); sh('input keyevent 3'); time.sleep(3); shot('home-large-text'); sh('settings put system font_scale 1.0')


def update():
    print('7. An update from version 0.9, offered by a release')
    import functools, http.server, json, threading
    new = re.search(r"versionName '(.*)'", open('app/build.gradle').read())[1]
    data = open(APK, 'rb').read()
    os.makedirs('site', exist_ok=True); open('site/app.apk', 'wb').write(data)
    json.dump({'tag_name': 'v' + new, 'assets': [{'name': 'zip-splitter.apk', 'browser_download_url': 'http://10.0.2.2:8000/app.apk', 'digest': 'sha256:' + '0' * 64}]}, open('site/latest.json', 'w'))
    threading.Thread(target=http.server.ThreadingHTTPServer(('127.0.0.1', 8000), functools.partial(http.server.SimpleHTTPRequestHandler, directory='site')).serve_forever, daemon=True).start()
    version = lambda: re.search(r'versionName=(\S+)', sh('dumpsys package app.zipsplitter'))[1]
    adb('uninstall', 'app.zipsplitter'); adb('install', OLD); assert version() == '0.9'; offline()
    sh('am start -W -n app.zipsplitter/.MainActivity')
    tap(seek('Check for updates')); find('Couldn’t check for updates.*', 40); shot('no-internet'); print('With no internet it says so')
    sh('cmd connectivity airplane-mode disable' if sdk >= 30 else 'svc wifi enable; svc data enable', check=False)
    for _ in range(40):
        if ' 0% packet loss' in sh('ping -c 1 -W 2 10.0.2.2', check=False): break
        time.sleep(3)
    else: print('The phone has no network:', sh('ip route; dumpsys connectivity | grep -m3 NetworkAgentInfo', check=False)[:600])
    time.sleep(5)
    tap(seek('Check for updates')); find(f'.*Version {new} is ready above.*', 40)
    for _ in range(6): scroll(up=True)
    shot('update-ready'); tap(find(f'Update to {new}')); time.sleep(2); shot('allow')
    tap(find('(?i)allow from this source|allow app installs|.*allow.*source.*')); time.sleep(1); back()
    find('The update didn’t download.*', 60); shot('wrong-file'); print('It refused a file that differs from the release')
    json.dump({'tag_name': 'v' + new, 'assets': [{'name': 'zip-splitter.apk', 'browser_download_url': 'http://10.0.2.2:8000/app.apk', 'digest': 'sha256:' + hashlib.sha256(data).hexdigest()}]}, open('site/latest.json', 'w'))
    tap(seek('Check for updates')); find(f'.*Version {new} is ready above.*', 40)
    for _ in range(6): scroll(up=True)
    tap(find(f'Update to {new}')); n = find('(?i)cancel', 60); shot('android-asks'); tap(n); time.sleep(2)
    assert version() == '0.9'; tap(find(f'Update to {new}')); print('Cancel leaves the app as it was')
    tap(find('(?i)update|install', 60)); end = time.time() + 90
    while version() != new and time.time() < end: time.sleep(2)
    shot('updated'); assert version() == new, version()
    print('UPDATED from 0.9 to', version()); sh('am start -W -n app.zipsplitter/.MainActivity'); seek(f'You have version {new}.*'); shot('new-version')


failed = []
for part in (split, rejoin, names, widget, big, trouble, update):
    if sys.argv[4:] and part.__name__ not in sys.argv[4:]: continue
    try: part()
    except (SystemExit, Exception) as e:
        failed.append(part.__name__); print(f'FAILED in {part.__name__}: {type(e).__name__} {e}')
        shot('FAILED-' + part.__name__)
        print('\n'.join(l[:220] for l in adb('logcat', '-d', '-t', '4000').splitlines() if 'ZipSplitter' in l and '\tat ' not in l)[-2500:])
        for _ in range(6): sh('input keyevent 4')
        sh('am start -W -n app.zipsplitter/.MainActivity'); time.sleep(2)
        for _ in range(6): scroll(up=True)
    sys.stdout.flush()
crash = [l for l in adb('logcat', '-d').splitlines() if re.search(r'Process: app\.zipsplitter|ANR in app\.zipsplitter', l)]
assert not crash, crash
print('No crash')
sys.exit(f'Failed: {failed}' if failed else 0)
