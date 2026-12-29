const assert = require('node:assert/strict');
const ts = require('typescript');
const fs = require('fs');
const source = fs.readFileSync('src/app/tv/tv-link.service.ts','utf8');
const code = ts.transpileModule(source,{compilerOptions:{
  target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,experimentalDecorators:true
}}).outputText;
const commands = [];
let handler;
const lan = {
  addListener: async (_, callback) => { handler = callback; },
  state: async () => ({sharing:false}), listen:async()=>{}, stop:async()=>{},
  send: async cmd => commands.push(cmd)
};
const durations = {exports:{}};
require('vm').runInNewContext(ts.transpileModule(fs.readFileSync('src/app/services/focus-duration.ts','utf8'),
  {compilerOptions:{module:ts.ModuleKind.CommonJS}}).outputText,durations);
const mocks = {
  ...durations.exports,
  Injectable:()=>x=>x,generateUUID:require('crypto').randomUUID,
  Capacitor:{isNativePlatform:()=>true,getPlatform:()=>'android'},registerPlugin:()=>lan
};
const ctx = {exports:{},require:()=>mocks,setTimeout,clearTimeout,setInterval,clearInterval};
require('vm').runInNewContext(code,ctx);
const {TvLinkService}=ctx.exports;
const list=[{id:'a',title:'Primero',status:'UNLOCKABLE',updatedAt:1}];
const timer={state$:{subscribe(){}},snapshot:{running:false,totalSeconds:0},
  start(knotId,min){this.snapshot={running:true,knotId,totalSeconds:min*60,endAt:Date.now()+min*60000}},
  stop(){this.snapshot.running=false}};
const tv=new TvLinkService({getKnots:()=>list,knots$:{subscribe(){}}},timer,
  {countDoneToday:()=>0,getDailyGoal:()=>2},{transitionToDone(){list[0].status='DONE'}},{run:fn=>fn()});
