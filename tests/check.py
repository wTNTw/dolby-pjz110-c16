"""Run from repo root after building. Does not access the phone."""
import hashlib
import json
import subprocess
import zipfile
from pathlib import Path
from xml.etree import ElementTree as ET

def route(text):
    p=subprocess.run(['awk','-f','module/bin/route.awk'],input=text,text=True,capture_output=True,check=True)
    return json.loads(p.stdout)

def output(io, active=True, spatial=False):
    return f"""Output thread {io} type {'7 (SPATIALIZER)' if spatial else '0 (MIXER)'}
  I/O handle: {io}
  Standby: {'no' if active else 'yes'}
  Sample rate: 48000
  1 Tracks of which 1 are active
  133 yes 28966/ 1000 10705 141 A 0x000 00000001 00000003 48000 3 1 2
  1 Effect Chains
"""

def effect(name,session=0,suspended='n'):
    return f""" Effect ID 123:
 Session State Registered Internal Enabled Suspended:
 {session} 003 y n y {suspended}
 - name: {name}
"""

def game_confirm(text, session=10705):
    return subprocess.check_output(['awk','-v',f'gameSession={session}','-f','module/bin/route.awk'],
                                   input=text,text=True).strip() == '1'

a=output(37)
game_track=output(557,spatial=True).replace('00000003 48000 3 1','000C003F 48000 3 e')
assert game_confirm(game_track)
assert game_confirm(game_track.replace('7 (SPATIALIZER)','0 (MIXER)'))
assert not game_confirm(game_track,10706)
assert not game_confirm(game_track.replace('3 e 2','3 1 2'))
assert not game_confirm(game_track.replace('48000','96000'))
assert not game_confirm(game_track.replace('Standby: no','Standby: yes'))
assert not game_confirm(game_track+a)
assert not game_confirm(a)
print("Exact game session: active 48 kHz 5.1.2, usage, ambiguity and thread checks passed")
vqe='64a0f614-7fa4-48b8-b081-d59dc954616f'
assert route(a+effect(vqe))['vqe']==1
assert route(a+effect(vqe,0,'y'))['vqe']==0
assert route(a+effect(vqe,10705))['vqe']==0
dolby_spat=effect('Spatializer',-1)+' - UUID: ccd4cf09-a79d-46c2-9aae-06a1698d6c8f\n'
assert route(output(42,True,True)+dolby_spat)['dap']=='spatializer'
assert not route(output(42,True,False)+dolby_spat)['spat']
spat=effect('Oplus Spatializer Effect',-1)
assert route(output(41,False,True)+spat+a)['spat']==0
assert route(output(42,True,True)+spat)['dap']=='spatializer'
assert route(output(42,True,True)+spat)['spatThread']==1
assert route(output(42,True,True))['dap']=='missing' and route(output(42,True,True))['spatThread']==1
assert route(a+effect('DAP'))['spatThread']==0
assert route(a+effect('DAP_game',10705))['gamedap']==1
assert route(a+effect('GameDAP',19))['gamedap']==0
assert route(a+effect('DAP',0,'y'))['dap']=='missing'
assert route(a+effect('DAP'))['dap']=='attached'
assert route(a)['mixer']==1
assert route(a.replace('0 (MIXER)','1 (DIRECT)'))['mixer']==0
assert route(a+output(9))['mixer']==0
assert not route(a+effect('SpkEq Native IIR',0,'y'))['spkeq']
assert route(a+effect('DAP')+output(9))['dap']=='unknown'
assert route(a+effect('SpkEq Native IIR',10705))['spkeq']==1
assert route(output(1,False))['dap']=='idle'
ver=next(x[8:] for x in Path('module/module.prop').read_text().splitlines() if x.startswith('version='))
with zipfile.ZipFile('spk-eq-'+ver+'.zip') as z:
    decoder=z.read('system/system_ext/lib64/libcodec2_soft_ac4dec_dolby.so')
    with zipfile.ZipFile('.local16/spk-eq-v4.1.zip') as base:
        assert decoder == base.read('system/system_ext/lib64/libcodec2_soft_ac4dec_dolby.so')
    assert hashlib.sha256(decoder).hexdigest()=='970756232c566c024845184c61e5d2a5210f15a5c0a0f9ee924a8d2d8f59fece'
    assert z.read('LICENSE-ac4-renderer')==Path('src/ac4/LICENSE').read_bytes()
    assert z.read('bin/dolby.xml')==z.read('system/odm/etc/audio_effects_config.xml')
    assert len(z.read('bin/oplus.xml'))==len(z.read('bin/dolby.xml'))
    stock=ET.fromstring(z.read('bin/oplus.xml'))
    assert [e.get('path') for e in stock.findall('.//{*}library') if e.get('name')=='spatializersw']==['libOplusSpatializerAidl_DKY.so']
    effects=ET.fromstring(z.read('system/odm/etc/audio_effects_config.xml'))
    assert [e.get('path') for e in effects.findall('.//{*}library') if e.get('name')=='spatializersw']==['libswspatializeraidl.so']
    assert [e.get('uuid') for e in effects.findall('.//{*}effect') if e.get('name')=='spatializer']==['ccd4cf09-a79d-46c2-9aae-06a1698d6c8f']
    ET.fromstring(z.read('system/odm/etc/dolby/dax-default-spatializer.xml'))
    assert z.testzip() is None
    for path in z.namelist():
        if path.endswith(('.sh', '.prop', '.rc', '.tsv', '.conf')) or path == 'bin/spkeq':
            assert b'\r' not in z.read(path), path
    manifest = z.read('early/vintf/system_ext.xml')
    original = Path('.local16/stock/system_ext_manifest_16.0.10.501.xml').read_bytes()
    assert original.replace(b' max-level="8"', b'', 1) == manifest
    assert b'android.hidl.token' in manifest and b'max-level="8"' in manifest
    assert 'system/vendor/etc/media_codecs_c2_audio.xml' not in z.namelist()
    for table, source, count in [('player.tsv', 'liboplusmediaplayerservice.so', 2),
                                 ('nuplayer.tsv', 'libmediaplayerservice.so', 18)]:
        data = Path('.local16/stock', source).read_bytes()
        rows = z.read(table).decode().splitlines()
        assert len(rows) == count
        for row in rows:
            at, old, new, octal = row.split()
            offset = int(at, 16)
            assert data[offset:offset+4].hex() == old
            assert bytes(int(x, 8) for x in octal.split('\\')[1:]).hex() == new
        if table == 'nuplayer.tsv':
            assert offset == 0xd68cc and new == (0x94000000 | (0x1819a0-offset)//4).to_bytes(4,'little').hex()
    assert hashlib.sha256(z.read('system/vendor/lib64/soundfx/libswvqe.so')).hexdigest()=='50e916ea939367e843c9015c189c87595fb09bfc6616eb3e3af1fcb4b8628f4b'
    for tree in [effects,stock]:
        assert [e.get('uuid') for e in tree.findall('.//{*}effect') if e.get('name')=='pjz_vqe']==['64a0f614-7fa4-48b8-b081-d59dc954616f']
    rows=z.read('files.tsv').decode().splitlines()
    assert len(rows)==len(set(x.split('\t')[1] for x in rows))==64
    for row in rows:
        src,target,size,label=row.split('\t')
        assert z.getinfo(src).file_size==int(size),src
    xml=ET.fromstring(z.read('system/odm/etc/dolby/dax-default.xml'))
    assert [int(e.get('id')) for e in xml.findall('profile')]==list(range(8))
    assert len(xml.findall('preset[@type="ieq"]'))==3
    assert len(xml.findall('preset[@type="geq"]'))==8
    assert all(len(list(e.iter('band_geq')))==20 for e in xml.findall('preset[@type="geq"]'))
    assert not any(n.lower().endswith('.apk') for n in z.namelist())
    assert 'quiet.dex' not in z.namelist()
    assert 'meta.sh' in z.namelist() and 'providers.tsv' in z.namelist()
    cust = z.read('customize.sh').decode()
    assert '/data/adb/ksud initrc --help' in cust and '[ "$KSU" = true ]' in cust
    lrows=z.read('labels.tsv').decode().splitlines()
    assert len(lrows)==len(set(x.split('\t')[0] for x in lrows))
    for info in z.infolist():
        if not info.is_dir():
            mode=(info.external_attr>>16)&0o777
            assert mode in (0o644, 0o755), (info.filename, oct(mode))
print('Route cases, zip, manifest, permissions and DAX inventory passed')
# Android native track masks refer to the mixer input, not the encoded source.
for mask,fmt in [('00000003','2.0'),('0000003F','5.1'),('0000063F','7.1'),('000C003F','5.1.2'),('0002D63F','7.1.4')]:
    result=route(output(42,True,True).replace('00000003',mask)+dolby_spat)
    assert (result['layout'],result['trackRate'],result['renderer'])==(fmt,48000,'dolby')
assert route(output(42,True,True)+spat)['renderer']=='oplus'
assert route(output(42,False,True)+dolby_spat)['renderer']==''
print('Input channel masks and renderer identity passed')

def candidate(s,guard=0):
    return int(subprocess.check_output(['awk','-v','candidate=1','-v',f'guard={guard}','-f','module/bin/route.awk'],input=s,text=True))
st=output(42,True,True)
assert candidate(st)==10705
ims=" Client\n  mime(audio/ac4)\n  session Id(10705), flags(0)\n"
assert candidate(st,1)==0
assert candidate("PLAYER_OK\n"+st,1)==10705
assert candidate(ims+"PLAYER_OK\n"+st,1)==0
track=next(line for line in st.splitlines() if "10705" in line)
assert candidate(st.replace(track,track+"\n"+track))==0
assert candidate(ims+st)==0
assert candidate(ims+st+effect('DAP',10705))==0
assert candidate(ims.replace('10705','99')+st)==10705
assert candidate(st.replace('48000 3 1','48000 3 14'))==0

assert candidate(st+effect('DAP',10705))==-10705
assert route(st+effect('DAP',10705))['dap']=='attached'
assert route(st+effect('DAP',99))['dap']=='missing'
for sample in [a,st+a,st+effect('DAP'),st+dolby_spat,st+effect('GameDAP',10705),st.replace('00000003','0002D63F')]:
    assert candidate(sample)==0
for mask,layout in [('0002D03F','5.1.4'),('000C063F','7.1.2')]:
    assert route(st.replace('00000003',mask))['layout']==layout
print('Stereo session eligibility and matching passed')

game = a.replace('00000001 00000003 48000 3 1 2',
                 '00000005 000C003F 48000 3 e 0 -3.5 0 0 0 -3.5 false 00011580 6748 6720 A 0 0 false false 309.97 t')
assert route(game)['game512']==1 and route(game)['trackLatencyMs']==309.97
assert route(game.replace('3 e 0','3 1 0'))['game512']==0
assert route(game.replace('48000 3 e','44100 3 e'))['game512']==0
assert route(game+output(77))['game512']==0
assert route(game+output(77))['trackLatencyMs']==0
assert candidate(game)==0
print('Game track usage, layout, latency and multi-output exclusion passed')
gameLine=next(x for x in game.splitlines() if 'C003F' in x)
mixedGame=a.replace('  1 Effect Chains',gameLine.replace('10705','19901')+'\n  1 Effect Chains')
for pair in [mixedGame, mixedGame.replace('000C003F','00000003')]:
    parsed=route(pair)
    assert parsed['trackLatencyMs']==0 and parsed['gameLatencyMs']==309.97
    assert parsed['gameRate']==48000 and candidate(pair)==0
    assert parsed['gameLayout']==('5.1.2' if parsed['game512'] else '2.0')
twoGames=route(mixedGame.replace('48000 3 1 2','48000 3 e 2'))
assert twoGames['gameLayout']=='mixed' and not twoGames['game512'] and not twoGames['gameLatencyMs']
assert route(game+output(77))['gameLayout']==''
