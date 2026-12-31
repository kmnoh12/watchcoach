// node grab.mjs <이름> <url> [너비=1440] [높이=900] : 스크롤하며 최대 14장 찍고 글 구조 저장
import {writeFileSync} from 'fs';
import {open,out} from './browser.mjs';
const [,,name,url,w=1440,h=900]=process.argv;const D=out('ref/'+name);
const b=await open();
const p=await b.newPage({viewport:{width:+w,height:+h},locale:'ko-KR'});
const r=await p.goto(url,{waitUntil:'domcontentloaded',timeout:30000});await p.waitForTimeout(3000);
const H=await p.evaluate(()=>document.documentElement.scrollHeight);const n=Math.min(14,Math.max(1,Math.ceil(H/+h)));
for(let i=0;i<n;i++){const y=n>1?(H-+h)*i/(n-1):0;await p.evaluate(y=>scrollTo({top:y,behavior:'instant'}),y);await p.waitForTimeout(900);await p.screenshot({path:`${D}/${String(i).padStart(2,'0')}.png`})}
const s=await p.evaluate(()=>[...document.querySelectorAll('h1,h2,h3,button,a[class*=btn],a[class*=button]')].map(e=>e.tagName+': '+e.innerText.trim().replace(/\s+/g,' ').slice(0,90)).filter(x=>x.length>5).slice(0,90));
writeFileSync(`${D}/text.json`,JSON.stringify({url:p.url(),status:r?.status(),height:H,screens:+(H/+h).toFixed(1),videos:await p.evaluate(()=>document.querySelectorAll('video').length),s},null,1));await b.close();
console.log(name,r?.status(),'화면',(H/+h).toFixed(1),D);
