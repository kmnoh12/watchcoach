{
const $=id=>document.getElementById(id);
const still=matchMedia('(prefers-reduced-motion:reduce)').matches;
document.documentElement.classList.add('js');
const {app:A,at:SPOT}=L,KO=LANG.code==='ko',say=(k,ko)=>KO?ko:L[k];
const clamp=(v,a=0,b=1)=>Math.min(b,Math.max(a,v));
const smooth=v=>{v=clamp(v);return v*v*(3-2*v)};
const span=(t,a,b)=>clamp((t-a)/(b-a));
const mix=(a,b,k)=>a+(b-a)*k;
// 앱 뷰어의 한 회와 같은 가속: 0에서 1로 갔다가 돌아온다
const ease=t=>t<.5?2*t*t:1-Math.pow(-2*t+2,2)/2;
const rep=u=>{u-=Math.floor(u);return u<.5?ease(u*2):ease((1-u)*2)};
// [시각,x,y,크기] 사이를 부드럽게 잇는다. x,y는 화면 비율
const track=(t,keys)=>{
  if(t<=keys[0][0])return keys[0].slice(1);
  for(let i=1;i<keys.length;i++)if(t<keys[i][0]){
    const a=keys[i-1],b=keys[i],k=smooth(span(t,a[0],b[0]));
    return a.slice(1).map((v,j)=>mix(v,b[j+1],k));
  }
  return keys.at(-1).slice(1);
};

// 앱 3D 뷰어에서 뽑은 동작 그림 묶음. 장수가 많아 두 장으로 나눠 담는다
class Clip{
  constructor(name,w,h,cols,n){Object.assign(this,{name,w,h,cols,n,half:n/2,seen:new WeakMap()})}
  // 스크롤 중에 멈칫하지 않게 미리 풀어 두고, 지나간 구역의 것은 놓아준다
  async load(){
    this.want=true;
    if(this.busy||this.ready)return;
    this.busy=true;
    try{
      const got=await Promise.all([0,1].map(async i=>{
        const m=new Image();m.src=`img/${this.name}_${i}.webp`;await m.decode();
        return window.createImageBitmap?createImageBitmap(m):m;
      }));
      this.ready=got;
    }catch{}
    this.busy=false;
    if(!this.want)this.drop();
  }
  drop(){this.want=false;this.ready?.forEach(b=>b.close?.());this.ready=null}
  draw(canvas,act,box,bg){
    const i=Math.min(this.n-1,Math.max(0,Math.round(act*(this.n-1))));
    if(!this.ready||this.seen.get(canvas)===i)return;
    this.seen.set(canvas,i);
    const c=canvas.getContext('2d'),b=box||[0,0,canvas.width,canvas.height],k=i%this.half;
    if(bg){c.fillStyle=bg;c.fillRect(0,0,canvas.width,canvas.height)}else c.clearRect(0,0,canvas.width,canvas.height);
    c.drawImage(this.ready[i<this.half?0:1],k%this.cols*this.w,Math.floor(k/this.cols)*this.h,this.w,this.h,...b);
  }
}
const curl=new Clip('hammer_curl',423,1000,6,48);

/* ---------- 운동 한 번 ---------- */
const set=$('set'),stage=$('stage'),man=$('man'),watch=$('watch'),phone=$('phone'),pie=$('pie'),gold=$('gold'),dive=$('dive'),fly=$('fly');
const intro=$('intro'),says=[...document.querySelectorAll('.say')],steps=[...$('steps').children];
const manCanvas=man.firstElementChild,card=phone.querySelector('.card');
const END=9.3,REPS=[2.1,4.6],REST=[7.35,8.6];
let W,H,tall,size,pace,far; // far: 스크롤 거리의 기준 높이. 폭이 바뀔 때만 다시 정한다
// 폰은 주소창이 접히면 화면이 길어진다. 장면은 늘 접힌 높이(--full)로 채우고, 주소창에 가린 만큼(--cut)만 아래 단추를 올린다
const touch=matchMedia('(hover:none) and (pointer:coarse)');let tallest=0,wideAt=0;
function fill100(){
  const st=document.documentElement.style,h=innerHeight;
  st.removeProperty('--full');
  if(!touch.matches){st.removeProperty('--cut');return}
  if(innerWidth!==wideAt||h<tallest*.7){tallest=0;wideAt=innerWidth}
  tallest=Math.max(tallest,stage.offsetHeight,h);
  st.setProperty('--full',tallest+'px');st.setProperty('--cut',tallest-h+'px');
}
// 장면 시각과 스크롤 거리(px)의 짝. 마우스 휠 한 칸이 100px. 횟수는 스스로 세므로 두 칸만 머물고, 휴식은 네 칸이면 끝난다
const NOTCH=100,setPace=()=>{
  pace=[[0,0]];
  for(const [t,px] of [[REPS[0],far*1.5],[REPS[1],NOTCH*2],[6.75,far*1.5],[REST[0],NOTCH*2],[REST[1],NOTCH*4],[9.25,NOTCH*3],[END,NOTCH*2]])pace.push([t,pace.at(-1)[1]+px]);
  stretch();
};
let spare=false;
const stretch=()=>{set.style.height=H+pace.at(-1)[1]+(spare?H*(touch.matches?30:8):0)+'px'};
const along=(v,from,to)=>{ // 짝지은 표에서 한쪽 값을 다른 쪽 값으로
  const i=Math.max(1,pace.findIndex(p=>v<=p[from])),a=pace[i-1],b=pace[i];
  return mix(a[to],b[to],span(v,a[from],b[from]));
};
const sceneY=window.sceneY=t=>set.offsetTop+along(clamp(t,0,END),0,1);
// 세로 배치. 폴드 외부 화면처럼 짧거나 정사각형에 가까운 좁은 화면도 여기에 든다(style.css와 같은 조건)
const portrait=matchMedia('(max-aspect-ratio:1/1),(max-width:900px) and (max-aspect-ratio:5/4)');
function measure(force){
  fill100();
  const w0=W,h0=H;W=stage.clientWidth;H=stage.clientHeight;
  if(W!==w0||!touch.matches)far=H;
  else if(H===h0&&!force)return; // 주소창만 움직였다
  tall=portrait.matches;setPace();
  const m=tall?H*.6:H*.9,w=tall?Math.min(W*1.4,H*.68):Math.min(H*1.02,W*.62),p=tall?Math.min(H*.76,W*1.72):Math.min(H*1.0,W*.62);
  size={man:[m*.423,m],watch:[w*.8,w],phone:[p*1100/1900,p],pie:[Math.max(W,H)*.62,Math.max(W,H)*.62]};
  if(tall)size.pie=[W*1.25,W*1.25];
  for(const [k,el] of [['man',man],['watch',watch],['phone',phone],['pie',pie]]){el.style.width=size[k][0]+'px';el.style.height=size[k][1]+'px'}
  // 첫 화면의 폰은 신청칸 바로 아래에서 시작한다
  const top=Math.max(H*.38,intro.offsetTop+intro.offsetHeight+10);
  PATH.tall.phone[0][2]=(top+size.phone[1]*.51)/H;PATH.tall.watch[0][2]=Math.max(.8,(top+size.phone[1]*.42)/H);
  if(tall)below();
  if(duo.api)duo.lay();
  wall();
}
const put=(el,k,[x,y,s])=>{
  const half=size[k][1]*s/H/2,off=y-half>1.05||y+half<-.05;
  el.style.visibility=off?'hidden':'visible';
  if(!off)el.style.transform=`translate(${x*W-size[k][0]/2}px,${y*H-size[k][1]/2}px) scale(${s})`;
};
// 워치 접사 → 물러나며 횟수 측정 → 폰으로 기록 → 휴식
const PATH={
  wide:{man:[[1.35,.56,1.6,.94],[2.0,.56,.54,.94],[4.7,.56,.54,.94],[5.3,.5,1.7,.94]],
    watch:[[.1,.625,.63,.64],[.95,.72,.5,1.6],[1.35,.72,.5,1.6],[2.0,.82,.5,1],[4.7,.82,.5,1],[5.4,.51,.68,.5],[6.75,.51,.68,.5],[7.35,.7,.5,1.08]],
    phone:[[.15,.82,.6,1.16],[.95,1.0,1.8,1.16],[4.7,.8,1.8,1.45],[5.4,.8,.53,1.45],[6.75,.8,.53,1.45],[7.3,.8,-.95,1.45]]},
  tall:{man:[[1.25,.24,1.6,.8],[1.95,.24,.71,.86],[4.7,.24,.71,.86],[5.3,-.4,.72,.86]],
    watch:[[.1,.22,.9,.46],[.95,.5,.66,1.2],[1.35,.5,.66,1.2],[1.95,.7,.71,.74],[4.7,.7,.71,.74],[5.4,.17,.9,.34],[6.75,.17,.9,.34],[7.35,.5,.62,1.08]],
    phone:[[.15,.6,.89,1.02],[.95,.8,1.8,1.02],[4.7,.56,1.8,1.2],[5.4,.56,.75,1.2],[6.75,.56,.75,1.2],[7.3,.56,-.8,1.2]]}
};
// 세로 배치에서는 물체가 글 밑에 들어가게 자리와 크기를 정한다. 넉넉한 화면에서는 원래 값 그대로다. .39와 .456은 그림 속 기기의 반높이
function below(){
  const [a,b,c]=says.map(e=>e.offsetTop+e.offsetHeight+8),{man,watch,phone}=PATH.tall,h=size.watch[1],m=size.man[1],p=size.phone[1];
  let k=Math.min(1.2,(H*1.03-a)/(.78*h)),y=Math.max(.66,(a+.39*h*k)/H);
  for(const i of [1,2])watch[i].splice(2,2,y,k);
  k=Math.min(.86,(H*.968-a)/m);y=.968-m*k/H/2;
  for(const i of [1,2])man[i].splice(2,2,y,k);
  for(const i of [3,4])watch[i].splice(2,2,y,k*.86);
  k=Math.min(1.2,(H*.97-b)/(.616*p));y=Math.max(.75,(b+.456*p*k)/H);
  for(const i of [2,3,4,5])phone[i][3]=k;
  for(const i of [3,4])phone[i][2]=y;
  k=Math.min(1.08,(H*.98-c)/(.78*h));watch[7].splice(2,2,Math.max(.62,(c+.39*h*k)/H),k);
}
let rowNow,shown=-1,done=null,doneAt=0,restShown=-1;
const pop=el=>!still&&el.animate([{transform:'scale(1.16)'},{transform:'scale(1)'}],{duration:260,easing:'cubic-bezier(.2,.8,.2,1)'});
for(const id of ['wCount','pCount'])Object.assign($(id).style,{transformBox:'fill-box',transformOrigin:'50% 60%'});
const LAND=6.05;

// 세는 장면은 스크롤이 아니라 시간으로 돈다. 6회에서 시작해 10회를 채우고 시작 자세로 멈춘다.
// 다 세기 전에 스크롤하면 두 배로 빨라지고, 다음 장면은 10회가 될 때까지 기다린다
const FROM=6,REP=1500,READY=600;
let reps=FROM,ready=0,rate=1,clock=0,lastY=0,movedAt=-1e4,catching=false,again=false;
function count(now,to){
  const dt=Math.min(now-clock,100);clock=now;
  if(scrollY>lastY)movedAt=now;lastY=scrollY;
  if(again&&to<=REPS[1]){again=false;reps=FROM;ready=0;rate=1;movedAt=-1e4} // 메뉴로 돌아오면 처음부터
  if(still||to>REST[1])reps=10;
  else if(to<1.3&&(t===null||t<1.3)){reps=FROM;ready=0;rate=1}
  else if(t>1.9&&reps<10){
    // 한참 지나쳐 내려간 사람은 오래 붙잡지 않는다
    const want=to>6.2?rushing()?4:6:to>REPS[1]||now-movedAt<300?2:1;
    rate+=(want-rate)*(1-Math.exp(-dt/90));
    ready+=dt*rate;
    if(ready>READY)reps=Math.min(10,reps+dt*rate/REP);
    if(reps===10)catching=true;
  }
  if(reps<10)return Math.min(to,REPS[1]);
  // 기다리는 동안 내려간 만큼은 숫자가 날아가는 게 보이는 속도로 따라잡는다
  if(catching&&(t>LAND+.1||to>REST[1]||to-t<.05))catching=false;
  return catching?Math.min(to,t+dt*.0014/.16):to;
}

// 손으로 세게 굴려도 휴식은 1:30에서 멈춰 서서 시작한다. 거기서 다시 굴리면 0초까지 줄고 넘어간다.
// 멈춰 있는 동안 지나친 거리는 구역을 잠깐 늘려 받아 두었다가, 화면이 그대로인 채 제자리로 되돌린다.
// 메뉴, 키보드, 스크롤 막대로 옮길 때는 붙잡지 않는다
let hand=-1e4,guided=false,stop=0,heldAt=0,stirred=-1e4,seenY=0,gateClock=0; // stop 0 오기 전, 1 멈춤, 2 지나감
for(const e of ['wheel','touchmove'])addEventListener(e,()=>{hand=performance.now()},{passive:true});
// 폰에서 확확 연달아 튕길 때만 켠다. 켜진 동안에는 한 번 튕겨 탭을 건너뛰지 못한다(style.css의 .rush). 천천히 내리면 아무것도 걸리지 않는다
let rushTill=-1e4,openedAt=0,finger=null,liftedAt=-1e4;
const rushing=()=>performance.now()<rushTill,rush=()=>{if(!still){rushTill=performance.now()+900;document.documentElement.classList.add('rush')}};
addEventListener('touchstart',e=>{const n=performance.now();finger=e.touches.length===1?[e.touches[0].clientY,n]:null;if(n-liftedAt<450&&n-stirredAt<120)rush()},{passive:true});
addEventListener('touchmove',e=>{
  if(!finger)return;
  const n=performance.now(),y=e.touches[0].clientY,ms=n-finger[1];
  if(ms>24){if(Math.abs(finger[0]-y)/ms>1.8)rush();finger=[y,n]}
},{passive:true});
addEventListener('touchend',()=>{liftedAt=performance.now()},{passive:true});
let stirredAt=-1e4;addEventListener('scroll',()=>{stirredAt=performance.now();if(rushing())rushTill=Math.max(rushTill,stirredAt+300)},{passive:true});
// 이동하기 전에 늘려 둔 길이를 먼저 되돌려야 제자리로 간다
const letGo=()=>{hand=-1e4;guided=spare=false;settle();stretch()};
document.addEventListener('click',e=>{if(e.target.closest('a[href^="#"]'))letGo()},true);
addEventListener('keydown',e=>{if(['End','Home','PageDown','PageUp',' '].includes(e.key)&&!e.target.closest('input,button,a,summary,dialog'))letGo()},true);
addEventListener('mousedown',e=>{if(e.clientX>=document.documentElement.clientWidth)letGo()},true);
function settle(at=pace.at(-1)[1]){
  if(scrollY-set.offsetTop>at)scrollTo({top:set.offsetTop+at,behavior:'instant'});
  seenY=scrollY;
}
// 아무리 세게 넘겨도 휴식 화면은 눈에 들어올 만큼 머문다. 장면 시각이 1ms에 나아가는 최대 거리
const slow=t=>t<6.7?.0018:t<REST[0]?.0009:t<OPEN[0]?.00105:.0008;
// 검은 원은 열리기 시작하면 스크롤을 멈춰도 끝까지 열리고, 거꾸로 올리면 끝까지 닫힌다
const OPEN=[8.62,9.25];
let way=1,wasY=0;
// 다 센 10은 스스로 날아가 폰의 칸에 앉는다. 스크롤하면 조금 빨라질 뿐 건너뛰지 않고, 연달아 튕겨도 앉은 뒤 잠깐 보여준다
const SAT=6.3;let satAt=0;
function flight(now,to,dt){
  const raw=goal();
  if(still||t===null||reps<10||t<REPS[1]-.05||t>SAT+.01)return to;
  if(t<SAT-.02)satAt=now;
  const down=way>0&&raw>4.85&&(guided||raw<SAT);
  if(!down&&!(way<0&&raw>4.85&&raw<6.15))return guided&&to>t?Math.min(to,t+dt*.0016/.16):to;
  const end=down?SAT:REPS[1];
  if(Math.abs(end-t)<.01){
    if(down&&raw>SAT&&!(rushing()&&now-satAt<900))return to;
    if(now-stirred>160&&!spare&&raw<SAT){scrollTo({top:Math.round(sceneY(end)),behavior:'instant'});seenY=wasY=scrollY}
  }
  const step=dt*(now-stirred<200?.0015:.0009)/.16;
  return clamp(end,t-step,t+step);
}
function iris(now,to,dt){
  const raw=goal();
  if(still||t===null||!(raw>OPEN[0]&&raw<END-.01||t>OPEN[0]&&t<OPEN[1]&&raw>REST[0]))return to;
  if(way<0&&raw>OPEN[1])return to;
  const end=way>0?END:OPEN[0]-.04;
  // 다 끝나고 손도 멈추면 스크롤 자리를 화면에 맞춘다. 화면은 붙어 있어 움직이지 않는다
  if(Math.abs(end-t)<.01&&now-stirred>160&&!spare){scrollTo({top:Math.round(sceneY(end)),behavior:'instant'});seenY=wasY=scrollY}
  const step=dt*slow(9)/.16;
  return clamp(end,t-step,t+step);
}
const brake=()=>{const st=document.documentElement.style;st.overflowY='hidden';setTimeout(()=>st.overflowY='',60)}; // 튕긴 힘이 남아 다음 탭까지 건너뛰지 않게
function gate(now,to){
  if(scrollY!==wasY){way=scrollY>wasY?1:-1;wasY=scrollY}
  const dt=Math.min(now-gateClock,100);gateClock=now;
  if(scrollY!==seenY){seenY=scrollY;stirred=now}
  const idle=now-stirred>160;
  guided=!still&&(now-hand<1500||guided&&!idle);
  if(t<6.8)stop=0;else if(t>REST[0]+.05||!guided&&stop===0)stop=2;
  if(stop===0&&guided&&t>REST[0]-.02&&to>=REST[0]-.02){stop=1;heldAt=now}
  if(stop===1&&(idle&&now-heldAt>(rushing()?900:350)||now-heldAt>(rushing()?1400:1100))){stop=2;settle(along(REST[0],0,1));to=Math.min(to,goal())}
  // 루틴 화면이 다 열릴 때까지도 구역 밖으로 나가지 않는다
  if(t<OPEN[1])openedAt=now;
  const want=guided&&(t<OPEN[1]||rushing()&&now-openedAt<900);
  if(want!==spare){if(!want){settle();if(rushing())brake()}spare=want;stretch()}
  if(spare&&scrollY-set.offsetTop>pace.at(-1)[1]+H*8)settle(pace.at(-1)[1]+H*2);
  if(guided){
    if(stop<2)to=Math.min(to,REST[0]);
    if(t>6&&to>t)to=Math.min(to,t+dt*slow(t)/.16);
  }
  return stop===1?to:iris(now,flight(now,to,dt),dt);
}

// 휴식은 실제로 1초씩 줄고, 스크롤하면 남은 시간이 그만큼 훅 줄어든다
// 워치의 −10, +10, 일시정지, 건너뛰기는 앱처럼 눌린다. 늘린 시간이 처음 시간을 넘으면 그 시간이 링의 새 기준이 된다
let rest=90,restAll=90,held=false,pushed=0,restClock=0,holdAt=-1e4,ringLeft=1;
function resting(t,now){
  const dt=Math.min(now-restClock,250)/1000,p=span(t,...REST);restClock=now;
  if(t<6.8){if(held)hold(false);rest=restAll=90}
  else if(!held){
    if(p!==pushed)rest=pushed<1?Math.min(restAll,rest*(1-p)/(1-pushed)):restAll*(1-p);
    if(t>7.05)rest=Math.max(0,rest-dt);
  }
  pushed=p;
  const left=rest/restAll;ringLeft=still||t<7.05||Math.abs(left-ringLeft)<.002?left:mix(ringLeft,left,.22);
  return rest;
}
const keys=$('keys'),[kLess,kMore,kHold,kSkip]=keys.children;
function hold(on){held=on;holdAt=performance.now();kHold.setAttribute('aria-label',on?A.resume:A.pause)}
kLess.setAttribute('aria-label',`${say('aria.down','내리기')} 10`);kMore.setAttribute('aria-label',`${say('aria.up','올리기')} 10`);
kHold.setAttribute('aria-label',A.pause);kSkip.setAttribute('aria-label',A.skip);
const add=s=>{rest=clamp(rest+s,0,1800);restAll=Math.max(restAll,rest)};
kLess.addEventListener('click',()=>add(-10));kMore.addEventListener('click',()=>add(10));
kHold.addEventListener('click',()=>hold(!held));
kSkip.addEventListener('click',()=>{if(held)hold(false);letGo();scrollTo({top:sceneY(END),behavior:still?'auto':'smooth'})});
[...keys.children].forEach((b,i)=>{
  const key=document.querySelectorAll('.key')[i];
  b.addEventListener('pointerdown',()=>key.classList.add('down'));
  for(const e of ['pointerup','pointerleave','pointercancel'])b.addEventListener(e,()=>key.classList.remove('down'));
  b.addEventListener('click',()=>kMore.classList.remove('hint'));
});

// 루틴 장면의 폰 두 대. 가까워지면 미리 켜고 지나가면 그래픽 메모리를 놓아준다. 못 켜는 기기는 한 장짜리 그림이 남는다
const duo={canvas:$('duo'),box:$('routine'),txt:$('routine').querySelector('.txt'),api:null,want:false,busy:false,dead:false,since:0,aim:[0,0],to:[0,0],dpr:2,slowest:0,last:0,
  async load(){
    this.want=true;if(this.api||this.busy||this.dead)return;this.busy=true;
    try{
      const {open}=await import('./run/phones.js');
      this.api=await open(this.canvas,['home','routine'].map(n=>`img/${LANG.code}/${n}.webp`));
      this.box.classList.add('on');this.lay();
    }catch(e){console.warn('3D 폰을 켜지 못했다',e);this.dead=true}
    this.busy=false;if(!this.want)this.drop();
  },
  drop(){
    this.want=false;if(!this.api)return;
    this.api.close();this.api=null;this.box.classList.remove('on');
    const fresh=this.canvas.cloneNode();this.canvas.replaceWith(fresh);this.canvas=fresh; // 닫은 캔버스는 다시 못 쓴다
  },
  lay(){
    const {txt}=this;let P,x,y;
    if(tall){
      const a=txt.offsetTop+txt.offsetHeight+18,room=H-a;
      P=Math.min(room/1.16,W*1.02);x=.485;y=(a+P*.54+(room-P*1.14)*.42)/H;
    }else{const l=txt.offsetLeft;P=Math.min(H*.77,l*1.12);x=l*.5/W+.01;y=.535}
    this.at={x,y,tall:P/H};this.box.style.setProperty('--gx',x*100+'%');this.box.style.setProperty('--gy',y*100+'%');
  },
  draw(t,now){
    if(!this.api&&(t>4||this.idle)&&set.getBoundingClientRect().bottom>-H)this.load();
    if(t<=OPEN[0]){this.since=0;return}
    this.since||=now;
    const time=still?9:(now-this.since)/1000,p=smooth(span(time,.35,1.15));
    this.txt.style.opacity=p;this.txt.style.transform=p<1?`translateY(${(1-p)*36}px)`:'';
    const left=set.getBoundingClientRect().bottom;
    if(!this.api||left<=0||this.api.lost())return;
    // 버거운 기기는 그림을 조금 거칠게 해서 움직임을 지킨다
    const dt=now-this.last;this.last=now;
    if(dt<200){this.slowest+=((dt>26)-this.slowest)*.04;if(this.slowest>.6&&this.dpr>1){this.dpr-=.5;this.slowest=0}}
    const k=Math.min(devicePixelRatio||1,this.dpr);this.api.size(Math.round(W*k),Math.round(H*k));
    this.aim=this.aim.map((v,i)=>v+(this.to[i]-v)*.07);
    this.api.draw({...this.at,time,drift:still?0:clamp(1-left/H),aim:this.aim,calm:still});
  }
};
// 첫 화면을 보는 동안 미리 준비해 둔다
addEventListener('load',()=>setTimeout(()=>{duo.idle=true},900));
addEventListener('pointermove',e=>{if(e.pointerType==='mouse')duo.to=[e.clientX/innerWidth*2-1,e.clientY/innerHeight*2-1]},{passive:true});
function scene(t,now){
  const path=PATH[tall?'tall':'wide'];
  const w=track(t,path.watch),ph=track(t,path.phone);
  put(watch,'watch',w);put(phone,'phone',ph);put(man,'man',track(t,path.man));

  // 첫 화면은 계속 돌고, 세는 장면은 count()가 센다
  const idle=still?6.5:now/2600+2,first=t<.6;
  const c=first?idle%10:reps,act=first?rep(idle):rep(c);
  curl.draw(manCanvas,act);
  curl.draw(card,t>4.65?0:act,[17,13,217,514],'#34322e');

  const out=smooth(span(t,.1,.6));
  intro.style.opacity=1-out;intro.style.visibility=out<1?'visible':'hidden';intro.style.transform=`translateY(${-out*90}px)`;
  for(const s of says){
    const a=+s.dataset.in,b=+s.dataset.out,i=smooth(span(t,a-.3,a+.1)),o=smooth(span(t,b-.05,b+.25)),v=i*(1-o);
    s.style.opacity=v;s.style.visibility=v>.01?'visible':'hidden';s.style.transform=`translateY(${(1-i)*70-o*70}px)`;
  }
  const at=reps===10?2:reps>FROM?1:0;
  steps.forEach((s,i)=>s.classList.toggle('on',i===at));

  // 횟수
  const n=Math.floor(c+.5),landed=t>=LAND,row=t<4.9||landed?n:'';
  if(n!==shown){
    for(const id of ['wCount','pCount'])$(id).textContent=n;
    if(shown>=0&&n>shown&&t>1)pop($('wCount'));
    shown=n;
  }
  if(rowNow!==row+'|'+landed){
    rowNow=row+'|'+landed;
    $('pRow').textContent=row;
    // 앱은 세는 동안 '7 / 10'을, 끝나면 숫자만 칸 가운데에 둔다
    $('pOf').textContent=row===''||landed?'':'/ 10';
  }

  // 워치의 숫자가 곡선을 그리며 날아가 폰의 그 칸에 같은 크기로 앉는다. 좌표는 글자의 가운데와 밑선
  const f=span(t,5.45,LAND);
  fly.style.visibility=f>0&&f<1?'visible':'hidden';
  if(f>0&&f<1){
    const [ww,wh]=size.watch,[pw,phh]=size.phone,k=smooth(f),z=smooth(span(f,.2,1));
    const face=ww*.54682*w[2]/900,cell=pw*.71638*ph[2]/1440;
    const A=[w[0]*W+(-.5+.22659)*ww*w[2]+350*face,w[1]*H+(-.5+.28127)*wh*w[2]+604*face,366*face];
    const B=[ph[0]*W+(-.5+.14181)*pw*ph[2]+987*cell,ph[1]*H+(-.5+.0506)*phh*ph[2]+SPOT.cell[0]*cell,80*cell];
    const C=[mix(A[0],B[0],.55),Math.min(A[1],B[1])-H*.3];
    const at=i=>(1-k)*(1-k)*A[i]+2*k*(1-k)*C[i]+k*k*B[i];
    // 청록 배경 위에서도 보이게 나는 동안만 희게, 앉을 때는 앱의 색으로
    const white=smooth(span(f,.04,.22))*(1-smooth(span(f,.55,.95)));
    fly.setAttribute('fill',`rgb(${[99,214,222].map(v=>Math.round(mix(v,255,white)))})`);
    fly.setAttribute('transform',`translate(${at(0)} ${at(1)}) scale(${mix(A[2],B[2],z)/100})`);
  }

  // 기록
  const d=t>LAND+.08;
  if(d!==done){
    done=d;doneAt=now;
    $('pDone').setAttribute('opacity',d?1:0);
    $('pHead').textContent=d?A.rest:A.head;shrink($('pHead'));
    $('pTotal').textContent=d?30:20;
  }
  // 앱처럼 체크 선이 그려지고, '자동'은 잠깐 남았다가 체크가 칸 가운데로 오며 사라진다
  if(d){
    const s=still?9e3:now-doneAt,gone=smooth(span(s,1200,1500)),tick=$('pTick');
    tick.setAttribute('stroke-dashoffset',1-smooth(span(s,0,260)));
    tick.setAttribute('stroke',`rgb(${[[99,185],[214,190],[222,195]].map(([a,b])=>Math.round(mix(a,b,gone)))})`);
    tick.setAttribute('transform',`translate(1247 ${mix(1857,1890,gone)}) scale(${mix(1,.8,gone)})`);
    $('pAuto').setAttribute('opacity',gone);
  }
  const v=smooth(span(t,LAND+.05,LAND+.4)),kg=Math.round((280+140*v)/2)*2;
  $('pVol').textContent=kg;$('pBar').setAttribute('width',kg/532*1312);

  // 휴식: 워치에서 노란색이 번진다
  const g=smooth(span(t,6.8,7.4)),R=Math.hypot(W,H)*1.05,spot=`${w[0]*W}px ${w[1]*H}px`;
  gold.style.clipPath=`circle(${g*R}px at ${spot})`;
  $('watchGold').style.opacity=smooth(span(t,6.75,7));
  const r=smooth(span(t,6.85,7.05));
  $('fCount').setAttribute('opacity',1-r);$('fRest').setAttribute('opacity',r);
  const secs=resting(t,now),left=ringLeft,sec=Math.ceil(secs-.001);
  keys.hidden=r<.5||t>=OPEN[0];
  const hush=still?1:smooth(clamp((now-holdAt)/340,0,1)),dim=held?hush:1-hush;
  if(sec!==restShown){restShown=sec;$('wRest').textContent=`${Math.floor(sec/60)}:${String(sec%60).padStart(2,'0')}`;$('wRest').setAttribute('font-size',sec<600?211:172)}
  const ring=$('ring');
  ring.setAttribute('stroke',r>.5?'#ffdb6b':'#63d6de');
  const q=r>.5?left*100:c*10;
  ring.setAttribute('stroke-dasharray',`${q} 101`);ring.setAttribute('stroke-opacity',q>.4?1-(r>.5?.65*dim:0):0);
  $('wRest').setAttribute('fill',`rgb(${[[255,243],[219,243],[107,243]].map(([a,b])=>Math.round(mix(a,b,dim)))})`);
  $('wPause').setAttribute('opacity',1-dim);$('wPlay').setAttribute('opacity',dim);$('wDown').setAttribute('opacity',1-dim);
  const pi=smooth(span(t,7.15,7.45));
  put(pie,'pie',[w[0],w[1],.6+.4*pi]);pie.style.opacity=pi;pie.style.setProperty('--rest',left*360+'deg');

  // 검은 원이 메뉴를 지나는 동안에는 메뉴를 감춘다
  $('top').style.opacity=1-smooth(span(t,8.55,8.7))+smooth(span(t,9.1,9.25));

  // 휴식이 끝나면 워치의 검은 화면이 커지고, 그 안에 루틴 화면이 바로 보인다
  $('routine').style.opacity=smooth(span(t,8.64,8.85));
  const z=Math.pow(span(t,8.62,9.25),1.6),dial=size.watch[0]*.54682*w[2]/2;
  duo.draw(t,now);
  dive.style.clipPath=z>0?`circle(${dial+z*R}px at ${spot})`:'circle(0 at 50% 50%)';
}

/* ---------- 3D 운동 벽 ---------- */
if(!KO)for(const m of window.MOVES)[m[1],m[2]='']=L.moves[m[0]];
const DATA=window.MOVES,grid=$('grid'),hall=$('hall'),solo=$('solo'),peek=$('peek'),parts=$('parts');
const lat=new Clip('lat_pull_down',436,640,4,32);
const NAMES=say('parts',['전체','자동','가슴','등','어깨','삼두','이두','하체','코어','유산소']),PARTS=[()=>true,m=>m[4],...['가슴','등','어깨','삼두','이두','하체','코어','유산소'].map(p=>m=>m[3]===p)].map((f,i)=>[NAMES[i],f]);
const tiles=DATA.map((m,i)=>{
  const b=document.createElement('button');b.type='button';b.setAttribute('aria-label',m[1]);
  b.m=m;b.at=i;b.on=1;return b;
});
// 256칸을 한 장에 그린다. 칸마다 따로 겹치면 그래픽 메모리가 적은 폰에서 그림이 잘려 나간다. 단추는 누르는 자리만 맡는다
const mural={canvas:$('mural'),key:'',
  async load(){
    this.want=true;if(this.img||this.busy)return;this.busy=true;
    const m=new Image();m.src='img/wall.webp';
    try{await m.decode();this.img=m}catch{}
    this.busy=false;this.key='';if(!this.want)this.drop();
  },
  drop(){this.want=false;this.img=this.small=null;this.key='';this.canvas.width=this.canvas.height=0},
  draw(a,s,dx,dy,dt){
    const c=this.canvas;c.style.opacity=a;
    if(!this.img||a<=0)return;
    let moving=false;
    for(const b of tiles){const to=b.off?.1:1;if(b.on!==to){moving=true;b.on=still?to:to>b.on?Math.min(to,b.on+dt/450):Math.max(to,b.on-dt/450)}}
    const d=Math.min(devicePixelRatio||1,3),w=Math.round(W*d),h=Math.round(H*d),key=[s,dx,dy,w,h,box.x,box.y].join();
    if(!moving&&key===this.key)return;
    this.key=key;if(c.width!==w||c.height!==h){c.width=w;c.height=h}
    const g=c.getContext('2d'),z=box.s*s;g.setTransform(d,0,0,d,0,0);g.clearRect(0,0,W,H);g.imageSmoothingQuality='medium';
    const rest=s===1,p=Math.max(1,Math.round(box.s*d)); // 다 물러난 뒤에는 그 크기로 한 번 줄여 둔 그림을 그대로 옮긴다
    if(rest&&this.small?.p!==p){
      const q=this.small=document.createElement('canvas');q.p=p;q.width=q.height=p*16;
      const e=q.getContext('2d');e.imageSmoothingQuality='high';e.drawImage(this.img,0,0,p*16,p*16);
    }
    const from=rest?this.small:this.img,u=rest?p:192;
    box.list.forEach((b,i)=>{
      const x=box.x+dx+(Math.floor(i/box.rows)-Math.floor(box.mid/box.rows)-.5)*z,y=box.y+dy+(i%box.rows-box.mid%box.rows-.5)*z;
      if(x>W||y>H||x+z<0||y+z<0)return;
      g.globalAlpha=b.on;rest?g.drawImage(from,b.at%16*u,Math.floor(b.at/16)*u,u,u,Math.round(x*d)/d,Math.round(y*d)/d,p/d,p/d):g.drawImage(from,b.at%16*u,Math.floor(b.at/16)*u,u,u,x,y,z,z);
    });
  }
};
parts.innerHTML=PARTS.map(([n,f],i)=>`<button type="button" aria-pressed="${!i}">${n}<small>${DATA.filter(f).length}</small></button>`).join('');
const chips=[...parts.children];
parts.insertAdjacentHTML('afterbegin','<div class="meter"><i><b></b></i><button type="button"><svg viewBox="0 0 16 16" aria-hidden="true"><path/></svg></button></div>');
const fill=parts.querySelector('.meter b'),toggle=parts.querySelector('.meter button'),HOLD=2200;
let part=0,spent=0,last=0,playing=!still,box=null; // spent: 지금 부위가 켜져 있던 시간. 멈추면 그대로 둔다
function play(on){
  playing=on;parts.classList.toggle('paused',!on);
  toggle.setAttribute('aria-label',on?say('aria.pause','자동 전환 일시정지'):say('aria.play','자동 전환 시작'));
  toggle.querySelector('path').setAttribute('d',on?'M3 2h3.4v12H3zM9.6 2H13v12H9.6z':'M4 1.8v12.4L14 8z');
}
play(playing);
function light(i){
  part=i;spent=0;
  tiles.forEach(b=>b.off=!PARTS[i][1](b.m));
  chips.forEach((c,j)=>c.setAttribute('aria-pressed',i===j));
}
function wall(){
  const top=hall.querySelector('.head'),y0=top.offsetTop+top.offsetHeight,y1=parts.offsetTop,h=y1-y0,w=W-(tall?20:W*.06);
  let cols=Math.ceil(Math.sqrt(256*w/h));
  while(Math.ceil(256/cols)*(w/cols)>h)cols++;
  // 맨 왼쪽 줄부터 위에서 아래로 앱 운동 목록 순서로 채운다(부위 단추도 같은 순서)
  const rows=Math.ceil(256/cols);cols=Math.ceil(256/rows);
  const s=Math.min(w/cols,h/rows),x=(W-cols*s)/2,y=y0+(h-rows*s)/2,spot=i=>[(Math.floor(i/rows)+.5)*s,(i%rows+.5)*s];
  const list=tiles,mid=list.findIndex(b=>b.m[0]==='lat_pull_down');
  grid.replaceChildren(...list);
  const [cx,cy]=spot(mid);
  Object.assign(grid.style,{left:x+'px',top:y+'px',width:cols*s+'px',gridAutoFlow:'column',gridTemplate:`repeat(${rows},${s}px)/repeat(${cols},${s}px)`});
  box={s,x:x+cx,y:y+cy,list,rows,mid,top:y0,bottom:y1};
}
let peekOf=null;
function show(b){
  if(peekOf)peekOf.style.outline='';
  if(!b||b===peekOf){peek.hidden=true;peekOf=null;return}
  peekOf=b;b.style.outline='2px solid var(--aqua)';b.style.outlineOffset='-2px';
  const m=b.m;peek.querySelector('img').src=`moves/${m[0]}.webp`;
  peek.querySelector('b').textContent=m[1];
  peek.querySelector('span').textContent=m[3]==='유산소'?NAMES[9]:`${m[2]} · ${m[4]?say('auto','자동 측정'):say('manual','직접 입력')}`;
  peek.hidden=false;
  const r=b.getBoundingClientRect(),o=hall.getBoundingClientRect(),pw=peek.offsetWidth,ph=peek.offsetHeight;
  let x=r.right-o.left+10;if(x+pw>W-12)x=r.left-o.left-pw-10;
  peek.style.left=clamp(x,12,W-pw-12)+'px';
  const fits=box.bottom-box.top>=ph+8; // 제목과 부위 단추를 가리지 않는다
  peek.style.top=clamp(r.top-o.top+r.height/2-ph/2,fits?box.top+4:60,(fits?box.bottom-4:H-12)-ph)+'px';
}
grid.addEventListener('click',e=>{const b=e.target.closest('button');if(b){play(false);show(b)}});
parts.addEventListener('click',e=>{const i=chips.indexOf(e.target.closest('button'));if(i>=0){play(false);show(null);light(i)}});
toggle.addEventListener('click',()=>{show(null);play(!playing)});
addEventListener('keydown',e=>e.key==='Escape'&&show(null));
function moves(now){
  const r=$('moves').getBoundingClientRect(),t=still?1:clamp(-r.top/(r.height-H));
  // 한 동작에서 물러나면 전체가 보인다
  const k=smooth(span(t,.06,.46)),S=solo.offsetHeight,Z=S/box.s*.95;
  const s=Math.exp(mix(Math.log(Z),0,k)),dx=(W/2-box.x)*(1-k),dy=(H*.54-box.y)*(1-k);
  const dt=Math.min(now-last,100);last=now; // 다른 탭에 다녀와도 건너뛰지 않는다
  mural.draw(smooth(span(k,.12,.5)),s,dx,dy,dt);grid.style.visibility=k>.98?'visible':'hidden';
  const lone=1-smooth(span(k,.15,.45));solo.style.opacity=lone;solo.style.visibility=lone?'visible':'hidden';
  solo.style.transform=`translate(-50%,-50%) scale(${s/Z})`;
  if(k<.5)lat.draw(solo,still?1:rep(now/2600));
  parts.style.opacity=smooth(span(k,.8,1));parts.style.visibility=k>.8?'visible':'hidden';
  if(k<1){if(peekOf)show(null);if(playing){if(part)light(0);spent=0}}
  else if(playing&&(spent+=dt)>=HOLD)light((part+1)%PARTS.length);
  fill.style.transform=`scaleX(${(part+spent/HOLD)/PARTS.length})`;
}

/* ---------- 유산소, 통계 ---------- */
// 앱 뷰어의 러닝머신을 그대로 묶은 것(web/run). 왼쪽 인물과 폰 화면이 같은 한 사람을 그린다
const cardio={speed:55,grade:10,ms:754000,on:true,busy:false,last:0,shown:''},runs=[{canvas:$('run')},{canvas:$('cView'),bg:0x34322e,follow:true}],scr=$('cView').parentElement;
const kmh=v=>A.kmh.replace(/5([.,])5/,(_,dot)=>v.toFixed(1).replace('.',dot));
const cadence=(v,g)=>{const r=smooth((v-6)/3);return 120*mix(.55+.07*v,1.3+.022*v,r)};
const burn=(v,g)=>{ // 앱과 같은 식(70kg, 평균 심박 118). 분당 kcal
  const m=v*1000/60,walk=.1*m+1.8*m*g/100+3.5,run=.2*m+.9*m*g/100+3.5;
  return mix(walk,run,clamp((v-6.4)/1.6))*.35*.976;
};
Object.assign(cardio,{kcal:burn(5.5,10)*754/60,steps:cadence(5.5)*754/60});
function fit(c){
  const k=Math.min(devicePixelRatio||1,2),w=Math.round(c.clientWidth*k),h=Math.round(c.clientHeight*k);
  if(c.width!==w||c.height!==h){c.width=w;c.height=h;return true}
}
async function board(){
  if(cardio.busy)return;
  cardio.busy=true;runs.forEach(r=>fit(r.canvas));
  try{
    const {start}=await import('./run/run.js');
    cardio.body=await start(cardio.speed/10,cardio.grade,runs);
    cardio.body.set(cardio.speed/10,cardio.grade);
    runs[0].canvas.style.background='none';
  }catch(e){console.warn('3D를 켜지 못했다',e)} // 그림 한 장과 숫자는 그대로 남는다
}
function run(now){
  const dt=Math.min(.05,(now-cardio.last)/1000),v=cardio.speed/10,g=cardio.grade,gone=cardio.from?now-cardio.last:0;
  cardio.last=now;
  if(!cardio.from){const r=scr.getBoundingClientRect();if(r.top<H*.8&&r.bottom>0)cardio.from=now} // 화면에 들어올 때 12:34부터 흐른다
  if(cardio.on){cardio.ms+=gone;cardio.kcal+=burn(v,g)*gone/60000;cardio.steps+=cadence(v)*gone/60000}
  const s=Math.floor(cardio.ms/1000),time=[...(s>=3600?[s/3600|0]:[]),(s/60|0)%60,s%60].map(n=>String(n).padStart(2,'0')).join(':');
  const key=[time,v,g].join();
  if(key!==cardio.shown){
    cardio.shown=key;
    const speed=kmh(v),slope=A.pct.replace('10',g);
    for(const id of ['cTop','cTime','wTime'])$(id).textContent=time;
    $('cSpeed').textContent=$('cPace').textContent=speed;$('cGrade').textContent=slope;
    $('wLine').innerHTML=`<tspan fill="#63d6de">●</tspan> ${A.set1} · ${A.speed} ${speed} · ${A.grade} ${slope}`;
    $('wBurn').textContent=`${Math.round(cardio.kcal)}kcal · ${A.steps.replace('#',Math.round(cardio.steps))}`;
    shrink($('wLine'));shrink($('wBurn'));
  }
  const sized=runs.map(r=>fit(r.canvas)).some(Boolean);
  if(cardio.body&&(sized||(cardio.on&&(!still||now<cardio.until))))cardio.body.step(cardio.on?dt:0);
}
function turn(b){
  const of=b.dataset.of,[lo,hi]=of==='speed'?[3,200]:[0,50];
  cardio[of]=clamp(cardio[of]+ +b.dataset.by,lo,hi);
  cardio.until=performance.now()+1500;cardio.body?.set(cardio.speed/10,cardio.grade);
  scr.querySelector('.hint')?.classList.remove('hint');
  name();
}
const knobs=[...scr.querySelectorAll('[data-of]')];
const name=()=>knobs.forEach(b=>{
  const s=b.dataset.of==='speed';
  b.setAttribute('aria-label',`${s?A.speed:A.grade} ${b.dataset.by>0?say('aria.up','올리기'):say('aria.down','내리기')}, ${say('aria.now','지금')} ${s?kmh(cardio.speed/10):A.pct.replace('10',cardio.grade)}`);
});
name();$('cPause').setAttribute('aria-label',A.pause);
for(const b of knobs){ // 한 번 누르면 한 칸, 길게 누르면 계속
  let wait,held;
  const stop=()=>{clearTimeout(wait);clearInterval(wait)};
  b.addEventListener('pointerdown',e=>{if(e.button)return;held=false;stop();wait=setTimeout(()=>{held=true;wait=setInterval(()=>turn(b),90)},450)});
  for(const e of ['pointerup','pointercancel','pointerleave'])b.addEventListener(e,stop);
  b.addEventListener('contextmenu',e=>e.preventDefault());
  b.addEventListener('click',()=>{stop();if(!held)turn(b);held=false});
}
$('cPause').addEventListener('click',()=>{
  cardio.on=!cardio.on;scr.classList.toggle('off',!cardio.on);
  $('cOn').setAttribute('visibility',cardio.on?'visible':'hidden');$('cOff').setAttribute('visibility',cardio.on?'hidden':'visible');
  $('cPause').setAttribute('aria-label',cardio.on?A.pause:A.resume);
});
const statsPhone=$('statsPhone'),view=$('view'),sums=[...$('sum').children];
function stats(){
  // 폰은 제 칸 안에서만 위에서 아래로 훑는다. 볼륨 → 근육 피로도
  const r=$('stats').getBoundingClientRect(),t=still?1:clamp(-r.top/(r.height-H)),k=smooth(span(t,.2,.75));
  const room=view.clientHeight-statsPhone.offsetHeight,top=tall?0:$('top').offsetHeight,end=room-(tall?16:H*.03);
  statsPhone.style.transform=`translate(-50%,${end>top?(room+top)/2:mix(top,end,k)}px)`;
  sums.forEach((s,i)=>s.classList.toggle('on',still||i===+(k>.5)));
}

// 긴 언어의 글은 제 칸에 맞게 줄이고, 단추의 그림과 글은 함께 가운데에 둔다
function shrink(e){
  const size=e._size||(e._size=+e.getAttribute('font-size')),w=e.getComputedTextLength()*size/+e.getAttribute('font-size'),k=Math.min(1,+e.dataset.fit/(w||1));
  e.setAttribute('font-size',size*k);return w*k;
}
function fitText(){
  document.querySelectorAll('[data-fit]').forEach(e=>{
    const w=shrink(e),mid=+e.dataset.mid;
    if(mid){const x=mid-(w-96)/2,icon=e.previousElementSibling;e.setAttribute('x',x);icon.setAttribute('transform',`translate(${x-70-icon.dataset.x} 0)`)}
  });
}
/* ---------- 배경색은 다음 구역이 올라오는 만큼만 섞인다 ---------- */
const zones=[...document.querySelectorAll('[data-bg]')],rgb=h=>[1,3,5].map(i=>parseInt(h.slice(i,i+2),16));
const root=document.documentElement,theme=document.querySelector('meta[name=theme-color]');let bgNow='';
const GOLD=rgb('#ffd45c');
function paint(){
  const inSet=set.getBoundingClientRect().bottom>H*.98;
  let c=inSet?rgb(zones[0].dataset.bg):[0,0,0];
  for(let i=1;i<zones.length;i++){
    const k=smooth(span(zones[i].getBoundingClientRect().top/innerHeight,.85,.35));
    if(k<=0)break;
    const to=rgb(zones[i].dataset.bg);c=c.map((v,j)=>mix(v,to[j],k));
  }
  let bar=c,diving=false;
  if(live.has('set')&&t!==null&&inSet){
    const g=span(t,7,7.3);diving=t>8.72;
    bar=diving?[0,0,0]:rgb('#63d6de').map((v,j)=>mix(v,GOLD[j],g));c=t>8.6?[0,0,0]:rgb('#63d6de');
  }
  const page=inSet?diving?c:bar:c; // 화면 밖 틈과 상태 표시줄도 지금 장면 색
  const f=v=>`rgb(${v.map(Math.round)})`,key=f(c)+f(bar)+diving;
  if(key===bgNow)return;bgNow=key;
  root.style.setProperty('--bg',f(c));root.style.setProperty('--page',f(page));theme.content=f(page);root.style.setProperty('--bar',diving?'#0000':f(bar));
  root.style.setProperty('--fg',bar[0]*.3+bar[1]*.59+bar[2]*.11>110?'#080d10':'#fff');
}

/* ---------- 보이는 구역만 그린다 ---------- */
const live=new Set(),clips={set:[curl,{load(){},drop(){duo.drop()}}],moves:[lat,mural]},seen=new IntersectionObserver(es=>es.forEach(e=>{
  const id=e.target.id;
  e.isIntersecting?live.add(id):live.delete(id);
  (clips[id]||[]).forEach(c=>e.isIntersecting?c.load():c.drop());
}),{rootMargin:'70% 0px'});
for(const id of ['set','moves','cardio','stats'])seen.observe($(id));
const rise=new IntersectionObserver(es=>es.forEach(e=>{if(e.isIntersecting){e.target.classList.add('in-view');rise.unobserve(e.target)}}),{rootMargin:'0px 0px -22% 0px'});
document.querySelectorAll('.rise').forEach(e=>rise.observe(e));
document.querySelectorAll('[data-t]').forEach(a=>a.addEventListener('click',e=>{
  e.preventDefault();again=+a.dataset.t<REPS[1];scrollTo({top:sceneY(+a.dataset.t),behavior:still?'auto':'smooth'});
}));
document.querySelector('a[href="#moves"]').addEventListener('click',e=>{e.preventDefault();const m=$('moves');scrollTo({top:m.offsetTop+(m.offsetHeight-H)*.55,behavior:still?'auto':'smooth'})});

/* ---------- 출시 문자 신청 ---------- */
if(KO){
const form=$('notify'),tel=$('tel'),told=$('told'),terms=$('terms');
tel.addEventListener('input',()=>{const d=tel.value.replace(/\D/g,'').slice(0,11);tel.value=[d.slice(0,3),d.slice(3,7),d.slice(7)].filter(Boolean).join('-')});
$('why').addEventListener('click',()=>terms.showModal());
form.addEventListener('submit',async e=>{
  e.preventDefault();
  if(!/^010-\d{4}-\d{4}$/.test(tel.value)){told.textContent='휴대폰 번호를 확인해 주세요';tel.focus();return}
  if(!$('agree').checked){told.textContent='동의에 체크해 주세요';$('agree').focus();return}
  const b=form.querySelector('div button');b.disabled=true;told.textContent='';
  try{
    const r=await fetch('/api/notify',{method:'POST',headers:{'content-type':'application/json'},body:JSON.stringify({phone:tel.value,agree:true})});
    if(r.status===429)told.textContent='잠시 뒤에 다시 시도해 주세요';
    else if(!r.ok)throw 0;
    else{form.classList.add('done');told.textContent='신청했어요. 출시일에 문자로 알려드릴게요'}
  }catch{told.textContent='신청하지 못했어요. 잠시 뒤에 다시 시도해 주세요'}
  b.disabled=false;
});
document.querySelectorAll('a[href="#notify"]').forEach(a=>a.addEventListener('click',e=>{
  e.preventDefault();scrollTo({top:0,behavior:'instant'});t=0;
  intro.style.visibility='visible';tel.focus({preventScroll:true}); // 바로 잡아야 폰 자판이 올라온다
}));
}
// 이메일은 누르면 복사된다. 복사를 막은 브라우저에서는 메일 앱이 열린다
const mail=$('mail'),MAIL=mail.textContent;let mailWait;
mail.addEventListener('click',async e=>{
  if(e.ctrlKey||e.metaKey)return;
  e.preventDefault();
  try{await navigator.clipboard.writeText(MAIL)}catch{location.href=mail.href;return}
  mail.style.minWidth=mail.offsetWidth+'px';mail.textContent=say('copied','클립보드에 복사됨');
  clearTimeout(mailWait);mailWait=setTimeout(()=>{mail.textContent=MAIL},1600);
});

let t=null;window.sceneNow=()=>t;
const goal=()=>along(clamp(-set.getBoundingClientRect().top,0,pace.at(-1)[1]),1,0);
function frame(now){
  if(rushTill>0&&!rushing()){rushTill=-1e4;root.classList.remove('rush')}
  if(live.has('set')){
    const to=t===null?count(now,goal()):gate(now,count(now,goal()));
    t=t===null||still?to:t+(to-t)*.16;
    if(Math.abs(to-t)<.0005)t=to;
    scene(t,now);
  }
  if(live.has('moves'))moves(now);
  if(live.has('cardio')){board();run(now)}
  if(live.has('stats'))stats();
  paint();
  requestAnimationFrame(frame);
}
addEventListener('resize',()=>{const w=W,h=H;measure();if(W!==w||H!==h)show(null)});
light(0);measure(true);fitText();document.fonts?.ready.then(()=>{measure(true);fitText()});requestAnimationFrame(frame);
}
