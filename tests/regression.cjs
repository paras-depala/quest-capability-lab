const assert=require('node:assert/strict');
const fs=require('node:fs');
const core=require('../web/core.js');
const checks=core.regression();
for(const c of checks){console.log((c.ok?'PASS':'FAIL')+' '+c.name);assert.ok(c.ok,c.name);}
const catalog=JSON.parse(fs.readFileSync('web/catalog.json','utf8'));
assert.equal(catalog.length,164);assert.equal(new Set(catalog.map(t=>t.id)).size,catalog.length);
for(const t of catalog)assert.ok(t.id&&t.name&&t.probe&&t.acceptance);
console.log(`${checks.length} regression checks passed; ${catalog.length} unique catalogue entries`);
