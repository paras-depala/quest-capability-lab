import {test} from "node:test";
import assert from "node:assert/strict";
import {BridgeState,code,digest} from "../src/bridge-state.js";
import {privateFetch} from "../src/private.js";
import {sealRequest,openRequest,grantForRequest} from "../src/sealed-authorization.js";
import {AUTH_REQUEST_MS} from "../src/bridge-state.js";
const BASE="https://quest-mcp.evilmuffinface.workers.dev";
const RESOURCE=BASE+"/device-mcp";
const REDIRECT="https://chatgpt.com/connector_platform_oauth_redirect";
function fixture(){
  const m=new Map();let alarm=null;
  const storage={get:async k=>structuredClone(m.get(k)),put:async(k,v)=>{m.set(k,structuredClone(v));},transaction:async fn=>fn(storage),getAlarm:async()=>alarm,setAlarm:async a=>{alarm=a;}};
  const obj=new BridgeState({storage});
  const env={OWNER_KEY:code(),DEVICE_KEY:code(),OAUTH_CLIENT_SECRET:code(),PRIVATE_BRIDGE:{idFromName:()=>0,get:()=>({fetch:(u,options)=>obj.fetch(new Request(u,options))})}};
  const call=(path,options={})=>privateFetch(new Request(BASE+path,options),env);
  const form=(path,params,headers={})=>call(path,{method:"POST",body:new URLSearchParams(params),headers});
  return {env,call,form,storage:m};
}
test("private endpoint refuses anonymous and device-only credentials; setup is locked without secrets",async()=>{
  const {env,call}=fixture();
  assert.equal((await call("/device-mcp")).status,401);
  assert.match((await call("/device-mcp")).headers.get("WWW-Authenticate"),/oauth-protected-resource/);
  const meta=await (await call("/.well-known/oauth-protected-resource/device-mcp")).json();
  assert.equal(meta.resource,RESOURCE);
  assert.equal((await call("/device-mcp",{headers:{Authorization:"Bearer "+env.DEVICE_KEY}})).status,401);
  assert.equal((await call("/device/start",{method:"POST",body:JSON.stringify({session:code()})})).status,401);
  delete env.OWNER_KEY;
  assert.equal((await call("/device-mcp")).status,503);
});
test("browser owner consent, PKCE and client secret required; resource-bound grant is single use",async()=>{
  const {env,call,form,storage}=fixture();
  const verifier=code(),challenge=await digest(verifier);
  const query=new URLSearchParams({client_id:"quest-assistant-chatgpt",response_type:"code",redirect_uri:REDIRECT,resource:RESOURCE,scope:"quest.control offline_access",code_challenge_method:"S256",code_challenge:challenge,state:"test-state"});
  assert.equal((await call("/oauth/authorize?"+new URLSearchParams({...Object.fromEntries(query),redirect_uri:"https://attacker.invalid/"}))).status,400);
  const page=await call("/oauth/authorize?"+query);
  assert.equal(page.status,200);
  assert.equal(page.headers.get("Referrer-Policy"),"strict-origin");
  assert.match(page.headers.get("Content-Security-Policy"),/form-action 'self'/);
  const tx=(await page.text()).match(/name=tx value='(v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+)'/)[1];
  assert.equal(storage.has("auth"),false,"GET must not require storage");
  for(const [headers,kind] of [[{Origin:"https://attacker.invalid"},"unexpected"],[{Origin:"null"},"opaque"],[{},"missing"]]){
    const rejected=await form("/oauth/authorize",{tx,owner:env.OWNER_KEY},headers);
    assert.equal(rejected.status,403);
    assert.deepEqual(await rejected.json(),{error:"invalid_origin",diagnosticVersion:"0.3.6",stage:"oauth_authorize_post",origin:kind});
  }
  assert.equal((await form("/oauth/authorize",{tx,owner:code()},{Origin:BASE})).status,403);
  const approval=await form("/oauth/authorize",{tx,owner:env.OWNER_KEY},{Origin:BASE});
  assert.equal(approval.status,303);
  assert.equal(approval.headers.get("Referrer-Policy"),"no-referrer");
  const redirect=new URL(approval.headers.get("Location"));
  assert.equal(redirect.origin+redirect.pathname,REDIRECT);
  assert.equal(redirect.searchParams.get("state"),"test-state");
  assert.equal(redirect.searchParams.get("iss"),BASE);
  const params={client_id:"quest-assistant-chatgpt",client_secret:env.OAUTH_CLIENT_SECRET,grant_type:"authorization_code",code:redirect.searchParams.get("code"),code_verifier:verifier,resource:RESOURCE,redirect_uri:REDIRECT};
  assert.equal((await form("/oauth/token",{...params,client_secret:code()})).status,401);
  assert.equal((await form("/oauth/token",{...params,code_verifier:code()})).status,400);
  assert.equal((await form("/oauth/token",{...params,resource:BASE+"/wrong"})).status,400);
  const grant=await form("/oauth/token",params);assert.equal(grant.status,200);
  const tokens=await grant.json();assert.match(tokens.access_token,/^[A-Za-z0-9_-]{43}$/);assert.ok(tokens.refresh_token);
  assert.equal((await form("/oauth/token",params)).status,400);
  const repeated=await form("/oauth/authorize",{tx,owner:env.OWNER_KEY},{Origin:BASE});
  assert.equal(repeated.status,200);
  assert.match(await repeated.text(),/already exchanged/);
  assert.equal((await form("/oauth/token",params)).status,400);
  // Access and device credentials cannot be interchanged.
  const session=code();
  const post=(key)=>call("/device/start",{method:"POST",body:JSON.stringify({session}),headers:{Authorization:"Bearer "+key}});
  assert.equal((await post(tokens.access_token)).status,401);
  assert.equal((await post(env.DEVICE_KEY)).status,200);
  const refresh={client_id:"quest-assistant-chatgpt",client_secret:env.OAUTH_CLIENT_SECRET,grant_type:"refresh_token",refresh_token:tokens.refresh_token,resource:RESOURCE};
  assert.equal((await form("/oauth/token",refresh)).status,200);
  assert.equal((await form("/oauth/token",refresh)).status,400);
  assert.equal((await call("/device-mcp",{headers:{Authorization:"Bearer "+tokens.access_token}})).status,401);
});

