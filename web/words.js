// 고른 언어의 글과 앱 화면을 페이지에 넣는다. 한국어 글은 index.html에 그대로 있다
{
const {code,all}=LANG,A=L.app,P=L.at,$=id=>document.getElementById(id),each=(q,f)=>document.querySelectorAll(q).forEach(f);
each('[data-pic]',i=>{i.src=`img/${code}/${i.dataset.pic}.webp`});
each('[data-app]',e=>{e.textContent=A[e.dataset.app]});
if(code!=='ko'){
  document.title=A.name;
  each('meta[name=description]',m=>{m.content=L.desc});
  each('[data-i]',e=>{e.innerHTML=L[e.dataset.i]});
  each('[data-name]',e=>{e.textContent=A.name});
  each('[data-aria]',e=>e.setAttribute('aria-label',L[e.dataset.aria]));
  each('#more dl',e=>{e.innerHTML=L.more.map(([a,b])=>`<div><dt>${a}</dt><dd>${b}</dd></div>`).join('')});
  each('#faq details',(e,i)=>{e.children[0].textContent=L.faq[i][0];e.children[1].textContent=L.faq[i][1]});
  each('#terms dl',e=>{e.innerHTML=L['join.dl'].map(([a,b])=>`<dt>${a}</dt><dd>${b}</dd>`).join('')});
  each('.kr',e=>e.remove()); // 메뉴의 알림 단추는 글이 긴 언어에서 자리가 없어 한국어에만 둔다
  each('.badge',e=>e.setAttribute('aria-label','Google Play. '+L['join.btn']));
  each('img[alt]:not([alt=""])',e=>{e.alt=A.name});
  each('canvas[aria-label]',e=>e.setAttribute('aria-label',e.id==='run'?A.incline:e.id==='solo'?L.moves.lat_pull_down[0]:A.curl));
}
// 움직이는 숫자를 그 언어의 화면 자리에 놓는다. 단위는 앱 화면의 1440×3120
const put=(id,o)=>{for(const k in o)$(id).setAttribute(k,o[k])};
put('pHead',{x:P.head[0],y:P.head[1],'data-fit':P.head[2]});put('pCount',{x:P.count[0],y:P.count[1],'font-size':P.count[2]});
put('pSet',{y:P.cell[0]});put('pDone',{transform:`translate(0 ${P.done-1814})`});
put('pTotal',{x:P.total[0],y:P.total[1]});put('pVol',{x:P.vol[0],y:P.vol[1]});put('pBar',{y:P.bar});
const c=document.querySelector('.card').style,[x,y,w,h]=P.man;
c.left=14.181+x/1440*71.638+'%';c.top=5.06+y/3120*89.88+'%';c.width=w/1440*71.638+'%';c.height=h/3120*89.88+'%';
put('cAll',{transform:`translate(0 ${P.dy})`});put('cName',{y:P.title-P.dy});
$('cView').parentElement.style.setProperty('--dy',P.dy/31.2+'%');
// 언어 고르기
const pick=$('lang');
pick.innerHTML=Object.entries(all).map(([k,v])=>`<option value="${k}" lang="${k}">${v[0]}</option>`).join('');pick.value=code;
$('langNow').textContent=all[code][0];
pick.addEventListener('change',()=>{
  try{localStorage.lang=pick.value}catch{}
  const u=new URL(location);u.hash='';
  // 저장이 막힌 브라우저에서도 바뀌게, 저장됐을 때만 주소에서 언어를 뗀다
  let ok;try{ok=localStorage.lang===pick.value}catch{}
  ok?u.searchParams.delete('lang'):u.searchParams.set('lang',pick.value);
  history.replaceState(null,'',u);location.reload();
});
document.documentElement.classList.remove('wait');
}
