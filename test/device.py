"""Uses the finished app on a running emulator the way a person would, then compares what it saved with the original zip."""
import base64, collections, hashlib, html, os, random, re, shutil, subprocess, sys, time, zipfile

APK, OUT, OLD = sys.argv[1:4]
os.makedirs(OUT, exist_ok=True)
shots = 0


def answers():
    try: return subprocess.run(['adb', 'shell', 'echo ok'], capture_output=True, timeout=30).stdout.strip() == b'ok'
    except subprocess.TimeoutExpired: return False


def frozen():
    """GitHub's test phone now and then stops answering at all, even to an echo. The workflow then starts the test again on a new one."""
    print("The test phone froze: it doesn't even answer an echo. This is no result about the app.")
    for c in ('free -m', 'df -h . /tmp', 'ps -eo pid,stat,rss,etime,comm | grep -E "qemu|adb"', 'tail -15 emulator.log'): print(subprocess.run(c, shell=True, capture_output=True, text=True).stdout)
    sys.stdout.flush(); os._exit(75)


LOOKS = 'dumpsys|uiautomator|screencap|getprop|ls |am stack list|-d' # these only look, so they can look again


def adb(*a, check=True, binary=False, again=4):
    look = again and len(a) > 1 and re.match(LOOKS, a[1])
    try: r = subprocess.run(['adb', *a], capture_output=True, timeout=120 if a[0] in ('shell', 'exec-out', 'logcat') else 400)
    except subprocess.TimeoutExpired:
        print('No answer to', a[:3]); on = answers()
        if not on: subprocess.run(['pkill', '-9', 'adb']); time.sleep(2); on = answers() # the connection, or the phone?
        if not on: frozen()
        if not look: raise SystemExit(f'adb {a} took too long, and the phone does answer')
        return adb(*a, check=check, binary=binary, again=0)
    if check and r.returncode and look and not r.stderr: # it stopped without an error: the connection was cut
        print('The emulator went away, once more:', a[1][:90]); wait(); time.sleep(4)
        return adb(*a, check=check, binary=binary, again=again - 1)
    if check and r.returncode: raise SystemExit(f'adb {a} failed: {r.stdout[-500:]!r} {r.stderr[-500:]!r}')
    return r.stdout if binary else r.stdout.decode(errors='replace')


def wait():
    """Until the phone is there again."""
    try: subprocess.run(['adb', 'wait-for-device'], timeout=90)
    except subprocess.TimeoutExpired: frozen()


def sh(cmd, **k): return adb('shell', cmd, **k)


def nodes():
    for _ in range(8):
        out = sh('rm -f /sdcard/ui.xml; uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; cat /sdcard/ui.xml 2>/dev/null', check=False)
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
    """Scroll until it shows, whole and clear of the bar at the top and of what is at the bottom."""
    last = None
    for _ in range(14):
        n = find(what, 1, optional=True)
        area = next((a['box'] for a in nodes() if re.fullmatch(r'app\.zipsplitter:id/(scroll|list)', a.get('resource-id', '')) and a.get('scrollable') == 'true'), None)
        if n:
            inside = area and n['box'][3] > area[1] and n['box'][1] < area[3]
            clear = n['box'][1] > area[1] + 2 and n['box'][3] < min(area[3], tall - 170) - 2 if inside else n['box'][3] - n['box'][1] > 40 and n['box'][3] < tall - 170
            if clear or n['box'] == last: return n
        last = n and n['box']
        scroll(n['box'][1] <= area[1] + 2 if n and area else up)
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


def ours(seen):
    """The app itself is in front. Its widget on the Home screen carries the app's name too."""
    return any(n.get('package') == 'app.zipsplitter' for n in seen) and not any('launcher' in n.get('package', '') for n in seen)


def back():
    """Back out of another app until the zip splitter is in front again."""
    for _ in range(6):
        sh('input keyevent 4'); time.sleep(1.5)
        if ours(nodes()): return
    raise SystemExit('Back never returned to the app')


def on_screen(what): return any(re.fullmatch(what, n.get('text', '')) for n in nodes())


def home():
    """Go back to the first screen."""
    sh('input keyevent 224; wm dismiss-keyguard', check=False)
    for _ in range(8):
        seen = nodes()
        if any(re.fullmatch('app.zipsplitter:id/(more_sizes|go_settings)', n.get('resource-id', '')) for n in seen): return
        if ours(seen): sh('input keyevent 4'); time.sleep(1.5)
        else: sh('am start -W -n app.zipsplitter/.MainActivity'); time.sleep(1)
    shot('no-first-screen'); raise SystemExit(f'The first screen never came. On screen: {[(n.get("package"), n.get("text")) for n in nodes() if n.get("text")]}')


def key(size):
    """The size's key, not the large number above it, which can be the same."""
    find(str(size)); tap([n for n in nodes() if n.get('text') == str(size)][-1])


def pull(name):
    """One file at a time: GitHub's Android 15 emulator drops its connection now and then in a long copy."""
    os.makedirs(name, exist_ok=True)
    folder = f'/sdcard/Download/Zip splitter/{name}'
    for f in [f for f in sh(f'ls "{folder}"').split('\n') if f]:
        for tries in range(5):
            try: adb('pull', f'{folder}/{f}', f'{name}/{f}'); break
            except SystemExit as e:
                if tries == 4: raise
                print('The emulator went away, once more:', str(e)[-90:]); wait(); time.sleep(4)
    return name


def choose(name):
    if not find(re.escape(name), 6, optional=True): # go to Downloads by the side menu
        tap(find('Show roots'))
        tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
        time.sleep(2)
    tap(seek(re.escape(name)))


sdk = int(sh('getprop ro.build.version.sdk'))
tall = int(re.findall(r'\d+x(\d+)', sh('wm size'))[-1])
rnd = random.Random(7)
make('Trip.zip', [('Trip/', b''), ('Trip/empty.txt', b'')] + [(f'Trip/फ़ोटो {i}.jpg', rnd.randbytes(rnd.randint(50_000, 400_000))) for i in range(50)]
     + [('Trip/తిరుపతి video.mp4', rnd.randbytes(8_000_000)), ('Trip/notes.txt', b'hello ' * 90_000)])
with zipfile.ZipFile('Backup.zip', 'w', zipfile.ZIP_STORED) as z:
    for i in range(120): z.writestr(f'Backup/video {i}.mp4', rnd.randbytes(9_990_000 + i))
# A photo as a camera makes it: big, with a note that says to turn it
open('Photo.java', 'w').write('''
public class Photo { public static void main(String[] a) throws Exception {
    java.util.Random r = new java.util.Random(Integer.parseInt(a[0]));
    int w = Integer.parseInt(a[2]), h = Integer.parseInt(a[3]);
    java.awt.image.BufferedImage i = new java.awt.image.BufferedImage(w, h, 1);
    for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) i.setRGB(x, y, (x / 16 & 255) << 16 | (y / 12 & 255) << 8 | r.nextInt(120) + (x + y) / 60 & 255);
    javax.imageio.ImageIO.write(i, a[1].replaceAll(".*[.]", ""), new java.io.File(a[1])); } }''')
