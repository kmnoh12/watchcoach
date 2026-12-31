// 폰에서 연타로 튕기는 사람과 천천히 내리는 사람이 탭마다 얼마나 보는지 잰다: PAGE=... node rush.mjs
import {open,PAGE} from './browser.mjs';
const b=await open();
const run=async(name,{gap,step,ms,dist,from='#set'})=>{
  const c=await b.newContext({viewport:{width:384,height:832},isMobile:true,hasTouch:true}),p=await c.newPage(),s=await c.newCDPSession(p);p.on('pageerror',e=>console.log('ERR',e.message));
  await p.goto(PAGE+'?lang=ko');await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(700);
  if(from!=='#set')await p.evaluate(f=>scrollTo(0,document.querySelector(f).offsetTop-900),from);await p.waitForTimeout(600);
  await p.evaluate(()=>{window.see={};window.rushed=0;let l=performance.now();const g=n=>{const d=n-l;l=n;if(document.documentElement.classList.contains('rush'))rushed+=d;
    for(const q of ['set','.routine','moves','cardio','stats','more','faq']){const e=q[0]==='.'?null:document.getElementById(q);let on,k=q;if(e){const r=e.getBoundingClientRect();on=Math.min(r.bottom,innerHeight)-Math.max(r.top,0)>innerHeight*.6;if(q==='set'&&on){const t=sceneNow();k=t<1?'첫화면':t<4.7?'횟수':t<6.9?'기록':t<8.62?'휴식':'루틴'}if(q==='moves'&&on)k=-r.top/(r.height-innerHeight)>.45?'운동벽':'운동하나'}if(on)see[k]=(see[k]||0)+d}
    requestAnimationFrame(g)};requestAnimationFrame(g)});
  const t0=Date.now();let n=0;
  for(;Date.now()-t0<38000;n++){
    const pt=y=>[{x:372,y}];await s.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:pt(700)});
    for(let y=700-step;y>=700-dist;y-=step){await s.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:pt(y)});await p.waitForTimeout(ms)}
    await s.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await p.waitForTimeout(gap);
    if(await p.evaluate(()=>document.querySelector('#faq').getBoundingClientRect().top<innerHeight*.3))break;
  }
  console.log(name,n+1+'번',((Date.now()-t0)/1000).toFixed(1)+'초','걸림 켜짐',Math.round(await p.evaluate(()=>rushed))+'ms',JSON.stringify(await p.evaluate(()=>Object.fromEntries(Object.entries(see).map(([k,v])=>[k,+(v/1000).toFixed(1)])))));await c.close();
};
await Promise.all([run('연타',{gap:230,step:90,ms:10,dist:540}),run('아주 빠른 연타',{gap:90,step:120,ms:8,dist:600}),run('천천히',{gap:500,step:14,ms:14,dist:420,from:'#moves'})]);await b.close();
