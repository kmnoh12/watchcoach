import json, subprocess, shutil
from pathlib import Path
parts = {}
mats = {}

def num(x):
    return ('%.6f' % x).rstrip('0').rstrip('.') or '0'

def v(*xs):
    return ','.join(map(num, xs))

def block(n,m,x,X,y,Y,z,Z,b=.001,cut='',axis='all'):
    assert X > x and Y > y and (Z > z), n
    a = 'box(' + v(X - x, Y - y, Z - z) + ')'
    if b:
        a += f' | bevel({axis},{num(b)},2)'
    if cut:
        a += ' | ' + cut
    put(n, m, a + ' | move(' + v((X + x) / 2, (Y + y) / 2, (Z + z) / 2) + ')')

def put(n,m,a):
    key = 'p%03d' % len(mats)
    mats[key] = [n, m, grp]
    c = {'metal': '.45,.48,.49', 'paper': '.78,.74,.66', 'grout': '.19,.18,.16', 'seal': '.10,.10,.09', 'ash': '.59,.40,.23', 'door': '.31,.37,.37', 'tile': '.33,.31,.28', 'glass': '.36,.56,.61', 'vinyl': '.68,.49,.33', 'film': '.54,.49,.41'}.get(m, '.85,.83,.77')
    parts[key] = f'{key} = {a} | mat("{key}",color=({c}))'

def export():
    f = P / (grp + '.forma')
    f.write_text('units("m")\n' + '\n'.join(parts.values()) + '\n')
    with (P/(grp+'.log')).open('w') as log:
        a = subprocess.run([shutil.which('forma-3d.cmd') or shutil.which('forma-3d'), 'eval', '--scene', '--strict', '--critique', '--out', grp + '.glb', str(f)], cwd=P, stdout=log, stderr=subprocess.STDOUT)
    if a.returncode:
        raise Exception((P / (grp + '.log')).read_text(errors='ignore')[-850:])
    print(grp, len(parts), flush=True)
    parts.clear()

grp = 'entry'
B = block
# Interior Y=-2.6. Outward opening leaf, deep return + compression stop.
for x, X in [(-1.65, -0.66), (0.34, 1.65)]:
    B('Entry pier', 'paper', x, X, -2.75, -2.6, -0.08, 2.4, 0)
B('Entry header', 'paper', -0.66, 0.34, -2.75, -2.6, 2.1, 2.4, 0)
for x, X in [(-0.66, -0.615), (0.295, 0.34)]:
    B('Steel jamb', 'door', x, X, -2.751, -2.58, -0.064, 2.1, 0.002)
B('Steel transom', 'door', -0.615, 0.295, -2.751, -2.58, 2.055, 2.1)
B('Steel Door', 'door', -0.611, 0.291, -2.743, -2.69, -0.036, 2.051, 0.003)
for x in [-.615,.276]:
    B('Stop', 'door', x, x + 0.019, -2.685, -2.607, -0.041, 2.055)
    B('Weatherstrip', 'seal', x, x + 0.019, -2.69, -2.685, -0.035, 2.05)
B('Saddle', 'metal', -0.615, 0.295, -2.75, -2.564, -0.064, -0.041, 0.002)
B('Threshold bed', 'grout', -0.775, 0.465, -2.6, -1.84, -0.08, -0.073, 0)
for x in [-0.775, 0.455]:
    B('Threshold cheek', 'ash', x, x + 0.01, -2.6, -1.84, -0.073, 0.002)
B('Threshold oak nose', 'ash', -0.765, 0.455, -1.868, -1.84, -0.073, 0.001)
B('Edge bright', 'metal', -0.765, 0.455, -1.868, -1.853, 0.001, 0.003, 0.0004)
for i in range(4):
    for j in range(3):
        x = -0.765 + i * 0.305
        y = -2.6 + j * 0.244
        B('Entry porcelain', 'tile', x + 0.0015, x + 0.3035, y + 0.0015, y + 0.2425, -0.073, -0.064, 0.0007)
for x in [-.58,.239]:
    for z in [1.84, 1.96]:
        B('Door closer fixing', 'metal', x, x + 0.022, -2.69, -2.684, z, z + 0.019)
