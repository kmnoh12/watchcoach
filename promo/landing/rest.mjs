// 휴식 타이머의 −10, +10, 일시정지, 건너뛰기를 실제로 누르고 숫자와 링을 읽는다: PAGE=... node rest.mjs [너비 높이 언어]
import {open,PAGE,out} from './browser.mjs';
const b=await open(),D=out('rest'),one=process.argv[2],L=one?[[+one,+process.argv[3],process.argv[4]||'ko']]:[[390,844,'ko'],[1440,900,'en'],[416,540,'de'],[360,480,'ja'],[844,390,'es']];
await Promise.all(L.map(async([w,h,l])=>{
  const m=w<900,c=await b.newContext({viewport:{width:w,height:h},isMobile:m,hasTouch:m,deviceScaleFactor:m?2:1}),p=await c.newPage(),n=w+'x'+h+' '+l;
  p.on('pageerror',e=>console.log(n,'ERR',e.message));await p.goto(PAGE+'?lang='+l);await p.waitForFunction(()=>!!window.sceneY);await p.waitForTimeout(400);
  await p.evaluate(()=>scrollTo(0,sceneY(6.8)));await p.waitForTimeout(3500);await p.evaluate(()=>scrollTo(0,sceneY(7.35)));await p.waitForTimeout(1500);
  const read=()=>p.evaluate(()=>{const s=document.getElementById('wRest').textContent.split(':');return {s:s[0]*60+ +s[1],ring:Math.round(parseFloat(document.getElementById('ring').getAttribute('stroke-dasharray'))),dim:+(+document.getElementById('ring').getAttribute('stroke-opacity')).toFixed(2)}});
  const press=async i=>{const r=await p.evaluate(i=>{const b=document.getElementById('keys').children[i],r=b.getBoundingClientRect(),x=r.left+r.width/2,y=r.top+r.height/2;return {x,y,w:Math.round(r.width),top:document.elementFromPoint(x,y)===b}},i);
    if(!r.top)console.log(n,'NO 가려짐',i);m?await p.touchscreen.tap(r.x,r.y):await p.mouse.click(r.x,r.y);await p.waitForTimeout(500);return r.w};
  const a=await read(),size=await press(1);await press(1);const plus=await read();
  await p.waitForTimeout(3000);const later=await read();await p.screenshot({path:`${D}${w}_더함.png`});
  await press(0);const minus=await read();await press(2);const p1=await read();await p.waitForTimeout(1600);const p2=await read();await p.screenshot({path:`${D}${w}_멈춤.png`});
  await press(1);const p3=await read();await press(2);await p.waitForTimeout(1500);const go=await read(),y=await p.evaluate(()=>sceneNow());
  await press(3);await p.waitForTimeout(2500);const end=await p.evaluate(()=>sceneNow());
  const ok={더하기:plus.s>=a.s+18&&plus.ring>=98,바로줄어듦:later.ring<plus.ring&&later.s<plus.s,빼기:minus.s<=later.s-9,멈춤:p1.s===p2.s&&p2.dim===.35,멈춘채더하기:p3.s===p2.s+10,다시:go.s<p3.s&&go.dim===1,제자리:y<7.6,건너뛰기:end>9.2};
  console.log(n,'단추',size+'px',Object.entries(ok).filter(e=>!e[1]).map(e=>'NO '+e[0]).join(' ')||'모두 맞음',JSON.stringify([a,plus,later,minus,p2,p3,go]));await c.close();
}));await b.close();
