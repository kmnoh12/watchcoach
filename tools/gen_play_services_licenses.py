#!/usr/bin/env python3
"""Rebuilds phone/src/main/res/raw/play_services_licenses.txt from the notices inside the Play services AARs.
Run after changing a Play services version (update `libs` to the resolved versions first)."""
import zipfile,json,re,pathlib
base=pathlib.Path.home()/'.gradle/caches/modules-2/files-2.1/com.google.android.gms'
libs=[('play-services-base','18.5.0'),('play-services-basement','18.9.0'),('play-services-tasks','18.2.0'),('play-services-wearable','20.0.1')]
# Apache 2.0 terms (sections 1-9), matched whatever the line wrapping and indentation.
apache=re.compile(r'(Apache License\s+Version 2\.0, January 2004\s+https?://www\.apache\.org/licenses/\s+)?TERMS AND CONDITIONS FOR USE, REPRODUCTION, AND DISTRIBUTION\s+1\. Definitions\..*?(END OF TERMS AND CONDITIONS|of your accepting any such warranty or additional\s+liability\.)',re.S)
appendix=re.compile(r'APPENDIX: How to apply the Apache License to your work\..*?limitations under the License\.',re.S)
texts={}
for lib,v in libs:
    f=next(base.glob(f'{lib}/{v}/*/{lib}-{v}.aar'))
    z=zipfile.ZipFile(f); t=z.read('third_party_licenses.txt')
    for name,at in json.loads(z.read('third_party_licenses.json')).items():
        s=t[at['start']:at['start']+at['length']].decode('utf-8','replace')
        s=appendix.sub('',apache.sub('[Apache License 2.0: full text above]',s))
        s=re.sub(r'\n\s*\n\s*\n+','\n\n',s).strip()
        texts.setdefault(' '.join(s.split()),[s,[]])[1].append(name)
out=['Google Play services\nOpen source notices in play-services-base 18.5.0, basement 18.9.0, tasks 18.2.0 and wearable 20.0.1']
for s,names in texts.values():
    out.append(' · '.join(dict.fromkeys(names))+'\n\n'+s)
(pathlib.Path(__file__).resolve().parent.parent/'phone/src/main/res/raw/play_services_licenses.txt').write_text('\n\n\n'.join(out)+'\n')