test("configuration diagnostic identifies invalid or missing bindings without returning any secret material",async()=>{
  const {env,call}=fixture();
  const original=env.OAUTH_CLIENT_SECRET;
  const device=env.DEVICE_KEY;
  env.OWNER_KEY="invalid-format-example";
  delete env.OAUTH_CLIENT_SECRET;
  const response=await call("/device-mcp");
  assert.equal(response.status,503);
  const result=await response.json();
  assert.equal(result.diagnosticVersion,"0.3.6");
  assert.deepEqual(result.checks,{OWNER_KEY:"invalid_format",DEVICE_KEY:"valid",OAUTH_CLIENT_SECRET:"missing"});
  assert.equal(result.distinct,null);
  assert.equal(result.privateBridgeBinding,"present");
  assert.equal(result.configured,false);
  const serialized=JSON.stringify(result);
  for(const value of [original,device,env.OWNER_KEY])assert.equal(serialized.includes(value),false);
  const post=await call("/device-mcp",{method:"POST",body:"{}"});
  assert.deepEqual(await post.json(),{error:"private_bridge_not_configured"});
  env.OWNER_KEY=device;
  env.OAUTH_CLIENT_SECRET=original;
  const duplicate=await (await call("/device-mcp")).json();
  assert.equal(duplicate.distinct,false);
  assert.equal(duplicate.configured,false);
  env.OWNER_KEY=code()+"\n";
  assert.equal((await (await call("/device-mcp")).json()).checks.OWNER_KEY,"invalid_format");
  env.OWNER_KEY=code();
  delete env.PRIVATE_BRIDGE;
  assert.equal((await (await call("/device-mcp")).json()).privateBridgeBinding,"missing");
  assert.equal((await call("/device-mcp")).status,503);
});

test("private MCP rejects untrusted or opaque Origin without disclosing the header",async()=>{
  const {call}=fixture();
  for(const [origin,kind] of [["https://untrusted.invalid","unexpected"],["null","opaque"]]){
    const r=await call("/device-mcp",{headers:{Origin:origin}});
    assert.equal(r.status,403);
    assert.deepEqual(await r.json(),{error:"invalid_origin",diagnosticVersion:"0.3.6",stage:"mcp_transport",origin:kind});
  }
  assert.equal((await call("/device-mcp")).status,401);
});

