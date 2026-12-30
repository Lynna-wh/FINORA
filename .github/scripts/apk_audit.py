#!/usr/bin/env python3
"""Static audit of the CI-built APK: identity, manifest, DEX classes/methods/strings. Writes a report; no network."""
import sys, zipfile, struct, hashlib, re, subprocess, json, os

apk, out = sys.argv[1], sys.argv[2]
sha = hashlib.sha256(open(apk, 'rb').read()).hexdigest()
lines = [f"APK: {os.path.basename(apk)} size={os.path.getsize(apk)} sha256={sha}",
         f"git_sha={os.environ.get('GITHUB_SHA','?')} run_id={os.environ.get('GITHUB_RUN_ID','?')}"]

def uleb(b, p):
    r = s = 0
    while True:
        x = b[p]; p += 1; r |= (x & 0x7f) << s; s += 7
        if not x & 0x80: return r, p

def parse_dex(b):
    ss, so = struct.unpack_from('<II', b, 0x38); ts, to = struct.unpack_from('<II', b, 0x40)
    ms, mo = struct.unpack_from('<II', b, 0x58)
    strs = []
    for i in range(ss):
        off, = struct.unpack_from('<I', b, so + 4 * i)
        _, p = uleb(b, off); e = b.index(b'\0', p)
        strs.append(b[p:e].decode('utf-8', 'replace'))
    types = [strs[struct.unpack_from('<I', b, to + 4 * i)[0]] for i in range(ts)]
    methods = []
    for i in range(ms):
        c, _, n = struct.unpack_from('<HHI', b, mo + 8 * i)
        methods.append(types[c] + '.' + strs[n])
    return strs, types, methods

strs, types, methods = set(), set(), set()
z = zipfile.ZipFile(apk)
dex = sorted(n for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n))
for n in dex:
    s, t, m = parse_dex(z.read(n)); strs |= set(s); types |= set(t); methods |= set(m)
lines.append(f"dex_files={dex} strings={len(strs)} types={len(types)} methods={len(methods)}")

def hits(pool, pat, limit=60):
    r = re.compile(pat, re.I); h = sorted(x for x in pool if r.search(x) and not x.startswith('$') and 'PinKt' not in x)
    return len(h), h[:limit]

app_types = {t for t in types if t.startswith('Lcom/finora/')}
app_methods = {m for m in methods if m.startswith('Lcom/finora/')}
lines.append(f"app_types={len(app_types)} app_methods={len(app_methods)}")

sections = [
 ("PIN class/method names in com.finora (active implementation would appear here)", app_types | app_methods, r'(?<![a-z])pin(?![a-z])|pinenabled|pinhash|passcode|applock|lockscreen'),
 ("Biometric in com.finora types/methods", app_types | app_methods, r'biometric'),
 ("Biometric / PIN library classes anywhere", types, r'androidx/biometric|BiometricPrompt|KeyguardManager'),
 ("PIN-related strings (user-visible or keys)", strs, r'(?<![a-z])pin(?![a-z])|kode pin|masukkan pin|app pin|pin_|pinhash'),
 ("FLAG_SECURE usage (setFlags/addFlags/clearFlags on Window)", methods, r'Landroid/view/Window;\.(setFlags|addFlags|clearFlags)'),
 ("Backup crypto: AES/GCM/PBKDF2/SHA-256 strings", strs, r'^(AES/GCM/NoPadding|PBKDF2WithHmacSHA256|SHA-256|AES)$'),
 ("Backup crypto classes in com.finora", app_types, r'BackupCrypto'),
 ("hideAmounts / privacy masking in com.finora", app_types | app_methods, r'hideamounts|masked|privacy'),
 ("Notification action receiver", app_types, r'NotificationActionReceiver'),
 ("Glance widget classes", app_types, r'Widget'),
]
for title, pool, pat in sections:
    n, h = hits(pool, pat)
    lines.append(f"\n## {title}: {n} hit(s)")
    lines += ["  " + x for x in h]

# Manifest via aapt2 (permissions, exported components)
try:
    sdk = os.environ.get('ANDROID_HOME', '')
    aapt2 = sorted(__import__('glob').glob(f"{sdk}/build-tools/*/aapt2"))[-1]
    perms = subprocess.run([aapt2, 'dump', 'permissions', apk], capture_output=True, text=True).stdout
    tree = subprocess.run([aapt2, 'dump', 'xmltree', '--file', 'AndroidManifest.xml', apk], capture_output=True, text=True).stdout
    lines.append("\n## Permissions\n" + perms.strip())
    comp = []; cur = None
    for l in tree.splitlines():
        m = re.search(r'E: (activity|receiver|service|provider)', l)
        if m: cur = [m.group(1), None, None]; comp.append(cur)
        m = re.search(r'name\(0x01010003\)="([^"]+)"', l)
        if m and cur and cur[1] is None: cur[1] = m.group(1)
        m = re.search(r'exported\(0x01010010\)=(\S+)', l)
        if m and cur: cur[2] = m.group(1)
    lines.append("\n## Components (type, name, exported)")
    lines += [f"  {c[0]} {c[1]} exported={c[2]}" for c in comp]
except Exception as e:
    lines.append(f"manifest audit error: {e}")

open(out, 'w').write('\n'.join(lines) + '\n')
print('\n'.join(lines[:3]))
