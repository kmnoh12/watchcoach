import json
d=json.load(open('measure.json'))
for k,v in d.items():
  if v['mode']!='pad': continue
  print('==',k,v['human_frames'])
  for p in v['parts']:
    print('  ',p['part'],p['worst_mm'],'f',p['worst_frame'],'hits',p['frames'],p['regions'],'moving' if p['moving'] else '', 'sup',p['supports'])
    for dn,o in list(p['options'].items())[:3]: print('      ',dn,o)
