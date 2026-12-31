// 맥은 받아 둔 headless shell, 윈도우는 설치된 Chrome을 화면 없이 쓴다
import {globSync,mkdirSync} from 'fs';import os from 'os';
import {chromium} from 'playwright-core';
const shell=globSync(os.homedir()+'/Library/Caches/ms-playwright/chromium_headless_shell-*/*/chrome-headless-shell')[0];
export const open=()=>chromium.launch(shell?{executablePath:shell,args:['--use-angle=metal','--enable-gpu']}:{channel:'chrome'});
export const PAGE=process.env.PAGE||'http://127.0.0.1:8791/';
export const out=n=>{const d=new URL(`./tmp/${n}/`,import.meta.url);mkdirSync(d,{recursive:true});return decodeURIComponent(d.pathname).replace(/^\/([A-Z]:)/,'$1')};
