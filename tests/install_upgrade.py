"""Exercise the packaged SDK 36 installer, boot guards and game adapters in temporary trees."""
from pathlib import Path
from hashlib import sha256
from subprocess import run
from tempfile import TemporaryDirectory
from zipfile import ZipFile
import os
import shutil
import sys

ZIP = ZipFile(sys.argv[1])
FP = 'OnePlus/PJZ110/OP5D0DL1:16/BP2A.250605.015/V.3205195-ced00f-d0523d:user/release-keys'
FX = '/odm/etc/audio_effects_config.xml'
CODEC = '/vendor/etc/media_codecs_vendor_audio.xml'
STOCK = Path('.local16/stock')
STUBS = '''
ui_print() { echo "$*"; }
abort() { echo "$*"; exit 42; }
chown() { :; }
chcon() { :; }
sync() { :; }
set_perm() { :; }
set_perm_recursive() { :; }
getprop() {
  case "$1" in
    ro.product.model) echo PJZ110 ;;
    ro.build.version.sdk) echo "$SDK" ;;
    ro.build.fingerprint) echo "$FP" ;;
  esac
}
'''


def write(path, data):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(data)
    path.chmod(0o755)


def shell(cmd, **env):
    return run(['sh', '-c', STUBS + cmd],
               env=dict(PATH=os.environ['PATH'], **env), timeout=15,
               capture_output=True, text=True)


def install(root, case, error):
    adb = root/'data/adb'
    mod = adb/'modules_update/spk_eq_master'
    prev = adb/'modules/spk_eq_master'
    cfg = adb/'spk-eq'
    nm = adb/'modules/nomount'
    early = root/'metadata/vold/ksu/spk_eq_master'
    early.parent.mkdir(parents=True)
    ZIP.extractall(mod)
    write(adb/'ksud', '#!/bin/sh\nexit 0')
    write(adb/'ksu/bin/busybox', '#!/bin/sh\nexec "$@"')
    version = 874 if case == 'old_nm' else 896
    write(nm/'module.prop', f'id=nomount\nversionCode={version}\n')
    write(nm/'bin/nm', f'#!/bin/sh\n[ "$1" = version ] && exit 0\ncat {root}/rules')
    write(root/'rules', '')
    (adb/'metamodule').symlink_to(nm)
    if case == 'disabled':
        (nm/'disable').touch()
    if case in ('conflict', 'pending'):
        (adb/('modules' if case == 'conflict' else 'modules_update')/'dolby_pjz110_fix').mkdir()
    for line in (mod/'early/vintf.tsv').read_text().splitlines():
        src, target, _, ours, _ = line.split()
        assert sha256((mod/'early'/src).read_bytes()).hexdigest() == ours
        dest = root/target[1:]
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(mod/'early'/src, dest)
    if case == 'one_xml':
        (mod/'early/vintf.tsv').write_text(line+'\n')
    if case == 'bad_xml':
        (mod/'early'/src).write_text('broken')
    if case == 'missing_bridge':
        (mod/'spkeq-btbridge.dex').unlink()
    if case == 'truncated':
        rows = (mod/'files.tsv').read_text().splitlines()
        (mod/'files.tsv').write_text('\n'.join(rows[:-1])+'\n')
    if case == 'template':
        (mod/'initrc/dolby.rc').write_text('broken')
    # Use a synthetic stock effects file; never require or redistribute the OEM XML.
    fx = root/FX[1:]
    write(fx, 'stock-fx')
    conf = mod/'stock.conf'
    stock = dict(l.split('=', 1) for l in conf.read_text().splitlines())
    conf.write_text(conf.read_text().replace(stock['EFFECTS_STOCK'], sha256(fx.read_bytes()).hexdigest()))
    codec = root/CODEC[1:]
    codec.parent.mkdir(parents=True, exist_ok=True)
    shutil.copyfile(STOCK/'media_codecs_vendor_audio.xml', codec)
    upgrade = case in ('upgrade', 'split', 'foreign', 'rule', 'removed', 'missing')
    if upgrade:
        ZIP.extractall(prev)
        write(prev/'backend', 'nomount\n')
        shutil.copyfile(prev/'bin/oplus.xml', prev/('system'+FX))
        for row in (prev/'files.tsv').read_text().splitlines():
            src, target, *_ = row.split()
            if target in (FX, CODEC) or Path(target).parent == Path('/system_ext/lib64'):
                live = root/target[1:]
                live.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(prev/src, live)
                if Path(target).parent == Path('/system_ext/lib64'):
                    library = live
        if case == 'split':
            (prev/'system/system_ext').rename(prev/'system_ext')
        if case == 'foreign':
            library.write_bytes(b'foreign')
        if case == 'rule':
            write(root/'rules', f'{FX} -> /another/provider [UID: 0-9999]\n')
        if case == 'removed':
            (prev/'remove').touch()
        if case == 'missing':
            (prev/'files.tsv').unlink()
        write(cfg/'compat.conf', 'salt_whitelist=0\n')
        write(cfg/'engine.conf', 'preset=vocal\n')
        write(cfg/'dolby_stack.conf', 'FIX_AC3=0\n')
    if case == 'effects':
        fx.write_text('foreign')
    if case == 'codec':
        codec.write_text('foreign')
    for name in ('customize.sh', 'common.sh', 'meta.sh'):
        file = mod/name
        s = file.read_text().replace('/data/adb', str(adb)).replace('/metadata', str(root/'metadata'))
        s = s.replace('-e "$target"', f'-e "{root}$target"').replace('sha "$target"', f'sha "{root}$target"')
        file.write_text(s.replace('cmp -s "$path" "$2"', f'cmp -s "$path" "{root}$2"'))
    proc = shell('. "$MODPATH/customize.sh"', MODPATH=str(mod), KSU='true',
                 SDK='37' if case == 'sdk' else '36', FP='other' if case == 'ota' else FP,
                 APATCH='true' if case == 'ap' else '')
    assert proc.returncode == (42 if error else 0) and (error or '安装完成') in proc.stdout, (
        case, proc.stdout[-440:], proc.stderr[:300])
    if upgrade:
        assert (cfg/'compat.conf').read_text() == 'salt_whitelist=0\n'
        assert (cfg/'engine.conf').read_text() == 'preset=vocal\n'
        assert (cfg/'dolby_stack.conf').read_text() == 'FIX_AC3=0\n'
    if error:
        assert not early.exists() and (upgrade or not cfg.exists()), case
        return
    assert (mod/'skip_mount').exists() and (mod/'backend').read_text().strip() == 'nomount'
    assert (mod/('system'+FX)).read_bytes() == ZIP.read('bin/oplus.xml' if upgrade else 'bin/dolby.xml')
    if not upgrade:
        assert (cfg/'compat.conf').read_bytes() == ZIP.read('merge/compat.conf')
        assert 'pa_drive=0' in (cfg/'engine.conf').read_text().splitlines()
        assert 'ATMOS_GAME=3' in (cfg/'dolby_stack.conf').read_text().splitlines()
        post_fs(root, mod, early, nm)
        boot_guards(root, early)
    rc = (mod/'initrc/dolby.rc').read_text()
    assert '@PREINIT@' not in rc and 'property:init.svc.hwservicemanager=running' in rc
    for name in ('early.sh', 'gate.sh'):
        assert f'/system/bin/sh {early}/{name}' in rc and (early/name).is_file()


