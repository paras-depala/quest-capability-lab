// Private, single-owner bridge. The object is reachable only through validated Worker routes.
export const now = () => Date.now();
export const SESSION_MS = 10 * 60 * 1000;
export const LEASE_MS = 20000;
export const COMMAND_MS = 60000;
export const ACCESS_MS = 3600000;
export const REFRESH_MS = 7 * 24 * 3600000;
export const AUTH_REQUEST_MS = 10 * 60 * 1000;
const AUTH_GRANT_MS = 120000;
const MAX_PENDING = 64;
export const code = () => {
  const b = crypto.getRandomValues(new Uint8Array(32));
  return btoa(String.fromCharCode(...b)).replaceAll("+","-").replaceAll("/","_").replaceAll("=","");
};
export const digest = async (s) => {
  const b = new Uint8Array(await crypto.subtle.digest("SHA-256",new TextEncoder().encode(s)));
  return btoa(String.fromCharCode(...b)).replaceAll("+","-").replaceAll("/","_").replaceAll("=","");
};
const idOK = s => typeof s === "string" && s.length===43 && /^[a-zA-Z0-9_-]{43}$/.test(s);
const live = (s,t) => !!s && t < s.expires && t < s.seen + LEASE_MS;
const done = (c,status,t) => ({id:c.id,type:c.type,status,expires:t+10*60*1000});
const allowed = {open_website: ["chatgpt","youtube","meta"], select_avatar:["Chat","Work"]};
export function validCommand(type,value){
  return type==="show_message" ? typeof value==="string" && value.trim().length>0 && value.length<=160 :
    Object.hasOwn(allowed,type) && allowed[type].includes(value);
}
const error=(error,status=400)=>({status,body:{error}});
const ok=body=>({status:200,body});
// Track concurrent OAuth browser transactions by the SHA-256 hash of their opaque ID.
// The same applies to single-use grants, so another authorization cannot overwrite them.
// Retain the old singleton data on upgrade if it has not expired.
function pruneAuth(a,t){
  let changed=false;
  for(const [oldKey,mapKey] of [["tx","transactions"],["grant","grants"]]){
    if(a[oldKey]){
      const old=a[oldKey];
      if(idOK(old.hash)&&old.expires>t){
        a[mapKey]??={};
        a[mapKey][old.hash]??=old;
      }
      delete a[oldKey];changed=true;
    }
    if(a[mapKey]){
      for(const [hash,record] of Object.entries(a[mapKey])){
        if(record.expires<=t){delete a[mapKey][hash];changed=true;}
      }
    }
  }
  if(a.receipts){
    for(const [hash,receipt] of Object.entries(a.receipts)){
      if(receipt.expires<=t){delete a.receipts[hash];changed=true;}
    }
  }
  if(a.tokens&&a.tokens.refreshExpires<=t){delete a.tokens;changed=true;}
  return changed;
}