test("opening a second OAuth page does not invalidate the first browser form",async()=>{
  const {env,call,form}=fixture(),verifier=code(),challenge=await digest(verifier);
  const params={client_id:"quest-assistant-chatgpt",response_type:"code",redirect_uri:REDIRECT,resource:RESOURCE,scope:"quest.control",code_challenge_method:"S256",code_challenge:challenge};
  const open=async state=>{
    const page=await call("/oauth/authorize?"+new URLSearchParams({...params,state}));
    assert.equal(page.status,200);
    return (await page.text()).match(/name=tx value='(v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+)'/)[1];
  };
  const first=await open("first"),second=await open("second");
  const approve=tx=>form("/oauth/authorize",{tx,owner:env.OWNER_KEY},{Origin:BASE});
  const r1=await approve(first);assert.equal(r1.status,303);
  assert.equal(new URL(r1.headers.get("Location")).searchParams.get("state"),"first");
  const r2=await approve(second);assert.equal(r2.status,303);
  assert.equal(new URL(r2.headers.get("Location")).searchParams.get("state"),"second");
  const replay=await approve(first);
  assert.equal(replay.status,303);
  assert.equal(replay.headers.get("Location"),r1.headers.get("Location"),"duplicate submission returns same grant, not a new one");
});

test("tampered, old, rotated, and expired sealed forms fail closed",async()=>{
  const {env,call,form,storage}=fixture();
  const t=Date.now(),ep=await digest(env.OWNER_KEY+"."+env.OAUTH_CLIENT_SECRET+"."+env.DEVICE_KEY);
  const record={version:1,id:code(),epoch:ep,issued:t-AUTH_REQUEST_MS-10000,expires:t-10000,
    client:"quest-assistant-chatgpt",state:"test",redirect:REDIRECT,resource:RESOURCE,challenge:await digest(code()),scope:"quest.control"};
  const expired=await sealRequest(env,record);
  const submit=tx=>form("/oauth/authorize",{tx,owner:env.OWNER_KEY},{Origin:BASE});
  const result=await submit(expired);
  assert.equal(result.status,400);
  assert.equal((await result.json()).reason,"transaction_expired");
  const valid=await sealRequest(env,{...record,issued:t,expires:t+AUTH_REQUEST_MS});
  const i=valid.indexOf(".",3)+6;
  const tampered=valid.slice(0,i)+(valid[i]==="A"?"B":"A")+valid.slice(i+1);
  assert.equal((await (await submit(tampered)).json()).reason,"authorization_form_invalid_or_old");
  assert.equal((await (await submit(code())).json()).reason,"authorization_form_invalid_or_old");
  assert.equal(await openRequest({...env,DEVICE_KEY:code()},valid),null);
  assert.equal(storage.has("auth"),false);
  const first=await grantForRequest(env,record.id);
  assert.equal(await grantForRequest(env,record.id),first);
  assert.notEqual(await grantForRequest({...env,DEVICE_KEY:code()},record.id),first);
});
test("a lost grant write is detected before issuing an OAuth redirect",async()=>{
  const {env,call,form,storage}=fixture();
  const verifier=code();
  const params={client_id:"quest-assistant-chatgpt",response_type:"code",redirect_uri:REDIRECT,resource:RESOURCE,scope:"quest.control",code_challenge_method:"S256",code_challenge:await digest(verifier),state:"lost-write-test"};
  const page=await call("/oauth/authorize?"+new URLSearchParams(params));
  const tx=(await page.text()).match(/name=tx value='(v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+)'/)[1];
  const oldGet=env.PRIVATE_BRIDGE.get;
  env.PRIVATE_BRIDGE.get=(id)=>{
    const original=oldGet(id);
    return {fetch:async(u,options)=>{
      const r=await original.fetch(u,options);
      if(new URL(u).pathname==="/auth-approve-sealed")storage.delete("auth");
      return r;
    }};
  };
  const response=await form("/oauth/authorize",{tx,owner:env.OWNER_KEY},{Origin:BASE});
  assert.equal(response.status,503);
  assert.equal((await response.json()).reason,"grant_not_readable");
});