def post_fs(root, mod, early, nm):
    """Run post-fs-data with a fake nm; exercise the KernelSU split-directory layout."""
    write(early/'bound', Path('/proc/sys/kernel/random/boot_id').read_text())
    for partition in ('odm', 'system_ext', 'vendor'):
        sub = mod/'system'/partition
        sub.rename(mod/partition)
        sub.symlink_to('../'+partition)
    write(nm/'bin/nm', f'''#!/bin/sh
[ "$1" = version ] && exit 0
[ "$1 $2 $3 $4" = "rule add --uid-range 0-9999" ] || exit 1
shift 4
printf '%s\\n' "$@" > {root}/mapped
''')
    script = (mod/'post-fs-data.sh').read_text()
    script = script.replace('/system/bin/sh "$M/atmosgame.sh"', 'echo games')
    file = mod/'post-test.sh'
    write(file, 'chcon(){ :; }\n'+script)
    run(['sh', str(file)], check=True, timeout=6)
    mapped = (root/'mapped').read_text().splitlines()
    assert len(mapped) == 128 and (mod/'skip_mount').exists()
    for target, source in zip(mapped[::2], mapped[1::2]):
        assert source == str(mod)+target and Path(source).is_file()
    (root/'mapped').unlink()
    (nm/'disable').touch()
    run(['sh', str(file)], check=True, timeout=6)
    assert not (root/'mapped').exists()
    assert (mod/'.runtime/refuse.boot').read_text() == (early/'bound').read_text()


