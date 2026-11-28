const fs=require('fs'),vm=require('vm'),assert=require('assert');
let s=fs.readFileSync('app/src/main/java/com/triliumzro/android/MainActivity.kt','utf8');
s=s.slice(s.indexOf('    private fun fillLoginScript('),s.indexOf('    /** Fullscreen from the page'));
let js=[...s.matchAll(/"((?:[^"\\]|\\.)*)"/g)].slice(2).map(m=>JSON.parse('"'+m[1]+'"')).join('');
// Kotlin interpolation is string concatenation: reconstruct pass/rem tokens explicitly.
js=js.replace('var pass=,','var pass="fake-password",').replace('!!c.checked!==)','!!c.checked!==true)');
let timer,checked=false,submitted=0,state=false,success=0;
const el={value:'',dispatchEvent(){},closest(){return {requestSubmit(){assert.equal(state,true,'remember state must commit before submit');submitted++}}}};
const c={get checked(){return checked},click(){checked=true;queueMicrotask(()=>state=true)}};
const ctx={window:{},document:{querySelector(q){if(q==='input[type=password]')return el;if(q==='input[type=checkbox]')return c;return null},querySelectorAll(){return[]}},location:{href:'https://example.invalid/login'},Event:function(){},setInterval(f){timer=f;return 1},clearInterval(){},ZRQ:{loginSubmitted(){},loggedIn(){success++},loginFailed(){}},Date,Object};
vm.runInNewContext(js,ctx);
(async()=>{timer();assert.equal(submitted,0);await Promise.resolve();timer();assert.equal(submitted,1);assert.equal(success,0);console.log('PASS delayed remember state before submit; no premature success')})().catch(e=>{console.error(e);process.exitCode=1});