test("owner key errors distinguish format and mismatch without revealing values; whitespace paste succeeds",async()=>{
  const {env,call,form}=fixture();
  const verifier=code();
  const params={client_id:"quest-assistant-chatgpt",response_type:"code",redirect_uri:REDIRECT,resource:RESOURCE,scope:"quest.control",code_challenge_method:"S256",code_challenge:await digest(verifier),state:"owner-input-test"};
  const page=await call("/oauth/authorize?"+new URLSearchParams(params));
  assert.equal(page.status,200);
  const body=await page.text();
  assert.match(body,/Authorization protocol 0.3.6/);
  assert.doesNotMatch(body,/maxlength=43/);
  const tx=body.match(/name=tx value='(v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+)'/)[1];
  const submit=owner=>form("/oauth/authorize",{tx,owner},{Origin:BASE});
  for(const [owner,reason] of [[env.OWNER_KEY.slice(0,42),"owner_key_invalid_format"],[env.OWNER_KEY+"x","owner_key_invalid_format"],[env.OWNER_KEY.slice(0,20)+" "+env.OWNER_KEY.slice(20),"owner_key_invalid_format"],[code(),"owner_key_mismatch"],[env.DEVICE_KEY,"owner_key_mismatch"]]){
    const r=await submit(owner);
    assert.equal(r.status,403);
    const html=await r.text();
    assert.match(html,new RegExp(reason));
    assert.equal(html.includes(owner),false);
    assert.equal(html.includes(env.OWNER_KEY),false);
    assert.equal(html.includes(env.DEVICE_KEY),false);
    assert.equal(html.includes(env.OAUTH_CLIENT_SECRET),false);
  }
  assert.equal((await submit("  "+env.OWNER_KEY+"\n")).status,303);
});

test("explicit browser continuation preserves the same OAuth callback and security checks",async()=>{
  const {env,call,form}=fixture(),verifier=code();
  const state='opaque"&<state>';
  const params={client_id:"quest-assistant-chatgpt",response_type:"code",redirect_uri:REDIRECT,resource:RESOURCE,scope:"quest.control",code_challenge_method:"S256",code_challenge:await digest(verifier),state};
  const page=await call("/oauth/authorize?"+new URLSearchParams(params));
  assert.equal(page.status,200);
  const body=await page.text();
  assert.match(body,/name=handoff value=manual>Authorize</);
  const tx=body.match(/name=tx value='(v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]+)'/)[1];
  const submit=(owner,handoff,headers={Origin:BASE})=>form("/oauth/authorize",{tx,owner,handoff},headers);
  assert.equal((await submit(code(),"manual")).status,403);
  assert.equal((await submit(env.OWNER_KEY,"manual",{Origin:"https://untrusted.invalid"})).status,403);
  assert.equal((await submit(env.OWNER_KEY,"unknown")).status,400);
  const manual=await submit(env.OWNER_KEY,"manual");
  assert.equal(manual.status,200);
  assert.equal(manual.headers.get("Referrer-Policy"),"no-referrer");
  assert.equal(manual.headers.get("Cache-Control"),"no-store");
  assert.match(manual.headers.get("Content-Security-Policy"),/default-src 'none'/);
  const markup=await manual.text();
  assert.match(markup,/Owner authorization accepted/);
  assert.match(markup,/ChatGPT is not connected yet/);
  assert.doesNotMatch(markup,/<script|target=/);
  for(const key of [env.OWNER_KEY,env.DEVICE_KEY,env.OAUTH_CLIENT_SECRET])assert.equal(markup.includes(key),false);
  const href=markup.match(/<a href="([^"]+)"/)[1].replaceAll("&amp;","&");
  const url=new URL(href);
  assert.equal(url.origin+url.pathname,REDIRECT);
  assert.equal(url.searchParams.get("state"),state);
  assert.equal(url.searchParams.get("iss"),BASE);
  const grant=url.searchParams.get("code");
  assert.match(grant,/^[A-Za-z0-9_-]{43}$/);
  const automatic=await submit(env.OWNER_KEY,"redirect");
  assert.equal(automatic.status,303);
  assert.equal(automatic.headers.get("Location"),href);
  const exchange={client_id:"quest-assistant-chatgpt",client_secret:env.OAUTH_CLIENT_SECRET,grant_type:"authorization_code",code:grant,code_verifier:verifier,resource:RESOURCE,redirect_uri:REDIRECT};
  assert.equal((await form("/oauth/token",{...exchange,code_verifier:code()})).status,400);
  assert.equal((await form("/oauth/token",exchange)).status,200);
  assert.equal((await form("/oauth/token",exchange)).status,400);
});
