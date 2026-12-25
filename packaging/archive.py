"""Create a portable Windows distribution from a clean app image."""
from pathlib import Path
from sys import argv
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(argv[1]).resolve()
out = Path(__file__).resolve().parents[1] / 'target' / 'SystemPulse-Windows-x64.zip'
out.parent.mkdir(exist_ok=True)
for name in ('SystemPulse.exe', 'app/SystemPulse.cfg', 'app/SystemPulse.jar',
             'app/sensors/SystemPulse.Sensors.exe', 'runtime/bin/server/jvm.dll',
             'runtime/bin/jli.dll', 'THIRD-PARTY.md'):
    if not (root / name).is_file():
        raise SystemExit(f'Missing {name}')
with ZipFile(root / 'app/SystemPulse.jar') as jar:
    for name in ('io/systempulse/app/Launcher.class', 'io/systempulse/report/FullReport.class',
                 'win32-x86-64/PulseKernels.dll', 'ui/arcade.png'):
        jar.getinfo(name)
    manifest = jar.read('META-INF/MANIFEST.MF').decode().replace('\r\n ', '')
    paths = next(line for line in manifest.splitlines() if line.startswith('Class-Path: ')).split()[1:]
    if not any(name.endswith('-win.jar') for name in paths):
        raise SystemExit('Expected the Windows build of JavaFX')
    for name in paths:
        if not (root / 'app' / name).is_file():
            raise SystemExit(f'Missing dependency {name}')
with ZipFile(out, 'w', ZIP_DEFLATED, compresslevel=6) as archive:
    for file in sorted(root.rglob('*')):
        if file.is_symlink() or file.name.lower().endswith(('.log','.db','.db-wal','.db-shm')):
            raise SystemExit(f'Unexpected local file: {file}')
        if file.is_file():
            archive.write(file, Path('SystemPulse') / file.relative_to(root))
with ZipFile(out) as archive:
    bad = archive.testzip()
    if bad:
        raise SystemExit(f'Failed CRC: {bad}')
print(out)
