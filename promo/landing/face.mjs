// node face.mjs <언어...>: 세는 중인 워치 화면(7회)을 언어마다 찍는다. screens.py --end가 부른다
import {open,PAGE,out} from './browser.mjs';
const b=await open(),D=out('face');
await Promise.all(process.argv.slice(2).map(async l=>{
  const p=await b.newPage({viewport:{width:900,height:900}});
  await p.goto(PAGE+'?lang='+l,{waitUntil:'load'});await p.evaluate(()=>document.fonts.ready);await p.waitForTimeout(500);
  if(!await p.evaluate(l=>document.documentElement.lang===l&&document.querySelector('[data-app=curl]').textContent===L.app.curl,l))throw l+' 글이 안 들어갔다';
  await p.evaluate(()=>{const f=document.querySelector('.face').cloneNode(true);document.body.replaceChildren(f);document.body.style.cssText='background:#000;visibility:visible';
    f.style.cssText='position:fixed;inset:0;width:900px;height:900px';f.querySelector('#wCount').textContent=7;f.querySelector('#fCount').setAttribute('opacity',1);f.querySelector('#fRest').setAttribute('opacity',0);
    const r=f.querySelector('#ring');r.setAttribute('stroke','#63d6de');r.setAttribute('stroke-dasharray','70 101');r.setAttribute('stroke-opacity',1)});
  await p.waitForTimeout(100);await p.screenshot({path:D+l+'.png'});await p.close();
}));
await b.close();
