// node langs.mjs <이름> <너비> <높이> <언어,...>: 언어마다 모든 장면을 찍고 넘치거나 겹친 글을 알린다
import {open,PAGE,out} from './browser.mjs';
const [,,name,w,h,list]=process.argv,b=await open(),D=out('langs');
await Promise.all(list.split(',').map(async l=>{
  const c=await b.newContext({viewport:{width:+w,height:+h},reducedMotion:'reduce'}),p=await c.newPage(),bad=[];
  p.on('pageerror',e=>bad.push('ERR '+e.message));p.on('requestfailed',r=>bad.push('FAIL '+r.url()));p.on('response',r=>r.status()>399&&bad.push(r.status()+' '+r.url()));
  await p.goto(PAGE+'?lang='+l,{waitUntil:'load'});await p.evaluate(()=>document.fonts.ready);await p.waitForTimeout(400);
  const look=()=>p.evaluate(()=>{ // 화면 밖으로 나간 글, 칸보다 긴 글
    const r=[];for(const e of document.querySelectorAll('h1,h2,p,li,dt,dd,summary,.top a,.lang,.badge,.parts>button')){
      const s=getComputedStyle(e),q=e.getBoundingClientRect();if(!q.width||s.visibility=='hidden'||q.bottom<0||q.top>innerHeight)continue;
      if(q.left<-1||q.right>innerWidth+1||e.scrollWidth>e.clientWidth+2&&s.display!='inline')r.push((e.className||e.tagName)+':'+e.textContent.slice(0,28));
    }
    const y=[...document.querySelectorAll('.top>*,.top nav a')].filter(e=>e.offsetWidth&&e.tagName!='NAV').map(e=>e.getBoundingClientRect()).sort((a,b)=>a.left-b.left);
    y.forEach((q,i)=>i&&q.left<y[i-1].right-1&&r.push('메뉴 겹침'));return r});
  let i=0;const snap=async()=>{await p.waitForTimeout(450);bad.push(...await look());await p.screenshot({path:`${D}${name}_${l}_${i++}.png`})};
  await snap();if(!await p.evaluate(()=>!!window.sceneY)){console.log(name,l,'멈춤',bad.join(' | '));return c.close()}
  for(const t of [3,6.6,7.7,9.3]){await p.evaluate(t=>scrollTo(0,sceneY(t)),t);await snap()}
  for(const [q,k] of [['#moves',.8],['#cardio',0],['#cardio',1],['#stats',.5],['#more',.3],['#faq',.2],['.end',.5]]){await p.evaluate(([q,k])=>{const e=document.querySelector(q);e.querySelectorAll('.rise').forEach(x=>x.classList.add('in-view'));scrollTo(0,e.offsetTop+Math.max(0,e.offsetHeight-innerHeight)*k)},[q,k]);await snap()}
  console.log(name,l,await p.evaluate(()=>document.documentElement.scrollWidth-innerWidth),[...new Set(bad)].join(' | ')||'ok');await c.close();
}));
await b.close();
