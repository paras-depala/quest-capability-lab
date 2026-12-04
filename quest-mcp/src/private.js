import { McpServer, createMcpHandler } from "@modelcontextprotocol/server";
import { z } from "zod";
import { code,digest,validCommand,AUTH_REQUEST_MS } from "./bridge-state.js";
import { sealRequest,openRequest,grantForRequest } from "./sealed-authorization.js";

const BASE="https://quest-mcp.evilmuffinface.workers.dev";
const RESOURCE=BASE+"/device-mcp";
const META=BASE+"/.well-known/oauth-protected-resource/device-mcp";
const CLIENT="quest-assistant-chatgpt";
const REDIRECT="https://chatgpt.com/connector_platform_oauth_redirect";
const SCOPE="quest.control";
const secretOK=s=>typeof s==="string"&&s.length===43&&/^[A-Za-z0-9_-]{43}$/.test(s);
const requiredKeys=["OWNER_KEY","DEVICE_KEY","OAUTH_CLIENT_SECRET"];
// Report only fixed diagnostic categories. Never return values, lengths, prefixes,
// hashes, arbitrary environment names or other credentials.
function configurationStatus(e){
  const checks={};
  for(const name of requiredKeys){
    const value=e[name];
    checks[name]=value===undefined||value===null||value===""?"missing":
      typeof value!=="string"?"not_string_binding":
      !secretOK(value)?"invalid_format":"valid";
  }
  const valid=requiredKeys.every(name=>checks[name]==="valid");
  const distinct=valid?new Set(requiredKeys.map(name=>e[name])).size===3:null;
  const binding=typeof e.PRIVATE_BRIDGE?.get==="function"&&typeof e.PRIVATE_BRIDGE?.idFromName==="function"?"present":"missing";
  return {configured:valid&&distinct===true&&binding==="present",checks,distinct,privateBridgeBinding:binding};
}
const json=(v,status=200,extra={})=>Response.json(v,{status,headers:{"Cache-Control":"no-store",...extra}});
const fail=(error,status=400)=>json({error},status);
// Do not echo arbitrary incoming header values or any credential material.
const originError=(request,stage)=>json({error:"invalid_origin",diagnosticVersion:"0.3.6",stage,origin:request.headers.get("Origin")===null?"missing":request.headers.get("Origin")==="null"?"opaque":"unexpected"},403);
const bearer=r=>r.headers.get("Authorization")?.match(/^Bearer ([A-Za-z0-9_-]{43})$/i)?.[1]??"";
const equal=async(a,b)=>{const x=await digest(a),y=await digest(b);let diff=0;for(let i=0;i<x.length;i++)diff|=x.charCodeAt(i)^y.charCodeAt(i);return diff===0;};
const epoch=e=>digest(e.OWNER_KEY+"."+e.OAUTH_CLIENT_SECRET+"."+e.DEVICE_KEY);
const authorizationFailure=(reason,status=400)=>json({error:"invalid_or_expired_authorization",diagnosticVersion:"0.3.6",stage:"owner_authorization",reason,action:"Start a fresh connection in ChatGPT."},status);
const rpc=async(e,path,body)=>{
  const stub=e.PRIVATE_BRIDGE.get(e.PRIVATE_BRIDGE.idFromName("single-owner-v1"));
  const r=await stub.fetch("https://internal.invalid/"+path,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(body)});
  return {ok:r.ok,status:r.status,data:await r.json()};
};
const unauth=()=>json({error:"invalid_token"},401,{"WWW-Authenticate":'Bearer resource_metadata="'+META+'", scope="'+SCOPE+'"'});
const safeResponse=(res)=>json(res.data,res.status);
const resourceMetadata={resource:RESOURCE,authorization_servers:[BASE],scopes_supported:[SCOPE],bearer_methods_supported:["header"]};
const authMetadata={issuer:BASE,authorization_endpoint:BASE+"/oauth/authorize",token_endpoint:BASE+"/oauth/token",
  revocation_endpoint:BASE+"/oauth/revoke",response_types_supported:["code"],grant_types_supported:["authorization_code","refresh_token"],
  token_endpoint_auth_methods_supported:["client_secret_basic","client_secret_post"],revocation_endpoint_auth_methods_supported:["client_secret_basic","client_secret_post"],
  code_challenge_methods_supported:["S256"],scopes_supported:[SCOPE,"offline_access"],authorization_response_iss_parameter_supported:true};
