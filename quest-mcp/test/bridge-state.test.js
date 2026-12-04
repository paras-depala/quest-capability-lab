import {test} from "node:test";
import assert from "node:assert/strict";
import {BridgeState,code,digest} from "../src/bridge-state.js";
function fixture(){
  const v=new Map();let alarm=null;
  const storage={get:async k=>structuredClone(v.get(k)),put:async(k,x)=>{v.set(k,structuredClone(x));},transaction:async fn=>fn(storage),getAlarm:async()=>alarm,setAlarm:async x=>{alarm=x;}};
  const o=new BridgeState({storage});
  const call=async(path,p)=>{const r=await o.fetch(new Request("https://internal.invalid/"+path,{method:"POST",body:JSON.stringify(p)}));return {status:r.status,body:await r.json()};};
  return {call,v};
}
test("OAuth grant is PKCE-bound and single-use; token verification and rotation",async()=>{
  const {call}=fixture();const epoch="epoch",hash=await digest(code()),challenge=await digest(code()),grant=await digest(code());
  const redirect="https://chatgpt.com/connector_platform_oauth_redirect",resource="https://example.test/device-mcp",scope="quest.control offline_access";
  await call("auth-start",{hash,epoch,challenge,redirect,resource,scope,state:"state"});
  assert.equal((await call("auth-approve",{hash,epoch,codeHash:grant})).status,200);
  const access=await digest(code()),refresh=await digest(code());
  const p={hash:grant,epoch,challenge,redirect,resource,scope,access,refresh};
  assert.equal((await call("auth-exchange",{...p,challenge:"wrong"})).status,400);
  assert.equal((await call("auth-exchange",p)).status,200);
  assert.equal((await call("auth-exchange",p)).status,400);
  assert.equal((await call("auth-verify",{hash:access,epoch})).status,200);
  assert.equal((await call("auth-verify",{hash:access,epoch:"rotated"})).status,401);
  const next=await digest(code());
  assert.equal((await call("auth-refresh",{hash:refresh,epoch,scope,access:next,refresh:await digest(code())})).status,200);
  assert.equal((await call("auth-verify",{hash:access,epoch})).status,401);
  assert.equal((await call("auth-verify",{hash:next,epoch})).status,200);
});
test("remote command needs live device and local approval; no replay",async()=>{
  const {call,v}=fixture();const session=code(),id=code(),auth={hash:"token",epoch:"epoch"};
  v.set("auth",{tokens:{access:auth.hash,epoch:auth.epoch,scope:"quest.control",accessExpires:Date.now()+60000,refreshExpires:Date.now()+60000}});
  assert.equal((await call("mcp-status",{hash:"wrong",epoch:"epoch"})).status,401);
  const cmd={...auth,id,type:"show_message",value:"hello"};
  assert.equal((await call("mcp-command",cmd)).status,409);
  assert.equal((await call("device-start",{session})).status,200);
  assert.equal((await call("device-start",{session:code()})).status,409);
  assert.equal((await call("mcp-command",cmd)).body.status,"pending");
  assert.equal((await call("device-poll",{session})).body.command.id,id);
  assert.equal((await call("device-finish",{session,id,success:true})).status,409);
  assert.equal((await call("device-claim",{session,id,approve:true})).status,200);
  assert.equal((await call("device-claim",{session,id,approve:true})).status,409);
  assert.equal((await call("device-finish",{session,id,success:true})).status,200);
  assert.equal((await call("mcp-result",{...auth,id})).body.status,"executed");
  assert.equal(v.get("device").job.value,undefined);
  assert.equal((await call("mcp-command",{...auth,id:code(),type:"open_website",value:"https://unknown.test"})).status,400);
  await call("device-stop",{session});
  assert.equal((await call("mcp-status",auth)).body.headsetConnected,false);
});
