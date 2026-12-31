// 출시 알림 메일 신청을 언어와 화면 크기마다 끝까지 해본다. 로컬 주소에서만 돌린다: PAGE=http://127.0.0.1:8792/ node join.mjs
import {open,PAGE,out} from './browser.mjs';
if(!/127\.0\.0\.1|localhost/.test(PAGE)){console.log('실제 주소에 시험 신청을 넣지 않는다');process.exit(1)}
const b=await open(),D=out('join'),J=[['ko',390,844],['de',390,844],['es',360,640],['ja',416,540],['pt-BR',844,390],['zh-Hans',768,1024],['zh-Hant',1440,900],['en',1280,720],['de',360,480],['ko',1440,900]];
const one=async([l,w,h])=>{
  const m=w<900,c=await b.newContext({viewport:{width:w,height:h},hasTouch:m,isMobile:m}),p=await c.newPage(),n=`${l}_${w}x${h}`,bad=[];
  p.on('pageerror',e=>bad.push('ERR '+e.message));let hits=[];
  await p.route('**/api/notify',r=>{hits.push(r.request().postDataJSON());return r.continue({headers:{...r.request().headers(),'cf-connecting-ip':n}})});
  await p.goto(PAGE+'?lang='+l);await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(500);
  const look=()=>p.evaluate(()=>{const r=[],q=s=>document.querySelector(s),box=e=>e.getBoundingClientRect(),f=box(q('#notify'));
    if(f.left<0||f.right>innerWidth||f.bottom>innerHeight)r.push('칸이 화면 밖 '+Math.round(f.bottom)+'/'+innerHeight);
    const e=q('#email');if(e.offsetWidth&&e.offsetWidth<165)r.push('입력칸 좁음 '+e.offsetWidth);
    const btn=q('#notify div button');if(btn.scrollWidth>btn.clientWidth+1)r.push('단추 글 잘림');
    
    return r});
  bad.push(...await look());await p.screenshot({path:`${D}${n}_0.png`});
  const told=()=>p.locator('#told').textContent(),go=p.locator('#notify div button');
  await go.click();const a=await told();await p.fill('#email','bad@x');await go.click();const a2=await told();
  await p.fill('#email',`Test+${n}@Example.com `);await go.click();const a3=await told();
  await p.click('#why');await p.waitForTimeout(200);if(!await p.evaluate(()=>{const d=document.getElementById('terms'),r=d.getBoundingClientRect();return d.open&&r.left>=0&&r.right<=innerWidth}))bad.push('동의창');
  await p.screenshot({path:`${D}${n}_1.png`});await p.click('#terms form button');
  await p.check('#agree');await go.click();await p.waitForFunction(()=>document.getElementById('told').textContent,{timeout:5000}).catch(()=>{});const d=await told();
  if(!await p.evaluate(()=>document.getElementById('notify').classList.contains('done')))bad.push('신청 안 됨');
  if(!a||a!==a2||!a3||a3===a||hits.length!==1||hits[0]?.lang!==l)bad.push('검사 순서 '+JSON.stringify([a,a2,a3,hits]));
  await p.screenshot({path:`${D}${n}_2.png`});console.log(n,bad.join(' | ')||'ok','·',d);await c.close();
};
for(let i=0;i<J.length;i+=5)await Promise.all(J.slice(i,i+5).map(one));
await b.close();