const requestedScope=s=>{
  const parts=(s||SCOPE).split(/\s+/).filter(Boolean);
  return parts.includes(SCOPE)&&parts.every(x=>[SCOPE,"offline_access"].includes(x))?
    SCOPE+(parts.includes("offline_access")?" offline_access":""):null;
};
// strict-origin preserves Origin on same-origin HTML form POSTs, without sending path/query in Referer.
// Keep the redirect and key-generator responses on no-referrer.
const html=(body,status=200,referrerPolicy="strict-origin")=>new Response("<!doctype html><html><head><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Quest Assistant authorization</title></head><body>"+body+"</body></html>",{
  status,headers:{"Content-Type":"text/html; charset=utf-8","Cache-Control":"no-store","Referrer-Policy":referrerPolicy,"Content-Security-Policy":"default-src 'none'; form-action 'self'; frame-ancestors 'none'; base-uri 'none'","X-Content-Type-Options":"nosniff"}});
// The callback URI is fixed and the state/code/issuer are URL-encoded; also escape
// its HTML attribute context. Never include secrets, external scripts or analytics.
function callbackPage(callback){
  const href=callback.toString().replaceAll("&","&amp;").replaceAll('"',"&quot;").replaceAll("'","&#39;").replaceAll("<","&lt;").replaceAll(">","&gt;");
  return html("<h1>Owner authorization accepted</h1><p>Authorization protocol 0.3.6</p><p>Your owner key was accepted and the single-use authorization code was verified in storage. ChatGPT is not connected yet.</p><p><a href=\""+href+"\" referrerpolicy=\"no-referrer\" rel=\"noreferrer\">Continue to ChatGPT</a></p><p>Click the link promptly in this same tab, within the two-minute code lifetime. Keep your original ChatGPT tab open. If the connection is not completed, check the original ChatGPT tab and start a fresh connection if needed. Do not copy or share the callback address.</p>",200,"no-referrer");
}
async function form(request){
  if(!request.headers.get("content-type")?.startsWith("application/x-www-form-urlencoded"))throw Error("form_required");
  const raw=await request.text();if(raw.length>8192)throw Error("too_large");
  const p=new URLSearchParams(raw);for(const k of p.keys())if(p.getAll(k).length!==1)throw Error("duplicate_parameter");
  return p;
}
async function clientOK(request,p,e){
  let id=p.get("client_id"),secret=p.get("client_secret");
  const auth=request.headers.get("Authorization");
  if(auth){
    if(!auth.startsWith("Basic ")||secret)return false;
    try{const raw=atob(auth.slice(6));const i=raw.indexOf(":");if(i<0)return false;const basicId=decodeURIComponent(raw.slice(0,i));if(id&&id!==basicId)return false;id=basicId;secret=decodeURIComponent(raw.slice(i+1));}catch{return false;}
  }
  return id===CLIENT&&secretOK(secret)&&await equal(secret,e.OAUTH_CLIENT_SECRET);
}
async function authorize(request,e,url){
  if(request.method==="GET"){
    const p=url.searchParams;
    for(const k of p.keys())if(p.getAll(k).length!==1)return fail("invalid_request");
    const scope=requestedScope(p.get("scope"));
    if(p.get("client_id")!==CLIENT||p.get("response_type")!=="code"||p.get("redirect_uri")!==REDIRECT||
      p.get("resource")!==RESOURCE||p.get("code_challenge_method")!=="S256"||!secretOK(p.get("code_challenge"))||
      !scope||!p.get("state")||p.get("state").length>1024)return fail("invalid_request");
    // A valid GET does not create persistent state. The encrypted form carries the complete
    // server-authenticated authorization request across browser/Worker instances.
    const issued=Date.now();
    const tx=await sealRequest(e,{version:1,id:code(),epoch:await epoch(e),issued,expires:issued+AUTH_REQUEST_MS,
      client:CLIENT,state:p.get("state"),redirect:REDIRECT,resource:RESOURCE,challenge:p.get("code_challenge"),scope});
    if(tx.length>7000)return fail("invalid_request");
    return html("<h1>Connect your Quest Assistant</h1><p>Authorization protocol 0.3.6</p><p>Authorize the official ChatGPT plugin to request limited actions on your headset. Each command still requires local approval. No screen access is enabled.</p><p>Enter the OWNER_KEY you created in Cloudflare. Never enter your OpenAI password here. This authorization request expires after ten minutes.</p><form method=post action='/oauth/authorize'><input type=hidden name=tx value='"+tx+"'><label>Owner key <input type=password name=owner autocomplete=new-password autocapitalize=none autocorrect=off spellcheck=false required></label><button type=submit name=handoff value=manual>Authorize</button> <button type=submit name=handoff value=redirect>Authorize and redirect automatically</button></form><p>The first button shows a confirmation page before returning to ChatGPT.</p>");
  }
  if(request.method!=="POST")return fail("method_not_allowed",405);
  if(request.headers.get("Origin")!==BASE)return originError(request,"oauth_authorize_post");
  const p=await form(request),tx=p.get("tx"),owner=p.get("owner")?.trim();
  const handoff=p.get("handoff");
  if(handoff!==null&&!["manual","redirect"].includes(handoff))return fail("invalid_request");
  // The generated credential cannot contain whitespace. Normalize only surrounding
  // whitespace from the submitted field; never alter configured secrets or internal characters.
  if(!secretOK(owner))return html("<h1>Authorization denied</h1><p>Diagnostic 0.3.6: owner_key_invalid_format</p><p>The submitted owner key must contain exactly 43 letters, digits, hyphens or underscores. Check for missing characters, labels, quotation marks or internal spaces. Use Back, clear the field and paste the key again.</p>",403);
  if(!await equal(owner,e.OWNER_KEY))return html("<h1>Authorization denied</h1><p>Diagnostic 0.3.6: owner_key_mismatch</p><p>The submitted key has the correct format but does not match the active Cloudflare runtime OWNER_KEY. The setup page creates new keys on every load. Copy the exact owner key into Cloudflare runtime Secrets, deploy, then start a fresh connection and paste the same key.</p>",403);
  const pending=await openRequest(e,tx);
  if(!pending)return authorizationFailure("authorization_form_invalid_or_old");
  const ep=await epoch(e),t=Date.now();
  if(pending.version!==1||!secretOK(pending.id)||pending.epoch!==ep||pending.client!==CLIENT||
     pending.redirect!==REDIRECT||pending.resource!==RESOURCE||!secretOK(pending.challenge)||
     !pending.state||typeof pending.state!=="string"||pending.state.length>1024||
     requestedScope(pending.scope)!==pending.scope||!Number.isSafeInteger(pending.issued)||
     !Number.isSafeInteger(pending.expires)||pending.expires-pending.issued!==AUTH_REQUEST_MS||pending.issued>t+5000)
    return authorizationFailure("authorization_form_invalid_or_old");
  if(pending.expires<=t)return authorizationFailure("transaction_expired");
  // A deterministic, secret-keyed code permits a safe retry of the same consent POST.
  // It is still exchanged only once, with the original PKCE verifier and client credentials.
  const grant=await grantForRequest(e,pending.id);
  const hash=await digest(grant);
  const r=await rpc(e,"auth-approve-sealed",{hash:await digest(pending.id),epoch:ep,codeHash:hash,
    expires:pending.expires,state:pending.state,redirect:pending.redirect,resource:pending.resource,
    challenge:pending.challenge,scope:pending.scope});
  if(!r.ok){
    const allowed=["transaction_expired","transaction_keys_changed","authorization_capacity","authorization_code_expired"];
    const reason=allowed.includes(r.data.error)?r.data.error:"authorization_unavailable";
    return authorizationFailure(reason,r.status===429?429:400);
  }
  if(r.data.status==="already_exchanged")return html("<h1>Authorization code already exchanged</h1><p>Return to ChatGPT to check whether the plugin connected. If it did not, start a new connection. This form cannot issue another code.</p>");
  if(r.data.status!=="issued"||r.data.state!==pending.state||r.data.redirect!==REDIRECT)return authorizationFailure("authorization_unavailable",503);
  // Verify persistence in a separate Durable Object request before returning a code.
  const stored=await rpc(e,"auth-grant-scope",{hash,epoch:ep});
  if(!stored.ok||stored.data.scope!==pending.scope){
    // A simultaneous callback may have redeemed the code between these requests.
    const retry=await rpc(e,"auth-approve-sealed",{hash:await digest(pending.id),epoch:ep,codeHash:hash,
      expires:pending.expires,state:pending.state,redirect:pending.redirect,resource:pending.resource,
      challenge:pending.challenge,scope:pending.scope});
    if(retry.ok&&retry.data.status==="already_exchanged")return html("<h1>Authorization code already exchanged</h1><p>Return to ChatGPT to check the connection. Start a fresh connection if necessary.</p>");
    return authorizationFailure("grant_not_readable",503);
  }
  const callback=new URL(REDIRECT);callback.searchParams.set("code",grant);callback.searchParams.set("state",pending.state);callback.searchParams.set("iss",BASE);
  if(handoff==="manual")return callbackPage(callback);
  return new Response(null,{status:303,headers:{Location:callback.toString(),"Cache-Control":"no-store","Referrer-Policy":"no-referrer"}});
}
async function token(request,e,revoke=false){
  if(request.method!=="POST")return fail("method_not_allowed",405);
  const p=await form(request);
  if(!await clientOK(request,p,e))return json({error:"invalid_client"},401,{"WWW-Authenticate":"Basic realm=\"Quest Assistant\""});
  const ep=await epoch(e);
  if(revoke){
    const t=p.get("token");if(secretOK(t))await rpc(e,"auth-revoke",{hash:await digest(t),epoch:ep});
    return new Response(null,{status:200,headers:{"Cache-Control":"no-store"}});
  }
  if(p.get("resource")!==RESOURCE)return fail("invalid_target");
  const grant=p.get("grant_type");
  let supplied,action,scopeResult,extras={};
  if(grant==="authorization_code"){
    supplied=p.get("code");const verifier=p.get("code_verifier");
    if(!secretOK(supplied)||typeof verifier!=="string"||! /^[A-Za-z0-9._~-]{43,128}$/.test(verifier)||p.get("redirect_uri")!==REDIRECT)return fail("invalid_grant");
    action="auth-exchange";scopeResult="auth-grant-scope";
    extras={challenge:await digest(verifier),redirect:REDIRECT,resource:RESOURCE};
  }else if(grant==="refresh_token"){
    supplied=p.get("refresh_token");if(!secretOK(supplied))return fail("invalid_grant");
    action="auth-refresh";scopeResult="auth-refresh-scope";
  }else return fail("unsupported_grant_type");
  const hash=await digest(supplied);
  const sc=await rpc(e,scopeResult,{hash,epoch:ep});
  if(!sc.ok)return fail("invalid_grant");
  const scope=sc.data.scope;
  if(p.get("scope")&&requestedScope(p.get("scope"))!==scope)return fail("invalid_scope");
  const access=code(),refresh=scope.includes("offline_access")?code():null;
  const r=await rpc(e,action,{hash,epoch:ep,scope,access:await digest(access),refresh:refresh?await digest(refresh):null,...extras});
  if(!r.ok)return fail(r.data.error||"invalid_grant");
  return json({access_token:access,token_type:"Bearer",expires_in:3600,scope,...(refresh?{refresh_token:refresh}:{})});
}
const output=(r)=>({...(r.ok?{}:{isError:true}),content:[{type:"text",text:JSON.stringify(r.data)}]});
function createPrivateServer(e,identity){
  const server=new McpServer({name:"Quest Assistant — private",version:"0.3.0"});
  const schemes=[{type:"oauth2",scopes:[SCOPE]}];
  const register=(name,description,inputSchema,read,fn)=>server.registerTool(name,{description,inputSchema,
    annotations:{readOnlyHint:read,destructiveHint:false,idempotentHint:read,openWorldHint:name==="request_open_website"},
    _meta:{securitySchemes:schemes}},fn);
  const call=(path,body={})=>rpc(e,path,{...body,...identity}).then(output);
  register("get_headset_status","Read live session status; no screen, identity, camera or file data.",z.object({}),true,()=>call("mcp-status"));
  const command=(type,value)=>validCommand(type,value)?call("mcp-command",{id:code(),type,value}):Promise.resolve(output({ok:false,data:{error:"invalid_command"}}));
  register("request_headset_message","Request a short visible test message on the headset. Requires explicit local approval. Returns a pending command ID, not proof of execution.",z.object({message:z.string().min(1).max(160)}),false,a=>command("show_message",a.message));
  register("request_select_avatar","Request selecting the Chat or Work avatar mode. Requires explicit local headset approval.",z.object({avatar:z.enum(["Chat","Work"])}),false,a=>command("select_avatar",a.avatar));
  register("request_open_website","Request opening a fixed official website in the headset browser. No arbitrary URL, purchase or input. Requires explicit local approval.",z.object({site:z.enum(["chatgpt","youtube","meta"])}),false,a=>command("open_website",a.site));
  const id=z.object({id:z.string().regex(/^[A-Za-z0-9_-]{43}$/)});
  register("get_command_result","Check whether a requested command was actually approved and executed, denied, cancelled, expired or failed.",id,true,a=>call("mcp-result",a));
  register("cancel_headset_command","Cancel a command that is still awaiting local approval. Does not undo a command that has been claimed.",id,false,a=>call("mcp-cancel",a));
  return server;
}
async function device(request,e,path){
  if(request.method!=="POST")return fail("method_not_allowed",405);
  const key=bearer(request);
  if(!key||!await equal(key,e.DEVICE_KEY))return fail("invalid_device_key",401);
  if(!["start","poll","claim","finish","stop"].includes(path))return fail("not_found",404);
  const raw=await request.text();if(raw.length>4096)return fail("too_large",413);
  const p=JSON.parse(raw);
  if(!secretOK(p.session))return fail("invalid_session");
  if(["claim","finish"].includes(path)&&!secretOK(p.id))return fail("invalid_command");
  // Device token never grants MCP access. Strip any unrecognized parameters.
  return safeResponse(await rpc(e,"device-"+path,{session:p.session,id:p.id,approve:p.approve===true,success:p.success===true}));
}
function setupPage(){
  const nonce=code();
  const script="const names=['OWNER_KEY','DEVICE_KEY','OAUTH_CLIENT_SECRET'];const box=document.getElementById('keys');for(const name of names){const a=crypto.getRandomValues(new Uint8Array(32));const key=btoa(String.fromCharCode(...a)).replaceAll('+','-').replaceAll('/','_').replaceAll('=','');const row=document.createElement('p');const label=document.createElement('label');label.textContent=name+' ';const input=document.createElement('input');input.value=key;input.readOnly=true;input.type='password';input.size=45;const copy=document.createElement('button');copy.textContent='Copy';copy.onclick=async()=>{try{await navigator.clipboard.writeText(key);copy.textContent='Copied';}catch{input.type='text';input.select();copy.textContent='Select and copy';}};const show=document.createElement('button');show.textContent='Show / hide';show.onclick=()=>input.type=input.type==='password'?'text':'password';label.append(input);row.append(label,copy,show);box.append(row);}";
  const body="<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'><title>Quest bridge key generator</title><h1>Quest bridge keys</h1><p>Three independent random keys are generated locally in this tab. This page cannot send them to the network. Copy each into the matching Cloudflare Secret and save them in a password manager. Never paste them into a chat, repository, or build log. Refreshing creates new keys.</p><div id=keys></div><script nonce='"+nonce+"'>"+script+"</script>";
  return new Response(body,{headers:{"Content-Type":"text/html; charset=utf-8","Cache-Control":"no-store","Referrer-Policy":"no-referrer","Content-Security-Policy":"default-src 'none'; script-src 'nonce-"+nonce+"'; connect-src 'none'; form-action 'none'; frame-ancestors 'none'; base-uri 'none'","X-Content-Type-Options":"nosniff"}});
}