B('Closer', 'metal', -0.557, -0.344, -2.69, -2.629, 1.917, 1.983, 0.004)
B('Closer link', 'seal', -0.472, -0.24, -2.65, -2.635, 1.983, 1.996)
B('Closer arm', 'metal', -0.254, -0.239, -2.65, -2.598, 1.996, 2.055)
B('Latch housing', 'seal', 0.091, 0.2, -2.69, -2.646, 0.918, 1.18, 0.006)
B('Thumb turn', 'metal', 0.131, 0.16, -2.646, -2.62, 1.099, 1.15, 0.005)
B('Lever neck', 'metal', 0.127, 0.164, -2.646, -2.59, 0.98, 1.017, 0.006)
B('Inside grip', 'metal', -0.011, 0.164, -2.59, -2.563, 0.98, 1.017, 0.007)
B('Entry plinth', 'ash', 0.465, 1.54, -2.6, -2.58, 0, 0.068)
B('Entry plinth', 'ash', -1.55, -0.775, -2.6, -2.584, 0, 0.068)
export()

grp = 'bath'
for y, Y in [(-2.6, -1.916), (-1.004, 2.6)]:
    B('East wall', 'paper', 1.55, 1.69, y, Y, -0.08, 2.4, 0)
B('Bath soffit', 'paper', 1.55, 1.69, -1.916, -1.004, 2.088, 2.4, 0)
for y,Y in [(-1.916,-1.876),(-1.044,-1.004)]:
    B('Door casing', 'pvc', 1.529, 1.69, y, Y, 0, 2.088)
    B('Stop', 'film', 1.543, 1.58, Y if y < -1.5 else y - 0.014, Y + 0.014 if y < -1.5 else y, 0.026, 2.042)
B('Bath lintel', 'pvc', 1.529, 1.69, -1.876, -1.044, 2.046, 2.088)
B('Bath door', 'pvc', 1.584, 1.623, -1.872, -1.048, 0.035, 2.041, 0.002)
B('Stone sill', 'stone', 1.529, 1.69, -1.876, -1.044, 0, 0.026, 0.003)
for z in [.21,1.20]:
    for y in [-1.779, -1.16]:
        B('Raised stile', 'pvc', 1.576, 1.584, y, y + 0.018, z, z + 0.632, 0.002)
    for Z in [z, z + 0.614]:
        B('Raised panel', 'pvc', 1.576, 1.584, -1.761, -1.16, Z, Z + 0.018, 0.002)
for y,Y in [(-2.58,-1.916),(-1.004,2.586)]:
    B('Edge base', 'ash', 1.537, 1.55, y, Y, 0, 0.069)
B('West plinth', 'ash', -1.55, -1.537, 0.062, 2.586, 0, 0.069)
B('North base', 'ash', -1.55, 1.55, 2.586, 2.6, 0, 0.069)
B('Bath escutcheon', 'metal', 1.565, 1.584, -1.197, -1.123, 0.923, 0.997, 0.006)
B('Shoe toe', 'film', 0.59, 1.405, -2.58, -2.287, 0, 0.175)
export()

grp = 'sash'
for x,X,z,Z in [(-1.65,1.69,0,.94),(-1.65,1.69,2.16,2.4),(-1.65,-1.31,.94,2.16),(.67,1.69,.94,2.16)]:
    B('Window reveal', 'paper', x, X, 2.6, 2.818, z, Z, 0)
B('Window stool', 'pvc', -1.31, 0.67, 2.512, 2.817, 0.94, 0.965, 0.002)
for z in [.965,2.124]:
    B('Double track bed', 'pvc', -1.31, 0.67, 2.574, 2.8, z, z + 0.036)
    for y in [2.615,2.686,2.762]:
        a = z + 0.036 if z < 1 else z - 0.014
        B('Runner', 'metal', -1.27, 0.63, y, y + 0.005, a, a + 0.014)
for x in [-1.31, 0.63]:
    B('Window liner', 'pvc', x, x + 0.04, 2.574, 2.8, 1.001, 2.124)
