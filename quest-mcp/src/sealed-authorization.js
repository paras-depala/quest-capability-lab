// Stateless encrypted browser authorization requests. AES-GCM and HMAC use
// separate domain-separated keys derived from the three independent 256-bit secrets.
// No raw secret, access token, or refresh token is included in a browser form.
const encoder=new TextEncoder();
const decoder=new TextDecoder("utf-8",{fatal:true});
const aad=encoder.encode("quest-mcp:authorization-form:v1");
const b64=b=>btoa(String.fromCharCode(...new Uint8Array(b))).replaceAll("+","-").replaceAll("/","_").replaceAll("=","");
function unb64(s){
  const b=Uint8Array.from(atob(s.replaceAll("-","+").replaceAll("_","/")+"=".repeat((4-s.length%4)%4)),c=>c.charCodeAt(0));
  if(b64(b)!==s)throw Error("noncanonical");
  return b;
}
async function material(e,domain){
  return crypto.subtle.digest("SHA-256",encoder.encode("quest-mcp:v1:"+domain+":"+e.OWNER_KEY+"."+e.OAUTH_CLIENT_SECRET+"."+e.DEVICE_KEY));
}
async function aes(e){
  return crypto.subtle.importKey("raw",await material(e,"seal"),{name:"AES-GCM"},false,["encrypt","decrypt"]);
}
export async function sealRequest(e,record){
  const iv=crypto.getRandomValues(new Uint8Array(12));
  const ciphertext=await crypto.subtle.encrypt({name:"AES-GCM",iv,additionalData:aad,tagLength:128},await aes(e),encoder.encode(JSON.stringify(record)));
  return "v1."+b64(iv)+"."+b64(ciphertext);
}
export async function openRequest(e,sealed){
  if(typeof sealed!=="string"||sealed.length>7000||!/^v1\.[A-Za-z0-9_-]{16}\.[A-Za-z0-9_-]{22,}$/.test(sealed))return null;
  try{
    const [,iv,ciphertext]=sealed.split(".");
    const bytes=await crypto.subtle.decrypt({name:"AES-GCM",iv:unb64(iv),additionalData:aad,tagLength:128},await aes(e),unb64(ciphertext));
    const value=JSON.parse(decoder.decode(bytes));
    return value&&typeof value==="object"&&!Array.isArray(value)?value:null;
  }catch{return null;}
}
export async function grantForRequest(e,id){
  const key=await crypto.subtle.importKey("raw",await material(e,"grant"),{name:"HMAC",hash:"SHA-256"},false,["sign"]);
  return b64(await crypto.subtle.sign("HMAC",key,encoder.encode("authorization-code:"+id)));
}