def boot_guards(root, early):
    # Exercise skip/block paths only. Never issue a real mount, reboot or property change.
    script = (early/'early.sh').read_text().replace('/dev/.mio_dolby', str(root/'fake'))
    script = script.replace('mkdir "$T" ||', 'exit 88\nmkdir "$T" ||')
    write(early/'guard.sh', script)
    rows = []
    for line in (early/'vintf.tsv').read_text().splitlines():
        src, target, _, ours, label = line.split()
        rows.append(f'{src}\t{root}{target}\t{ours}\t{ours}\t{label}\n')
    for state, fp, count, marker, msg in [
        ('', 'other', 2, 'skip', '系统已更新'), ('', FP, 1, 'skip', '清单记录不完整'),
        ('started 1', FP, 2, 'blocked', '上次开机没有完成'),
        ('completed 3', FP, 2, 'blocked', '连续 3 次')]:
        (early/'blocked').unlink(missing_ok=True)
        write(early/'vintf.tsv', ''.join(rows[:count]))
        write(early/'boot_try', state+'\n')
        result = run(['sh', '-c', STUBS + 'mount(){ exit 99; }; umount(){ exit 99; }; . "$0"',
                      str(early/'guard.sh')], env=dict(PATH=os.environ['PATH'], SDK='36', FP=fp),
                     capture_output=True, timeout=5)
        assert result.returncode == 0 and msg in (early/marker).read_text(), (state, result)
    gate = (early/'gate.sh').read_text().replace('/data/adb', str(root/'data/adb'))
    gate = gate.replace('/data/vendor/dolby', str(root/'vendor-data'))
    write(early/'test-gate.sh', gate)
    write(early/'bound', Path('/proc/sys/kernel/random/boot_id').read_text())
    (early/'blocked').unlink()
    for _ in range(2):
        run(['sh', '-c', STUBS + 'reboot(){ echo reboot >> "$P/mock"; }; setprop(){ exit 99; }; . "$0"',
             str(early/'test-gate.sh')], check=True, timeout=5)
    assert (early/'blocked').is_file() and (early/'mock').read_text() == 'reboot\n'


def game(root):
    hashes = dict(x.split('=') for x in ZIP.read('atmosgame/stock.conf').decode().splitlines())
    targets = ['4ea2a260777d5a56dc3422a01113c6b21081194529449127d9448adfabc1794b',
               '8c1f0163fee15a6655d32036d88e97309d7579dc062cfedd46e63d85707c2631',
               '094956bff5e0134dbefd3486b0c7dec7ab5a4839bcbad4874fa92968726e1d90']
    ZIP.extractall(root)
    write(root/'common.sh', 'BB=env\nNM_DIR=$M\nconf_tune(){ echo "$MODE"; }\n')
    write(root/'bin/nm', '''#!/bin/sh
case "$2" in
    list) exit 0 ;;
    add) cp "$4" "$3" ;;
    del) rm -f "$3" ;;
esac
''')
    script = (root/'atmosgame.sh').read_text().replace('/system/lib64/', str(root)+'/')
    script = script.replace('/system_ext/lib64/', str(root)+'/')
    write(root/'game.sh', 'chown(){ :; }; chcon(){ :; }; stat(){ echo "$LABEL"; }\n'+script)
    for mode, want in enumerate(targets, 1):
        lib = root/'libwilhelm.so'
        shutil.copyfile(STOCK/lib.name, lib)
        for args, expected in [([], f'ATMOS_GAME {mode} ok'), (['status'], f'atmosgame {mode} {mode}')]:
            p = run(['sh', str(root/'game.sh'), *args], env=dict(PATH=os.environ['PATH'], MODE=str(mode)),
                    timeout=6, capture_output=True, text=True)
            assert p.returncode == 0 and expected in p.stdout, (p.stdout, p.stderr)
        assert sha256(lib.read_bytes()).hexdigest() == hashes[f'OUT_SHA{mode}'] == want
        assert (root/'libgameextimpl.so').exists() == (mode == 3)
    assert not any('libaudioflinger.so' in name for name in ZIP.namelist())


cases = dict(fresh=None, upgrade=None, split=None, missing_bridge='缺少合并组件', disabled='NoMount', old_nm='NoMount',
             truncated='载荷清单缺失', one_xml='VINTF 清单缺失', bad_xml='安装包清单校验失败',
             sdk='只支持 Android 16', ota='只适配 PJZ110', ap='APatch 暂不支持',
             effects='系统配置与适配版本不同', codec='系统配置与适配版本不同', template='早期启动路径错误',
             foreign='同名库无法核实', rule='其他 NoMount', removed='撤销卸载', missing='同名库无法核实',
             conflict='请先卸载 dolby_pjz110_fix', pending='请先卸载 dolby_pjz110_fix')
for case, error in cases.items():
    with TemporaryDirectory() as tmp:
        install(Path(tmp), case, error)
with TemporaryDirectory() as tmp:
    game(Path(tmp))
print(f'{len(cases)} installer cases, 64 scoped mappings, fingerprint/manifest/boot guards, one-shot fallback and GameDAP modes 1–3 passed')