for x,y in [(-1.27,2.689),(-.345,2.618)]:
    X = x + 0.975
    for a in [x, X - 0.049]:
        B('Sash stile', 'pvc', a, a + 0.049, y - 0.026, y + 0.026, 1.015, 2.11, 0.002)
    for z in [1.015, 2.059]:
        B('Sash rail', 'pvc', x + 0.049, X - 0.049, y - 0.026, y + 0.026, z, z + 0.051)
    for a in [x + 0.049, X - 0.054]:
        B('Rubber bead', 'seal', a, a + 0.005, y - 0.008, y + 0.008, 1.066, 2.059, 0.0006)
    for z in [1.066, 2.054]:
        B('Glazing bead', 'seal', x + 0.054, X - 0.054, y - 0.008, y + 0.008, z, z + 0.005, 0.0006)
    B('Sliding glazing', 'glass', x + 0.054, X - 0.054, y - 0.003, y + 0.003, 1.071, 2.054, 0.0004)
B('Crescent', 'metal', -0.34, -0.313, 2.563, 2.592, 1.45, 1.56, 0.004)
for x in [-1.19, 0.44]:
    B('Bracket', 'pvc', x, x + 0.045, 2.545, 2.6, 2.18, 2.232)
B('Blind head', 'pvc', -1.327, 0.65, 2.483, 2.545, 2.175, 2.237, 0.005)
B('Bottom weight', 'pvc', -1.315, 0.646, 2.481, 2.501, 1.355, 1.38, 0.002)
B('Blind voile', 'voile', -1.315, 0.646, 2.499, 2.501, 1.38, 2.175, 0)
for i in range(7):
    B('Blind band', 'blind', -1.315, 0.646, 2.497, 2.499, 1.39 + 0.114 * i, 1.469 + 0.114 * i, 0)
export()

grp = 'galley'
# 32mm composite top, 0.2m deep bowl and rolled stainless rim
B('Stone Worktop', 'stone', -1.55, -0.933, -1.888, 0.07, 0.8535, 0.8855, 0.003, 'cut(box(.416,.538,.12) | bevel(vertical,.048,5),at=(.03,-.004,0))')
B('Drawn sink', 'metal', -1.4185, -1.0045, -1.181, -0.645, 0.686, 0.8855, 0.046, 'cut(box(.408,.53,.245) | bevel(vertical,.044,6),at=(0,0,.026))', 'vertical')
B('Sink rolled lip', 'metal', -1.4335, -0.9895, -1.196, -0.63, 0.8855, 0.889, 0.058, 'cut(box(.408,.53,.016) | bevel(vertical,.044,6))', 'vertical')
B('Back upstand', 'stone', -1.529, -1.515, -1.88, 0.066, 0.8855, 0.923, 0.002)
B('Sink plinth', 'film', -1.519, -1.035, -1.265, 0.054, 0, 0.097)
B('Carcass deck', 'film', -1.54, -0.991, -1.265, 0.054, 0.097, 0.115)
for y in [-1.265, -0.615, 0.036]:
    B('Gable', 'film', -1.54, -0.991, y, y + 0.018, 0.115, 0.8535)
B('Under counter rail', 'film', -1.52, -0.992, -1.887, -1.265, 0.8335, 0.8535)
B('Under counter lip', 'stone', -0.963, -0.933, -1.888, 0.07, 0.847, 0.8535)
B('Gable front rail', 'film', -0.991, -0.986, -1.265, 0.054, 0.116, 0.844)
B('Kitchen back', 'film', -1.55, -1.54, -1.265, 0.054, 0.097, 0.8535)
for y,Y in [(-1.263,-.607),(-.604,.052)]:
    B('Cupboard Front', 'film', -0.986, -0.967, y, Y, 0.101, 0.845, 0.0015)
    for yy in [(y + Y) / 2 - 0.083, (y + Y) / 2 + 0.071]:
        B('Pull post', 'metal', -0.967, -0.94, yy, yy + 0.012, 0.752, 0.765)
    B('Drawer pull', 'metal', -0.94, -0.929, (y + Y) / 2 - 0.097, (y + Y) / 2 + 0.097, 0.751, 0.766, 0.003)
B('Tile substrate', 'grout', -1.55, -1.548, -1.883, 0.068, 0.8855, 1.515, 0)
B('Shadow rail', 'seal', -1.215, -1.204, -1.881, 0.055, 1.52, 2.16)
for i in range(4):
    y = -1.881 + i * 0.484
    B('Locker Door', 'upper', -1.201, -1.183, y + 0.002, y + 0.482, 1.518, 2.164, 0.0014)
    B('Wall Locker', 'pvc', -1.55, -1.215, y, y + 0.484, 1.515, 2.165, 0.001)
