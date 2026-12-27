const assert = require('node:assert/strict');
const ts = require('typescript');
const source = require('fs').readFileSync('src/app/tv/tv-link.service.ts','utf8');
const code = ts.transpileModule(source,{compilerOptions:{target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,experimentalDecorators:true}}).outputText;
const files = {'nudos.json':{content:'original'}};
let isPublic=false;
const ctx = {exports:{}, require:()=>({Injectable:()=>x=>x,generateUUID:require('crypto').randomUUID}),
  document:{hidden:false},AbortController,setTimeout,clearTimeout,setInterval:()=>1,clearInterval(){},
  async fetch(url,opts) {
    assert.equal(url,'https://api.github.com/gists/abcdef');
    if(opts.body) Object.assign(files,JSON.parse(opts.body).files);
    return {ok:true,json:async()=>({files,public:isPublic})};
  }};
require('vm').runInNewContext(code,ctx);
const {TvLinkService}=ctx.exports;
const list=[{id:'a',title:'Primero',status:'UNLOCKABLE',updatedAt:1}];
const timer={snapshot:{running:false,totalSeconds:0},start(knotId,min){this.snapshot={running:true,knotId,totalSeconds:min*60,endAt:Date.now()+min*60000}},stop(){this.snapshot.running=false}};
let done=0;
const make=()=>new TvLinkService({getKnots:()=>list},timer,{countDoneToday:()=>done,getDailyGoal:()=>2},
  {transitionToDone(){done++;list[0].status='DONE'}},{getGistId:()=>'abcdef',getToken:()=>'mock'});
const phone=make(), tv=make();
const flush=()=>new Promise(r=>setImmediate(r));
const sync=async()=>{await phone.poll(phone.auth);await tv.poll(tv.auth)};
(async()=>{
 isPublic=true;phone.host();await flush();assert(!files['nudos-tv.json']);phone.disconnect();
 isPublic=false;phone.host();await flush();tv.connect('abcdef','mock');await flush();
 assert.equal(tv.remote.items[0].title,'Primero');
 await tv.send('short','a');await sync();assert.equal(tv.remote.total,120);assert.equal(tv.pending,'');
 await tv.send('stop','a');await sync();assert.equal(tv.remote.running,'');
 await tv.send('done','a');list[0].updatedAt++;await sync();assert.equal(done,0);
 await tv.send('done','a');await sync();await sync();assert.equal(done,1);assert.equal(tv.remote.items.length,0);
 assert.equal(files['nudos.json'].content,'original');tv.disconnect();assert(!tv.remote);
 console.log('OK: public rejected, link, short timer, stop, stale rejection, done once, backup unchanged, disconnect');
})().catch(e=>{console.error(e);process.exitCode=1});
