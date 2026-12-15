#!/usr/bin/env python3
"""Make a new NEMESIS release from the previous one, changing only the migration script.

The APKs and the speed bridge are copied byte for byte from the previous release.
Only svc/migrate.sh (from migration/), mod.json and the package version change.
With --drop-legacy the old dev.ev6.taximeter.prototype APK leaves the module, so
HMG-API uninstalls that app and its data: release it only after a version that
migrates the data (1.0.3) has run on the car.
"""
import argparse, io, json, subprocess, tempfile, zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
REPO = HERE.parent
UUID = '66d41aae-0fdd-843e-b118-1c852240f5f7'
LEGACY = 'dev.ev6.taximeter.prototype'

def unzip(data, dest):
    with zipfile.ZipFile(io.BytesIO(data)) as z: z.extractall(dest)

def zipdir(src, out):
    with zipfile.ZipFile(out, 'x', zipfile.ZIP_DEFLATED) as z:
        for item in sorted(src.rglob('*')):
            if item.is_file(): z.write(item, item.relative_to(src).as_posix())

def main():
    ap = argparse.ArgumentParser(description=__doc__)
    ap.add_argument('--base', type=Path, required=True, help='previous taximeter-experiment-X-nemesis.zip')
    ap.add_argument('--version', required=True)
    ap.add_argument('--key', type=Path, required=True, help='HMG-API mod signing key (uuid %s)' % UUID)
    ap.add_argument('--workspace', type=Path, required=True, help='folder holding simulation_source/build/signclasses and .tools')
    ap.add_argument('--drop-legacy', action='store_true')
    ap.add_argument('--out-dir', type=Path, default=REPO)
    a = ap.parse_args()
    java = a.workspace/'.tools/java-build/jdk-17.0.21+9/Contents/Home/bin/java'
    signing = a.workspace/'simulation_source/build/signclasses'
    sign = lambda *x: subprocess.run([str(java), '-cp', str(signing), 'hmgapi.engine.Signing', *map(str, x)], check=True, capture_output=True, text=True).stdout
    usb_out = a.out_dir/f'taximeter-experiment-{a.version}-nemesis.zip'
    pkg_out = a.out_dir/f'taximeter-experiment-{a.version}-nemesis-package.zip'
    for p in (usb_out, pkg_out):
        if p.exists(): ap.error(f'{p} exists')
    with tempfile.TemporaryDirectory() as tmp:
        t = Path(tmp); usb, pkg, mod = t/'usb', t/'pkg', t/'mod'
        unzip(a.base.read_bytes(), usb)
        inner = usb/'packages/hmgapi.taximeter-experiment.zip'
        unzip(inner.read_bytes(), pkg); inner.unlink()
        unzip((pkg/'mod/package.zip').read_bytes(), mod); (pkg/'mod/package.zip').unlink()
        if UUID not in sign('verify', mod): raise SystemExit('previous release has another signer')
        meta = json.loads((mod/'mod.json').read_text())
        old_version = meta['version']
        for f in (mod/'META-HMGAPI').iterdir(): f.unlink()
        (mod/'META-HMGAPI').rmdir()
        (mod/'svc/migrate.sh').write_bytes((REPO/'migration/migrate.sh').read_bytes())
        meta['version'] = a.version
        if a.drop_legacy:
            meta['apps'] = [x for x in meta['apps'] if x['package'] != LEGACY]
            for name in ('LegacyTaximeter.apk', 'LegacyTaximeter.apk.idsig'):
                (mod/'app'/name).unlink(missing_ok=True)
        (mod/'mod.json').write_text(json.dumps(meta, ensure_ascii=False, indent=2) + '\n', encoding='utf8')
        sign('sign', mod, a.key)
        out = sign('verify', mod)
        if UUID not in out or a.version not in out: raise SystemExit('signature check failed: ' + out)
        zipdir(mod, pkg/'mod/package.zip')
        data = (pkg/'NEMESIS.data').read_text(encoding='utf8')
        data = data.replace(f'package-version={old_version}', f'package-version={a.version}').replace(f' {old_version}, a HMG-API mod', f' {a.version}, a HMG-API mod')
        if f'package-version={a.version}' not in data: raise SystemExit('NEMESIS.data version not updated')
        (pkg/'NEMESIS.data').write_text(data, encoding='utf8')
        zipdir(pkg, pkg_out)
        (usb/'packages').mkdir(exist_ok=True)
        inner.write_bytes(pkg_out.read_bytes())
        readme = usb/'README.txt'
        readme.write_text(readme.read_text(encoding='utf8').replace(old_version, a.version, 1), encoding='utf8')
        zipdir(usb, usb_out)
    print(usb_out); print(pkg_out)

if __name__ == '__main__': main()