for i in range(4):
    y = -1.881 + 0.484 * i
    B('Aluminium underpull', 'metal', -1.183, -1.174, y + 0.004, y + 0.48, 1.519, 1.532, 0.001)
B('Filler', 'upper', -1.55, -1.2, -1.881, 0.055, 2.165, 2.365)
for x in [-1.47,-1.012]:
    for y in [-1.839, -1.321]:
        B('Machine shoe', 'seal', x - 0.022, x + 0.022, y - 0.022, y + 0.022, 0, 0.006)
B('Mixer base', 'metal', -1.492, -1.433, -0.93, -0.87, 0.8855, 0.928, 0.009)
B('Tap lever', 'metal', -1.466, -1.45, -0.87, -0.796, 0.915, 0.93, 0.004)
export()

grp = 'cold'
B('Fridge', 'enamel', -1.526, -0.956, -2.575, -1.935, 0.017, 1.44, 0.009)
for x in [-1.469,-1.035]:
    for y in [-2.51, -1.97]:
        B('Foot', 'seal', x - 0.025, x + 0.025, y - 0.025, y + 0.025, 0, 0.017, 0.002)
for i,(z,Z) in enumerate([(.025,.998),(1.016,1.439)]):
    B(['Fridge Door', 'Freezer Door'][i], 'enamel', -0.947, -0.916, -2.572, -1.938, z, Z, 0.009)
    for y in [-2.56, -1.964]:
        B(['Gasket', 'Upper seal'][i], 'seal', -0.956, -0.947, y, y + 0.014, z + 0.01, Z - 0.01, 0.002)
    for a in [z + 0.01, Z - 0.024]:
        B(['Gasket', 'Upper seal'][i], 'seal', -0.956, -0.947, -2.546, -1.964, a, a + 0.014, 0.002)
B('Hinge cap', 'metal', -0.956, -0.933, -1.998, -1.945, 0.999, 1.014, 0.003)
B('Vent plinth', 'seal', -1.007, -0.978, -2.49, -1.99, 0, 0.017)
export()

grp = 'sleep'
B('Storage Bed', 'ash', 0.417, 1.515, 0.524, 2.489, 0.042, 0.271, 0.002)
B('Slat top', 'ash', 0.392, 1.518, 0.494, 2.508, 0.271, 0.289, 0.003)
B('Recessed base', 'film', 0.464, 1.49, 0.554, 2.489, 0, 0.042)
for y in [0.494, 2.489]:
    B('End rail', 'ash', 0.392, 1.515, y, y + 0.019, 0, 0.271)
for y in [.519,1.504]:
    B('Storage Drawer', 'ash', 0.394, 0.413, y, y + 0.98, 0.022, 0.256, 0.002)
    B('Finger grip', 'film', 0.383, 0.394, y + 0.419, y + 0.561, 0.229, 0.249, 0.002)
B('Headboard', 'ash', 0.389, 1.519, 2.524, 2.567, 0, 0.769, 0.006)
B('Bedside Shelf', 'ash', 0.005, 0.325, 2.175, 2.56, 0, 0.41, 0.003, 'cut(box(.282,.38,.196),at=(0,-.03,.084))')
B('USB supply', 'pvc', -0.139, -0.081, 2.53, 2.581, 0.222, 0.28, 0.004)
B('Socket', 'pvc', -0.176, -0.043, 2.581, 2.6, 0.201, 0.3, 0.003)
B('Monitor plug', 'seal', -1.153, -1.117, 2.299, 2.335, 0.794, 0.831, 0.004)
B('Strip plug', 'pvc', -1.512, -1.474, 1.26, 1.298, 0.251, 0.289, 0.004)
export()

grp = 'trim'
for x in [-1.55,1.524]:
    B('Cove', 'pvc', x, x + 0.026, -2.57, 2.57, 2.365, 2.4, 0.002)
B('Window cove', 'pvc', -1.55, 1.55, 2.57, 2.6, 2.365, 2.4, 0.002)
B('Entrance cove', 'pvc', -1.55, 1.55, -2.6, -2.57, 2.365, 2.4, 0.002)
export()
(P / 'parts.json').write_text(json.dumps(mats))