open('Look.java', 'w').write('''
public class Look { public static void main(String[] a) throws Exception {
    java.awt.image.BufferedImage i = javax.imageio.ImageIO.read(new java.io.File(a[0]));
    for (int x : new int[] {i.getWidth() / 8, i.getWidth() * 7 / 8}) { java.awt.Color c = new java.awt.Color(i.getRGB(x, i.getHeight() / 8)); System.out.println(c.getRed() > 180 && c.getGreen() < 80 && c.getBlue() < 80 ? "red" : "other"); } } }''')
CAMERA = b'\xff\xe1\x00\x22Exif\0\0MM\0*\0\0\0\x08\0\x01\x01\x12\0\x03\0\0\0\x01\0\x06\0\0\0\0\0\0'


def picture(seed, name, w, h):
    subprocess.run(['java', '-Djava.awt.headless=true', 'Photo.java', str(seed), name, str(w), str(h)], check=True)
    return open(name, 'rb').read()


photos = []
for i in range(3):
    b = picture(i, 'p.jpg', 4000, 3000); photos.append((f'Goa/IMG_{i}.jpg', b[:2] + CAMERA + b[2:]))
IPHONE, PLACE = open('test/photo.heic', 'rb').read(), bytes.fromhex('0000005100000001') # it is red at the top right, and was taken at 81 degrees east
assert PLACE in IPHONE
SCREEN = picture(9, 'p.png', 1080, 2400)
make('Photos.zip', photos + [('Goa/IMG_9.HEIC', IPHONE), ('Goa/Screenshot.png', SCREEN), ('Goa/broken.jpg', rnd.randbytes(400_000)), ('Goa/notes.txt', b'hello ' * 2000)])
# A photo with a place, larger than the memory that some phones give an app. A normal one is beside it.
GPS = b'\xff\xe1\x00\x34Exif\0\0MM\0*\0\0\0\x08\0\x01\x88\x25\0\x04\0\0\0\x01\0\0\0\x1a\0\0\0\0\0\x01\0\x01\0\x02\0\0\0\x02N\0\0\0\0\0\0\0'
with zipfile.ZipFile('Huge.zip', 'w', zipfile.ZIP_STORED) as z: z.writestr('Huge/large.jpg', b[:2] + GPS + b[2:] + rnd.randbytes(20_000_000)); z.writestr('Huge/normal.jpg', photos[0][1])
make('Office.zip', [(f'Office/Bills/bill {i}.pdf', rnd.randbytes(2_500_000)) for i in range(3)] + [('Office/Tools/setup.exe', rnd.randbytes(900_000)), ('Office/Tools/how to.txt', b'hello ' * 500)]
     + [(f'Office/Plans/plan {i}.pdf', rnd.randbytes(1_500_000)) for i in range(4)])
# One zip in three parts, and one whose download stopped in the middle of a file
make('Parts.zip', [(f'day {i}.txt', rnd.randbytes(300_000)) for i in range(8)])
b = open('Parts.zip', 'rb').read()
for i in range(3): open(f'Parts.zip.00{i + 1}', 'wb').write(b[i * 900_000:(i + 1) * 900_000])
open('Stopped.zip', 'wb').write(open('Office.zip', 'rb').read()[:10_500_000]) # in the second plan
for _ in range(60): # storage can come up a little after the phone does
    if 'ok' in sh('echo ok > /sdcard/Download/ready.txt && cat /sdcard/Download/ready.txt && rm /sdcard/Download/ready.txt', check=False): break
    time.sleep(2)
for f in ('Trip.zip', 'Backup.zip', 'Photos.zip', 'Huge.zip', 'Office.zip', 'Stopped.zip', 'Parts.zip.001', 'Parts.zip.002', 'Parts.zip.003'):
    adb('push', f, '/sdcard/Download/' + f)
    sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{f}')
adb('install', APK)
print('Permissions asked for:', [l.strip() for l in sh('dumpsys package app.zipsplitter').splitlines() if 'android.permission' in l] or 'none')
if sys.argv[4:] and sdk > 32: sh('pm grant app.zipsplitter android.permission.POST_NOTIFICATIONS') # split() answers that question, and may not run
sh('settings put global hide_error_dialogs 1; settings put system screen_off_timeout 1800000; svc power stayon true')


def offline(): sh('cmd connectivity airplane-mode enable' if sdk >= 30 else 'svc wifi disable; svc data disable', check=False); time.sleep(3)


def save():
    """Press Save, and allow notifications the first time Android asks."""
    button = find(r'Save (the zip|(all|the other) \d+ zips)', 60); tap(button)
    if sdk >= 33 and 'POST_NOTIFICATIONS: granted=true' not in sh('dumpsys package app.zipsplitter'):
        n = find('Allow', 6, optional=True)
        if n: shot('may-notify'); tap(n)
    return button


def notes(): return sh('dumpsys notification --noredact')


def split():
    print('1. Split Trip.zip at 3 MB, with no internet')
    offline()
    sh('am start -W -n app.zipsplitter/.MainActivity')
    find('Choose a zip'); shot('first')
    tap(find('.* MB, change the size')); shot('size'); tap(find(r'.*:id/size', by='resource-id')); sh('input text 3'); shot('typing'); sh('input keyevent 66')
    find('3 MB, change the size')
    tap(find('Choose a zip')); time.sleep(2); shot('picker'); choose('Trip.zip')
    find(r'\d+ zips', 40); find('Under 3 MB'); shot('split')
    save()
    find(r'In Download/Zip splitter/Trip', 60); shot('saved')
    compare('Trip.zip', pull('Trip'), 3_000_000)
    tap(find('Share all')); time.sleep(3); shot('share'); print('With the note:', [n['text'] for n in nodes() if 'Each zip opens on its own' in n.get('text', '')]); back()
    tap(find('Show the folder')); time.sleep(3); shot('folder'); back()
    scroll(); shot('list')


def together(files, folder=None, out=True):
    """Unzip: choose these files, in this folder of the zip splitter's or in Downloads."""
    home(); tap(seek('Unzip')); tap(find('Choose the zips')); time.sleep(3)
    if not find(re.escape(files[0]), 3, optional=True):
        tap(find('Show roots')); tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
        for d in ('Zip splitter', folder) if folder else ():
            n = find(re.escape(d), 6, optional=True)
            if n: tap(n)
    for k, f in enumerate(files): tap(seek(re.escape(f)), long=k == 0)
    shot('together-chosen'); tap(find('(?i)select|open'))
    if out: shot('what-is-inside'); tap(find(r'Unzip [\d,]+ files?', 90))


def opened(name):
    subprocess.run(['rm', '-rf', name]); adb('pull', f'/sdcard/Download/Zip splitter/Opened/{name}', name)
    return {os.path.relpath(f'{d}/{f}', name): open(f'{d}/{f}', 'rb').read() for d, _, fs in os.walk(name) for f in fs}


