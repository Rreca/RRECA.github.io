// Actual store, rules, pending action handler and Today view with an in-memory Android bridge.
const assert = require('node:assert/strict');
const ts = require('typescript');
const fs = require('node:fs');
const vm = require('node:vm');
const memory = new Map();
let failWrite = false;
const localStorage = {
  getItem: k => memory.get(k) ?? null,
  setItem(k,v) {
    if (failWrite && k === 'nudos_v1_knots') throw Error('Simulated storage error');
    memory.set(k,v);
  }
};
const decorate = () => () => {};
const bridge = {};
function load(path) {
  const source = fs.readFileSync('src/app/' + path + '.ts', 'utf8');
  const context = {exports:{},localStorage,require:name=>name==='rxjs' ? require('rxjs') : {
    Injectable:decorate,Component:decorate,ViewChild:decorate,default:bridge,
    generateUUID:require('crypto').randomUUID
  }};
  vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{
    module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,experimentalDecorators:true
  }}).outputText,context);
  return context.exports;
}
const {StoreService} = load('services/store.service');
const {RulesService} = load('services/rules.service');
const {TodayPage} = load('pages/today/today.page');
const {LockScreenService} = load('services/lock-screen.service');
const store = new StoreService();
const goal = {getDailyGoal:()=>5,countDoneToday:()=>store.getKnots().filter(k=>k.status==='DONE').length};
const rules = new RulesService(store,{},goal);
const today = Object.assign(Object.create(TodayPage.prototype),{
  store, rules, goal, ctx:{getActiveFilter:()=>'ALL',isKnotVisibleInFilter:()=>true},
  chainService:{getChains:()=>[]},backlogSort:'recent'
});
store.createKnot({id:'x',title:'Nudo de prueba',status:'DOING',weight:2,impact:2});
store.knots$.subscribe(()=>today.render());
const service = new LockScreenService(rules,store,{}, {is:()=>false},{run:fn=>fn()});
let pending = [{type:'TV_DONE',knotId:'x',receipt:'r1'}];
bridge.consumePendingActions = async()=>({actions:pending.slice()});
bridge.refresh = async()=>{};
bridge.acknowledgeTv = async ({receipt,done})=>{
  assert(done);
  assert.equal(store.getKnotById('x').status,'DONE');
  pending=pending.filter(a=>a.receipt!==receipt);
};
(async()=>{
  assert.equal(today.doingKnot.id,'x');
  failWrite=true;
  await service.applyPendingActions();
  assert.equal(pending.length,1);
  assert.equal(today.doingKnot.id,'x');
  failWrite=false;
  await Promise.all([service.applyPendingActions(),service.applyPendingActions()]);
  assert.equal(pending.length,0);
  assert.equal(today.doingKnot,null);
  assert.equal(today.doneKnots[0].id,'x');
  pending=[{type:'TV_DONE',knotId:'x',receipt:'r2'}];
  await service.applyPendingActions();
  assert.equal(store.getEvents().filter(e=>e.type==='KNOT_DONE').length,1);
  assert.equal(pending.length,0);
  console.log('OK: failed save retained, retry moved En progreso to Hechos and duplicate ignored');
})().catch(e=>{console.error(e);process.exitCode=1});
