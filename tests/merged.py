"""Exercise packaged shell code with mocked properties, bind mount and app_process."""
from hashlib import sha256
from pathlib import Path
from subprocess import run
from tempfile import TemporaryDirectory
from xml.etree import ElementTree as ET
import json
import os
import shutil

pkg = Path(os.environ['PAYLOAD'])
assert sha256((pkg/'spk-eq.dex').read_bytes()).hexdigest() == '697491b5c9068fd39bfa136c26f46279ce6afb819ff8f2a15ab2ca0b2a7bb3d9'
assert b'LSpkeqBtBridge;' in (pkg/'spkeq-btbridge.dex').read_bytes()
assert 'Multimedia_Daemon_List' not in (pkg/'files.tsv').read_text()
assert not list(pkg.rglob('*.apk')) and not list(pkg.rglob('libbluetooth_jni.so'))
post = (pkg/'post-fs-data.sh').read_text()
assert post.index('merge/compat.sh') < post.index('if ! is_active')


def executable(path, code):
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text('#!/bin/sh\n'+code)
    path.chmod(0o755)


def check(args, expected, ok=True, **kwargs):
    result = run(args, text=True, capture_output=True, env=dict(env, **kwargs), timeout=8)
    assert (result.returncode == 0) == ok and expected in result.stdout, (args, result)


