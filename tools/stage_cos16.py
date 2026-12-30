"""Stage the pinned v4.1 payload for PJZ110 16.0.10.501. No device/network access."""
from hashlib import sha256
from pathlib import Path
from subprocess import check_output
from xml.etree import ElementTree as ET
from zipfile import ZipFile
import re
import shutil
import sys

INPUT = Path('.local16')
BASE = INPUT / 'spk-eq-v4.1.zip'
BASE_SHA = '8a3e77cee0eec05570cb3d7633433effbcd2e42824d26f3a3b631a0655a4a1a4'
MANIFEST = '6a0ba8db62519cc63ad78c9aa9b5227c4007a6e8617152aeb88d6f1762a95b48'
CODECS = '7243761f12b860cd9edc37295f3f3452d159e11249baab8525e59f65f5e392dc'
PLAYER = 'af107857a71ddff429eb8c623f030775e2230a9730539dd471e5b86c8916b4cc'
NU = 'fa70374026583daed0fda563a2682d1dd943067843d4593def57a44cd9d3d578'
SL = '20dd553ebefaca76a30461f7c5ee61f67514d4d8ba0aac1b3ee82eb9eed9b729'
GX = 'af5fdab67e572a120de01acc3e68ce2b99034d662e7cc6ec753156d17ebd3bd2'
FX = 'system/odm/etc/audio_effects_config.xml'
OLD_CODEC = '/vendor/etc/media_codecs_c2_audio.xml'
NEW_CODEC = '/vendor/etc/media_codecs_vendor_audio.xml'


def require(ok, msg):
    if not ok:
        raise ValueError(msg)


def digest(data):
    return sha256(data).hexdigest()


def checked(path, expected):
    data = path.read_bytes()
    require(digest(data) == expected, f'Unexpected SHA-256: {path}')
    return data


def replace_once(path, old, new):
    s = path.read_text()
    require(s.count(old) == 1, f'{path}: expected one {old!r}')
    path.write_text(s.replace(old, new))


def verify_instruction(ndk, lib, offset, pattern):
    asm = check_output([ndk / 'llvm-objdump', '-d', f'--start-address={offset}',
                        f'--stop-address={offset + 4}', lib], text=True)
    require(re.search(rf'^\s*{offset:x}:\s+[a-f0-9]+[ \t]+{pattern}', asm, re.M),
            f'Unrecognized instruction: {asm}')


def game(pkg, ndk):
    # Android 16: keep libaudioflinger.so stock. Only relax processedType in GameExtImpl.
    gx = pkg / 'atmosgame/libgameextimpl.so'
    data = checked(gx, '31a368f979d6b36df3241ada2acb27f74bf3a8926910250a948eb34db175754c')
    verify_instruction(ndk, gx, 0x1298, r'b\.ne\s+0x13cc')
    fixed = data[:0x1298] + bytes.fromhex('1f2003d5') + data[0x129c:]
    require(digest(fixed) == GX, 'GameExtImpl patch')
    gx.write_bytes(fixed)

    # Generate per-mode tables, never ship an OEM OpenSL library.
    lib = INPUT / 'stock/libwilhelm.so'
    stock = checked(lib, SL)
    verify_instruction(ndk, lib, 0x21754, 'paciasp')
    verify_instruction(ndk, lib, 0x1f1f4, r'mov\s+w8, #0x8000')
    verify_instruction(ndk, lib, 0x217b8, r'cbnz\s+x0, 0x217d0')
    verify_instruction(ndk, lib, 0x2180c, r'adrp\s+x0,')
    ret_true = (0x21754, '20008052c0035fd6')
    patches = {1: [ret_true, (0x1f1f4, '08008052')], 2: [ret_true], 3: [(0x217b8, '15000014')]}
    config = [f'STOCK_SHA={SL}', f'GX_SHA={GX}']
    for mode, changes in patches.items():
        output = bytearray(stock)
        table = []
        for at, value in changes:
            new = bytes.fromhex(value)
            output[at:at+len(new)] = new
            table.append(f'{at}\t{len(new)}\t{octal(new)}\n')
        (pkg / f'atmosgame/mode{mode}.tsv').write_text(''.join(table))
        config.append(f'OUT_SHA{mode}={digest(output)}')
    (pkg / 'atmosgame/stock.conf').write_text('\n'.join(config) + '\n')


def octal(data):
    return ''.join('\\%03o' % byte for byte in data)