def rejoin():
    print('2. Unzip: a cut file, a zip in parts and a damaged zip')
    holds = [f for f in sorted(os.listdir('Trip')) if b'piece' in zipfile.ZipFile('Trip/' + f).comment]
    os.rename('Trip', 'Trip zips'); together(holds, 'Trip')
    find(r'\d+ files? (is|are) in Download/Zip splitter/Opened/Trip\..*1 cut file was put back together\..*', 60); shot('together')
    whole = zipfile.ZipFile('Trip.zip'); got = opened('Trip')
    for f, b in got.items(): assert b == whole.read(next(n for n in whole.namelist() if n.endswith(f))), f
    assert any(f.endswith('video.mp4') for f in got), list(got); print('MATCH: the cut file, and', len(got) - 1, 'more from the same zips')
    together(['Parts.zip.001', 'Parts.zip.003'], out=False); find('“Parts.zip” comes in parts. Choose these too: Parts.zip.002.', 30); shot('part-missing')
    together(['Parts.zip.001', 'Parts.zip.002', 'Parts.zip.003']); find('8 files are in Download/Zip splitter/Opened/Parts.', 30); shot('parts')
    whole = zipfile.ZipFile('Parts.zip'); assert opened('Parts') == {n: whole.read(n) for n in whole.namelist()}; print('MATCH: the zip in 3 parts')
    home(); tap(find('.* MB, change the size')); tap(find(r'.*:id/size', by='resource-id')); sh('input text 5; input keyevent 66'); tap(find('Choose a zip')); choose('Stopped.zip')
    find('This zip is damaged, but 6 files in it are good..*1 damaged file was left out: plan 1.pdf..*The end of the zip is missing.*', 40); shot('damaged'); save(); find('In Download/Zip splitter/Stopped', 30)
    whole, got = zipfile.ZipFile('Office.zip'), {}
    for f in os.listdir(pull('Stopped')): z = zipfile.ZipFile('Stopped/' + f); assert z.testzip() is None; got.update((n, z.read(n)) for n in z.namelist())
    assert got == {n: whole.read(n) for n in whole.namelist()[:6]}, list(got); print('MATCH: the 6 good files of the damaged zip')


def ways():
    print('4. The Gmail check, main folders, what is in a zip and a number of zips')
    home(); tap(find('.* MB, change the size')); tap(seek('Gmail')); tap(find('Choose a zip')); choose('Office.zip')
    find('Gmail refuses 1 file', 40); find('In zips of their own: setup.exe'); shot('refused')
    tap(find('Gmail refuses 1 file')); find('Leave them out.*'); shot('refused-question'); tap(find('(?i)cancel'))
    tap(seek('How to fill the zips')); tap(find('One zip for each main folder.*')); find('One zip for each main folder'); shot('folders')
    save(); find('In Download/Zip splitter/Office', 40); pull('Office'); shot('folders-saved')
    has = {f: {n.split('/')[1] for n in zipfile.ZipFile('Office/' + f).namelist()} for f in sorted(os.listdir('Office'))}; print(has)
    assert all(len(v) == 1 for v in has.values()) and [f for f in has if 'not-gmail' in f and 'setup.exe' in str(zipfile.ZipFile('Office/' + f).namelist())], has
    everything = [d for f in has for d in digest(zipfile.ZipFile('Office/' + f)) if not d[0].endswith('/')]; assert sorted(everything) == sorted(digest(zipfile.ZipFile('Office.zip'))); print('MATCH: one zip for each folder, and the exe apart')
    tap(seek(r'Office-part\d+-Bills\.zip')); find(r'3 files, .*'); shot('inside'); tap(find(r'.*:id/find', by='resource-id')); sh('input text ill%s2'); find('1 of 3 files'); shot('inside-search'); sh('input keyevent 4'); time.sleep(1)
    home(); tap(find('.* MB, change the size')); tap(seek('A number of zips')); shot('number'); tap(find('Use this number')); find('Split into'); shot('number-first')
    tap(find('Office.zip')); n = find('Change the split', 5, optional=True)
    if n: tap(n)
    find('5 zips', 30); shot('into-5'); save(); find(r'In Download/Zip splitter/Office \(2\)', 40); sizes = [os.path.getsize('Office (2)/' + f) for f in os.listdir(pull('Office (2)'))]; print('Into 5:', sizes); assert len(sizes) == 5
    home(); tap(find('5 zips, change this')); key(30)


def names():
    print('3. A size of their own, choosing files, sharing one by one and past splits')
    home(); tap(find('Choose a zip')); choose('Trip.zip'); find(r'\d+ zips|Fits in one zip', 40); tap(find('Size')); tap(seek('Add your own'))
    tap(find(r'.*:id/own_name', by='resource-id')); sh('input text Work'); tap(find(r'.*:id/own_mb', by='resource-id')); sh('input keyevent 123; input keyevent 67 67 67 67; input text 10'); shot('own-size')
    sh('input keyevent 66'); find('Work, under 10 MB'); shot('own-size-chosen')
    tap(find('Files')); find('Choose files'); shot('files'); tap(find('Tick none')); assert find('Tick a file')['enabled'] == 'false'
    want = ['फ़ोटो 3.jpg', 'notes.txt']
    for f in want: tap(seek(re.escape(f)))
    shot('files-ticked'); tap(find('Use 2 of 53 files')); find('Fits in one zip'); find('2 of 53'); shot('files-chosen')
    save(); find(r'In Download/Zip splitter/Trip \(2\)', 30); pull('Trip (2)')
    got = [d for f in os.listdir('Trip (2)') for d in digest(zipfile.ZipFile('Trip (2)/' + f)) if not d[0].endswith('/')]
    assert sorted(got) == sorted(d for d in digest(zipfile.ZipFile('Trip.zip')) if d[0][5:] in want), got
    print('MATCH: only the 2 ticked files are in the zip')
    home(); tap(seek('Past splits')); find('They take up .* MB.'); shot('past')
    tap(find('Trip')); n = find(r'Share zip 1 of \d+'); shot('past-open'); tap(n); time.sleep(3); shot('share-one')
    apps = [n for n in nodes() if n.get('text') and n.get('package') != 'app.zipsplitter']
    print('To share with:', [n['text'] for n in apps]); assert not any(n['text'] in ('Unzip or split', 'Zip splitter') for n in apps), 'it offers itself'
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
    home(); tap(find('Trip.zip')); find('Save the zip'); shot('after-delete')


def jpeg(b):
    """What the camera wrote, and the width and height."""
    assert b[:2] == b'\xff\xd8', 'no photo'
    o, camera = 2, None
    while True:
        kind, size = b[o + 1], int.from_bytes(b[o + 2:o + 4], 'big')
        if kind == 0xE1 and camera is None: camera = b[o:o + 2 + size]
        if kind in (0xC0, 0xC1, 0xC2): return camera, int.from_bytes(b[o + 7:o + 9], 'big'), int.from_bytes(b[o + 5:o + 7], 'big')
        o += 2 + size


