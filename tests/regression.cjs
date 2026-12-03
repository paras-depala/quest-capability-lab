const assert=require('node:assert/strict');
const fs=require('node:fs');
const core=require('../web/core.js');
const checks=core.regression();
for(const c of checks){console.log((c.ok?'PASS':'FAIL')+' '+c.name);assert.ok(c.ok,c.name);}
const catalog=JSON.parse(fs.readFileSync('web/catalog.json','utf8'));
assert.equal(catalog.length,164);assert.equal(new Set(catalog.map(t=>t.id)).size,catalog.length);
for(const t of catalog)assert.ok(t.id&&t.name&&t.probe&&t.acceptance);
console.log(`${checks.length} regression checks passed; ${catalog.length} unique catalogue entries`);

const auto=core.autoPlan(catalog,{},true), browserAuto=core.autoPlan(catalog,{},false);
assert.equal(auto.length,50);assert.equal(browserAuto.length,51);
assert.ok(!auto.some(t=>['manual','micPermission','micSignal','speech','tts','xr','scenePermission','cameraPermission','notifications','notify','launchChatGPT','settings','clipboard','file','openFile','editor'].includes(t.probe)));
for(const id of ['PASS','FAIL','RESTRICTED'])assert.ok(!core.autoPlan(catalog,{C01:{state:id}},true).some(t=>t.id==='C01'));
assert.ok(!core.autoPlan(catalog,{E10:{state:'UNTESTED',autoAttempted:true}},true).some(t=>t.id==='E10'));
assert.ok(!core.autoPlan([{id:'C01',probe:'micSignal'}],{},true).length);
assert.equal(core.autoOutcome('E10',{state:'PASS',detail:'enumeration'}).state,'UNTESTED');
assert.equal(core.autoOutcome('C01',{state:'PASS',detail:'device'}).state,'PASS');
assert.equal(core.nextGuided(catalog,{A01:{state:'PASS'}},true).id,'B01');
assert.equal(core.nextGuided(catalog,{},true,'A01').id,'B01');
assert.ok(!core.nextGuided(catalog.filter(t=>t.id==='E03'),{},true));
console.log('Automatic plan, safety exclusions, resume, guided routing and evidence scope passed; '+auto.length+' native / '+browserAuto.length+' browser candidates.');

const focus=require('../web/focus.js');
assert.deepEqual(focus.plan(catalog,{},true).map(t=>t.id),['Z06','I02','I03']);
assert.deepEqual(focus.plan(catalog,{},false).map(t=>t.id),['E02','E03','E08','E09']);
for(const state of ['PASS','FAIL','RESTRICTED'])assert.ok(!focus.plan(catalog,{Z06:{state}},true).some(t=>t.id==='Z06'));
assert.equal(focus.plan(catalog,{Z06:{state:'UNTESTED'}},true).length,3);
assert.equal(focus.plan(catalog,{E02:{state:'RESTRICTED'}},false).length,0);
assert.deepEqual(focus.deferred({E02:{state:'RESTRICTED'}},false),['E03','E08','E09']);
assert.equal(focus.nextId(focus.plan(catalog,{},true),'Z06'),'I02');
assert.equal(focus.nextId([],'Z06'),null);
assert.deepEqual(focus.xrOutcomes({active:false,mode:'immersive-ar',frames:100,handJointObserved:true,controllerObserved:true,selectEvents:1,controllerSelectEvents:0}),['E08']);
assert.deepEqual(focus.xrOutcomes({active:false,mode:'immersive-ar',frames:100,handJointObserved:true,controllerObserved:true,controllerSelectEvents:1}),['E08','E09']);
assert.deepEqual(focus.xrOutcomes({active:true,mode:'immersive-ar',frames:100,handJointObserved:true,controllerObserved:true,controllerSelectEvents:1}),[]);
const html=fs.readFileSync('web/index.html','utf8');
assert.ok(html.indexOf('id="nextGuided"')<html.indexOf('id="tests"')&&html.indexOf('id="nextGuidedBottom"')>html.indexOf('id="tests"'));
assert.ok(html.includes('src="focus.js"'));
console.log('Focused queue, terminal filtering, XR prerequisites, source-specific input evidence and both navigation controls passed.');
