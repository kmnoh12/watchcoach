// node film.mjs : 스크롤 녹화 그림을 tmp/film에 저장. 뒤에 ffmpeg -framerate 30 -i tmp/film/%04d.jpg 로 묶는다
import {open,PAGE,out} from './browser.mjs';
const D=out('film');
const b=await open();
const p=await b.newPage({viewport:{width:1280,height:720}});p.on('pageerror',e=>console.log('ERR',e.message));
await p.addInitScript(()=>{let q=[],n=0;performance.now=()=>n;window.requestAnimationFrame=f=>q.push(f);window.__t=d=>{n+=d;const x=q;q=[];x.forEach(f=>f(n))}});
await p.goto(PAGE,{waitUntil:'networkidle'});await p.waitForTimeout(600);
const m=await p.evaluate(()=>{const s=document.getElementById('set').offsetHeight-innerHeight,y=i=>document.getElementById(i).offsetTop;return{s,f:y('form'),c:y('cardio'),t:y('stats'),e:document.body.scrollHeight-innerHeight}});
const u=t=>m.s*t/7.7,K=[[0,0],[2.4,0],[4.4,u(1.15)],[8.4,u(4.1)],[9.2,u(5.0)],[10,u(5.6)],[11.2,u(5.8)],[12.2,u(6.75)],[14.2,u(7.6)],[15.2,m.f],[18,m.f],[19,m.c],[21,m.c],[22.2,m.t],[23.4,m.t],[24.4,m.e],[25.5,m.e]];
const F=30;let i=0;
for(let t=0;t<25.5;t+=1/F){
  const j=K.findIndex(k=>k[0]>t),a=K[j-1],c=K[j],x=(t-a[0])/(c[0]-a[0]),y=a[1]+(c[1]-a[1])*x;
  await p.evaluate(y=>{scrollTo(0,y);for(let i=0;i<2;i++)__t(1000/60)},y);
  await p.screenshot({path:D+String(i++).padStart(4,'0')+'.jpg',type:'jpeg',quality:90});
}
await b.close();console.log('frames',i);
