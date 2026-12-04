import { test } from "node:test";
import assert from "node:assert/strict";
import { TestState } from "../src/state.js";
function fixture() {
  const values = new Map();
  const storage = { get: async (k) => values.get(k), put: async (k,v) => {values.set(k,v);}, transaction: async (fn) => fn(storage) };
  return { object: new TestState({storage}), values };
}
test("read does not mutate and increment persists only a synthetic count", async () => {
  const {object,values} = fixture();
  const read = () => object.fetch(new Request("https://internal.invalid/read"));
  const increment = () => object.fetch(new Request("https://internal.invalid/increment",{method:"POST"}));
  assert.equal((await (await read()).json()).count,0);
  assert.equal(values.size,0);
  assert.equal((await (await increment()).json()).count,1);
  assert.equal((await (await increment()).json()).count,2);
  assert.equal((await (await read()).json()).count,2);
  assert.deepEqual([...values.keys()],["syntheticCounter"]);
});
test("rejects all other operations", async () => {
  const {object,values} = fixture();
  assert.equal((await object.fetch(new Request("https://internal.invalid/increment"))).status,404);
  assert.equal((await object.fetch(new Request("https://internal.invalid/device"))).status,404);
  assert.equal(values.size,0);
});