export class BridgeState {
  constructor(ctx){ this.storage=ctx.storage; }
  async fetch(request){
    if(request.method!=="POST")return Response.json({error:"method"},{status:405});
    const path=new URL(request.url).pathname.slice(1);
    const p=await request.json();
    const t=now();
    // Hashes are precomputed before the transaction; no external I/O inside storage transactions.
    const out=await this.storage.transaction(async tx=>{
      const a=(await tx.get("auth")) ?? {};
      const d=(await tx.get("device")) ?? {};
      const priorTransaction=idOK(p.hash)?(a.transactions?.[p.hash]??(a.tx?.hash===p.hash?a.tx:null)):null;
      let authChanged=pruneAuth(a,t),deviceChanged=false;
      if(d.session&&!live(d.session,t)){
        delete d.session;deviceChanged=true;
        if(d.job&&["pending","claimed"].includes(d.job.status)){d.job=done(d.job,"session_ended",t);deviceChanged=true;}
      }
      if(d.job&&d.job.expires<=t){
        if(["pending","claimed"].includes(d.job.status))d.job=done(d.job,"expired",t);
        else delete d.job;
        deviceChanged=true;
      }
      let r;
      const sessionOK=()=>live(d.session,t)&&d.session.id===p.session;
      const tokenOK=()=>a.tokens&&a.tokens.epoch===p.epoch&&a.tokens.access===p.hash&&a.tokens.accessExpires>t;
      const tokenSet=()=>{a.tokens={access:p.access,refresh:p.refresh,scope:p.scope,epoch:p.epoch,
        accessExpires:t+ACCESS_MS,refreshExpires:p.refresh?t+REFRESH_MS:t+ACCESS_MS};authChanged=true;};
      switch(path){
        case "auth-start": {
          if(!idOK(p.hash)){r=error("invalid_request");break;}
          a.transactions??={};
          if(Object.hasOwn(a.transactions,p.hash)){r=error("invalid_request");break;}
          if(Object.keys(a.transactions).length>=MAX_PENDING){r=error("authorization_capacity",429);break;}
          a.transactions[p.hash]={...p,expires:t+AUTH_REQUEST_MS};
          authChanged=true;r=ok({});break;
        }
        case "auth-approve": {
          const pending=idOK(p.hash)?a.transactions?.[p.hash]:null;
          if(!pending){r=error(priorTransaction?.expires<=t?"transaction_expired":"transaction_missing_or_consumed");break;}
          if(pending.epoch!==p.epoch){r=error("transaction_keys_changed");break;}
          if(!idOK(p.codeHash)){r=error("invalid_request");break;}
          a.grants??={};
          if(Object.hasOwn(a.grants,p.codeHash)){r=error("invalid_request");break;}
          if(Object.keys(a.grants).length>=MAX_PENDING){r=error("authorization_capacity",429);break;}
          a.grants[p.codeHash]={...pending,hash:p.codeHash,expires:t+AUTH_GRANT_MS};
          delete a.transactions[p.hash];
          authChanged=true;r=ok({state:pending.state,redirect:pending.redirect});break;
        }
        // The Worker has already authenticated/decrypted the request and checked owner consent.
        // Persist the grant and its replay receipt atomically; no earlier GET write is required.
        case "auth-approve-sealed": {
          if(!idOK(p.hash)||!idOK(p.codeHash)||!idOK(p.challenge)||!idOK(p.epoch)||
             !Number.isSafeInteger(p.expires)||p.expires>t+AUTH_REQUEST_MS+5000){
            r=error("invalid_request");break;
          }
          if(p.expires<=t){r=error("transaction_expired");break;}
          a.receipts??={};
          a.grants??={};
          const receipt=a.receipts[p.hash];
          if(receipt){
            if(receipt.epoch!==p.epoch||receipt.codeHash!==p.codeHash){r=error("transaction_keys_changed");break;}
            if(receipt.redeemed){r=ok({status:"already_exchanged"});break;}
            const prior=a.grants[p.codeHash];
            if(!prior){r=error("authorization_code_expired");break;}
            r=ok({status:"issued",state:prior.state,redirect:prior.redirect});break;
          }
          if(Object.keys(a.receipts).length>=MAX_PENDING||Object.keys(a.grants).length>=MAX_PENDING){
            r=error("authorization_capacity",429);break;
          }
          if(Object.hasOwn(a.grants,p.codeHash)){r=error("invalid_request");break;}
          const expires=t+AUTH_GRANT_MS;
          a.grants[p.codeHash]={hash:p.codeHash,receiptHash:p.hash,epoch:p.epoch,
            challenge:p.challenge,redirect:p.redirect,resource:p.resource,scope:p.scope,state:p.state,expires};
          a.receipts[p.hash]={codeHash:p.codeHash,epoch:p.epoch,redeemed:false,expires:Math.max(expires,p.expires)};
          authChanged=true;r=ok({status:"issued",state:p.state,redirect:p.redirect});break;
        }
        case "auth-exchange": {
          const grant=idOK(p.hash)?a.grants?.[p.hash]:null;
          if(!grant||grant.epoch!==p.epoch||grant.challenge!==p.challenge||
            grant.redirect!==p.redirect||grant.resource!==p.resource){r=error("invalid_grant");break;}
          if(grant.scope!==p.scope){r=error("invalid_scope");break;}
          if(grant.receiptHash&&a.receipts?.[grant.receiptHash])a.receipts[grant.receiptHash].redeemed=true;
          delete a.grants[p.hash];tokenSet();r=ok({});break;
        }
        case "auth-grant-scope": {
          const grant=idOK(p.hash)?a.grants?.[p.hash]:null;
          if(!grant||grant.epoch!==p.epoch){r=error("invalid_grant");break;}
          r=ok({scope:grant.scope});break;
        }
        case "auth-refresh":
          if(!a.tokens||a.tokens.epoch!==p.epoch||a.tokens.refresh!==p.hash||!a.tokens.refresh||a.tokens.refreshExpires<=t){r=error("invalid_grant");break;}
          if(a.tokens.scope!==p.scope){r=error("invalid_scope");break;}
          tokenSet();r=ok({});break;
        case "auth-refresh-scope":
          if(!a.tokens||a.tokens.epoch!==p.epoch||a.tokens.refresh!==p.hash||!a.tokens.refresh){r=error("invalid_grant");break;}
          r=ok({scope:a.tokens.scope});break;
        case "auth-verify":
          r=tokenOK()?ok({scope:a.tokens.scope}):error("invalid_token",401);break;
        case "auth-revoke":
          if(a.tokens&&a.tokens.epoch===p.epoch&&[a.tokens.access,a.tokens.refresh].includes(p.hash)){delete a.tokens;authChanged=true;}
          r=ok({});break;
        case "device-start":
          if(!idOK(p.session)){r=error("invalid_session");break;}
          if(live(d.session,t)&&d.session.id!==p.session){r=error("another_session_active",409);break;}
          d.session={id:p.session,seen:t,expires:t+SESSION_MS};
          delete d.job;deviceChanged=true;r=ok({connected:true,sessionMs:SESSION_MS});break;
        case "device-poll":
          if(!sessionOK()){r=error("session_ended",409);break;}
          d.session.seen=t;deviceChanged=true;
          r=ok({connected:true,remainingMs:d.session.expires-t,command:d.job?.status==="pending"?{id:d.job.id,type:d.job.type,value:d.job.value,expires:d.job.expires}:null});break;
        case "device-claim":
          if(!sessionOK()||!d.job||d.job.id!==p.id||d.job.status!=="pending"){r=error("command_unavailable",409);break;}
          if(p.approve!==true){d.job=done(d.job,"denied",t);}
          else{d.job.status="claimed";}
          deviceChanged=true;r=ok({approved:p.approve===true});break;
        case "device-finish":
          if(!sessionOK()||!d.job||d.job.id!==p.id||d.job.status!=="claimed"){r=error("command_unavailable",409);break;}
          d.job=done(d.job,p.success===true?"executed":"failed",t);deviceChanged=true;r=ok({});break;
        case "device-stop":
          if(d.session?.id===p.session){
            delete d.session;
            if(d.job&&["pending","claimed"].includes(d.job.status))d.job=done(d.job,"session_ended",t);
            deviceChanged=true;
          }
          r=ok({connected:false});break;
        case "mcp-status":
          if(!tokenOK()){r=error("invalid_token",401);break;}
          r=ok({headsetConnected:live(d.session,t),deviceToolsEnabled:live(d.session,t),
            sessionRemainingMs:live(d.session,t)?d.session.expires-t:0,screenCapture:false,
            scope:"foreground panel only; all commands require headset approval"});break;
        case "mcp-command":
          if(!tokenOK()){r=error("invalid_token",401);break;}
          if(!live(d.session,t)){r=error("headset_offline",409);break;}
          if(d.job&&["pending","claimed"].includes(d.job.status)){r=error("command_pending",409);break;}
          if(!idOK(p.id)||!validCommand(p.type,p.value)){r=error("invalid_command");break;}
          d.job={id:p.id,type:p.type,value:p.value,status:"pending",expires:Math.min(t+COMMAND_MS,d.session.expires)};
          deviceChanged=true;r=ok({id:p.id,status:"pending",message:"Requires local headset approval. Use get_command_result to verify execution."});break;
        case "mcp-result":
          if(!tokenOK()){r=error("invalid_token",401);break;}
          r=d.job&&d.job.id===p.id?ok({id:d.job.id,type:d.job.type,status:d.job.status}):error("unknown_or_expired_command",404);break;
        case "mcp-cancel":
          if(!tokenOK()){r=error("invalid_token",401);break;}
          if(!d.job||d.job.id!==p.id||d.job.status!=="pending"){r=error("command_unavailable",409);break;}
          d.job=done(d.job,"cancelled",t);deviceChanged=true;r=ok({id:p.id,status:"cancelled"});break;
        default:r=error("not_found",404);
      }
      if(authChanged)await tx.put("auth",a);
      if(deviceChanged)await tx.put("device",d);
      return r;
    });
    // Cleanup even when no subsequent requests are made. A short alarm only while state is active.
    if(out.status===200&&["mcp-command","device-start","auth-start","auth-approve","auth-approve-sealed","auth-exchange","auth-refresh"].includes(path)){
      const alarm=await this.storage.getAlarm();
      if(alarm===null||alarm>t+60000)await this.storage.setAlarm(t+60000);
    }
    return Response.json(out.body,{status:out.status});
  }
  async alarm(){
    const t=now();
    const next=await this.storage.transaction(async tx=>{
      const a=(await tx.get("auth"))??{},d=(await tx.get("device"))??{};
      let changedA=pruneAuth(a,t),changedD=false;
      if(d.session&&!live(d.session,t)){delete d.session;changedD=true;
        if(d.job&&["pending","claimed"].includes(d.job.status)){d.job=done(d.job,"session_ended",t);changedD=true;}}
      if(d.job&&d.job.expires<=t){
        if(["pending","claimed"].includes(d.job.status))d.job=done(d.job,"expired",t);else delete d.job;
        changedD=true;
      }
      if(changedA)await tx.put("auth",a);
      if(changedD)await tx.put("device",d);
      return Math.min(...Object.values(a.transactions??{}).map(x=>x.expires),...Object.values(a.grants??{}).map(x=>x.expires),...Object.values(a.receipts??{}).map(x=>x.expires),a.tokens?.refreshExpires??Infinity,
        d.session?Math.min(d.session.expires,d.session.seen+LEASE_MS):Infinity,d.job?.expires??Infinity);
    });
    if(Number.isFinite(next))await this.storage.setAlarm(Math.max(t+1000,next));
  }
}