def light():
    print('5. Smaller photos, and photos without their place')
    home(); tap(find('.* MB, change the size')); tap(find(r'.*:id/size', by='resource-id')); sh('input text 1.5; input keyevent 66'); tap(find('Choose a zip')); choose('Photos.zip')
    find('6 photos', 40); find('Kept as they are'); before = find(r'\d+ zips|Fits in one zip')['text']; shot('photos-before')
    tap(find('6 photos')); find('Make them smaller.*'); shot('photos-question'); tap(find('Make them smaller.*'))
    said = find('Smaller: from .* to .*', 90)['text']; shot('photos-after'); after = find(r'\d+ zips|Fits in one zip')['text']; print(before, 'at first, then', after, said); assert before != after
    tap(seek('Place in photos')); tap(find('Remove it.*')); find('Removed from 1 photo', 60); shot('place-removed')
    save(); find('In Download/Zip splitter/Photos', 40)
    was, now = dict(photos), {}
    for f in os.listdir(pull('Photos')):
        z = zipfile.ZipFile('Photos/' + f); assert z.testzip() is None
        now.update((n, z.read(n)) for n in z.namelist())
    with zipfile.ZipFile('Photos.zip') as z: assert sorted(n.replace('.HEIC', '.jpg').replace('.png', '.jpg') for n in z.namelist()) == sorted(now), list(now); assert all(now[n] == z.read(n) for n in ('Goa/broken.jpg', 'Goa/notes.txt'))
    for n, b in was.items():
        camera, w, h = jpeg(now[n]); assert camera == CAMERA and abs(w * 3 - h * 4) < 8 and 1900 < h < 2000 and len(now[n]) < len(b) * 0.7, (n, camera, w, h, len(b), len(now[n]))
    print('MATCH: the photos are smaller and still say which way is up, and the other files are the same')
    b = now['Goa/IMG_9.jpg']; open('iphone.jpg', 'wb').write(b); camera, w, h = jpeg(b); looks = subprocess.run(['java', '-Djava.awt.headless=true', 'Look.java', 'iphone.jpg'], check=True, capture_output=True, text=True).stdout.split()
    print('iPhone photo:', len(IPHONE), 'to', len(b), w, h, looks); assert looks == ['other', 'red'] and w < h and b'iPhone 15' in camera and b'2026:12:01' in camera and PLACE not in b and len(b) < len(IPHONE) * 0.9
    b = now['Goa/Screenshot.jpg']; assert jpeg(b)[1:] == (1080, 2400) and len(b) < len(SCREEN) * 0.9; print('Screenshot:', len(SCREEN), 'to', len(b))


def widget():
    print('6. The widget')
    home(); tap(seek('Settings')); find('Home screen widget'); shot('settings'); tap(find('Home screen widget')); time.sleep(3); shot('pin')
    print('Asked to place it:', [n['text'] for n in nodes() if n.get('text')])
    n = find('(?i)add automatically|add', 6, optional=True) or find('(?i)add to home screen', 6, optional=True)
    if n: tap(n)
    time.sleep(3); sh('input keyevent 3'); time.sleep(3); shot('home')
    print('Home screen:', [n['text'] or n['content-desc'] for n in nodes() if n.get('text') or n.get('content-desc')])
    if find('Zips under.*', 5, optional=True):
        tap(find(r'50|50\sMB|Zips under .*change to 50\sMB')); time.sleep(2)
        find(r'Zips under 50\sMB|50\sMB'); shot('home-50')
        n = find(r'Share zip 1 of \d+', 5, optional=True) # the photos of the part before
        if n:
            tap(n); time.sleep(3); shot('widget-share')
            tap(next(n for n in nodes() if n.get('package') != 'app.zipsplitter' and re.fullmatch(r'Bluetooth|Messages|Messaging|Gmail|Drive|Save to Drive|Quick Share|Nearby Share|Chrome|Print', n.get('text', ''))))
            time.sleep(3); sh('input keyevent 3'); time.sleep(2); find(r'Share zip 2 of \d+', 20); shot('widget-share-next'); print('The widget shared zip 1, and offers zip 2')
        else: print('NOT TESTED: nothing to share on the widget')
        tap(find('Choose a zip|Choose another zip')); time.sleep(3); shot('widget-picker')
        choose('Backup.zip'); find('What do you want to do with this zip.'); find(r'Backup\.zip'); shot('widget-asks'); tap(find('Split'))
        print('The widget set 50 MB, opened the picker, and then asked: unzip or split')
    else:
        print('NOT TESTED: this launcher did not place the widget by itself')
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.AskActivity'); choose('Backup.zip'); tap(find('Split'))


def big():
    print('7. A 1.2 GB zip at 30 MB')
    if not find(r'Backup\.zip', 5, optional=True) or not on_screen(r'\d+ zips'): # the widget part didn't get this far
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.AskActivity'); time.sleep(2); choose('Backup.zip'); tap(find('Split'))
    find(r'\d+ zips', 60); shot('backup')
    tap(find('Size')); shot('size-again'); tap(seek('Gmail')); find('Gmail, under 18 MB'); find('120 zips'); shot('gmail')
    tap(find('Size')); key(30); find('Under 30 MB'); find('40 zips'); t = time.time()
    save(); shot('saving')
    sh('input keyevent 3'); time.sleep(1)
    said = notes(); assert re.search(r'Saving zip \d+ of 40', said), 'no notification while saving'
    assert 'isForeground=true' in sh('dumpsys activity services app.zipsplitter'), 'not saving as a foreground service'
    sh('cmd statusbar expand-notifications'); time.sleep(2); shot('notification'); sh('cmd statusbar collapse')
    where = lambda: [
        (m[1], t[1]) for m in re.finditer(r'(?:Stack|RootTask) id=(\d+)[^\n]*\n((?:(?!Stack id=|RootTask id=)[^\n]*\n?)*)', sh('am stack list') + '\n')
        for t in [re.search(r'taskId=(\d+): app\.zipsplitter/', m[2])] if t]
    before = where(); assert before, 'the app is not among the open apps'
    for b in before: sh(f'am stack remove {b[0] if sdk < 31 else b[1]}')
    time.sleep(1)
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
    tap(find('All 40 zips are saved')); find('In Download/Zip splitter/Backup'); shot('back-in-app'); print('The notification opens the result')
    sh('input keyevent 4'); find('More sizes'); find('Saved'); shot('first-again'); print('Back goes to the first screen')
    print(sh('dumpsys meminfo app.zipsplitter | grep -E "TOTAL PSS|TOTAL "', check=False).strip()[:120])
    compare('Backup.zip', pull('Backup'), 30_000_000)


