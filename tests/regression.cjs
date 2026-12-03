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
