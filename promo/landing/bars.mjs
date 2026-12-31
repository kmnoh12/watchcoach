// 폰 주소창이 접혔다 펴질 때 아래에 빈 띠가 생기는지 본다: PAGE=http://127.0.0.1:8792/ node bars.mjs [언어]
import {open,PAGE} from './browser.mjs';import fs from 'fs';
fs.mkdirSync('tmp/bars',{recursive:true});
const b=await open(),lang=process.argv[2]||'ko';
await Promise.all([[384,722,832],[360,640,740],[412,780,915],[416,470,540]].map(async([w,s,l])=>{
  const c=await b.newContext({viewport:{width:w,height:s},isMobile:true,hasTouch:true,deviceScaleFactor:1.5}),p=await c.newPage();
  p.on('pageerror',e=>console.log('ERR',e.message));await p.goto(PAGE+'?lang='+lang);await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(800);
  const at=async(n,f)=>{
    await p.evaluate(f);await p.waitForTimeout(n==='2count'?3500:1800);
    for(const [k,h] of [['긴',l],['짧은',s],['긴',l]]){
      const y0=await p.evaluate(()=>scrollY);await p.setViewportSize({width:w,height:h});await p.waitForTimeout(350);
      const r=await p.evaluate(()=>{const e=['stage','hall','hold'].map(c=>document.querySelector('.'+c).getBoundingClientRect()).find(r=>r.top<=1&&r.bottom>innerHeight*.6),q=document.querySelector('.parts').getBoundingClientRect();
        return {gap:e?Math.round(innerHeight-e.bottom):null,parts:Math.round(innerHeight-q.bottom),y:scrollY}});
      const bad=r.gap>0||Math.abs(r.y-y0)>2||(n==='5wall'&&r.parts!==0);if(bad)console.log('NO',w,n,k,JSON.stringify(r),y0);
      await p.screenshot({path:`tmp/bars/${w}_${n}_${k==='긴'?'L':'S'}.png`});
    }
  };
  await at('1intro',()=>scrollTo(0,0));
  for(const [n,t] of [['2count',3],['3sets',6],['4rest',7.6]])await at(n,`scrollTo(0,sceneY(${t}))`);
  await at('5wall',()=>{const m=document.querySelector('#moves');scrollTo(0,m.offsetTop+m.offsetHeight*.55)});
  await at('6stats',()=>{const m=document.querySelector('#stats');scrollTo(0,m.offsetTop+m.offsetHeight*.3)});
  console.log('done',w);await c.close();
}));await b.close();