def trouble():
    print('8. A file that is no zip, stopping, turning, large text, dark mode and Telugu')
    open('Bad.zip', 'wb').write(b'x' * 5000); adb('push', 'Bad.zip', '/sdcard/Download/Bad.zip')
    sh('am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/Bad.zip')
    sh('cmd uimode night yes'); time.sleep(2)
    home(); shot('dark'); key(30); tap(find('Choose a zip')); choose('Bad.zip')
    find('This isn’t a complete zip.*'); shot('bad'); tap(find('Choose another zip')); time.sleep(2); choose('Backup.zip')
    find('40 zips', 40); tap(save()) # Stop takes the place of Save; the screen can't be read while the progress bar moves
    find('Stopped.', 20); left = find(r'Save the other \d+ zips|Save all \d+ zips'); shot('stopped'); print('Stopped, then:', left['text'])
    sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(3); shot('turned'); find(r'Save the other \d+ zips|Save all \d+ zips')
    sh('settings put system user_rotation 0; settings put system font_scale 1.5; cmd uimode night no'); time.sleep(3)
    shot('large-text'); home(); shot('large-text-first'); sh('input keyevent 3'); time.sleep(3); shot('home-large-text'); sh('settings put system font_scale 1.0')
    if sdk < 33: return
    telugu = lambda name: re.search(f'name="{name}">(.*?)<', open('app/src/main/res/values-te/strings.xml', encoding='utf-8').read())[1]
    sh('cmd locale set-app-locales app.zipsplitter --user 0 --locales te'); home(); find(telugu('choose')); shot('telugu')
    tap(seek(telugu('settings'))); find('తెలుగు'); tap(find(telugu('language'))); time.sleep(2); shot('language'); print('Languages to choose:', [n['text'] for n in nodes() if n.get('text')][:9]); back()
    sh('cmd locale set-app-locales app.zipsplitter --user 0 --locales en'); home(); find('Choose a zip'); print('Telugu, and back to English')


def outside():
    """Another app opens or shares one zip, and lets only the screen that asks read it."""
    print('9. A zip from another app: unzip or split')
    sh('am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/Office.zip'); time.sleep(3)
    number = re.search(r'_id=(\d+), _display_name=Office\.zip', sh('content query --uri content://media/external/file --projection _id:_display_name'))[1]
    zip = f'content://media/external/file/{number}'
    ways = {'opened': f'-a android.intent.action.VIEW -d {zip} -t application/zip', 'shared': f'-a android.intent.action.SEND -d {zip} -t application/zip --eu android.intent.extra.STREAM {zip}'}
    for way, intent in ways.items(): # am lets the app read only the -d zip
        for answer in ('Unzip', 'Split'):
            sh('am force-stop app.zipsplitter')
            sh(f'am start -W {intent} --grant-read-uri-permission -n app.zipsplitter/.AskActivity')
            find('What do you want to do with this zip.'); find(r'Office\.zip'); shot(f'{way}-asks'); tap(find(answer))
            if answer == 'Split': find(r'\d+ zips|Fits in one zip', 60)
            else: tap(find(r'Unzip [\d,]+ files?', 60)); find(r'[\d,]+ files are in .*', 90)
            shot(f'{way}-{answer}'); print(f'A zip that another app {way}: {answer}')
    home()


def leave():
    print('10. Leaving the file picker')
    for k in range(3): # the widget's way in, left again without a zip
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.AskActivity'); time.sleep(3); find('Show roots'); back(); home()
        sh('am start -W -a app.zipsplitter.PICK -n app.zipsplitter/.AskActivity'); time.sleep(3)
        for _ in range(6): sh('input keyevent 4')
        time.sleep(1); home(); find('Choose a zip')
        if k == 0: sh('cmd uimode night yes'); time.sleep(2); home()
    sh('cmd uimode night no'); time.sleep(2); home(); print('Back from the picker always ends on the first screen')


def update():
    print('11. An update from version 0.9, offered by a release')
    import functools, http.server, json, threading
    new = re.search(r"versionName '(.*)'", open('app/build.gradle').read())[1]
    data = open(APK, 'rb').read()
    os.makedirs('site', exist_ok=True); open('site/app.apk', 'wb').write(data)

    def offer(sha):
        json.dump({'tag_name': 'v' + new, 'body': "- Smaller photos.\r\n\r\n## What's Changed\r\n* Not this one", 'assets': [
            {'name': 'zip-splitter.apk', 'browser_download_url': 'http://10.0.2.2:8000/app.apk', 'digest': 'sha256:' + sha}]}, open('site/latest.json', 'w'))
    offer('0' * 64)
    threading.Thread(target=http.server.ThreadingHTTPServer(('127.0.0.1', 8000), functools.partial(http.server.SimpleHTTPRequestHandler, directory='site')).serve_forever, daemon=True).start()
    version = lambda: re.search(r'versionName=(\S+)', sh('dumpsys package app.zipsplitter'))[1]
    adb('uninstall', 'app.zipsplitter'); adb('install', OLD); assert version() == '0.9'; offline()
    home(); tap(seek('Settings')); tap(find('Updates')); find('Couldn’t check for updates.*', 40); shot('no-internet'); print('With no internet it says so')
    sh('cmd connectivity airplane-mode disable' if sdk >= 30 else 'svc wifi enable; svc data enable', check=False)
    for _ in range(40):
        if ' 0% packet loss' in sh('ping -c 1 -W 2 10.0.2.2', check=False): break
        time.sleep(3)
    else: print('The phone has no network:', sh('ip route; dumpsys connectivity | grep -m3 NetworkAgentInfo', check=False)[:600])
    time.sleep(5)
    tap(find('Check for updates')); find(f'Version {new} is ready', 40); find('Smaller photos.'); assert not on_screen('Not this one'); shot('update-ready')
    home(); find(f'Version {new} is ready'); shot('update-row'); tap(find('See what’s new'))
    tap(find(f'Update to {new}')); time.sleep(2); shot('allow')
    tap(find('(?i)allow from this source|allow app installs|.*allow.*source.*')); time.sleep(1); back()
    find('The update didn’t download.*', 60); shot('wrong-file'); print('It refused a file that differs from the release')
    offer(hashlib.sha256(data).hexdigest())
    sh('am force-stop app.zipsplitter'); home(); tap(seek('Settings')); tap(find('Updates')); tap(find(f'Update to {new}', 40)) # the screen looks by itself
    n = find('(?i)cancel', 60); shot('android-asks'); tap(n); time.sleep(2)
    assert version() == '0.9'; tap(find(f'Update to {new}')); print('Cancel leaves the app as it was')
    tap(find('(?i)update|install', 60)); end = time.time() + 90
    while version() != new and time.time() < end: time.sleep(2)
    shot('updated'); assert version() == new, version()
    print('UPDATED from 0.9 to', version()); home(); find(ASK); shot('star-after-update'); tap(find('Not now')); time.sleep(1); assert not on_screen(ASK)
    sh('am force-stop app.zipsplitter'); home(); assert not on_screen(ASK); print('It asks for a star once after the update'); tap(seek('Settings')); find(f'You have version {new}.'); shot('new-version')


