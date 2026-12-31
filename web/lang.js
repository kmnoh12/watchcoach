// 언어를 정하고 그 언어의 글과 화면 자리를 먼저 읽는다. 앱과 같은 8개, 지원하지 않는 언어는 앱처럼 영어로 연다
{
const LANGS={ko:['한국어','KR'],en:['English'],ja:['日本語','JP'],es:['Español'],de:['Deutsch'],'pt-BR':['Português (Brasil)'],'zh-Hans':['简体中文','SC'],'zh-Hant':['繁體中文','TC']};
const match=s=>{
  s=(s||'').toLowerCase();
  if(s.startsWith('zh'))return /hant|tw|hk|mo/.test(s)?'zh-Hant':'zh-Hans';
  if(s.startsWith('pt'))return 'pt-BR';
  return Object.keys(LANGS).find(l=>l===s.split(/[-_]/)[0]);
};
let saved;try{saved=localStorage.lang}catch{}
const code=match(new URLSearchParams(location.search).get('lang'))||match(saved)||match(navigator.language)||'en',font='Noto Sans'+(LANGS[code][1]?' '+LANGS[code][1]:'');
window.LANG={code,all:LANGS};window.RUN_LANG='?lang='+code;
const root=document.documentElement;root.lang=code;root.style.setProperty('--font',`"${font}"`);
if(code!=='ko')root.classList.add('wait'); // 번역이 들어가기 전에 한국어가 잠깐 보이지 않게
document.write(`<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=${font.replace(/ /g,'+')}:wght@500;700;900&family=Roboto:wght@400;500;700&display=swap"><script src="lang/${code}.js"><\/script>`);
}
