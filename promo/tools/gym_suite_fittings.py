"""Forma sources for the fitted stalls, cubicles, vanities, benches and lockers.
Run via rebuild_locker_suites.py, which supplies the temporary output folder P.
"""
from pathlib import Path
import subprocess, shutil
items = {}
lines = []

def v(*a):
    return ','.join(('%.6f' % x for x in a))

def part(name,mat,e):
    k = 's%03d' % len(items)
    items[k] = [group, name, mat]
    c = {'gasket': '.05,.06,.06', 'stone': '.39,.38,.36', 'wet': '.36,.37,.36', 'porcelain': '.73,.72,.7', 'locker': '.22,.23,.24', 'steel': '.55,.56,.57', 'light': '.99,.98,.92'}.get(mat, '.62,.6,.56')
    lines.append(k + ' = ' + e + ' | mat("' + k + '",color=(' + c + '))')

def B(n,m,x,X,y,Y,z,Z,e=.0008,cut=''):
    assert min(X - x, Y - y, Z - z) > 0
    a = 'box(' + v(X - x, Y - y, Z - z) + ')'
    if e:
        a += ' | bevel(all,' + str(e) + ',2)'
    if cut:
        a += ' | ' + cut
    part(n, m, a + ' | move(' + v((X + x) / 2, (Y + y) / 2, (Z + z) / 2) + ')')

def C(n,m,x,y,z,r,h,axis='z'):
    part(n, m, 'cyl(' + v(r, h) + ',segs=24,axis=' + axis + ') | move(' + v(x, y, z) + ')')

def out():
    f = P / (group + '.forma')
    f.write_text('units("m")\n' + '\n'.join(lines) + '\n')
    with (P/(group+'.log')).open('w') as log:
        r = subprocess.run([shutil.which('forma-3d.cmd') or shutil.which('forma-3d'), 'eval', '--scene', '--strict', '--critique', '--out', group + '.glb', str(f)], cwd=P, stdout=log, stderr=subprocess.STDOUT)
    if r.returncode:
        raise Exception((P / (group + '.log')).read_text(errors='ignore')[-600:])
    print(group, len(lines))
    lines.clear()
# Relative to the booth entrance, x runs into a stall, y points to gym.

group = 'stall'
B('Kerb', 'stone', -0.044, 0.044, -0.5, 0.5, 0, 0.046, 0.003)
B('Cap', 'porcelain', -0.046, 0.046, -0.5, 0.5, 0.046, 0.05, 0.001)
B('Fixed shoe', 'steel', -0.011, 0.011, 0.13, 0.494, 0.05, 0.068, 0.001, 'cut(box(.012,.40,.024),at=(0,0,.005))')
B('Headrail', 'steel', -0.014, 0.014, -0.5, 0.5, 2.1, 2.131, 0.002)
B('Return rail', 'steel', 0.014, 1.05, 0.487, 0.513, 2.1, 2.131, 0.002)
B('Wall stile', 'steel', 1.045, 1.05, 0.485, 0.515, 0.05, 2.1)
for i in [-1,1]:
    y0 = 0.5 + i * 0.005
    B('Wall leg', 'steel', 1.025, 1.045, min(y0, y0 + i * 0.006), max(y0, y0 + i * 0.006), 0.05, 2.1)
for z in [.32,1.8]:
    for i in [-1,1]:
        B('Stationary leaf', 'steel', min(i * 0.005, i * 0.014), max(i * 0.005, i * 0.014), 0.14, 0.191, z - 0.044, z + 0.044, 0.0015)
        C('Clamp cap', 'gasket', i * 0.0148, 0.173, z, 0.0048, 0.0016, 'x')
    C('Pivot', 'steel', -0.02, 0.125, z, 0.0055, 0.099)
    B('Link', 'steel', -0.022, -0.011, 0.128, 0.151, z - 0.044, z + 0.044)
