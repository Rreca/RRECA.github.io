const assert = require('node:assert/strict');
const ts = require('typescript');
const fs = require('node:fs');
const vm = require('node:vm');

const actions = [
  {type:'MICRO', knotId:'micro', title:'Abrir el archivo', at:1},
  {type:'START', knotId:'micro'},
  {type:'TV_DONE', knotId:'micro'},
  {type:'TV_DONE', knotId:'micro'},
  {type:'DONE', knotId:'lock'}
];
const knots = new Map([['lock',{status:'UNLOCKABLE'}]]);
const events = [];
const plugin = {
  consumePendingActions:async()=>({actions}),
  refresh:async()=>events.push('refresh')
};
const source = fs.readFileSync('src/app/services/lock-screen.service.ts','utf8');
const context = {exports:{},require:()=>({Injectable:()=>x=>x,default:plugin})};
vm.runInNewContext(ts.transpileModule(source,{compilerOptions:{
  module:ts.ModuleKind.CommonJS,target:ts.ScriptTarget.ES2022,experimentalDecorators:true
}}).outputText,context);
const service = new context.exports.LockScreenService({
  transitionToDoing(id){ events.push('start '+id); knots.get(id).status='DOING'; },
  transitionToDone(id){ events.push('done '+id); knots.get(id).status='DONE'; }
},{
  getKnotById:id=>knots.get(id),
  createKnot:k=>knots.set(k.id,k)
},{stop:()=>events.push('stop')},{is:()=>false},{run:fn=>fn()});

service.applyPendingActions().then(()=>{
  assert.equal(knots.get('micro').estMinutes,2);
  assert.equal(knots.get('micro').title,'Abrir el archivo');
  assert.deepEqual(events,['start micro','done micro','stop','done lock','refresh']);
  console.log('OK: MICRO, START, TV_DONE, duplicate and lock-screen DONE');
}).catch(error=>{console.error(error);process.exitCode=1});
