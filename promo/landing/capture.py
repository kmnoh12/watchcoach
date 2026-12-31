import sys,json,base64,threading,http.server,urllib.parse,subprocess
from pathlib import Path
sys.path.insert(0,'tools')
import preview_capture as pc
OUT=Path(sys.argv[1])/'frames'; ids=sys.argv[2].split(','); N=int(sys.argv[3]); PORT=int(sys.argv[4]); W,H=map(int,sys.argv[5].split('x'))
PAGE='''<!doctype html><meta charset=utf-8><body><iframe id=f style="width:%dpx;height:%dpx;border:0"></iframe><script>
const ids=%s,N=%d,C=%s,f=document.getElementById("f");
const ease=t=>t<.5?2*t*t:1-Math.pow(-2*t+2,2)/2;
const ld=()=>new Promise(ok=>{f.onload=()=>{const t=setInterval(()=>{const w=f.contentWindow;if(w.__snap||w.__ready&&w.__cardio){clearInterval(t);setTimeout(ok,1500)}},50)}});
(async()=>{for(const id of ids){const c=C[id];f.src="index.html?ex="+id+"&snap=0&muscles=1"+(c?"&a="+c[0]+"&b="+c[1]:"");await ld();
for(let i=0;i<N;i++){const p=c?f.contentWindow.__cardio(i?1/c[2]/N:0):f.contentWindow.__snap(i/(N-1));
await fetch("/save?n="+id+"__"+String(i).padStart(2,"0"),{method:"POST",body:p})}await fetch("/log?n="+id,{method:"POST",body:""})}
await fetch("/finish",{method:"POST",body:""})})();
</script>'''%(W,H,json.dumps(ids),N,json.dumps(pc.CARDIO))
fin=threading.Event()
class S(http.server.SimpleHTTPRequestHandler):
    def __init__(s,*a,**k): super().__init__(*a,directory=str(pc.ASSETS),**k)
    def send(s,t,ct='text/html; charset=utf-8'):
        s.send_response(200);s.send_header('Content-Type',ct);s.end_headers();s.wfile.write(t.encode())
    def do_GET(s):
        p=s.path.split('?')[0]
        if p=='/capture.html': s.send(PAGE)
        elif p=='/index.html':
            h=(pc.ASSETS/'index.html').read_text().replace(pc.HOOK_AT,pc.HOOK)
            a='new THREE.WebGLRenderer({ antialias:true,'; assert a in h
            h=h.replace(a,'new THREE.WebGLRenderer({ alpha:true, antialias:true,')
            a='scene.background = new THREE.Color(0x34322e);'; assert a in h
            h=h.replace(a,'scene.background = null; renderer.setClearColor(0,0);')
            s.send(h)
        else: super().do_GET()
    def do_POST(s):
        u=urllib.parse.urlparse(s.path);n=urllib.parse.parse_qs(u.query).get('n',[''])[0]
        d=s.rfile.read(int(s.headers.get('Content-Length',0))).decode()
        if u.path=='/save': (OUT/f'{n}.png').write_bytes(base64.b64decode(d.split(',',1)[1]))
        elif u.path=='/log': print('ok',n,flush=True)
        else: fin.set()
        s.send('ok')
    def log_message(s,*a): pass
sv=http.server.ThreadingHTTPServer(('127.0.0.1',PORT),S);threading.Thread(target=sv.serve_forever,daemon=True).start()
import glob,os
ch=glob.glob(os.path.expanduser('~/Library/Caches/ms-playwright/chromium_headless_shell-*/chrome-headless-shell-mac-arm64/chrome-headless-shell'))[0]
p=subprocess.Popen([ch,'--remote-debugging-port=0','--use-angle=metal','--enable-gpu','--ignore-gpu-blocklist','--enable-unsafe-swiftshader','--force-device-scale-factor=1',f'--window-size={W+40},{H+40}',f'--user-data-dir={OUT.parent}/prof{PORT}',f'http://127.0.0.1:{PORT}/capture.html'],stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
print('finished',fin.wait(200));p.terminate()
