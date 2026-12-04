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

test("foreground bridge stays live past ten minutes but expires at one hour",async t=>{
  const {call}=fixture();
  const session=code();
  const start=Date.now();
  let time=start;
  t.mock.method(Date,"now",()=>time);
  const response=await call("device-start",{session});
  assert.deepEqual(response.body,{connected:true,sessionMs:3_600_000});

  // Regular heartbeats preserve the short lease without moving the absolute deadline.
  for(time=start+5_000;time<start+3_600_000;time+=5_000){
    const poll=await call("device-poll",{session});
    assert.equal(poll.status,200);
    assert.equal(poll.body.remainingMs,start+3_600_000-time);
  }
  assert.equal((await call("device-poll",{session})).body.error,"session_ended");

  const next=code();
  assert.equal((await call("device-start",{session:next})).status,200);
  time+=20_000;
  assert.equal((await call("device-poll",{session:next})).body.error,"session_ended");
});

test("multiple pending authorizations and grants are independent and single use",async()=>{
  const {call,v}=fixture(),epoch="epoch";
  const redirect="https://chatgpt.com/connector_platform_oauth_redirect",resource="https://example.test/device-mcp",scope="quest.control";
  const a={hash:await digest(code()),epoch,challenge:await digest(code()),redirect,resource,scope,state:"first"};
  const b={...a,hash:await digest(code()),challenge:await digest(code()),state:"second"};
  const g1=await digest(code()),g2=await digest(code());
  assert.equal((await call("auth-start",a)).status,200);
  assert.equal((await call("auth-start",b)).status,200);
  assert.equal((await call("auth-approve",{hash:a.hash,epoch:"rotated",codeHash:g1})).body.error,"transaction_keys_changed");
  assert.equal((await call("auth-approve",{hash:a.hash,epoch,codeHash:g1})).body.state,"first");
  assert.equal((await call("auth-approve",{hash:b.hash,epoch,codeHash:g2})).body.state,"second");
  assert.equal((await call("auth-approve",{hash:a.hash,epoch,codeHash:g1})).body.error,"transaction_missing_or_consumed");
  const exchange=(source,hash)=>({...source,hash,access:code(),refresh:null});
  assert.equal((await call("auth-exchange",exchange(b,g1))).status,400);
  assert.equal((await call("auth-exchange",exchange(a,g1))).status,200);
  assert.equal((await call("auth-exchange",exchange(a,g1))).status,400);
  assert.equal((await call("auth-exchange",exchange(b,g2))).status,200);
  assert.equal(Object.keys(v.get("auth").transactions).length,0);
  assert.equal(Object.keys(v.get("auth").grants).length,0);
});
test("expired requests are refused and active requests are not overwritten at capacity",async()=>{
  const {call,v}=fixture();
  const entry={hash:code(),epoch:"epoch",expires:Date.now()-1};
  v.set("auth",{transactions:{[entry.hash]:entry}});
  assert.equal((await call("auth-approve",{hash:entry.hash,epoch:"epoch",codeHash:code()})).body.error,"transaction_expired");
  const rows={};
  for(let i=0;i<64;i++){const hash=code();rows[hash]={hash,epoch:"epoch",expires:Date.now()+60000};}
  v.set("auth",{transactions:rows});
  assert.equal((await call("auth-start",{hash:code(),epoch:"epoch"})).status,429);
  assert.equal(Object.keys(v.get("auth").transactions).length,64);
});
test("unexpired singleton authorization state migrates safely",async()=>{
  const {call,v}=fixture(),hash=code();
  v.set("auth",{tx:{hash,epoch:"epoch",state:"legacy",expires:Date.now()+60000}});
  assert.equal((await call("auth-approve",{hash,epoch:"epoch",codeHash:code()})).body.state,"legacy");
  assert.equal(v.get("auth").tx,undefined);
});

test("sealed consent receipt prevents reissuing a grant after exchange or code expiry",async()=>{
  const {call,v}=fixture(),epoch=code(),hash=code(),codeHash=code(),challenge=code();
  const p={hash,codeHash,epoch,challenge,expires:Date.now()+600000,redirect:"https://example.test/callback",
    resource:"https://example.test/mcp",state:"one",scope:"quest.control"};
  assert.equal((await call("auth-approve-sealed",p)).body.status,"issued");
  const oldExpiry=v.get("auth").grants[codeHash].expires;
  assert.equal((await call("auth-approve-sealed",p)).body.status,"issued");
  assert.equal(v.get("auth").grants[codeHash].expires,oldExpiry);
  assert.equal((await call("auth-exchange",{...p,hash:codeHash,access:code(),refresh:null})).status,200);
  assert.equal((await call("auth-approve-sealed",p)).body.status,"already_exchanged");
  assert.equal((await call("auth-exchange",{...p,hash:codeHash,access:code(),refresh:null})).status,400);
  const next={...p,hash:code(),codeHash:code()};
  assert.equal((await call("auth-approve-sealed",next)).status,200);
  const auth=v.get("auth");auth.grants[next.codeHash].expires=Date.now()-1;v.set("auth",auth);
  assert.equal((await call("auth-approve-sealed",next)).body.error,"authorization_code_expired");
});
