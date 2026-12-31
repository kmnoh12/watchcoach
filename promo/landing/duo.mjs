// 루틴 장면의 폰 등장을 시간대로 찍는다: PAGE=... node duo.mjs <이름> <너비> <높이> [언어]
import {open,PAGE,out} from './browser.mjs';
const [,,name,w,h,lang='ko']=process.argv,b=await open(),D=out('duo'),m=+w<700;
const c=await b.newContext({viewport:{width:+w,height:+h},isMobile:m,hasTouch:m,deviceScaleFactor:m?2:1}),p=await c.newPage();
p.on('pageerror',e=>console.log('ERR',e.message));p.on('console',e=>/warn|error/.test(e.type())&&console.log(e.text()));
await p.goto(PAGE+'?lang='+lang);await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(500);
await p.evaluate(()=>scrollTo(0,sceneY(8.4)));await p.waitForTimeout(3500);
await p.evaluate(()=>scrollTo(0,sceneY(9.3)));
let i=0;const t0=Date.now();for(const at of [450,800,1150,1550,2300,4200]){await p.waitForTimeout(Math.max(0,at-(Date.now()-t0)));await p.screenshot({path:`${D}${name}_${i++}.png`})}
await p.evaluate(()=>scrollTo(0,sceneY(9.3)+innerHeight*.35));await p.waitForTimeout(700);await p.screenshot({path:`${D}${name}_${i}.png`});console.log(name,'찍음');await b.close();
