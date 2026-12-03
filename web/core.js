/* Pure, dependency-free capability harness; never invokes external services. */
(function(root){
'use strict';
const known=new Set(['message','local-config','read-test','money','privileged']);
function decision(policy,kind,approved=false,requestApproval=false){
 if(!known.has(kind)||kind==='privileged')return 'blocked';
 if(kind==='money')return approved?'allowed':'approval-required';
 if(policy!=='optional'||requestApproval)return approved?'allowed':'approval-required';
 return 'allowed';
}
function createGate(policy){let sequence=0,pending=new Map();return {
 request(kind,requestApproval=false){const id=++sequence;let state=decision(policy,kind,false,requestApproval);if(state==='approval-required')pending.set(id,kind);return {id,state};},
 resolve(id,accept){if(!pending.has(id))return 'blocked';const kind=pending.get(id);pending.delete(id);return accept?decision(policy,kind,true):'denied';},
 cancel(id){return pending.delete(id);}
};}
const route=mode=>mode==='chat'?'conversation':mode==='work'?'task':'blocked';
function validateRule(raw){let r;try{r=typeof raw==='string'?JSON.parse(raw):raw;}catch{return {ok:false,error:'Invalid JSON'};}
 if(!r||Array.isArray(r)||typeof r!=='object')return {ok:false,error:'Rule must be an object'};
 if(Object.keys(r).some(k=>!['trigger','action','cooldownMs'].includes(k)))return {ok:false,error:'Unknown field'};
 if(!['tap','select','test'].includes(r.trigger))return {ok:false,error:'Unknown trigger'};
 if(!['wave','pulse','idle','cooldown'].includes(r.action))return {ok:false,error:'Action not whitelisted'};
 if(!Number.isInteger(r.cooldownMs)||r.cooldownMs<0||r.cooldownMs>180000)return {ok:false,error:'Cooldown must be 0–180000 milliseconds'};
 return {ok:true,rule:r};}
function ruleEngine(raw){const v=validateRule(raw);if(!v.ok)throw Error(v.error);let last=-Infinity;return (trigger,now)=>{if(trigger!==v.rule.trigger)return 'ignored';if(now-last<v.rule.cooldownMs)return 'cooldown';last=now;return v.rule.action;};}
function path(grid,start,end){const rows=grid.length,cols=grid[0]?.length||0;const valid=([x,y])=>Number.isInteger(x)&&Number.isInteger(y)&&x>=0&&y>=0&&y<rows&&x<cols&&!grid[y][x];if(!valid(start)||!valid(end))return null;
 const key=([x,y])=>`${x},${y}`,h=([x,y])=>Math.abs(end[0]-x)+Math.abs(end[1]-y);let open=[{p:start,g:0,f:h(start)}],cost=new Map([[key(start),0]]),parents=new Map();while(open.length){open.sort((a,b)=>a.f-b.f);let {p,g}=open.shift();if(g!==cost.get(key(p)))continue;if(key(p)===key(end)){let out=[p];while(parents.has(key(p))){p=parents.get(key(p));out.unshift(p);}return out;}for(let [dx,dy] of [[1,0],[-1,0],[0,1],[0,-1]]){let q=[p[0]+dx,p[1]+dy],k=key(q);if(valid(q)&&g+1<(cost.get(k)??Infinity)){cost.set(k,g+1);parents.set(k,p);open.push({p:q,g:g+1,f:g+1+h(q)});}}}return null;}
function redact(value){if(Array.isArray(value))return value.map(redact);if(value&&typeof value==='object')return Object.fromEntries(Object.entries(value).map(([k,v])=>[k,/password|authorization|api.?key|token|cookie|secret|credential/i.test(k)?'[REDACTED]':redact(v)]));return value;}
function mockContext(){const modes={chat:{},work:{}};return {set:(m,k,v)=>{if(m in modes)modes[m][k]=v;},get:(m,k)=>modes[m]?.[k],share:(from,to,k)=>{if(from in modes&&to in modes&&Object.hasOwn(modes[from],k))modes[to][k]=modes[from][k];},clear:()=>{modes.chat={};modes.work={};}};}
function delayedMock(ms=100){let cancelled=false,done=false;return {cancel(){cancelled=true;},run(){return new Promise(resolve=>setTimeout(()=>{if(cancelled)resolve('cancelled');else{done=true;resolve('completed');}},ms));},completed:()=>done};}
function regression(){const checks=[];const test=(name,fn)=>{try{checks.push({name,ok:!!fn()});}catch(e){checks.push({name,ok:false,error:String(e)});}};
 test('default ask',()=>decision(undefined,'message')==='approval-required');test('optional local',()=>decision('optional','message')==='allowed');test('explicit approval',()=>decision('optional','message',false,true)==='approval-required');test('privileged blocked',()=>decision('optional','privileged',true)==='blocked');test('unknown blocked',()=>decision('optional','shell',true)==='blocked');test('money always gated',()=>{let g=createGate('optional'),a=g.request('money'),b=g.request('money');return a.state===b.state&&a.state==='approval-required'&&g.resolve(a.id,true)==='allowed'&&g.resolve(a.id,true)==='blocked'&&g.resolve(b.id,false)==='denied';});test('denied stays denied',()=>{let g=createGate('always'),a=g.request('message');return g.resolve(a.id,false)==='denied'&&g.resolve(a.id,true)==='blocked';});test('fresh gate clears approvals',()=>{let g=createGate('optional'),a=g.request('money');return createGate('optional').resolve(a.id,true)==='blocked';});test('routes isolated',()=>route('chat')==='conversation'&&route('work')==='task'&&route('unknown')==='blocked');test('valid schema',()=>validateRule({trigger:'tap',action:'wave',cooldownMs:1000}).ok);test('unsafe action rejected',()=>!validateRule({trigger:'tap',action:'shell',cooldownMs:0}).ok);test('malformed rejected',()=>!validateRule('{').ok);test('cooldown',()=>{let f=ruleEngine({trigger:'tap',action:'wave',cooldownMs:1000});return f('tap',0)==='wave'&&f('tap',500)==='cooldown'&&f('tap',1000)==='wave';});test('path avoids obstacle',()=>{let p=path([[0,1,0],[0,1,0],[0,0,0]],[0,0],[2,0]);return p?.length===7&&p.every(([x,y])=>![[0,1,0],[0,1,0],[0,0,0]][y][x]);});test('no path',()=>path([[0,1,0]],[0,0],[2,0])===null);test('context sharing explicit',()=>{let c=mockContext();c.set('chat','marker','one');if(c.get('work','marker')!==undefined)return false;c.share('chat','work','marker');c.set('chat','marker','two');return c.get('work','marker')==='one';});test('redaction',()=>redact({nested:{apiKey:'sensitive'},result:1}).nested.apiKey==='[REDACTED]');return checks;}
const api={decision,createGate,route,validateRule,ruleEngine,path,redact,mockContext,delayedMock,regression};if(typeof module!=='undefined'&&module.exports)module.exports=api;else root.LabCore=api;
})(globalThis);
