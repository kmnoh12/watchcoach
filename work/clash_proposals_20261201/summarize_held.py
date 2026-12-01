import json
d=json.load(open('measure.json'))
def rng(fs):
    fs=sorted(set(fs)); out=[]; s=None
    for i,f in enumerate(fs):
        if s is None: s=f
        if i+1==len(fs) or fs[i+1]!=f+1: out.append(f"{s}-{f}" if f>s else f"{s}"); s=None
    return ", ".join(out)
for k,v in d.items():
    if v['mode']=='pad' or not v['parts']: continue
    if v['mode']=='head':
        for z in ('head','body'):
            ps=[p for p in v['parts'] if z in p['zones']]
            if not ps: continue
            zz=[p['zones'][z] for p in ps]
            need={dn:max((x['need_mm'][dn] if x['need_mm'][dn] is not None else 999) for x in zz) for dn in zz[0]['need_mm']}
            print(k,z,max(x['worst_mm'] for x in zz), [x['frames'] for x in zz], need)
        continue
    fs=[i for p in v['parts'] for i,dd in enumerate(p['per_frame']) if dd>=5]
    dirs=v['parts'][0]['need_mm'].keys()
    need={dn:max((p['need_mm'][dn] if p['need_mm'][dn] is not None else 999) for p in v['parts']) for dn in dirs}
    regs=sorted(set(r for p in v['parts'] for r in p['regions']))
    print(k, max(p['worst_mm'] for p in v['parts']), rng(fs), regs, need)
