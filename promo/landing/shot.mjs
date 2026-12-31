// node shot.mjs <이름> <너비> <높이> <배율> <세트 장면 시각들> <구역 선택자들>  예: node shot.mjs d 1440 900 1 0,2.7,5.7 '#form,#stats'
import {open,PAGE,out} from './browser.mjs';
const [,,name,w,h,dpr,list,ids]=process.argv;
const b=await open();
const p=await b.newPage({viewport:{width:+w,height:+h},deviceScaleFactor:+dpr});
p.on('pageerror',e=>console.log('ERR',e.message));p.on('console',m=>m.type()=='error'&&console.log('CON',m.text()));p.on('requestfailed',r=>console.log('FAIL',r.url()));
await p.goto(PAGE,{waitUntil:'networkidle'});
const D=out('shots');
for(const t of (list||'').split(',').filter(Boolean)){
  await p.evaluate(t=>{const s=document.getElementById('set');scrollTo(0,(s.offsetHeight-innerHeight)*t/7.7)},+t);
  await p.waitForTimeout(1300);await p.screenshot({path:`${D}${name}_t${t}.png`});
}
for(const id of (ids||'').split(',').filter(Boolean)){
  await p.evaluate(s=>document.querySelector(s).scrollIntoView(),id);await p.waitForTimeout(1500);await p.screenshot({path:`${D}${name}_${id.slice(1)}.png`});
}
console.log(name,await p.evaluate(()=>[document.documentElement.scrollWidth,innerWidth]));
await b.close();