def low():
    if sdk > 29: return
    print('13. A phone with little memory')
    adb('root'); time.sleep(3); wait()
    sh('setprop dalvik.vm.heapgrowthlimit 16m; setprop dalvik.vm.heapsize 16m; setprop sys.boot_completed 0; stop; start'); end = time.time() + 180 # the emulator does this by itself now and then
    while sh('getprop sys.boot_completed', check=False).strip() != '1': assert time.time() < end, 'Android did not start again'; time.sleep(3)
    time.sleep(10); sh('input keyevent 82', check=False); home()
    tap(find('.* MB, change the size')); tap(find(r'.*:id/size', by='resource-id')); sh('input text 1.5; input keyevent 66'); tap(find('Choose a(nother)? zip')); choose('Photos.zip')
    if not find('Kept', 40, optional=True): tap(seek('Place in photos')); tap(find('Keep it.*'))
    tap(find('6 photos', 40)); tap(find('Make them smaller.*')); print('Photos and a screenshot:', find('Smaller: from .* to .*', 120)['text']); shot('low-photos')
    home(); tap(find('Choose a(nother)? zip')); choose('Huge.zip')
    tap(find('2 photos', 40)); tap(find('Make them smaller.*')); print('A 20 MB photo and a normal one:', find(r'Smaller: from .* to 2\d.*', 120)['text']); shot('low-huge')
    tap(seek('Place in photos')); tap(find('Remove it.*')); print(find('One of the photos is too large for this phone’s memory. The photos still show where they were taken.', 60)['text']); shot('low-place')
    with zipfile.ZipFile('Many.zip', 'w', zipfile.ZIP_STORED) as z:
        for i in range(8000): z.writestr(f'Many/Day {i % 9}/note {i}.txt', rnd.randbytes(500))
    with zipfile.ZipFile('Long.zip', 'w', zipfile.ZIP_STORED) as z:
        for i in range(200_000): z.writestr(f'{i}', b'')
    for f in ('Many.zip', 'Long.zip'): adb('push', f, '/sdcard/Download/' + f); sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{f}')
    home(); tap(find('Choose a(nother)? zip')); choose('Many.zip'); find(r'\d+ zips', 60)
    tap(seek('Files')); find('Many.zip.*8,000 files.*', 60); shot('low-files'); tap(find('Use all 8,000 files')); save(); find('In Download/Zip splitter/Many', 120)
    folder = pull('Many'); assert sum(len(zipfile.ZipFile(f'{folder}/{f}').namelist()) for f in os.listdir(folder)) == 8000
    tap(seek(r'Many-part01\.zip')); print('8,000 files, and in the first zip:', find(r'[\d,]+ files, .*', 60)['text']); shot('low-inside'); sh('input keyevent 4'); time.sleep(1)
    together(['Stopped.zip']); print('A damaged zip, opened:', find('6 files are in .*', 60)['text'][:60])
    home(); tap(find('Choose a(nother)? zip')); choose('Long.zip'); print('200,000 files:', find('This zip’s file list is too long for this phone’s memory.', 90)['text']); shot('low-long')
    together(['Long.zip'], out=False); find('This zip’s file list is too long for this phone’s memory.', 90)
    for n in (15_000, 30_000, 45_000, 60_000): # somewhere here the list only just fits, and each step has to do its work or say why not
        name, long = f'Edge{n}.zip', 'This zip’s file list is too long for this phone’s memory.'
        with zipfile.ZipFile(name, 'w', zipfile.ZIP_STORED) as z:
            for i in range(n): z.writestr(f'Edge/{i}', b'1')
        adb('push', name, '/sdcard/Download/' + name); sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{name}')
        home(); tap(find('Choose a(nother)? zip')); choose(name); said = find(r'\d+ zips|Fits in one zip|' + long, 90)['text']
        if said != long:
            tap(seek('Files')); time.sleep(5); home(); tap(find(re.escape(name))); save(); said += ', then: ' + find(r'In Download/Zip splitter/Edge.*|' + long, 120)['text']
        print(f'{n:,} files:', said)


# Made by 7-Zip with the password secret123, locked with AES
LOCKED = 'UEsDBDMAAQBjAC9/m10AAAAAHAAAAAAAAAAJAAsAZW1wdHkudHh0AZkHAAIAQUUDAADUtgnG5RMpqblxmp184md0xw+EMbrrfWqZR2w4UEsDBDMAAQBjAC9/m10AAAAAQwAAAOABAAAJAAsAaGVsbG8udHh0AZkHAAIAQUUDCACFs9Zsf2f+ZOUn54hQy1iMTnkkSmS+66FBHZO3WFMOcMjj4sj+NX2nSfV4mJDLDOH02sFw22XKX5gc8lBk3rC+IM0yUEsDBDMAAQBjAC9/m10AAAAAJgAAAAoAAAAIAAsAdGlueS5iaW4BmQcAAgBBRQMAADmavEMj1G74Fx4i+uUJkLAxup4zR6EyhkA5ADQCHukDD7kwnUFwUEsBAj8AMwABAGMAL3+bXQAAAAAcAAAAAAAAAAkALwAAAAAAAAAgAAAAAAAAAGVtcHR5LnR4dAoAIAAAAAAAAQAYAIDfn9/sld0BAAAAAAAAAAAAAAAAAAAAAAGZBwACAEFFAwAAUEsBAj8AMwABAGMAL3+bXQAAAABDAAAA4AEAAAkALwAAAAAAAAAgAAAATgAAAGhlbGxvLnR4dAoAIAAAAAAAAQAYAAAVXeDsld0BAAAAAAAAAAAAAAAAAAAAAAGZBwACAEFFAwgAUEsBAj8AMwABAGMAL3+bXQAAAAAmAAAACgAAAAgALwAAAAAAAAAgAAAAwwAAAHRpbnkuYmluCgAgAAAAAAABABgAABVd4OyV3QEAAAAAAAAAAAAAAAAAAAAAAZkHAAIAQUUDAABQSwUGAAAAAAMAAwAxAQAAGgEAAAAA'


def type_into(what, text):
    tap(find(what, by='resource-id')); sh(f'input text {text}'); time.sleep(1)
    if not on_screen('Unzip|Make the zip'): sh('input keyevent 4'); time.sleep(1) # the keyboard is in the way


