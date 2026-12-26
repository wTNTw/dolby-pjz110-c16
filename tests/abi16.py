"""Optional static check: only the SDK 36 stock DSOs in .local16/abi and the local ZIP."""
import os
import re
import subprocess
import sys
import tempfile
import zipfile
from functools import cache
from pathlib import Path

ndk = Path(os.environ['ANDROID_NDK_HOME'])/'toolchains/llvm/prebuilt/linux-x86_64/bin'
abi = Path('.local16/abi')


@cache
def exports(lib):
    table = subprocess.check_output([ndk/'llvm-nm', '-D', '--defined-only', lib], text=True)
    return {l.split()[-1].split('@')[0] for l in table.splitlines()}


symbols = dict(eff='android.hardware.audio.effect-V2-ndk.so', vcpp='libc++.so', fmq='libfmq.so',
               cutils='libcutils.so', RTLD_DEFAULT='libbinder_ndk.so')
native = Path('src/native/spkeq_effect_aidl.cpp').read_text()
lookups = re.findall(r'dlsym\(\s*(\w+), "([^"]+)"', native)
assert len(lookups) == 9
for handle, symbol in lookups:
    assert symbol in exports(abi/symbols[handle]), symbol
print('SDK 36: all 9 vendor API lookups present')

with zipfile.ZipFile(sys.argv[1]) as archive, tempfile.TemporaryDirectory() as tmp:
    targets = []
    for name in archive.namelist():
        if name.startswith('system/vendor/lib64/') and name.endswith('.so') or name.endswith('/libspkeqaidl.so'):
            lib = Path(archive.extract(name, tmp))
            if lib.name.startswith(('libswspatializer', 'libsp_', 'libpjzvqe', 'libswvqe', 'libspkeq')):
                targets.append(lib)
    assert len(targets) == 9
    for lib in targets:
        table = subprocess.check_output([ndk/'llvm-readelf', '-d', lib], text=True)
        available = set()
        for soname in re.findall(r'NEEDED.*?\[(.*?)\]', table):
            options = [abi/soname, lib.parent/soname, Path(tmp)/'system/vendor/lib64'/soname]
            matches = [path for path in options if path.is_file()]
            assert matches, soname
            available.update(exports(matches[0]))
        imports = subprocess.check_output([ndk/'llvm-nm', '-D', '-u', lib], text=True)
        required = {l.split()[-1].split('@')[0] for l in imports.splitlines() if ' U ' in l}
        print(lib.name, len(required), 'strong imports;', 'missing:', sorted(required-available))
        assert required <= available, lib.name