def player(pkg, out, ndk):
    def row(at, old, new):
        return f'{at:x}\t{old.hex()}\t{new.hex()}\t{octal(new)}\n'

    lib = INPUT / 'stock/liboplusmediaplayerservice.so'
    data = checked(lib, PLAYER)
    rows = []
    for at, target in [(0x1b698, 0x1b6f8), (0x1c080, 0x1c11c)]:
        verify_instruction(ndk, lib, at, rf'cbz\s+w0, 0x{target:x}')
        word = (0x14000000 | (target-at)//4).to_bytes(4, 'little')
        rows.append(row(at, data[at:at+4], word))
    (pkg / 'player.tsv').write_text(''.join(rows))

    lib = INPUT / 'stock/libmediaplayerservice.so'
    data = checked(lib, NU)
    start, call = 0x1819a0, 0xd68cc
    verify_instruction(ndk, lib, call, r'ldrb\s+w8, \[x28, #0x241\]')
    plt = check_output([ndk/'llvm-objdump', '-d', '--start-address=0x17fa48',
                        '--stop-address=0x17fa4c', lib], text=True)
    require('<property_get_int32@plt>' in plt, 'NuPlayer PLT')
    code = checked(out/'nuplayer16.bin', 'b2ca4637aa7952899f6116027d1c961065f115771645814fcaa8523b3747debe')
    require(data[start:start+len(code)] == bytes(len(code)) and start+len(code) <= 0x182000,
            'NuPlayer padding')
    # Publish the call last, only once the entire stub is in place.
    rows = [row(start+i, bytes(4), code[i:i+4]) for i in range(0, len(code), 4) if any(code[i:i+4])]
    rows.append(row(call, data[call:call+4], (0x94000000 | (start-call)//4).to_bytes(4, 'little')))
    (pkg/'nuplayer.tsv').write_text(''.join(rows))


def manifests(pkg):
    stock = checked(INPUT/'stock/system_ext_manifest_16.0.10.501.xml', MANIFEST)
    manager = b'<hal format="hidl" max-level="8">\n        <name>android.hidl.manager</name>'
    require(stock.count(manager) == 1, 'HIDL manager')
    data = stock.replace(manager, manager.replace(b' max-level="8"', b''))
    require(digest(data) == 'f975a0b581afcc48c7ad93bb7f715feb7f356ed06e1eaccf9a827c71674872cd',
            'Framework manifest')
    (pkg/'early/vintf/system_ext.xml').write_bytes(data)
    path = pkg/'early/vintf.tsv'
    rows = [line.split('\t') for line in path.read_text().splitlines()]
    require(len(rows) == 2 and rows[0][0] == 'vintf/system_ext.xml', 'VINTF layout')
    rows[0][2:4] = [MANIFEST, digest(data)]
    for source, _, _, want, _ in rows:
        ET.fromstring(checked(pkg/'early'/source, want))
    path.write_text(''.join('\t'.join(row)+'\n' for row in rows))

    # Do not overwrite the existing 7142-byte C2 list with the two Dolby entries.
    old = pkg/('system'+OLD_CODEC)
    blocks = re.findall(rb'[ \t]*<MediaCodec name="c2\.dolby\..*?</MediaCodec>\n', old.read_bytes(), re.S)
    original = checked(INPUT/'stock/media_codecs_vendor_audio.xml', CODECS)
    end = b'    </Decoders>\n'
    require(len(blocks) == 2 and original.count(end) == 1, 'Codec declarations')
    merged = original.replace(end, b''.join(blocks)+end)
    ET.fromstring(merged)
    require(digest(merged) == 'dbadadf74ffced7c630c06751ac6e100fb5c417767d62a03d6c00643997cade8',
            'Merged vendor codec list')
    (pkg/('system'+NEW_CODEC)).write_bytes(merged)
    old.unlink()

    for name in ('files.tsv', 'labels.tsv'):
        path = pkg/name
        rows = [line.replace(OLD_CODEC, NEW_CODEC).split('\t') for line in path.read_text().splitlines()]
        require(len(rows) == len({r[0] for r in rows}) == 64, name)
        for r in rows:
            f = pkg/r[0]
            require(f.is_file(), str(f))
            if name == 'files.tsv':
                require(r[0] == 'system'+r[1], r[0])
                r[2] = str(f.stat().st_size)
            else:
                f.chmod(int(r[1], 8))
        path.write_text(''.join('\t'.join(row)+'\n' for row in rows))
    (pkg/'stock.conf').write_text(
        'EFFECTS_STOCK=f80ad6eff3f9ea5de7e7500ba8159df2d02052b37d031d8f35e1475603664eea\n'
        f'CODECS_STOCK={CODECS}\nPLAYER_STOCK={PLAYER}\nNUPLAYER_STOCK={NU}\n'
        f'EFFECTS_AIO={digest((pkg/FX).read_bytes())}\n')


def stage(pkg, out, ndk):
    # The public git tree omits the integrated payload. Only consume the verified release,
    # never run its installer on the build host. Rebuild the DSP, VQE, dex and UI locally.
    checked(BASE, BASE_SHA)
    with ZipFile(BASE) as z:
        z.extractall(pkg)
    shutil.copytree('module', pkg, dirs_exist_ok=True)
    # WSL/DrvFS can report mode 0777 even for non-executable source files.
    for path in pkg.rglob('*'):
        path.chmod(0o755 if path.is_dir() else 0o644)
    for name, target in [('classes.dex', 'spk-eq.dex'), ('spkeq-btbridge.dex', 'spkeq-btbridge.dex'),
                         ('spatial-response', 'bin/spatial-response'),
                         ('libspkeqaidl.so', 'system/odm/lib64/soundfx/libspkeqaidl.so'),
                         ('libpjzvqeaidl.so', 'system/vendor/lib64/soundfx/libpjzvqeaidl.so')]:
        shutil.copyfile(out/name, pkg/target)
    # Keep the pinned v4.1 renderer as-is; no patching the AC-4 library.
    checked(pkg/'system/system_ext/lib64/libcodec2_soft_ac4dec_dolby.so',
            '970756232c566c024845184c61e5d2a5210f15a5c0a0f9ee924a8d2d8f59fece')
    require((pkg/FX).read_bytes() == (pkg/'bin/dolby.xml').read_bytes(), 'Default renderer')
    replace_once(pkg/'common.sh', 'NM_MIN=785', 'NM_MIN=875')
    replace_once(pkg/'common.sh', 'NoMount 版本低于 2.3.1', 'NoMount 版本低于 2.4.0')
    replace_once(pkg/'hrir.sh', '17.0.1.202 原厂房间模型', '16.0.10.501 原厂房间模型')
    hrir = pkg/'hrir.sh'
    for op, var in [('add', 'f'), ('del', 'f'), ('del', 'g')]:
        target = f'"$D/SPAT_AUDIOX_ROOMMODEL_${var}.bin"'
        replace_once(hrir, f'rule {op} {target}', f'rule {op} --uid-range 0-9999 {target}')
    gate = pkg/'early/gate.sh'
    for op in ('add', 'del'):
        replace_once(gate, f'rule {op} "$target"', f'rule {op} --uid-range 0-9999 "$target"')
    replace_once(gate, '[ "$n" -gt 0 ]', '[ "$n" -eq 64 ]')
    replace_once(gate, '文件清单为空', '文件清单数量异常')
    replace_once(gate, '    echo "FILES_OK $n"', '''    echo "FILES_OK $n"
    manifests=0''')
    replace_once(gate, '        if [ "$backend" = nomount ]; then swap', '''        manifests=$((manifests+1))
        if [ "$backend" = nomount ]; then swap''')
    replace_once(gate, '    done < "$P/vintf.tsv"\nfi\nif [ -n "$why" ]; then',
                 '''    done < "$P/vintf.tsv"
    [ -n "$why" ] || [ "$manifests" = 2 ] || why='双清单记录不完整'
fi
if [ -n "$why" ]; then''')
    replace_once(pkg/'initrc/dolby.rc', '    start mio-dolby-hidl\n    start mio-dolby-dms',
                 '    start mio-dolby-dms')
    with (pkg/'initrc/dolby.rc').open('a') as rc:
        rc.write('\non property:debug.mio.dolby.ready=1 && property:init.svc.hwservicemanager=running\n'
                 '    start mio-dolby-hidl\n')
    game(pkg, ndk)
    player(pkg, out, ndk)
    manifests(pkg)
    for f in [*pkg.rglob('*.sh'), pkg/'bin/spkeq', pkg/'bin/spatial-response', pkg/'atmosprobe']:
        f.chmod(0o755)
    (pkg/'skip_mount').touch()


if __name__ == '__main__':
    stage(*map(Path, sys.argv[1:]))
