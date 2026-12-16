"""Run extracted installers under sh with only temporary filesystem targets."""
import os, shutil, subprocess, tempfile, zipfile
from pathlib import Path
import sys
archives=Path(sys.argv[1])
candidate=Path(sys.argv[2])
def run(old,case,new=candidate):
 with tempfile.TemporaryDirectory() as tmp:
  r=Path(tmp)
  m=r/'data/adb/modules_update/spk_eq_master'
  adb=r/'data/adb'
  prev=adb/'modules/spk_eq_master'
  def write(file,data):
   file.parent.mkdir(parents=True,exist_ok=True)
   file.write_text(data)
   file.chmod(0o755)
  def visible(src,target):
   f=r/target.lstrip('/')
   f.parent.mkdir(parents=True,exist_ok=True)
   shutil.copyfile(src,f)
   return f
  zipfile.ZipFile(new).extractall(m)
  (r/'metadata').mkdir()
  for tool in ('ksud','ksu/bin/busybox'):write(adb/tool,'#!/bin/sh\nexit 0')
  nm=adb/'modules/nomount'
  write(nm/'module.prop','id=nomount\nversionCode=785\n')
  write(nm/'bin/nm','#!/bin/sh\n[ "$1" = version ] && exit 0\ncat '+tmp+'/rules')
  write(r/'rules','')
  (adb/'metamodule').symlink_to(nm)
  if case in ('magic','ap'):
   mm=adb/'modules/magic_mount_rs'
   zipfile.ZipFile(sys.argv[3]).extractall(mm)
   binary=mm/'bin/arm64-v8a/magic_mount_rs'
   binary.chmod(0o755)
   (mm/'meta-mm').symlink_to(binary)
   (adb/'metamodule').unlink()
   (adb/'metamodule').symlink_to(mm)
  for row in (m/'early/vintf.tsv').read_text().splitlines():
   src,target,*_=row.split()
   visible(m/'early'/src,target)
  if case=='truncated':
   rows=(m/'files.tsv').read_text().splitlines()
   (m/'files.tsv').write_text('\n'.join(rows[:-1])+'\n')
  if case=='no_vintf':(m/'early/vintf.tsv').unlink()
  if old:
   zipfile.ZipFile(Path(sys.argv[4]) if old=='4.1' else archives/f'spk-eq-v{old}.zip').extractall(prev)
   if old=='4.1':write(prev/'backend','nomount\n')
   if case=='magic':
    write(prev/'.runtime/renderer','oplus\n')
    provider=next(x.split() for x in (m/'providers.tsv').read_text().splitlines() if x.startswith('magic_mount_rs '))
    write(prev/'backend',':'.join([provider[3],*provider[:3]])+'\n')
   for row in (prev/'files.tsv').read_text().splitlines():
    src,target,*_=row.split()
    if Path(target).parent==Path('/system_ext/lib64'):
     live=visible(prev/src,target)
   if case=='foreign':live.write_bytes(b'foreign')
   if case=='rule':write(r/'rules','/'+str(live.relative_to(r))+' -> /another/provider\n')
   if case=='removed':(prev/'remove').touch()
   if case=='missing':(prev/'files.tsv').unlink()
   if case=='split':
    (prev/'system/system_ext').rename(prev/'system_ext')
    write(prev/'backend','nomount\n')
   write(adb/'spk-eq/engine.conf','preset=vocal\n')
   write(adb/'spk-eq/dolby_stack.conf','FIX_AC3=1\n')
  for file in ['customize.sh','common.sh','meta.sh']:
   p=m/file
   s=p.read_text().replace('/data/adb',tmp+'/data/adb').replace('/metadata',tmp+'/metadata')
   s=s.replace('-e "$target"','-e "'+tmp+'$target"').replace('sha "$target"','sha "'+tmp+'$target"').replace('cmp -s "$path" "$2"','cmp -s "$path" "'+tmp+'$2"')
   p.write_text(s)
  setup="""ui_print(){ echo "$*"; }
abort(){ echo "$*"; exit 42; }
chown(){ :; }
sync(){ :; }
set_perm(){ :; }
set_perm_recursive(){ :; }
getprop(){ case "$1" in ro.product.model) echo PJZ110;; ro.build.version.sdk) echo 37;; esac; }
. "$MODPATH/customize.sh"
"""
  proc=subprocess.run(['sh','-c',setup],env=dict(PATH=os.environ['PATH'],MODPATH=str(m),KSU='true' if case!='ap' else '',APATCH='true' if case=='ap' else ''),capture_output=True,text=True)
  if old:
   assert (adb/'spk-eq/engine.conf').read_text()=='preset=vocal\n'
   assert (adb/'spk-eq/dolby_stack.conf').read_text()=='FIX_AC3=1\n'
  if case=='magic':assert (m/'.runtime/renderer').read_text().strip()=='oplus'
  if case in ('truncated','no_vintf'):assert not any((r/'metadata').iterdir())
  expected={'truncated':'载荷清单缺失','no_vintf':'VINTF 清单缺失','baseline' :'系统里已有同名库','ap':'APatch 暂不支持','foreign':'同名库无法核实','missing':'同名库无法核实','rule':'其他 NoMount','removed':'撤销卸载'}
  assert proc.returncode==(42 if case in expected else 0) and expected.get(case,'安装完成') in proc.stdout,(old,case,proc.stdout[-270:],proc.stderr[:100])
  print(old,case,'OK')
run('4.0.40','baseline',Path(sys.argv[4]))
run(None,'fresh')
run(None,'truncated')
run(None,'no_vintf')
run(None,'ap')
for ver in ('4.0.25','4.0.29','4.0.40','4.0.41','4.1'):run(ver,'upgrade')
for c in ('magic','split','foreign','rule','missing','removed'):run('4.1',c)
