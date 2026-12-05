from pathlib import Path
import hashlib,json,xml.etree.ElementTree as E
import argparse
p=argparse.ArgumentParser(description='Verify a release APK preserves both fixed-image decisions and the actual camera pixels.');p.add_argument('root',type=Path)
r=p.parse_args().root
read=lambda p:json.loads(p.read_text())
sha=lambda p:hashlib.sha256(p.read_bytes()).hexdigest()
cases=read(r/'inputs/manifest.json');out=[]
for c in cases:
 k=c['id'];a=r/'final/android'/k;b=r/'verified/android'/k
 checks={}
 for sub in ['','fixed']:
  old,new=a/sub,b/sub
  for file in ['chosen.jpg']+[f'trial-{i}.png' for i in range(13)]:
   if (old/file).exists()!=(new/file).exists():raise ValueError(file)
   if (old/file).exists():checks[str(Path(sub)/file)]=sha(old/file)==sha(new/file)
  for name in ['crop','zoom','ranked','recipe','verified']:
   checks[str(Path(sub)/name)]=read(old/'result.json')[name]==read(new/'result.json')[name]
  old_trace=read(old/'response.json')['decisionTrace'];new_trace=read(new/'response.json')['decisionTrace']
  for stage in ('framing','styles'):
   if stage not in old_trace and stage not in new_trace: continue
   checks[str(Path(sub)/stage)]=[i['rows'] for i in old_trace[stage]]==[i['rows'] for i in new_trace[stage]]
 assert all(checks.values()),(k,checks)
 out.append(dict(id=k,checks=checks))
suites=[E.parse(p).getroot() for p in (r/'builds/verified/checks/test-results').rglob('TEST-*.xml')]
tests={key:sum(int(s.get(key,0)) for s in suites) for key in ['tests','failures','errors','skipped']}
(r/'verified/decision-equivalence.json').write_text(json.dumps(dict(algorithm_apk=sha(r/'builds/final/app-debug.apk'),shipping_apk=sha(r/'builds/verified/app-debug.apk'),jvm=tests,cases=out),indent=2)+'\n')