(async()=>{
  const qr = require('qrcode-generator')(0,'M');
  const payload = 'NUDOS2|192.168.1.10|53100|'+'1'.repeat(64)+'|'+'a'.repeat(48);
  qr.addData(payload); qr.make();
  const size = (qr.getModuleCount()+8)*8;
  const image = new Uint8ClampedArray(size*size*4).fill(255);
  for(let y=32;y<size-32;y++) for(let x=32;x<size-32;x++) {
    if(qr.isDark((y>>3)-4,(x>>3)-4)) image.fill(0,4*(y*size+x),4*(y*size+x)+3);
  }
  assert.equal(require('jsqr')(image,size,size).data,payload);
  await tv.listen();
  const board={items:[{id:'b',title:'Remoto'}],revision:'v1',remaining:120000,clock:500,ack:''};
  handler({state:'board',data:JSON.stringify(board)});
  assert.equal(tv.remote.items[0].title,'Remoto');
  const deadline=tv.remote.until;
  assert(Math.abs(deadline-Date.now()-120000)<1000);
  await tv.send('done','b'); await tv.send('done','b');
  assert.equal(commands.length,1);
  assert.equal(commands[0].revision,'v1');
  handler({state:'board',data:JSON.stringify({...board,ack:commands[0].id,remaining:100000})});
  assert.equal(tv.pending,'');
  assert.equal(tv.remote.until,deadline);
  await tv.send('start','b');
  assert.match(tv.status,/Actualizá/);
  assert.equal(commands.length,1);
  const running = {...board,canSetDuration:true,running:'b',total:300,revision:'v2'};
  handler({state:'board',data:JSON.stringify(running)});
  await tv.send('duration','b',9);
  await tv.send('duration','other',15);
  assert.equal(commands.length,1);
  await tv.send('duration','b',15);
  await tv.send('duration','b',20);
  assert.equal(commands.length,2);
  assert.equal(commands[1].minutes,15);
  assert.equal(commands[1].revision,'v2');
  assert.equal(commands[1].action,'duration');
  handler({state:'board',data:JSON.stringify({...running,ack:commands[1].id,clock:900,remaining:900000,total:900})});
  assert.equal(tv.pending,'');
  assert(Math.abs(tv.remote.until-Date.now()-900000)<1000);
  handler({state:'closed'});
  assert(!tv.remote);
  assert.equal(tv.local().items[0].title,'Primero');
  for (const estimate of [undefined, null, 1, 5, 25, 30]) {
    list[0].estMinutes = estimate;
    assert.equal(tv.local().items[0].minutes,5);
    tv.apply('start','a');
    assert.equal(timer.snapshot.totalSeconds,300);
    assert.throws(()=>tv.apply('duration','a',7));
    for (const min of [1,2,3,5,10,15,20,25,30]) {
      tv.apply('duration','a',min);
      assert.equal(timer.snapshot.totalSeconds,min*60);
      assert.equal(timer.snapshot.knotId,'a');
    }
    assert.equal(list[0].estMinutes,estimate);
    tv.apply('stop','a');
    assert.throws(()=>tv.apply('duration','a',10));
  }
  console.log('OK: TV starts at 5, local and linked duration changes, old phone and stale commands');
  tv.apply('short','a'); assert.equal(timer.snapshot.totalSeconds,120);
  tv.apply('stop','a'); assert(!timer.snapshot.running);
  tv.apply('done','a'); assert.equal(tv.local().items.length,0);
  let poll, expire, stopped = 0;
  ctx.setInterval = fn => { poll=fn; return 1; };
  ctx.setTimeout = (fn,ms) => { assert.equal(ms,22000); expire=fn; return 2; };
  lan.stop = async () => { stopped++; };
  tv.monitor('network');
  assert.match(tv.status,/1\/3/);
  handler({state:'connecting',data:'tls'});
  assert.match(tv.status,/2\/3/);
  handler({state:'connecting',data:'pair'});
  assert.match(tv.status,/3\/3/);
  lan.state = async () => ({sharing:true});
  lan.update = async () => {};
  poll();
  await new Promise(resolve=>setImmediate(resolve));
  expire();
  assert(tv.hosting && !tv.connecting);
  assert.equal(stopped,0);
  handler({state:'closed',data:'Error de red'});
  assert.equal(tv.status,'Error de red');
  tv.monitor('network');
  expire();
  assert(!tv.hosting && !tv.connecting);
  assert.equal(stopped,1);
  assert.match(tv.status,/agotó/);
  lan.state = async () => ({sharing:false,phase:'',error:''});
  tv.monitor('service');
  for (let i=0; i<4; i++) { poll(); await new Promise(resolve=>setImmediate(resolve)); }
  assert(!tv.hosting && !tv.connecting);
  assert.match(tv.status,/no arrancó/);
  let listens=0, shares=0, forget=false;
  lan.listen=async()=>{listens++};
  lan.share=async options=>{assert.equal(options.resume,true); assert(!options.qr); shares++};
  lan.stop=async options=>{forget=options.forget};
  async function reopen(isTv, paused=false) {
    lan.state=async()=>({tv:isTv,remembered:true,sharing:false,paused});
    const link=new TvLinkService(tv.store,timer,tv.goal,tv.rules,{run:fn=>fn()});
    await new Promise(resolve=>setImmediate(resolve));
    return link;
  }
  const reopened=await reopen(true);
  assert(reopened.listening && reopened.remembered && !reopened.qr);
  const pageCode=ts.transpileModule(fs.readFileSync('src/app/tv/tv.page.ts','utf8'),{compilerOptions:{
    useDefineForClassFields:false,
    target:ts.ScriptTarget.ES2022,module:ts.ModuleKind.CommonJS,experimentalDecorators:true
  }}).outputText;
  const decorator=()=>()=>{};
  const pageCtx={exports:{},clearInterval,require:()=>({Component:decorator,HostListener:decorator})};
  require('vm').runInNewContext(pageCode,pageCtx);
  const page=new pageCtx.exports.TvPage(reopened,timer,tv.store);
  page.page='link';
  page.waiting=true;
  page.backKey({preventDefault(){assert.fail('Back must let Android exit while waiting')}});
  page.ngOnDestroy();
  assert(reopened.listening && reopened.remembered);
  assert.equal(listens,1);
  handler({state:'waiting'});
  handler({state:'paired'});
  handler({state:'board',data:JSON.stringify(board)});
  assert.equal(reopened.remote.items[0].id,'b');
  reopened.disconnect();
  assert(!forget && reopened.remembered);
  const paused=await reopen(true,true);
  assert(!paused.listening && paused.remembered);
  assert.equal(listens,1);
  paused.disconnect(true);
  assert(forget && !paused.remembered);
  const phone=await reopen(false);
  assert.equal(shares,1);
  handler({state:'waiting'});
  assert(phone.remembered && phone.hosting && !phone.connecting);
  handler({state:'sharing'});
  assert(phone.hosting && !phone.connecting);
  const sleeping=await reopen(false,true);
  assert(!sleeping.hosting);
  assert.equal(shares,1);
  await sleeping.resumePhone();
  assert.equal(shares,2);
  console.log('OK: automatic pairing restore, explicit pause, resume and forget');
  lan.history=async()=>({version:'13.5',linkLoss:1000,supported:true,exits:[{time:2000,reason:4},{time:3000,reason:3}]});
  await phone.checkExits();
  assert.match(phone.diagnostics,/desconexión de TV/);
  assert.match(phone.diagnostics,/Fallo de la app/);
  assert.match(phone.diagnostics,/Memoria insuficiente/);
  lan.history=async()=>({version:'13.5',linkLoss:0,supported:false});
  await phone.checkExits();
  assert.match(phone.diagnostics,/Android 11/);
  lan.history=async()=>({version:'13.5',linkLoss:0,supported:true,exits:[]});
  await phone.checkExits();
  assert.match(phone.diagnostics,/no devolvió cierres/);
  console.log('OK: link loss, crash, low memory, older Android, no exits');
  console.log('OK: phases, lost event recovery, error display and timeout');
  console.log('OK: QR round trip, linked state, duplicate prevention, ack, clock, disconnect, independent local mode');
})().catch(e=>{console.error(e);process.exitCode=1});
