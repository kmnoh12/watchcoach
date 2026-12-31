// 빠르게 튕기는 폰과 휠을 굴리다 멈추는 PC에서 휴식과 루틴 전환을 잰다: PAGE=... node flow.mjs
import {open,PAGE} from './browser.mjs';
const b=await open(),U=PAGE+(PAGE.includes('?')?'':'?lang=ko');
const page=async o=>{const c=await b.newContext(o),p=await c.newPage();p.on('pageerror',e=>console.log('ERR',e.message));await p.goto(U);await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(700);
  await p.evaluate(()=>{window.log=[];const g=()=>{log.push([performance.now(),window.sceneNow?.()??0,scrollY]);requestAnimationFrame(g)};g()});return p};
const now=p=>p.evaluate(()=>({t:+sceneNow().toFixed(2),raw:Math.round(scrollY-sceneY(0)),end:Math.round(sceneY(9.3)-sceneY(0)),moves:document.querySelector('#moves').getBoundingClientRect().top<innerHeight*.5}));
const stay=(p,a,z)=>p.evaluate(([a,z])=>{const l=log.filter(x=>x[1]>=a&&x[1]<=z);return l.length?Math.round(l.at(-1)[0]-l[0][0]):0},[a,z]);
await Promise.all([
(async()=>{const p=await page({viewport:{width:384,height:832},isMobile:true,hasTouch:true}),s=await p.context().newCDPSession(p);
  await p.evaluate(()=>scrollTo(0,sceneY(5.3)));await p.waitForTimeout(9000);let n=0;
  for(;n<24;n++){const pt=y=>[{x:190,y}];await s.send('Input.dispatchTouchEvent',{type:'touchStart',touchPoints:pt(700)});for(let y=640;y>=160;y-=80){await s.send('Input.dispatchTouchEvent',{type:'touchMove',touchPoints:pt(y)});await p.waitForTimeout(12)}await s.send('Input.dispatchTouchEvent',{type:'touchEnd',touchPoints:[]});await p.waitForTimeout(250);if((await now(p)).moves)break}
  console.log('폰 연속 튕김',n+1,'번, 노란 화면(ms)',await stay(p,7.2,8.62),'검은 원',await stay(p,8.62,9.25),'루틴',await stay(p,9.25,9.31),JSON.stringify(await now(p)));})(),
...[1,-1].map(async dir=>{const p=await page({viewport:{width:1440,height:900}});await p.mouse.move(700,450);
  await p.evaluate(d=>scrollTo(0,sceneY(d>0?8.3:9.3)),dir);await p.waitForTimeout(3500);
  for(let i=0;i<14;i++){await p.mouse.wheel(0,40*dir);await p.waitForTimeout(90);const r=await p.evaluate(()=>{const e=document.querySelector('#dive').style.clipPath;return e});const q=await now(p);if(dir>0?q.t>8.63:q.t<9.24)break}
  const a=await now(p);await p.waitForTimeout(2200);const z=await now(p);console.log(dir>0?'PC 내리다 멈춤':'PC 올리다 멈춤',JSON.stringify(a),'→',JSON.stringify(z));
  await p.screenshot({path:`tmp/flow_${dir}.png`});
  if(dir>0){for(let i=0;i<9;i++){await p.mouse.wheel(0,100);await p.waitForTimeout(60)}await p.waitForTimeout(700);console.log('이어서 내림',JSON.stringify(await now(p)))}}),
(async()=>{const p=await page({viewport:{width:1440,height:900}});await p.mouse.move(700,450);await p.evaluate(()=>scrollTo(0,sceneY(5.3)));await p.waitForTimeout(9000);let n=0;
  for(;n<60;n++){await p.mouse.wheel(0,100);await p.waitForTimeout(70);if((await now(p)).moves)break}
  console.log('PC 빠른 휠',n+1,'칸, 노란 화면',await stay(p,7.2,8.62),'루틴',await stay(p,9.25,9.31),JSON.stringify(await now(p)))})(),
]);await b.close();