def passwords():
    print('12. Passwords: unzip a locked zip, keep the password, and make a locked zip')
    if sdk > 32: sh('pm grant app.zipsplitter android.permission.POST_NOTIFICATIONS') # the update part installed the app afresh
    open('Locked.zip', 'wb').write(base64.b64decode(LOCKED))
    open('one.txt', 'wb').write(b'the first file\n' * 500)
    open('two.bin', 'wb').write(rnd.randbytes(2_000_000))
    open('inside.txt', 'wb').write(b'in a folder\n' * 50)
    sh('mkdir -p /sdcard/Download/Pics')
    for f, to in (('Locked.zip', ''), ('one.txt', ''), ('two.bin', ''), ('inside.txt', 'Pics/')):
        adb('push', f, f'/sdcard/Download/{to}{f}'); sh(f'am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/Download/{to}{f}')
    want = {'hello.txt': b'hello from another tool\n' * 20, 'tiny.bin': bytes(range(10)), 'empty.txt': b''}
    together(['Locked.zip']); find('This zip needs a password'); shot('password')
    type_into(r'.*:id/password', 'wrong'); tap(find('Unzip')); find('That password .*', 30); shot('password-wrong')
    tap(find(r'.*:id/password', by='resource-id')); sh('input keyevent 123; ' + 'input keyevent 67; ' * 8); sh('input text secret123'); sh('input keyevent 4'); time.sleep(1)
    tap(find('Remember this password')); tap(find('Unzip'))
    find(r'3 files are in Download/Zip splitter/Opened/Locked\..*', 60); shot('unlocked')
    assert opened('Locked') == want; print('MATCH: the 3 locked files')
    together(['Locked.zip'], out=False); find(r'Opened with a saved password\..*', 40); shot('opened-by-itself')
    tap(find('Unzip 3 files')); find(r'3 files are in Download/Zip splitter/Opened/Locked \(2\)\..*', 60); print('The saved password opened it')

    home(); tap(seek('Make a zip')); tap(find('Add files')); time.sleep(3)
    if not find('one.txt', 3, optional=True): tap(find('Show roots')); tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
    tap(seek('one.txt'), long=True); tap(seek('two.bin')); tap(find('(?i)select|open'))
    find('two.bin', 30); tap(seek('Add a folder')); time.sleep(3)
    if not find('Pics', 10, optional=True): # the folder picker may start at the top of the phone
        n = find('Download', 20, optional=True) # and it can take a while to show what is there
        if n: tap(n)
        else: tap(find('Show roots')); tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
    tap(seek('Pics')); tap(find('(?i)use this folder|select', 8, optional=True) or find('android:id/button1', by='resource-id')) # Android 10 gives that button no words here
    n = find('(?i)allow', 20, optional=True) # this question can take its time
    if n: tap(n)
    find('Folder, 1 file, .*', 30); shot('make')
    tap(seek('No password')); sh('input text open123'); sh('input keyevent 4'); time.sleep(1)
    tap(seek('(?s)Opens almost anywhere.*')); shot('make-locked'); tap(find('Make the zip'))
    said = find(r'.*\.zip is saved', 90)['text']; shot('made'); name = said[:-len(' is saved')]
    subprocess.run(['rm', '-f', 'made.zip']); adb('pull', f'/sdcard/Download/Zip splitter/Made/{name}', 'made.zip')
    z = zipfile.ZipFile('made.zip'); z.setpassword(b'open123')
    got = {n: z.read(n) for n in z.namelist() if not n.endswith('/')}
    assert got == {'one.txt': open('one.txt', 'rb').read(), 'two.bin': open('two.bin', 'rb').read(), 'Pics/inside.txt': open('inside.txt', 'rb').read()}, list(got)
    assert all(i.flag_bits & 1 for i in z.infolist() if not i.is_dir()); print('MATCH: the locked zip that the app made,', name)

    # and with the strong lock, which Python can't open, so 7-Zip does
    tap(find('Make another zip')); tap(find('Add files')); time.sleep(3)
    if not find('one.txt', 3, optional=True): tap(find('Show roots')); tap([n for n in nodes() if n.get('text') == 'Downloads'][-1])
    tap(seek('one.txt'), long=True); tap(seek('two.bin')); tap(find('(?i)select|open'))
    find('two.bin', 30); tap(seek('No password')); sh('input text strong456'); sh('input keyevent 4'); time.sleep(1); tap(find('Make the zip'))
    said = find(r'.*\.zip is saved', 90)['text']; name = said[:-len(' is saved')]; adb('pull', f'/sdcard/Download/Zip splitter/Made/{name}', 'strong.zip')
    seven = shutil.which('7z') or r'C:\Program Files\7-Zip\7z.exe'
    r = subprocess.run([seven, 't', '-pstrong456', 'strong.zip'], capture_output=True, text=True, errors='replace')
    assert r.returncode == 0 and 'Everything is Ok' in r.stdout, r.stdout[-600:]; print('MATCH: the strong lock opens in 7-Zip')

    home(); tap(seek('Past splits')); time.sleep(3); assert not on_screen('Made'), 'A new zip shows as a split'
    home(); tap(seek('Settings')); tap(seek('Saved passwords')); find('Locked.zip'); shot('saved-passwords')
    assert not on_screen('secret123'); tap(find('Show')); find('secret123'); tap(find('Hide'))
    sh('locksettings set-pin 1234'); time.sleep(2)
    try:
        home(); tap(seek('Settings')); tap(seek('Saved passwords')); tap(find('Show')); time.sleep(3); shot('prove'); sh('input text 1234; input keyevent 66')
        find('secret123'); print('The password showed after the screen lock'); tap(find('Hide'))
    finally: sh('locksettings clear --old 1234', check=False)
    tap(find('Delete')); tap([n for n in nodes() if n.get('text', '').lower() == 'delete'][-1]); find('No saved passwords yet.'); print('The password showed, and was deleted')


def push(name, to='Download/'):
    adb('push', name, f'/sdcard/{to}{name}'); sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d 'file:///sdcard/{to}{name}'")


PDF = b'%PDF-1.4\n1 0 obj<</Type/Catalog/Pages 2 0 R>>endobj\n2 0 obj<</Type/Pages/Kids[3 0 R 3 0 R]/Count 2>>endobj\n3 0 obj<</Type/Page/Parent 2 0 R/MediaBox[0 0 300 400]/Contents 4 0 R>>endobj\n4 0 obj<</Length 30>>stream\n1 0 0 rg 50 100 200 200 re f  \nendstream endobj\ntrailer<</Root 1 0 R>>\n'


def several():
    print('13. Files that another app shares become one zip, or several')
    for n in ('left.bin', 'right.bin'): open(n, 'wb').write(rnd.randbytes(2_000_000)); push(n)
    time.sleep(3)
    number = re.search(r'_id=(\d+), _display_name=left\.bin', sh('content query --uri content://media/external/file --projection _id:_display_name'))[1]
    uri = f'content://media/external/file/{number}'
    sh('am force-stop app.zipsplitter')
    share = f'am start -W -a android.intent.action.SEND -d {uri} -t application/octet-stream --eu android.intent.extra.STREAM {uri} --grant-read-uri-permission -n app.zipsplitter/.MakeActivity'
    sh(share); find('left.bin'); shot('shared-to-make'); tap(find('Make the zip'))
    find(r'left\.zip is saved', 60); shot('shared-made'); subprocess.run(['rm', '-f', 'left.zip']); adb('pull', '/sdcard/Download/Zip splitter/Made/left.zip', 'left.zip')
    assert zipfile.ZipFile('left.zip').read('left.bin') == open('left.bin', 'rb').read(); print('MATCH: one zip')
    sh(share); find('left.bin'); tap(find('Add files')); time.sleep(3); choose('right.bin'); find('right.bin', 30)
    tap(seek('How many zips')); tap(find('Several, each under your size')); tap(seek('Size')); tap(find(r'.*:id/size', by='resource-id')); sh('input text 3; input keyevent 66')
    shot('several'); tap(find('Make the zips')); find('2 zips saved', 90); shot('several-saved'); got = {}
    for f in os.listdir(pull('left')): assert os.path.getsize('left/' + f) < 3_000_000; got.update((n, zipfile.ZipFile('left/' + f).read(n)) for n in zipfile.ZipFile('left/' + f).namelist())
    assert got == {n: open(n, 'rb').read() for n in ('left.bin', 'right.bin')}, list(got); print('MATCH: two zips under 3 MB')
    home(); tap(seek('Make a zip')); tap(seek('How many zips')); tap(find('One zip')); home()