B('Fixed end', 'steel', -0.009, 0.009, 0.495, 0.5, 0.05, 2.1)
B('Divider lower shoe', 'steel', 0.048, 1.045, 0.489, 0.511, 0.027, 0.05, 0.001)
B('Support', 'stone', 0.048, 1.045, 0.489, 0.511, 0.0, 0.027, 0.001)
# Gentle one-way fall to a 73mm trench in front of each stall.
part('Fall', 'wet', 'extrude2d([(.117,0),(1.050,0),(1.050,.018),(.117,.006)],-.489,.489) | rot(90,0,0)')
B('Drain shadow', 'gasket', 0.044, 0.117, -0.489, 0.489, 0, 0.002, 0.0003)
for x in [0.044, 0.112]:
    B('Channel rim', 'steel', x, x + 0.005, -0.489, 0.489, 0.002, 0.006, 0.0004)
for i in range(81):
    y = -0.488 + i * 0.012
    B('Slat', 'steel', 0.049, 0.112, y, y + 0.006, 0.002, 0.006, 0.0004)
out()

group = 'leaf'
# Local X = door length. Matching moving and stationary hinge leaves.
for z in [.32,1.8]:
    for i in [-1,1]:
        B('Pivot plate', 'steel', 0.008, 0.064, min(i * 0.005, i * 0.014), max(i * 0.005, i * 0.014), z - 0.044, z + 0.044, 0.0015)
        C('Screw', 'gasket', 0.048, i * 0.0148, z, 0.0048, 0.0016, 'y')
    B('Hinge arm', 'steel', 0.006, 0.026, -0.022, -0.013, z - 0.027, z + 0.027)
B('Door sweep', 'gasket', 0.003, 0.606, -0.005, 0.005, 0.053, 0.07, 0.0008)
B('Magnetic seal', 'gasket', 0.61, 0.614, -0.005, 0.005, 0.071, 2.087)
B('Top profile', 'steel', 0.001, 0.61, -0.007, 0.007, 2.09, 2.097)
for y in [-.035,.035]:
    for z in [.92,1.18]:
        C('Pull post', 'steel', 0.54, y * 0.57, z, 0.01, 0.03, 'y')
        C('Spreader', 'steel', 0.54, y * 0.2, z, 0.021, 0.004, 'y')
    C('Pull', 'steel', 0.54, y, 1.05, 0.009, 0.285)
out()

group = 'grate'
B('Drain recess', 'gasket', -0.085, 0.085, -0.085, 0.085, 0, 0.001, 0.0002)
B('Inox lip', 'steel', -0.085, 0.085, -0.085, 0.085, 0.001, 0.003, 0.0004, 'cut(box(.15,.15,.02))')
for i in range(14):
    x = -0.074 + i * 0.0108
    B('Grate bar', 'steel', x, x + 0.007, -0.075, 0.075, 0.001, 0.003, 0.0003)
out()

group = 'wc'
# Back of fluted panel at -.008. Relative x follows wall, y points out.
B('Stone upstand', 'porcelain', -0.71, 0.71, 0.028, 0.045, 0.86, 0.925, 0.0015)
B('Seal', 'grout', -0.709, 0.709, 0.045, 0.049, 0.86, 0.864, 0.0006)
for x in [-.61,0,.61]:
    B('Mount flange', 'steel', x - 0.02, x + 0.02, 0, 0.012, 0.495, 0.81)
    B('Vanity bracket', 'steel', x - 0.02, x + 0.02, 0.012, 0.426, 0.784, 0.81, 0.002)
    part('Gusset', 'steel', 'extrude2d([(.012,.519),(.012,.565),(.328,.784),(.385,.784)],-.013,.013) | rot(90,0,90) | move(' + v(x, 0, 0) + ')')
for x in [-0.718, 0.71]:
    B('Trim', 'steel', x, x + 0.008, 0, 0.029, 0.861, 2.634, 0.001)
