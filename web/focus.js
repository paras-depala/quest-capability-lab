/* Focused follow-up diagnostic. The original 164-case catalogue is retained in source. */
(function(root){
'use strict';
const NATIVE=Object.freeze(['Z06','I02','I03']);
const BROWSER=Object.freeze(['E02','E03','E08','E09']);
const terminal=s=>['PASS','FAIL','RESTRICTED'].includes(s);
const blocked=s=>['FAIL','RESTRICTED'].includes(s);
const instructions=Object.freeze({
 Z06:'Keep this Lab open. Launch a separate immersive VR or mixed-reality app using the Quest system interface. Check whether the Lab stays visible. If not, press the Meta button and try returning to the Lab without ending the other app. Record whether the Lab is accessible, whether the immersive app was suspended or closed, and whether the Lab retained its results. PASS = accessible concurrently without ending the other app; RESTRICTED = only accessible through switching/suspending or closing the other app; FAIL = Lab crashes or cannot recover; UNTESTED = cannot perform. This is a panel accessibility test, not proof of an always-visible 3D avatar.',
 I02:'In the approval sandbox directly above, choose Ask for every action. Leave Force approval unchecked. Press Normal action; verify an approval prompt really appears, then decline. The output must say initial: approval-required and final: denied. Record PASS only if you actually saw the prompt and refusal. This is simulated, not a real external operation.',
 I03:'In the sandbox, choose Ask for money, otherwise optional. Uncheck Force approval, press Normal action: it should complete without a prompt (initial/final: allowed). Then check Force approval and press Normal action again: an approval prompt must appear. Decline it; output should show denied. Record PASS only if both behaviours occurred. No external action or payment occurs.',
 E02:'Press Check browser support. This checks immersive-ar in this HTTPS browser context, not native SDK support. If restricted, the session checks are deferred rather than treated as hardware failures.',
 E03:'Press Start mixed-reality session. Stay seated or stationary. Verify that the physical room is visible and two placeholder avatars appear. Move your head gently. Use a controller trigger, then try tracked hands and a pinch if your headset supports switching. Exit using the Quest system UI. Record PASS only if you saw both avatars against actual passthrough. This is browser WebXR, not a native cross-app overlay.',
 E08:'Use tracked hands during the mixed-reality session. If a tracked fingertip joint was observed, the Lab records PASS automatically after session exit. Otherwise leave UNTESTED or record a verified restriction. No custom gesture recognizer is implemented.',
 E09:'Use a controller trigger during the same mixed-reality session. A controller-originated select event is required, not a hand pinch. The Lab records PASS automatically when observed after session exit. Otherwise leave UNTESTED or record a verified restriction.'
});
function ids(native){return native?NATIVE:BROWSER;}
function plan(catalog,evidence={},native=false){
 const m=new Map(catalog.map(t=>[t.id,t]));
 const restrictedXR=!native&&(blocked(evidence.E02?.state)||blocked(evidence.E03?.state));
 return ids(native).filter(id=>m.has(id)&&!terminal(evidence[id]?.state)&&!(restrictedXR&&['E03','E08','E09'].includes(id))).map(id=>({...m.get(id),instructions:instructions[id]}));
}
function deferred(evidence={},native=false){return native?[]:ids(false).filter(id=>!terminal(evidence[id]?.state)&&['E03','E08','E09'].includes(id)&&(blocked(evidence.E02?.state)||blocked(evidence.E03?.state)));}
function nextId(queue,selected){if(!queue.length)return null;let i=queue.findIndex(t=>t.id===selected);return queue[(i+1)%queue.length].id;}
function xrOutcomes(x){if(!x||x.active||x.mode!=='immersive-ar'||!x.frames)return [];const out=[];if(x.handJointObserved)out.push('E08');if(x.controllerObserved&&x.controllerSelectEvents>0)out.push('E09');return out;}
const api={ids,plan,deferred,nextId,xrOutcomes,terminal};
if(typeof module!=='undefined'&&module.exports){module.exports=api;return;}
root.LabFocus=api;
const $=id=>document.getElementById(id),core=root.LabCore,catalog=LAB_CATALOG,native=typeof QuestNative!=='undefined';
const env=native?'Quest / Android native panel':'Browser / WebXR',key='quest.capability.lab.v1';
let evidence={},audit=[],selected=null,policy=null,gate=null,manualId=null,busy=false,xrStats=null,seq=0,exportPending=null;
function get(k){try{return native?QuestNative.load(k):localStorage.getItem(k);}catch{return null;}}
try{const old=JSON.parse(get(key)||'{}');evidence=old.evidence||{};audit=old.audit||[];xrStats=old.xrStats||null;}catch{}
function save(){try{const value=JSON.stringify({evidence,audit,xrStats});if(native)QuestNative.save(key,value);else localStorage.setItem(key,value);}catch(e){$('notice').textContent='Local storage unavailable: '+String(e);}}
function log(event,details={}){audit.push(core.redact({event,at:new Date().toISOString(),environment:env,...details}));if(audit.length>500)audit=audit.slice(-500);save();}
function record(id,state,source,detail){if(!ids(native).includes(id)||!['PASS','FAIL','RESTRICTED','UNTESTED'].includes(state)||terminal(evidence[id]?.state))return false;
 const row={id,state,source,detail:String(detail).slice(0,2000),at:new Date().toISOString(),environment:env};evidence[id]=row;log('test-result',row);return true;
}
function button(text,handler){const b=document.createElement('button');b.textContent=text;b.disabled=busy;b.onclick=handler;return b;}
function queue(){return plan(catalog,evidence,native);}
function render(){
 const q=queue(),d=deferred(evidence,native),all=ids(native);if(!q.some(t=>t.id===selected))selected=q[0]?.id||null;
 $('total').textContent=all.length;$('remaining').textContent=q.length;$('completed').textContent=all.filter(id=>terminal(evidence[id]?.state)).length;$('deferred').textContent=d.length;
 $('guideStatus').textContent=q.length?'Remaining: '+q.length+' · '+(selected?'Selected: '+selected:''):'Focused queue complete. Export evidence. Unimplemented capabilities are deferred to the next diagnostic build.';
 $('nextGuided').disabled=busy||!q.length;$('nextGuidedBottom').disabled=busy||!q.length;
 $('policySandbox').hidden=!native||!q.some(t=>t.id==='I02'||t.id==='I03');
 $('xrConsole').hidden=native||!q.some(t=>['E03','E08','E09'].includes(t.id));
 $('xrStart').disabled=busy||!q.some(t=>['E03','E08','E09'].includes(t.id));
 $('xrStop').disabled=!xrStats?.active;
 $('export').disabled=busy;
 const f=document.createDocumentFragment();
 for(const t of q){const card=document.createElement('article');card.id='focus-'+t.id;card.className='test focus-test'+(t.id===selected?' selected-test':'');
 const left=document.createElement('div'),h=document.createElement('h3'),p=document.createElement('p');h.textContent=t.id+' · '+t.name;p.textContent=t.instructions;left.append(h,p);
 if(evidence[t.id]){const note=document.createElement('p');note.textContent='Previous incomplete observation: '+evidence[t.id].detail;left.append(note);}
 const actions=document.createElement('div');actions.className='buttons';if(t.id==='E02')actions.append(button('Check browser support',checkXR));if(t.id==='E03')actions.append(button('Start mixed reality',startXR));if(t.id==='E08'||t.id==='E09')actions.append(button('Review XR evidence',()=>reviewXR(t.id)));
 actions.append(button('Record result',()=>openManual(t)));card.append(left,actions);f.append(card);}
 if(!q.length){const p=document.createElement('p');p.textContent='No further required manual checks in this build.';f.append(p);}
 $('tests').replaceChildren(f);$('deferredInfo').textContent=d.length?'Deferred because an XR prerequisite was not established: '+d.join(', ')+'. These are not counted as failures.':'';
 $('history').textContent=Object.values(evidence).map(r=>r.id+' · '+r.state+' · '+r.source+' · '+r.detail).join('\n')||'No focused results yet.';
 if(xrStats)$('xrInfo').textContent=JSON.stringify(xrStats,null,2);
}
function navigate(){if(busy)return;const q=queue();selected=nextId(q,selected);render();if(selected)$( 'focus-'+selected).scrollIntoView({block:'nearest',behavior:'smooth'});}
$('nextGuided').onclick=navigate;$('nextGuidedBottom').onclick=navigate;
function openManual(t){manualId=t.id;$('manualTitle').textContent=t.id+' · '+t.name;$('manualCriteria').textContent=t.instructions;$('manualState').value='UNTESTED';$('manualNote').value='';$('manualDialog').showModal();}
$('manualSave').onclick=()=>{const state=$('manualState').value,note=$('manualNote').value.trim();if(!note&&state!=='UNTESTED'){alert('Enter what you observed first.');return;}record(manualId,state,native?'Quest-only / manual':'Browser XR / manual',note||'Inconclusive; no result established.');$('manualDialog').close();render();};
$('manualCancel').onclick=()=>$('manualDialog').close();
function choosePolicy(p){policy=p;gate=core.createGate(p);$('policyLabel').textContent=p==='always'?'Ask for every action':'Ask for money, otherwise optional';$('policyDialog').close();log('session-policy',{policy:p});}
document.querySelectorAll('[data-policy]').forEach(b=>b.onclick=()=>choosePolicy(b.dataset.policy));
$('policyDialog').addEventListener('cancel',e=>{if(!policy)e.preventDefault();});$('policyBtn').onclick=()=>$('policyDialog').showModal();
document.querySelectorAll('[data-action]').forEach(b=>b.onclick=()=>{if(!gate)return;const a=gate.request(b.dataset.action,$('forceApproval').checked);let final=a.state;if(a.state==='approval-required')final=gate.resolve(a.id,confirm('Approve this simulated '+b.dataset.action+' operation #'+a.id+'? No external or financial operation occurs.'));const event={kind:b.dataset.action,policy,forced:$('forceApproval').checked,initial:a.state,final,simulated:true};$('actionLog').textContent=JSON.stringify(event,null,2);log('simulated-action',event);});
async function checkXR(){if(native||busy)return;busy=true;render();try{const s=await root.LabXR.support();record('E02',s.ar?'PASS':'RESTRICTED','Browser WebXR',JSON.stringify(s)+'; current browser context only.');}catch(e){record('E02','UNTESTED','Browser WebXR',String(e));}finally{busy=false;render();}}
function reviewXR(id){const x=xrStats;if(xrOutcomes(x).includes(id))record(id,'PASS','Browser WebXR',JSON.stringify(x));else alert('Required evidence was not observed. Keep UNTESTED unless you can verify a restriction. Use Start mixed reality again if necessary.');render();}
async function startXR(){if(native||busy||root.LabXR.isActive())return;busy=true;render();try{
 await root.LabXR.start('immersive-ar',x=>{xrStats=x;$('xrInfo').textContent=JSON.stringify(x,null,2);if(!x.active){busy=false;log('xr-session-ended',x);for(const id of xrOutcomes(x))record(id,'PASS','Browser WebXR',JSON.stringify(x));render();}},()=>{});
 $('xrStop').disabled=false;
 }catch(e){busy=false;const detail=String(e);if(e.name==='NotSupportedError'||!navigator.xr)record('E03','RESTRICTED','Browser WebXR',detail);else record('E03','UNTESTED','Browser WebXR',detail);$('notice').textContent=detail;render();}}
$('xrStart').onclick=startXR;$('xrStop').onclick=()=>root.LabXR.stop();
root.nativeLifecycle=state=>log('native-lifecycle',{state});
root.nativeResult=(id,result)=>{if(exportPending!==id)return;exportPending=null;busy=false;$('notice').textContent='Export: '+(typeof result.detail==='string'?result.detail:JSON.stringify(result.detail));log('export-result',{state:result.state});render();};
$('export').onclick=()=>{if(busy)return;const data=JSON.stringify(core.redact({schemaVersion:1,exportedAt:new Date().toISOString(),environment:env,device:navigator.userAgent,counts:{catalog:catalog.length,focused:ids(native).length},focusIds:ids(native),deferred:deferred(evidence,native),testResults:Object.values(evidence),audit,xrMetrics:xrStats}),null,2);if(native){busy=true;render();exportPending=String(++seq);try{QuestNative.run(exportPending,'export',JSON.stringify({data}));}catch(e){exportPending=null;busy=false;$('notice').textContent=String(e);render();}}else{const url=URL.createObjectURL(new Blob([data],{type:'application/json'})),a=document.createElement('a');a.href=url;a.download='quest-capability-focus-evidence.json';a.click();setTimeout(()=>URL.revokeObjectURL(url),5000);$('notice').textContent='Evidence download requested.';}};
$('environment').textContent=env; $('scope').textContent=native?'Three targeted native-panel checks. The original results stay in your previous installation/export.':'Four targeted browser checks; hand and controller results can be captured in one mixed-reality session.';
render();$('policyDialog').showModal();
})(globalThis);
