{
const $=id=>document.getElementById(id);
const still=matchMedia('(prefers-reduced-motion:reduce)').matches;
const clamp=(v,a=0,b=1)=>Math.min(b,Math.max(a,v));
const smooth=v=>{v=clamp(v);return v*v*(3-2*v)};
const span=(t,a,b)=>clamp((t-a)/(b-a));
// 앱 뷰어의 한 회와 같은 가속: 0에서 1로 갔다가 돌아온다
const ease=t=>t<.5?2*t*t:1-Math.pow(-2*t+2,2)/2;
const rep=u=>{u-=Math.floor(u);return u<.5?ease(u*2):ease((1-u)*2)};
// [시각,x,y,크기] 사이를 부드럽게 잇는다. x,y는 화면 비율
const track=(t,keys)=>{
  if(t<=keys[0][0])return keys[0].slice(1);
  for(let i=1;i<keys.length;i++)if(t<keys[i][0]){
    const a=keys[i-1],b=keys[i],k=smooth(span(t,a[0],b[0]));
    return a.slice(1).map((v,j)=>v+(b[j+1]-v)*k);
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

/* ---------- 한 세트 ---------- */
const set=$('set'),stage=$('stage'),man=$('man'),watch=$('watch'),phone=$('phone'),pie=$('pie'),gold=$('gold');
const intro=$('intro'),says=[...document.querySelectorAll('.say')];
const manCanvas=man.firstElementChild,card=phone.querySelector('.card');
$('pills').innerHTML='<i></i>'.repeat(10);
const pills=[...$('pills').children];
const END=7.7,REPS=[1.2,4.1],REST=[6.75,7.6];
let W,H,tall,size;
function measure(){
  W=stage.clientWidth;H=stage.clientHeight;tall=W<H*.9;
  const m=tall?H*.67:H*.9,w=tall?Math.min(W*1.4,H*.68):Math.min(H*1.02,W*.62),p=tall?Math.min(H*.76,W*1.72):Math.min(H*1.0,W*.62);
  size={man:[m*.423,m],watch:[w*.8,w],phone:[p*1100/1900,p],pie:[Math.max(W,H)*.62,Math.max(W,H)*.62]};
  if(tall)size.pie=[W*1.25,W*1.25];
  for(const [k,el] of [['man',man],['watch',watch],['phone',phone],['pie',pie]]){el.style.width=size[k][0]+'px';el.style.height=size[k][1]+'px'}
}
const put=(el,k,[x,y,s])=>{
  const off=y>1.6||y<-.7;
  el.style.visibility=off?'hidden':'visible';
  if(!off)el.style.transform=`translate(${x*W-size[k][0]/2}px,${y*H-size[k][1]/2}px) scale(${s})`;
};
const PATH={
  wide:{man:[[1.05,.525,.54,.94],[4.15,.525,.54,.94],[4.75,.4,1.75,.94]],
    watch:[[.1,.625,.63,.64],[1.05,.81,.5,1],[4.15,.81,.5,1],[4.85,.49,.6,.6],[6.05,.49,.6,.6],[6.7,.69,.5,1.08]],
    phone:[[.3,.82,.63,1.16],[1.1,.92,1.75,1.16],[4.2,.8,1.7,1],[4.9,.8,.52,1],[6.05,.8,.52,1],[6.65,.8,-.75,1]]},
  tall:{man:[[1.05,.2,.665,.8],[4.15,.2,.665,.8],[4.75,-.4,.7,.8]],
    watch:[[.1,.27,.82,.56],[1.05,.67,.66,.82],[4.15,.67,.66,.82],[4.75,.6,1.7,.82],[6.1,.5,1.5,1],[6.7,.5,.62,1.08]],
    phone:[[.3,.6,.715,1.02],[1.1,.75,1.75,1.02],[4.2,.55,1.7,1],[4.9,.55,.665,1],[6.05,.55,.665,1],[6.65,.55,-.75,1]]}
};
let shown=-1,done=null,restShown=-1;
const pop=el=>!still&&el.animate([{transform:'scale(1.16)'},{transform:'scale(1)'}],{duration:260,easing:'cubic-bezier(.2,.8,.2,1)'});
for(const id of ['wCount','pCount','pRow'])Object.assign($(id).style,{transformBox:'fill-box',transformOrigin:'50% 60%'});

function scene(t,now){
  const path=PATH[tall?'tall':'wide'];
  const w=track(t,path.watch),ph=track(t,path.phone);
  put(watch,'watch',w);put(phone,'phone',ph);

  // 첫 화면은 저절로 세고, 세는 장면부터는 스크롤이 한 회씩 밀어 준다
  const idle=still?6.5:now/2600+2,k=smooth(span(t,.45,1.12));
  const c=t<REPS[0]?idle%10*(1-k):span(t,...REPS)*10;
  const act=t<REPS[0]?rep(idle)*(1-k):rep(c);

  // 폰 화면 속 사람이 밖으로 나와 커진다
  const free=t>.12&&t<1.12,m=path.man;
  if(free){
    const o=smooth(span(t,.12,1.05)),P=size.phone[1]*ph[2],to=m[0];
    const from=[ph[0]+(-.0025*P*1100/1900)/W,ph[1]-.242*P/H,.1482*P/size.man[1]];
    put(man,'man',from.map((v,j)=>v+(to[j+1]-v)*o));
    man.style.setProperty('--floor',smooth((o-.55)/.45));
  }else if(t<=.12)man.style.visibility='hidden';
  else{put(man,'man',track(t,m));man.style.setProperty('--floor',1)}
  man.style.zIndex=free?2:'';
  curl.draw(manCanvas,act);
  if(free){const x=card.getContext('2d');x.fillStyle='#34322e';x.fillRect(0,0,card.width,card.height);curl.seen.delete(card)}
  else curl.draw(card,t>4.1?0:act,[17,13,217,514],'#34322e');

  // 소개
  const out=smooth(span(t,.12,.62));
  intro.style.opacity=1-out;intro.style.visibility=out<1?'visible':'hidden';intro.style.transform=`translateY(${-out*90}px)`;
  for(const s of says){
    const a=+s.dataset.in,b=+s.dataset.out,i=smooth(span(t,a-.35,a+.1)),o=smooth(span(t,b-.1,b+.25)),v=i*(1-o);
    s.style.opacity=v;s.style.visibility=v>.01?'visible':'hidden';s.style.transform=`translateY(${(1-i)*70-o*70}px)`;
  }

  // 횟수
  const n=Math.floor(c+.5);
  if(n!==shown){
    for(const id of ['wCount','pCount','pRow'])$(id).textContent=n;
    if(shown>=0&&n>shown&&t>1)pop($('wCount'));
    shown=n;
  }
  pills.forEach((p,i)=>p.style.setProperty('--f',t<REPS[0]?0:clamp((c-i)*2)));

  // 기록
  const d=t>5.25;
  if(d!==done){
    done=d;
    $('pDone').setAttribute('opacity',d?1:0);
    $('pHead').textContent=d?'3세트 후 휴식':'3세트 진행 중';
    $('pTotal').textContent=d?30:20;
  }
  const v=smooth(span(t,5.2,5.6)),kg=Math.round((280+140*v)/2)*2;
  $('pVol').textContent=kg;$('pBar').setAttribute('width',kg/532*1312);
  const sl=smooth(span(t,5.05,5.4)),slab=$('slab');
  slab.style.visibility=sl>.01?'visible':'hidden';slab.style.opacity=clamp(sl*2);slab.style.transform=`scale(${.86+.14*sl})`;

  // 휴식: 워치에서 노란색이 번진다
  const g=smooth(span(t,6.15,6.75)),R=Math.hypot(W,H)*1.05;
  gold.style.clipPath=`circle(${g*R}px at ${w[0]*W}px ${w[1]*H}px)`;
  $('watchGold').style.opacity=smooth(span(t,6.12,6.35));
  const r=smooth(span(t,6.2,6.4));
  $('fCount').setAttribute('opacity',1-r);$('fRest').setAttribute('opacity',r);
  const left=1-span(t,...REST),sec=Math.round(left*90);
  if(sec!==restShown){restShown=sec;$('wRest').textContent=`${Math.floor(sec/60)}:${String(sec%60).padStart(2,'0')}`}
  const ring=$('ring');
  ring.setAttribute('stroke',r>.5?'#ffdb6b':'#63d6de');
  const q=r>.5?left*100:c*10;
  ring.setAttribute('stroke-dasharray',`${q} 101`);ring.setAttribute('stroke-opacity',q>.4?1:0);
  const pi=smooth(span(t,6.55,6.85));
  put(pie,'pie',[w[0],w[1],.6+.4*pi]);pie.style.opacity=pi;pie.style.setProperty('--rest',left*360+'deg');
}

/* ---------- 3D 자세 ---------- */
const MOVES=[
  ['lat_pull_down','랫풀다운','등, 이두',436,640,1],
  ['barbell_squat','바벨 스쿼트','허벅지, 엉덩이',585,640,1],
  ['conventional_deadlift','데드리프트','엉덩이, 허벅지 뒤, 등',406,595,0],
  ['dumbbell_lateral_raise','덤벨 레터럴 레이즈','어깨',299,602,0]
].map(([id,name,part,w,h,cut])=>({clip:new Clip(id,w,h,4,32),name,part,w,h,cut}));
let picked=0,pickedAt=0,auto=!still;
$('list').innerHTML=MOVES.map((m,i)=>`<button type="button" aria-pressed="${!i}">${m.name}<small>${m.part}</small></button>`).join('');
$('show').innerHTML=MOVES.map((m,i)=>`<canvas width="${m.w}" height="${m.h}" class="${m.cut?'cut ':''}${i?'':'on'}" role="img" aria-label="${m.name} 3D 동작"></canvas>`).join('');
const buttons=[...$('list').children],views=[...$('show').children];
function pick(i){
  picked=i;pickedAt=performance.now();
  buttons.forEach((b,j)=>b.setAttribute('aria-pressed',i===j));
  views.forEach((v,j)=>v.classList.toggle('on',i===j));
}
buttons.forEach((b,i)=>b.addEventListener('click',()=>{auto=false;pick(i)}));

/* ---------- 유산소, 통계 ---------- */
const walk=new Clip('cardio_treadmill',554,583,6,48);
$('run').innerHTML='<canvas width="554" height="583" role="img" aria-label="러닝머신을 걷는 3D 인물"></canvas>';
const runner=$('run').firstElementChild,clock=$('clock'),began=performance.now();

/* ---------- 보이는 구역만 그린다 ---------- */
const live=new Set(),near=new IntersectionObserver(es=>es.forEach(e=>{
  e.isIntersecting?live.add(e.target.id):live.delete(e.target.id);
  const id=e.target.id,on=e.isIntersecting,clips={set:[curl],form:MOVES.map(m=>m.clip),cardio:[walk]}[id]||[];
  clips.forEach(c=>on?c.load():c.drop());
  if(on&&id==='form')pickedAt=performance.now();
}),{rootMargin:'70% 0px'});
for(const id of ['set','form','cardio','stats'])near.observe($(id));

let t=null;
function goal(){return clamp(-set.getBoundingClientRect().top/(set.offsetHeight-H))*END}
function frame(now){
  if(live.has('set')){
    const to=goal();
    t=t===null||still?to:t+(to-t)*.16;
    if(Math.abs(to-t)<.0005)t=to;
    scene(t,now);
  }
  if(live.has('form')){
    if(auto&&now-pickedAt>5200)pick((picked+1)%MOVES.length);
    const m=MOVES[picked];
    m.clip.draw(views[picked],still?1:rep((now-pickedAt)/2600));
  }
  if(live.has('cardio')){
    walk.draw(runner,still?.3:Math.floor(now/1000*.83*48)%48/47);
    const s=754+Math.floor((now-began)/1000),x=`${Math.floor(s/60)}:${String(s%60).padStart(2,'0')}`;
    if(clock.textContent!==x)clock.textContent=x;
  }
  if(live.has('stats')){
    const b=$('stats').getBoundingClientRect();
    $('stats').style.setProperty('--draw',still?0:1-smooth(span(-b.top,-H*.75,H*.12)));
  }
  requestAnimationFrame(frame);
}
addEventListener('resize',measure);
measure();requestAnimationFrame(frame);
}