with TemporaryDirectory() as td:
    root = Path(td)
    module = root/'modules/spk_eq_master'
    script = module/'merge/compat.sh'
    shutil.copytree(pkg/'merge', module/'merge')
    (module/'.runtime').mkdir()
    cfg = root/'spk-eq'
    cfg.mkdir()
    config = cfg/'compat.conf'
    config.write_bytes((pkg/'merge/compat.conf').read_bytes())
    tools = root/'ksu/bin'
    env = dict(PATH=f'{tools}:/usr/bin:/bin', ROOT=td,
               FP='OnePlus/PJZ110/OP5D0DL1:16/BP2A.250605.015/V.3205195-ced00f-d0523d:user/release-keys',
               JNI_SHA='5ea5e3c8a11a44246a2663cc08f43294a7e2e4e13d1a403e4e456f64bce3771d',
               APK_SHA='9160d6b1242b31fe026a51a05564bc1141816ea12287f0625342951b4329a849')
    executable(tools/'getprop', '''
case "$1" in
    ro.product.model) echo PJZ110 ;;
    ro.build.version.sdk) echo 36 ;;
    ro.build.display.id) echo 'PJZ110_16.0.10.501(CN01)' ;;
    ro.build.fingerprint) echo "$FP" ;;
    '')
        for key in "$ROOT"/*lhdc*; do
            [ ! -f "$key" ] || echo "[${key##*/}]: [$(cat "$key")]"
        done
        [ ! -f "$ROOT/persist.bluetooth.a2dp.limit_bitrate" ] || echo '[persist.bluetooth.a2dp.limit_bitrate]: [existing]' ;;
    *) [ ! -f "$ROOT/$1" ] || cat "$ROOT/$1" ;;
esac
''')
    executable(tools/'resetprop', '''
echo "$*" >> "$ROOT/props.log"
case "$1" in
    -n) echo "$3" > "$ROOT/$2" ;;
    -d) rm -f "$ROOT/$2" ;;
    *) exit 1 ;;
esac
''')
    mountinfo = root/'mountinfo'
    mountinfo.touch()
    xml = root/'stock.xml'
    stubs = '''
chown(){ :; }
chcon(){ :; }
stat(){ if [ "$1" = -c ]; then echo u:object_r:system_file:s0; else /usr/bin/stat "$@"; fi; }
mount(){
    [ "$1 $2" = "-o bind" ] && [ "$4" = "$ROOT/stock.xml" ] || exit 1
    echo bind >> "$ROOT/mount.log"
    [ "$FAIL_BIND" != yes ] && ln -f "$3" "$4"
}
umount(){ exit 99; }
sha256sum(){
    case "$1" in
        */libbluetooth_jni.so) echo "$JNI_SHA  $1" ;;
        */Bluetooth.apk) echo "$APK_SHA  $1" ;;
        *) /usr/bin/sha256sum "$@" ;;
    esac
}
'''
    source = script.read_text().replace('/data/adb', td).replace('/proc/self/mountinfo', str(mountinfo))
    source = source.replace('/proc/1/ns/mnt', '/proc/self/ns/mnt')
    source = source.replace('XML=/system_ext/etc/Multimedia_Daemon_List.xml', f'XML={xml}')
    executable(script, stubs + source)
    lhdc = ['sh', str(script), 'lhdc']
    salt = ['sh', str(script), 'salt']
    props = root/'props.log'
    for switch, legacy in [(salt, 'SaltMusicEnhance'), (lhdc, 'op13_lhdc_unlock')]:
        old = root/'modules'/legacy
        old.mkdir()
        check(switch, 'SKIP legacy')
        (old/'disable').touch()
        check(switch, 'SKIP firmware', FP='changed')
    check(lhdc, 'SKIP stock', JNI_SHA='unknown')
    check(lhdc, 'SKIP stock', APK_SHA='unknown')
    assert not props.exists()
    check(lhdc, 'OK LHDC')
    check(lhdc, 'OK LHDC')
    assert props.read_text().splitlines() == ['-n '+p+' true' for p in (
        'vendor.bluetooth.lhdc_codec.supported', 'persist.bluetooth.a2dp.lhdc',
        'persist.bluetooth.a2dp.lhdcv5', 'persist.vendor.bluetooth.3rd.lhdcv5.support')]
    config.write_text('unlock_lhdc_v3=0\nunlock_lhdc_v5=0\nsalt_whitelist=0\n')
    check(lhdc, 'SKIP disabled')
    check(salt, 'SKIP disabled')
    config.write_bytes((pkg/'merge/compat.conf').read_bytes())
    xml.write_text('not stock')
    check(salt, 'SKIP stock')
    mountinfo.write_text(f'1 0 1:2 / {xml} rw\n')
    check(salt, 'SKIP target already mounted')
    mountinfo.write_text('')
    assert not (root/'mount.log').exists()
    original = Path('.local16/stock/Multimedia_Daemon_List.xml')
    if original.exists():
        shutil.copyfile(original, xml)
        check(salt, 'FAIL bind', ok=False, FAIL_BIND='yes')
        assert xml.read_bytes() == original.read_bytes()
        check(salt, 'OK SaltPlayer')
        assert sha256(xml.read_bytes()).hexdigest() == 'fcdab0d396666b606c42b59fb23a4e77f7145c91c69124a685c86d6ca881c99e'
        names = [s.tag for s in ET.parse(xml).getroot() if 'com.salt.music' in [n.text for n in s.findall('name')]]
        assert len(names) == len(set(names)) == 9, names
        check(salt, 'SKIP stock')
        assert (root/'mount.log').read_text().splitlines() == ['bind', 'bind']
        print('SaltPlayer: exact OEM delta, 9 unique sections, duplicate and failed bind passed')
    else:
        print('SKIP Salt positive fixture: provide .local16/stock/Multimedia_Daemon_List.xml')
    print('LHDC: version, JNI/APK guards, four idempotent properties, feature and legacy switches passed')

    # Test the actual CLI with simulated su/app_process and a temporary /dev tree.
    cli = module/'bin/spkeq'
    executable(cli, (pkg/'bin/spkeq').read_text().replace('/data/adb/spk-eq', str(cfg)))
    # The raw service reports only legacy mods. Overlay safe mode on CLI output,
    # never on disk. Require the same boot and every property requested that boot.
    status = cfg/'status.json'
    marker = module/'.runtime/lhdc.log'
    def verify_mode(mode, legacy=False):
        raw = json.dumps({'btCodec': {'lhdcModActive': legacy, 'codec': 'AAC'}}, indent=2)
        status.write_text(raw)
        for cmd in (['status'], ['get'], ['get', '--lite']):
            result = run(['bash', str(cli), *cmd], capture_output=True, text=True, env=env, timeout=8)
            assert result.returncode == 0, result
            data = json.loads(result.stdout)
            bt_state = data.get('status', data)['btCodec']
            assert bt_state['lhdcSafeMode'] == mode, (cmd, mode, bt_state)
            assert bt_state['lhdcModActive'] == (legacy or mode is not None)
            assert bt_state['codec'] == 'AAC'
        assert status.read_text() == raw
    def boot_log(**override):
        result = run(lhdc, env=dict(env, **override), text=True, capture_output=True, check=True)
        marker.write_text(result.stdout)
    verify_mode(None)
    boot_log()
    verify_mode('v5')
    good = marker.read_text()
    marker.write_text(good.replace('boot=', 'boot=stale-'))
    verify_mode(None)
    verify_mode(None, legacy=True)
    boot_log(JNI_SHA='unknown')
    verify_mode(None)
    marker.write_text(good)
    (root/'persist.vendor.bluetooth.3rd.lhdcv5.support').write_text('false')
    verify_mode(None)
    config.write_text('unlock_lhdc_v3=1\nunlock_lhdc_v5=0\n')
    boot_log()
    verify_mode('v3')
    (root/'persist.bluetooth.a2dp.lhdc').write_text('false')
    verify_mode(None)
    print('CLI status/get/lite: LHDC V3/V5, stale boot, firmware rejection, property drift and legacy passed')
    shutil.copyfile(pkg/'spkeq-btbridge.dex', module/'spkeq-btbridge.dex')
    helper = module/'merge/btcodec.sh'
    helper.write_text('pidof(){ echo 123; }\n' + helper.read_text().replace('/data/adb', td).replace('/dev/.spkeq_dex', td+'/stage')
                      .replace('/proc/$spid/environ', td+'/environment'))
    environ = root/'environment'
    environ.write_bytes(b'ANDROID_ROOT=/system\0BOOTCLASSPATH=/system/framework/a.jar:/apex/b.jar\0UNRELATED=never_export\0')
    executable(tools/'busybox', '''
[ "$1" = timeout ] && [ "$5 $6 $7" = "su 1000 -c" ] || exit 90
case "$8" in
    *never_export*) exit 91 ;;
    *"unset LD_LIBRARY_PATH;"*"export ANDROID_ROOT=/system;"*"SpkeqBtBridge --set-bt-codec "*) ;;
    *) exit 92 ;;
esac
case "$SIM" in
  reject) echo 'ERR_BTCODEC target_not_selectable'; exit 1 ;;
  timed) exit 124 ;;
  bad) echo 'OK_BTCODEC type=19'; exit 0 ;;
esac
echo "OK_BTCODEC type=19 srMask=32 bitsMask=2 s1=32776"
''')
    bt = ['bash', str(cli), 'btcodec']
    flag = cfg/'bt_save_pref.flag'
    limit = root/'persist.bluetooth.a2dp.limit_bitrate'
    props.unlink()
    check(bt+['19;id', '8', '2'], 'ERR_BTCODEC', ok=False)
    check(bt+['--nosave', '19', '2', '2', '32777'], 'OK_BTCODEC')
    assert not props.exists() and not flag.exists()
    for failure in ('reject', 'timed', 'bad'):
        check(bt+['--nosave', '19', '8', '2', '32775'], 'ERR_BTCODEC', ok=False, SIM=failure)
        assert not limit.exists() and not flag.exists()
    check(bt+['best'], 'OK_BTCODEC')
    assert flag.read_text().strip() == '19 32 2 32776' and not limit.exists()
    assert props.read_text().splitlines() == [
        '-n persist.bluetooth.a2dp.limit_bitrate false', '-d persist.bluetooth.a2dp.limit_bitrate'] * 4
    props.unlink()
    limit.write_text('true')
    check(bt+['--nosave', 'best'], 'OK_BTCODEC')
    assert not props.exists() and limit.read_text() == 'true'
    environ.write_bytes(b'ANDROID_ROOT=/system;bad\0BOOTCLASSPATH=/x\0')
    check(bt+['best'], 'ERR_BTCODEC android_runtime', ok=False)
    print('BT CLI: save/--nosave, invalid input, rejection, timeout, cleanup and existing property passed')

    service = (pkg/'service.sh').read_text()
    guard = service[service.index('# spkeq-reboot-guard'):service.index('setprop ctl.start mio-dolby-crash')]
    test = root/'guard-test.sh'
    executable(test, '''
P="$ROOT"
getprop(){ [ "$1" != sys.powerctl ] || echo "$SHUTDOWN"; }
log(){ :; }
eq_pids(){ :; }
audio_crashed(){ [ "$CRASH" = yes ]; }
''' + guard.replace('/data/system/shutdown-checkpoints/', td+'/') + '\necho "FAILED $bad"\n')
    check(['sh', str(test)], 'INTERRUPTED', SHUTDOWN='reboot')
    check(['sh', str(test)], 'FAILED', SHUTDOWN='reboot', CRASH='yes')
    check(['sh', str(test)], 'FAILED')
    print('Shutdown guard: normal reboot interruption vs crash and unexpected exit passed')