def looks():
    print('14. Look at files before unzipping, then delete the old zip')
    picture(3, 'Hill.jpg', 1600, 1200); photo = open('Hill.jpg', 'rb').read()
    holds = {'Hill.jpg': photo, 'Paper.pdf': PDF, 'words.txt': b'words to read\n' * 20}
    with zipfile.ZipFile('Looks.zip', 'w', zipfile.ZIP_DEFLATED) as z:
        for n, b in holds.items(): z.writestr(n, b)
    push('Looks.zip'); time.sleep(2)
    together(['Looks.zip'], out=False); find('Unzip 3 files', 40); shot('with-eyes')
    for f, sees in (('Hill.jpg', 'Hill.jpg'), ('Paper.pdf', 'Page 1 of 2'), ('words.txt', '(?s)words to read.*')):
        tap(find('Open ' + re.escape(f))); time.sleep(3); assert not on_screen('This file can.t be shown here.*'), f
        find(sees, by='text' if f == 'words.txt' else 'content-desc'); shot('see-' + f[:4]); print('Shown before unzipping:', f)
        if f == 'words.txt':
            tap(find('Open in another app')); time.sleep(3); shot('see-elsewhere')
            if not ours(nodes()): back()
        sh('input keyevent 4'); time.sleep(1.5)
    tap(find('Unzip 3 files')); find(r'3 files are in .*', 60); assert opened('Looks') == holds
    assert 'Looks.zip' in sh('ls /sdcard/Download'); tap(find(r'Delete the old zip.*')); shot('delete-old')
    tap([n for n in nodes() if n.get('text', '').lower() == 'delete'][-1]); time.sleep(3)
    assert 'Looks.zip' not in sh('ls /sdcard/Download'), 'The old zip is still there'; assert not on_screen('Delete the old zip.*'); shot('old-deleted'); print('The old zip is gone, its files stay')


def elsewhere():
    print('15. Another folder to save in, and the ways in from the icon')
    sh('mkdir -p /sdcard/AAZips')
    if sdk > 32: sh('pm grant app.zipsplitter android.permission.POST_NOTIFICATIONS') # update() installs the app anew
    home(); tap(seek('Settings')); tap(seek('Where to save')); tap(find('Another folder or SD card')); time.sleep(3); shot('place-picker')
    tap(seek("AAZips")); tap(find('(?i)use this folder|select', 8, optional=True) or find('android:id/button1', by='resource-id'))
    n = find('(?i)allow', 20, optional=True)
    if n: tap(n)
    find('AAZips/Zip splitter', 20); shot('place-chosen')
    push('Office.zip'); together(['Office.zip']); find(r'[\d,]+ files are in AAZips/Zip splitter/Opened/Office\..*', 90); shot('place-unzipped')
    whole = zipfile.ZipFile('Office.zip'); subprocess.run(['rm', '-rf', 'far']); adb('pull', '/sdcard/AAZips/Zip splitter/Opened/Office', 'far')
    got = {os.path.relpath(f'{d}/{f}', 'far'): open(f'{d}/{f}', 'rb').read() for d, _, fs in os.walk('far') for f in fs}
    want = {n: whole.read(n) for n in whole.namelist() if not n.endswith('/')}
    assert sorted(got.values()) == sorted(want.values()), (list(got), list(want)); print('MATCH: unzipped into the chosen folder')
    home(); tap(find('.* MB, change the size')); tap(find(r'.*:id/size', by='resource-id')); sh('input text 5; input keyevent 66'); tap(find('Choose a zip')); choose('Office.zip'); save()
    find('In AAZips/Zip splitter/Office', 60); shot('place-split'); files = [f for f in sh('ls "/sdcard/AAZips/Zip splitter/Office"').split('\n') if f]
    assert files and all(f.endswith('.zip') for f in files), files; tap(find('Show the folder')); time.sleep(3); shot('place-folder'); back()
    home(); tap(seek('Past splits')); find('Office.*', 20); shot('place-past'); tap(find('Office.*')); tap(find('Delete|Delete all')); tap([n for n in nodes() if n.get('text', '').lower() == 'delete'][-1]); time.sleep(3)
    assert 'Office' not in sh('ls "/sdcard/AAZips/Zip splitter"').split('\n'); print('Split there, seen in the past splits, and deleted')
    sh('mv /sdcard/AAZips /sdcard/AAZips2'); home(); tap(seek('Settings')); find('The chosen folder can.t be found.*', 20); shot('place-gone'); sh('mv /sdcard/AAZips2 /sdcard/AAZips')
    home(); tap(seek('Settings')); find('AAZips/Zip splitter', 20); tap(seek('Where to save')); tap(find('Downloads')); find('Download/Zip splitter'); print('A folder that is gone is told, and comes back')
    ids = set(re.findall(r'ShortcutInfo \{id=(\w+)', sh('dumpsys shortcut | grep -A60 app.zipsplitter'))); print('On the icon:', ids or 'not listed here')
    home(); sh('am start -W -a app.zipsplitter.SPLIT -f 0x10008000 -n app.zipsplitter/.MainActivity'); time.sleep(3); find('Show roots'); back(); find('Choose a zip'); print('Split, from the icon, opens the file picker')



ASK = 'If you like the app, please star it on GitHub'


def developer():
    print('16. The first opening asks for a star, and Settings shows who made the app')
    sh('pm clear app.zipsplitter')
    if sdk > 32: sh('pm grant app.zipsplitter android.permission.POST_NOTIFICATIONS')
    home(); find(ASK); shot('star-first'); sh('settings put system accelerometer_rotation 0; settings put system user_rotation 1'); time.sleep(3); find('Choose a zip'); shot('star-turned')
    sh('settings put system user_rotation 0'); time.sleep(3); find(ASK); tap(find('Star')); time.sleep(4); assert not ours(nodes()), 'Star opened no browser'; shot('star-page')
    sh('am force-stop app.zipsplitter'); home(); find('Choose a zip'); assert not on_screen(ASK); print('It asks once, and Star opens the browser')
    for what in ('GitHub', 'Video Splitter', 'HTML Viewer', 'PDF Manager'):
        home(); tap(seek('Settings')); n = seek(what); shot('dev-' + what[:3]); tap(n); time.sleep(4); assert not ours(nodes()), what + ' opened no browser'; sh('am force-stop app.zipsplitter')
    print('The developer card and the three other apps open the browser')


failed = []
for part in (split, rejoin, names, ways, light, widget, big, trouble, outside, leave, update, passwords, several, looks, elsewhere, developer, low):
    if sys.argv[4:] and part.__name__ not in sys.argv[4:]: continue
    try: part()
    except (SystemExit, Exception) as e:
        failed.append(part.__name__); print(f'FAILED in {part.__name__}: {type(e).__name__} {e}')
        wait()
        shot('FAILED-' + part.__name__)
        print('\n'.join(l[:220] for l in adb('logcat', '-d', '-t', '4000').splitlines() if 'ZipSplitter' in l and '\tat ' not in l)[-2500:])
        for _ in range(6): sh('input keyevent 4')
        try: home()
        except (SystemExit, Exception): pass
    sys.stdout.flush()
crash = [l for l in adb('logcat', '-d').splitlines() if re.search(r'Process: app\.zipsplitter|ANR in app\.zipsplitter', l)]
assert not crash, crash
print('No crash')
sys.exit(f'Failed: {failed}' if failed else 0)
