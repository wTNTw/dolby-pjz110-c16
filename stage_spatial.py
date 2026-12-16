"""Stage private Dolby Spatializer dependencies without changing the DAP ABI."""
from pathlib import Path
import sys, subprocess, re
from xml.etree import ElementTree as ET

root = Path(sys.argv[1])
src = Path('spatial')
main = 'libswspatializeraidl.so'
# The donor DMS has an extra vtable slot before registerClient. Use the matching system_ext ABI.
names = {'libdapparamstorage.so':'libsp_dap.so',
         'libdlbpreg.so':'libsp_reg.so',
         'libdmshal.so':'libsp_dms.so',
         'libspatializerparamstorage.so':'libsp_cache.so',
         'vendor.dolby.dms-V1-ndk.so':'libsp_dms_v1.so',
         'libaudio_aidl_conversion_common_ndk_prebuilt.so':'libaudio_aidl_conversion_common_ndk.so'}

def stage(path, data, label):
    source = 'system' + path
    out = root/source
    out.parent.mkdir(parents=True, exist_ok=True)
    out.write_bytes(data)
    context = 'u:object_r:' + label + ':s0'
    for file, fields in [('files.tsv',[source,path,str(len(data)),context]),
                         ('labels.tsv',[source,'0644',context])]:
        with (root/file).open('a') as f:
            f.write('\t'.join(fields)+'\n')

def dynamic(path):
    return re.findall(r'\[(.*?)\]',subprocess.check_output(['readelf','-d',path],text=True))

names.update({'libdmshal_dolby.so':'libsp_dms.so', 'libdapparamstorage_dolby.so':'libsp_dap.so',
              'vendor.dolby.dms-V1-ndk_dolby.so':'libsp_dms_v1.so',
              'vendor.dolby.hardware.dms@2.0_dolby.so':'vendor.dolby.hardware.dms@2.0.so'})
for file in sorted(src.glob('*.so')) + [Path('dolby_payload/system_ext/lib64/libdmshal_dolby.so')]:
    data = file.read_bytes()
    entries = dynamic(file)
    for old in set(entries) & names.keys():
        key = old.encode()+b'\0'
        rep = names[old].encode()+b'\0'
        if len(rep) > len(key):
            raise ValueError((file, old, names[old]))
        if data.count(key)!=1:
            raise ValueError((file,old,data.count(key)))
        data = data.replace(key,rep.ljust(len(key),b'\0'))
    path = '/vendor/lib64/'+('soundfx/'+main if file.name==main else names[file.name])
    stage(path,data,'vendor_file')
    if dynamic(root/('system'+path)) != [names.get(x,x) for x in entries]:
        raise ValueError(path)

xml = 'dax-default-spatializer.xml'
ET.parse(src/xml)
stage('/odm/etc/dolby/'+xml,(src/xml).read_bytes(),'vendor_configs_file')
cfg = root/'system/odm/etc/audio_effects_config.xml'
text = cfg.read_text()
for old,new in [('libOplusSpatializerAidl_DKY.so',main),
                ('de4d6aaf-4e9d-473d-8168-4ce92d50a637','ccd4cf09-a79d-46c2-9aae-06a1698d6c8f')]:
    if text.count(old)!=1:
        raise ValueError(old)
    text = text.replace(old,new)
ET.fromstring(text)
cfg.write_text(text)
