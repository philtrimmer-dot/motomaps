#!/usr/bin/env python3
"""Drives the MotoMaps app on an emulator: adds the sample ride, gets it ready,
simulates the ride, and saves screenshots and screen recordings to ./demo-out.
Used by .github/workflows/android.yml. Needs adb on the PATH and one emulator running."""
import os, re, subprocess, sys, time, xml.etree.ElementTree as ET

OUT = 'demo-out'
os.makedirs(OUT, exist_ok=True)
PKG = 'nz.motomaps.app'


def adb(*a, check=True, **kw):
    return subprocess.run(['adb', *a], check=check, capture_output=True, text=True, **kw).stdout


def shot(name):
    with open(f'{OUT}/{name}.png', 'wb') as f:
        f.write(subprocess.run(['adb', 'exec-out', 'screencap', '-p'], capture_output=True).stdout)
    print('screenshot', name, flush=True)


def nodes():
    adb('shell', 'uiautomator', 'dump', '/sdcard/ui.xml', check=False)
    xml = adb('shell', 'cat', '/sdcard/ui.xml', check=False)
    try:
        return list(ET.fromstring(xml[xml.find('<'):]).iter('node'))
    except Exception:
        return []


def find(text):
    for n in nodes():
        if text.lower() in (n.get('text') or '').lower() or text.lower() in (n.get('content-desc') or '').lower():
            b = [int(x) for x in re.findall(r'\d+', n.get('bounds'))]
            return (b[0] + b[2]) // 2, (b[1] + b[3]) // 2
    return None


def dismiss_anr():
    """The emulator's own launcher sometimes stops responding; press Wait so it doesn't cover the app."""
    if find("responding"):
        w = find('Wait')
        if w:
            adb('shell', 'input', 'tap', str(w[0]), str(w[1]))
            print('dismissed a not-responding dialog', flush=True)
            time.sleep(1)


def wait_for(text, timeout=60):
    end = time.time() + timeout
    while time.time() < end:
        dismiss_anr()
        p = find(text)
        if p:
            return p
        time.sleep(2)
    return None


def tap(text, timeout=60):
    p = wait_for(text, timeout)
    if not p:
        shot('missing-' + re.sub(r'\W+', '-', text)[:30])
        print('could not find', repr(text), flush=True)
        return False
    adb('shell', 'input', 'tap', str(p[0]), str(p[1]))
    print('tapped', repr(text), flush=True)
    time.sleep(1.5)
    return True


def record(name, seconds):
    return subprocess.Popen(['adb', 'shell', 'screenrecord', '--bit-rate', '4000000', '--time-limit', str(seconds), f'/sdcard/{name}.mp4'])


def pull(name):
    adb('pull', f'/sdcard/{name}.mp4', f'{OUT}/{name}.mp4', check=False)


ok = True
adb('logcat', '-c', check=False)
# don't let the emulator's own launcher pop up "isn't responding" over the app
adb('shell', 'settings', 'put', 'secure', 'anr_show_background', '0', check=False)
adb('shell', 'settings', 'put', 'global', 'hide_error_dialogs', '1', check=False)
for perm in ['ACCESS_FINE_LOCATION', 'ACCESS_COARSE_LOCATION', 'POST_NOTIFICATIONS']:
    adb('shell', 'pm', 'grant', PKG, 'android.permission.' + perm, check=False)
adb('shell', 'monkey', '-p', PKG, '-c', 'android.intent.category.LAUNCHER', '1')
time.sleep(8)
dismiss_anr()
shot('1-rides')

# Offline detours: download New Zealand's road data (about 130 MB) while there's a connection
if tap('Download road data', 30):
    time.sleep(10)
    shot('1b-downloading-road-data')
    if wait_for('Road data from', 900):
        shot('1c-road-data-ready')
    else:
        ok = False
        shot('1c-road-data-missing')
else:
    ok = False

rec = record('demo-1-getting-ready', 170)
ok &= tap('Add a sample ride')
time.sleep(8)
shot('2-ride')
ok &= tap('Get ready for offline')
time.sleep(5)
shot('3-getting-ready')
if not wait_for('Simulate ride', 240):
    ok = False
    shot('3b-not-ready')
