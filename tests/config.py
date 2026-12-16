"""Run CLI validation, atomicity, locking, injection defense & JSON checks without touching a device."""
import base64, json, subprocess, tempfile
from pathlib import Path

with tempfile.TemporaryDirectory() as tmp:
    cli = Path(tmp, 'cli')
    config = Path(tmp, 'engine.conf')
    code = Path('module/bin/spkeq').read_text()
    assert code.count('D="/data/adb/spk-eq"') == 1
    cli.write_text(code.replace('D="/data/adb/spk-eq"', f'D="{tmp}"'))
    def call(*args, ok=True):
        p=subprocess.run(['bash',str(cli),*args],text=True,capture_output=True)
        assert (p.returncode==0)==ok and p.stdout.startswith('OK' if ok else 'ERR'),p
        return p
    call('set','width','60')
    before=config.read_bytes()
    for bad in ['bal_land=3.8','drive=9','bal_port=-4','bass_trim=6.001','limiter=-25','limiter=1','mid_trim=0\nother=1','deesser=2','foo']:
        call('set-multi','width=20',bad,ok=False)
        assert config.read_bytes()==before
    call('set-multi','width=20','bal_port=-3.0','mid_trim=6.0','limiter=-24.0','deesser=0','width=10')
    assert config.read_text().count('width=10\n')==1 and 'deesser=0\n' in config.read_text()
    parallel=[subprocess.Popen(['bash',str(cli),'set',k,v],stdout=subprocess.PIPE)
              for k,v in [('width','42'),('drive','2'),('frame_ms','10'),('mbc','0'),('deesser','1')]]
    for p in parallel: assert p.wait()==0
    assert {'width=42','drive=2','frame_ms=10','mbc=0','deesser=1'}<=set(config.read_text().splitlines())

    # Music recommend lifecycle & consistency
    call('music','on')
    call('set','speaker_dap_guard','1')
    call('set','dolby_per_bt','1')
    call('set','dolby_per_bt','2',ok=False)
    call('set','dolby_split_hp','1')
    call('set','dolby_split_hp','2',ok=False)
    assert 'dolby_split_hp=1' in config.read_text()
    call('set','speaker_dap_guard','2',ok=False)
    assert 'speaker_dap_guard=1' in config.read_text()
    call('set','music_keep_dolby','1')
    assert 'music_hp_mode=keep' in config.read_text()
    call('set','music_keep_dolby','0')
    assert 'music_hp_mode=spatial' in config.read_text()
    call('set','music_keep_dolby','1')
    call('set','music_hp_mode','spatial')
    call('set','music_hp_mode','invalid',ok=False)
    assert 'music_recommend=1' in config.read_text() and 'music_hp_mode=spatial' in config.read_text()
    call('preset','vocal')
    assert 'music_recommend=0' in config.read_text() and 'width=42' in config.read_text()
    call('music','on')
    call('music','off')
    assert 'preset=vocal' in config.read_text() and 'music_recommend=0' in config.read_text()

    # all-devices 1, set-conf-b64, set-hp-conf-b64, slot-save, slot-create exit music_recommend=1
    call('music','on')
    r=call('all-devices','1')
    assert 'music_recommend=0' in r.stdout and 'music_recommend=0' in config.read_text()
    call('all-devices','0')

    b64_eq=base64.b64encode(b'100:2.0:1.4:PK\n').decode()
    b64_nm=base64.b64encode('测试槽'.encode()).decode()
    call('music','on')
    r=call('set-hp-conf-b64',b64_eq)
    assert 'music_recommend=0' in r.stdout and 'music_recommend=0' in config.read_text()

    call('music','on')
    r=call('slot-create',b64_nm,b64_eq)
    assert r.stdout.splitlines()[0]=='OK s1' and 'music_recommend=0' in r.stdout

    call('music','on')
    r=call('slot-save','s1',b64_eq)
    assert 'music_recommend=0' in r.stdout and 'music_recommend=0' in config.read_text()

    # slot-delete & pa-reset must PRESERVE music_recommend=1
    call('music','on')
    call('pa-reset')
    assert 'music_recommend=1' in config.read_text()
    call('slot-delete','s1')
    assert 'music_recommend=1' in config.read_text()

    # Multiline injection defense on pkg and slot id
    call('app-set','com.valid.app\nevil','k1_evo','0',ok=False)
    call('slot-rename','s1\nevil',b64_nm,ok=False)

    # 7-column app-set with empty 6th col (mbcMode=follow) + btMode=lowlat must not collapse tabs
    call('app-set','com.game.demo','punch','0',base64.b64encode('测试游戏'.encode()).decode(),'70','follow','lowlat')
    # Inject C0 control chars, backslashes & quotes into service.log and verify `spkeq get` emits valid JSON
    Path(tmp,'service.log').write_bytes(b'ok\\path\\"q"\x01\x07\x1b[31mred\tline\n')
    g=subprocess.run(['bash',str(cli),'get'],text=True,capture_output=True,check=True)
    bundle=json.loads(g.stdout)
    assert 'ok\\path\\"q"' in bundle['logs']
    assert len(bundle['appRules'])==1
    assert bundle['appRules'][0]['mbcMode']=='' and bundle['appRules'][0]['btMode']=='lowlat'
    assert bundle['appRules'][0]['volPct']==70
    assert '\x01' not in bundle['logs'] and '\x1b' not in bundle['logs']

    assert bundle['appRules'][0]['dapProfile']==-1
    for profile in ('0','7','follow'):
        call('app-set','com.game.demo','punch','0','','-1','follow','follow',profile)
        bundle=json.loads(subprocess.check_output(['bash',str(cli),'get'],text=True))
        assert bundle['appRules'][0]['dapProfile']==(-1 if profile=='follow' else int(profile))
    call('app-set','com.game.demo','punch','0','','-1','follow','follow','8',ok=False)
    # Invalid engine.conf directory guard
    config.unlink()
    config.mkdir()
    call('set','width','1',ok=False)
print('Atomic settings, injection defense, music-rec consistency, 7/8-col app rules & JSON passed')
