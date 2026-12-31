// 그래픽 메모리가 적은 폰을 흉내 내 3D 운동 화면이 잘리는지 본다: PAGE=... node weak.mjs <이름> <MB>
import {chromium} from 'playwright-core';import {PAGE} from './browser.mjs';
const [,,name,mb]=process.argv,b=await chromium.launch({channel:'chrome',args:['--force-gpu-mem-available-mb='+mb,'--enable-gpu-rasterization','--ignore-gpu-blocklist','--use-angle=d3d11']});
const c=await b.newContext({viewport:{width:384,height:832},isMobile:true,hasTouch:true,deviceScaleFactor:2.8125}),p=await c.newPage();
p.on('pageerror',e=>console.log('ERR',e.message));
await p.goto(PAGE+'?lang=ko');await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(500);
const go=k=>p.evaluate(k=>{const m=document.querySelector('#moves');scrollTo(0,m.offsetTop+(m.offsetHeight-innerHeight)*k)},k);
for(const y of [3,6.5,8,9])await p.evaluate(y=>scrollTo(0,sceneY(y)),y),await p.waitForTimeout(400);
for(const [i,k] of [.15,.3,.6].entries()){await go(k);await p.waitForTimeout(600);await p.screenshot({path:`tmp/weak_${name}_${i}.png`})}
await p.waitForTimeout(2300);
// 한 프레임에 걸리는 시간: 물러나는 동안, 부위가 바뀌는 동안
const time=(what,ms,act)=>p.evaluate(([ms,act])=>new Promise(r=>{const step=eval(act),a=[];let l=performance.now(),s=l;const g=n=>{a.push(n-l);l=n;step((n-s)/ms);n-s<ms?requestAnimationFrame(g):r(a.slice(1).sort((x,y)=>x-y))};requestAnimationFrame(g)}),[ms,act])
  .then(f=>console.log(name,mb+'MB',what,'프레임',f.length,'중간',f[f.length>>1].toFixed(1),'느린 5%',f[Math.floor(f.length*.95)].toFixed(1),'최대',f.at(-1).toFixed(1)));
await time('물러남',1500,"(()=>{const m=document.querySelector('#moves');return k=>scrollTo(0,m.offsetTop+(m.offsetHeight-innerHeight)*k*.6)})()");
await p.waitForTimeout(300);
await time('부위',700,"(document.querySelectorAll('.parts>button')[3].click(),()=>{})");
await p.evaluate(()=>document.querySelectorAll('.parts>button')[1].click());await p.waitForTimeout(600);
const q=await p.evaluate(()=>{const g=document.querySelector('.grid').getBoundingClientRect();return[g.left+g.width*.68,g.top+g.height*.72]});await p.touchscreen.tap(...q);await p.waitForTimeout(1200);
await p.screenshot({path:`tmp/weak_${name}_3.png`});await b.close();