export async function privateFetch(request,e){
  const url=new URL(request.url),path=url.pathname;
  if(url.origin!==BASE)return fail("invalid_host",403);
  if(path==="/setup"&&request.method==="GET")return setupPage();
  if(path==="/.well-known/oauth-protected-resource/device-mcp"||path==="/.well-known/oauth-protected-resource")return json(resourceMetadata);
  if(path==="/.well-known/oauth-authorization-server")return json(authMetadata);
  const config=configurationStatus(e);
  if(!config.configured){
    // The browser's unauthenticated GET is the only diagnostic surface. All
    // protected operations still fail closed with the existing generic error.
    if(path==="/device-mcp"&&request.method==="GET")
      return json({error:"private_bridge_not_configured",diagnosticVersion:"0.3.6",...config},503);
    return fail("private_bridge_not_configured",503);
  }
  try{
    if(path==="/oauth/authorize")return await authorize(request,e,url);
    if(path==="/oauth/token")return await token(request,e);
    if(path==="/oauth/revoke")return await token(request,e,true);
    if(path.startsWith("/device/"))return await device(request,e,path.slice(8));
    if(path!=="/device-mcp")return fail("not_found",404);
    const origin=request.headers.get("Origin");
    if(origin!==null&&![BASE,"https://chatgpt.com","https://chat.openai.com"].includes(origin))return originError(request,"mcp_transport");
    const t=bearer(request);if(!t)return unauth();
    const identity={hash:await digest(t),epoch:await epoch(e)};
    const verified=await rpc(e,"auth-verify",identity);
    if(!verified.ok||!verified.data.scope.split(" ").includes(SCOPE))return unauth();
    const handler=createMcpHandler(()=>createPrivateServer(e,identity));
    return await handler.fetch(request);
  }catch{
    // Never log or echo credentials, OAuth forms, prompts or request payloads.
    return fail("request_failed",400);
  }
}
