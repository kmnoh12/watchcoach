// node shot.mjs <이름> <너비> <높이> <배율> <세트 장면 시각들> <구역 선택자들>  선택자 뒤에 @0.5를 붙이면 그 구역을 절반 지난 곳. 예: node shot.mjs d 1440 900 1 0,3,6 '#routine,#moves@0.6'
import {open,PAGE,out} from './browser.mjs';
const [,,name,w,h,dpr,list,ids]=process.argv;
const b=await open();
const p=await b.newPage({viewport:{width:+w,height:+h},deviceScaleFactor:+dpr});
p.on('pageerror',e=>console.log('ERR',e.message));p.on('console',m=>m.type()=='error'&&console.log('CON',m.text()));p.on('requestfailed',r=>console.log('FAIL',r.url()));
await p.goto(PAGE,{waitUntil:'networkidle'});
const D=out('shots');
for(const t of (list||'').split(',').filter(Boolean)){
  await p.evaluate(t=>{const s=document.getElementById('set');scrollTo(0,(s.offsetHeight-innerHeight)*t/9.3)},+t);
  await p.waitForTimeout(1300);await p.screenshot({path:`${D}${name}_t${t}.png`});
}
for(const id of (ids||'').split(',').filter(Boolean)){
  const [q,k]=id.split('@');
  await p.evaluate(([q,k])=>{const e=document.querySelector(q);scrollTo(0,e.offsetTop+(e.offsetHeight-innerHeight)*k)},[q,+(k||0)]);await p.waitForTimeout(1700);await p.screenshot({path:`${D}${name}_${id.replace(/\W/g,'')}.png`});
}
console.log(name,await p.evaluate(()=>[document.documentElement.scrollWidth,innerWidth]));
await b.close();