for x in [-.35,.35]:
    B('LED housing', 'steel', x - 0.227, x + 0.227, 0.028, 0.085, 1.957, 1.981, 0.003)
    B('Lens', 'light', x - 0.211, x + 0.211, 0.041, 0.081, 1.953, 1.957, 0.0007)
    C('Trap sleeve', 'steel', x, 0.026, 0.55, 0.024, 0.028, 'y')
out()

group = 'cubicle'
# Local x along leaf, y normal. Mounts wrap edge of the stiles.
for z in [.4,1.7]:
    for d in [-1,1]:
        a, h = sorted([d * 0.0125, d * 0.021])
        B('Pivot wing', 'steel', 0.01, 0.056, a, h, z - 0.042, z + 0.042, 0.001)
        for zz in [z - 0.023, z + 0.023]:
            C('Stud', 'gasket', 0.038, d * 0.022, zz, 0.004, 0.002, 'y')
for y in [-.041,.041]:
    for z in [0.77, 0.924]:
        C('Handle base', 'steel', 0.554, y * 0.65, z, 0.009, 0.028, 'y')
    C('Bar', 'steel', 0.554, y, 0.847, 0.009, 0.17)
B('Edge seal', 'gasket', 0.615, 0.618, -0.011, 0.011, 0.15, 2.03)
out()

group = 'post'
for z in [.4,1.7]:
    for d in [-1,1]:
        a, h = sorted([d * 0.0125, d * 0.021])
        B('Anchor wing', 'steel', -0.051, -0.005, a, h, z - 0.042, z + 0.042, 0.001)
        for zz in [z - 0.023, z + 0.023]:
            C('Stud', 'gasket', -0.032, d * 0.022, zz, 0.004, 0.002, 'y')
for x in [-.03,.65]:
    C('Foot plate', 'steel', x, 0, 0.006, 0.044, 0.012)
    C('Collar', 'steel', x, 0, 0.021, 0.028, 0.018)
B('Stop', 'gasket', 0.621, 0.625, -0.012, 0.012, 0.151, 2.049)
out()
for k,cw in enumerate([.33,.30,.286]):
    group = 'lock' + str(k)
    w = (cw - 0.004) / 2
    cut = ' | '.join(('cut(box(' + v(0.136 if k else 0.176, 0.044, 0.004) + '),at=(' + v(-0.02, 0, z) + '))' for z in [-0.316, -0.292]))
    B('Front', 'locker', -w, w, -0.01, 0.01, -0.473, 0.473, 0.0015, cut)
    x = cw * (0.3 if k else 0.33)
    for z in [-.066,.066]:
        B('Pull mount', 'steel', x - 0.007, x + 0.007, 0.01, 0.036, z - 0.006, z + 0.006, 0.001)
    B('Hand grip', 'steel', x - 0.007, x + 0.007, 0.036, 0.046, -0.078, 0.078, 0.002)
    for z in [-.32,.32]:
        C('Pivot knuckle', 'steel', -w + 0.002, 0.012, z, 0.004, 0.056)
    C('Key surround', 'steel', x, 0.011, 0.13, 0.017, 0.002, 'y')
    out()

group = 'bench'
for y in [-.83,.83]:
    for x in [-.12,.12]:
        B('Foot pad', 'gasket', x - 0.019, x + 0.019, y - 0.026, y + 0.026, 0, 0.003, 0.0006)
        B('Upper fixing', 'steel', x - 0.022, x + 0.022, y - 0.045, y + 0.045, 0.336, 0.343, 0.001)
B('Cross tie', 'black', -0.014, 0.014, -0.85, 0.85, 0.307, 0.343, 0.002)
out()

group = 'inlet'
B('Linear frame', 'steel', -0.5, 0.5, -0.05, 0.05, 0, 0.004, 0.0006, 'cut(box(.982,.084,.014))')
B('Linear recess', 'gasket', -0.491, 0.491, -0.042, 0.042, 0, 0.001, 0.0003)
for i in range(90):
    x = -0.49 + 0.0109 * i
    B('Inlet bar', 'steel', x, x + 0.005, -0.042, 0.042, 0.001, 0.004, 0.0003)
out()