time.sleep(4)
shot('4-ready')
ok &= tap('Simulate ride')
time.sleep(25)
shot('5-riding')
tap('4×', 10)
time.sleep(40)
shot('6-riding-4x')
rec.wait()
pull('demo-1-getting-ready')

# From here on there is no internet at all: detours have to be worked out on the phone
adb('shell', 'svc', 'wifi', 'disable', check=False)
adb('shell', 'svc', 'data', 'disable', check=False)
adb('shell', 'cmd', 'connectivity', 'airplane-mode', 'enable', check=False)
rec = record('demo-2-riding', 170)
time.sleep(20)
tap('Leave route', 10)
time.sleep(25)
shot('7-off-route')
tap('Rejoin route', 10)
time.sleep(25)
shot('8-back-on-route')
tap('10×', 10)
time.sleep(60)
shot('9-later')
rec.wait()
pull('demo-2-riding')

# Landscape
adb('shell', 'settings', 'put', 'system', 'accelerometer_rotation', '0', check=False)
adb('shell', 'settings', 'put', 'system', 'user_rotation', '1', check=False)
time.sleep(8)
shot('10-landscape')
adb('shell', 'settings', 'put', 'system', 'user_rotation', '0', check=False)
time.sleep(4)

# Miss a waypoint on purpose: leave the route and race past Featherston
rec = record('demo-3-missed-waypoint', 170)
tap('Leave route', 10)
tap('50×', 10)
time.sleep(45)
tap('1×', 10)
time.sleep(12)
shot('12-missed-waypoint')
# skip the missed waypoint from the full-screen menu
if tap('Menu', 20):
    shot('13-menu')
    if not tap('Skip next via point', 10):
        ok = False
else:
    ok = False
tap('Rejoin route', 10)
time.sleep(8)
shot('14-after-skip')
# End this ride part way and save it (it should show as "(part)" in Completed),
# then simulate again from the start, straight through to the overnight stop.
tap('Menu', 10)
tap('End ride', 10)
tap('Tap again to end ride', 8)
shot('14b-after-end')
time.sleep(5)
tap('Simulate ride', 30)
time.sleep(5)
# 10× is about 250 m between fixes; 50× jumps over 1 km at a time, which real GPS never does
tap('10×', 10)
if wait_for('End day', 900):
    tap('1×', 10)
    time.sleep(3)
    shot('15-end-day')
    tap('End day', 10)
    time.sleep(5)
    shot('16-start-day-2')
    if tap('Start day 2', 20):
        shot('17-start-choice')
        tap('Cancel', 10)
else:
    ok = False
    shot('15-no-end-day')
rec.wait()
pull('demo-3-missed-waypoint')
adb('shell', 'input', 'keyevent', '4', check=False)
time.sleep(6)
shot('18-rides-list')
tap('Completed', 10)
time.sleep(4)
shot('19-completed')

# Home screen as it looks signed in (test builds accept a pretend account)
adb('shell', 'am', 'force-stop', PKG, check=False)
adb('shell', 'am', 'start', '-n', f'{PKG}/.MainActivity', '--es', 'demo_account', 'rider@example.com', check=False)
time.sleep(6)
shot('11-home-signed-in')

with open(f'{OUT}/route.json', 'w') as f:
    f.write(adb('shell', 'run-as', PKG, 'cat', 'files/routes/sample-wairarapa.json', check=False))

with open(f'{OUT}/logcat.txt', 'w') as f:
    f.write(adb('logcat', '-d', '-v', 'time', check=False))
# only our app's crashes count (uiautomator itself sometimes falls over)
log = open(f'{OUT}/logcat.txt').read()
crash = bool(re.search(r'FATAL EXCEPTION[^\n]*\n[^\n]*Process: ' + re.escape(PKG), log)) \
    or bool(re.search(r'Fatal signal \d+[^\n]*\(' + re.escape(PKG) + r'\)', log))
on_phone = log.count('route worked out on the phone')
failed = log.count('offline route failed')
print('steps ok:', bool(ok), 'crash:', crash, 'routes on the phone:', on_phone, 'failed:', failed, flush=True)
open(f'{OUT}/result.txt', 'w').write(f'steps ok: {bool(ok)}\ncrash: {crash}\nroutes worked out on the phone: {on_phone}\noffline routes failed: {failed}\n')
