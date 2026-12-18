package dev.quest.assistant

import android.content.Context
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.math.BigInteger
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URL
import java.security.KeyFactory
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.RSAPublicKeySpec
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.net.ssl.HttpsURLConnection

/** Public, locally hosted Sign in with ChatGPT client. No API key or paid fallback. */
internal class PlanClient(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("plan_registration", Context.MODE_PRIVATE)
    private val vault = ProtectedStore(app, "quest_assistant_accounts_v1", "accounts")
    private val random = SecureRandom()
    private val issuer = "https://auth.openai.com"
    private val resource = "https://api.openai.com/v1"
    private val endpoint = "$issuer/api/accounts/oauth/token"
    private val requestedScope = "openid profile email offline_access resource.invoke chatgpt.tokens.use.direct"
    private val scopeRequired = "chatgpt.tokens.use.direct"
    @Volatile private var inference: HttpsURLConnection? = null

    data class Profile(val id: String, val label: String, val enabled: Boolean)
    data class Model(val id: String, val title: String)
    class ClientError(message: String): Exception(message)
    data class Pending(val socket: ServerSocket, val browserUrl: Uri, val callback: String,
                       val state: String, val nonce: String, val verifier: String,
                       val existingId: String?, val stopped: AtomicBoolean = AtomicBoolean(false)) {
        fun cancel() { stopped.set(true); runCatching { socket.close() } }
    }

    private fun root(): JSONObject = vault.read()
    private fun profiles(root: JSONObject): JSONObject = root.optJSONObject("profiles")
        ?: JSONObject().also { root.put("profiles", it) }
    private fun active(root: JSONObject): JSONObject? = profiles(root).optJSONObject(root.optString("active"))
    private fun enabled(p: JSONObject?): Boolean = p != null &&
        p.optString("access_token").isNotBlank() &&
        p.optString("scope").split(Regex("\\s+")).contains(scopeRequired)
    fun listProfiles(): List<Profile> {
        val records = profiles(root())
        return records.keys().asSequence().mapNotNull { id ->
            records.optJSONObject(id)?.let { Profile(id, it.optString("label", "ChatGPT account"), enabled(it)) }
        }.sortedBy { it.label }.toList()
    }
    fun current(): Profile? {
        val r = root(); val p = active(r) ?: return null
        return Profile(r.optString("active"), p.optString("label","ChatGPT account"), enabled(p))
    }
    fun select(id: String) {
        val r = root()
        if (!profiles(r).has(id)) throw ClientError("Account not found.")
        r.put("active", id); vault.write(r)
    }
    private fun hostId(): String {
        val old = prefs.getString("host", null)
        if (!old.isNullOrBlank()) return old
        val id = "urn:uuid:" + UUID.randomUUID().toString()
        check(prefs.edit().putString("host", id).commit()) { "Cannot persist registration." }
        return id
    }
    private fun b64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.URL_SAFE or Base64.NO_WRAP)
    private fun nonce(): String = ByteArray(32).also { random.nextBytes(it) }.let(::b64)
    private fun same(a: String, b: String): Boolean = MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
    private fun query(values: Map<String,String>): String =
        values.entries.joinToString("&") { java.net.URLEncoder.encode(it.key,"UTF-8")+"="+java.net.URLEncoder.encode(it.value,"UTF-8") }

    fun begin(existingId: String? = null): Pending {
        val r = root()
        val existing = existingId?.let { profiles(r).optJSONObject(it) ?: throw ClientError("Saved account not found.") }
        val host = hostId()
        val state = nonce(); val n = nonce(); val verifier = nonce()
        val challenge = b64(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
        val socket = ServerSocket()
        try {
            socket.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 8)
            socket.soTimeout = 1000
            val callback = "http://127.0.0.1:"+socket.localPort+"/auth/callback"
            val args = linkedMapOf(
                "client_id" to (existing?.optString("client_id") ?: "dynamic_agent_client"),
                "ext_agent_host_id" to host,
                "response_type" to "code", "redirect_uri" to callback,
                "scope" to requestedScope, "resource" to resource, "state" to state,
                "nonce" to n, "code_challenge_method" to "S256", "code_challenge" to challenge
            )
            if (existing == null) args["agent_name_hint"] = "Quest Assistant"
            else {
                existing.optString("id_token").takeIf { it.isNotBlank() }?.let { args["id_token_hint"]=it }
                existing.optString("email").takeIf { it.isNotBlank() }?.let { args["login_hint"]=it }
            }
            return Pending(socket, Uri.parse("$issuer/api/accounts/authorize?"+query(args)), callback, state, n, verifier, existingId)
        } catch(e: Exception) { runCatching { socket.close() }; throw e }
    }

    private fun browserPage(out: java.io.OutputStream, success: Boolean) {
        val message = if(success) "Browser callback received. Return to Quest Assistant to complete account verification. This page does not confirm that AI access is enabled." else "This callback could not be accepted. Return to Quest Assistant."
        val body = "<!doctype html><meta charset=utf-8><title>Quest Assistant</title><p>$message</p>".toByteArray(Charsets.UTF_8)
        out.write(("HTTP/1.1 "+(if(success)"200 OK" else "400 Bad Request")+"\r\nContent-Type: text/html; charset=utf-8\r\nContent-Security-Policy: default-src 'none'\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nConnection: close\r\nContent-Length: "+body.size+"\r\n\r\n").toByteArray(Charsets.US_ASCII))
        out.write(body); out.flush()
    }

    fun finish(p: Pending, stage: (String)->Unit = {}): Profile {
        var callback: Uri? = null
        val deadline = android.os.SystemClock.elapsedRealtime()+300_000
        try {
            while(!p.stopped.get() && android.os.SystemClock.elapsedRealtime()<deadline && callback==null) {
                val s = try { p.socket.accept() } catch(_:SocketTimeoutException) { continue }
                s.use {
                    it.soTimeout=2500
                    try {
                        val input=it.getInputStream().bufferedReader(Charsets.US_ASCII)
                        val line=readLimitedLine(input, 8192) ?: ""
                        val pieces=line.split(' ')
                        val target=pieces.getOrNull(1) ?: ""
                        val valid=pieces.size==3 && pieces[0]=="GET" && target.startsWith("/auth/callback?")
                        val uri=if(valid) Uri.parse("http://127.0.0.1:"+p.socket.localPort+target) else null
                        val match=uri!=null && uri.path=="/auth/callback" && same(uri.getQueryParameter("state") ?: "",p.state)
                        browserPage(it.getOutputStream(),match)
                        if(match)callback=uri
                    } catch(_:Exception) { /* Ignore malformed local requests until timeout. */ }
                }
            }
            if(p.stopped.get())throw ClientError("Sign-in cancelled.")
        } finally { runCatching { p.socket.close() } }
        if(p.stopped.get())throw ClientError("Sign-in cancelled.")
        val cb=callback ?: throw ClientError("No sign-in callback received. Return to the app and try again.")
        if(cb.getQueryParameter("error")!=null)throw ClientError("Authorization stopped: "+safeCode(cb.getQueryParameter("error") ?: "unknown")+". Check browser consent.")
        val code=cb.getQueryParameter("code")?.takeIf{it.isNotBlank()} ?: throw ClientError("Authorization code missing.")
        val r=root(); val records=profiles(r)
        val old=p.existingId?.let{records.optJSONObject(it) ?: throw ClientError("Registration no longer exists.")}
        val issued=cb.getQueryParameter("client_id")
        val client=old?.optString("client_id") ?: issued ?: throw ClientError("Registration did not issue a client ID.")
        if(client.isBlank()||client=="dynamic_agent_client"||(issued!=null&&issued!=client))
            throw ClientError("Registration identity mismatch.")
        stage("Browser callback received. Exchanging authorization code…")
        val token=postForm(endpoint,linkedMapOf("grant_type" to "authorization_code","client_id" to client,
            "code" to code,"code_verifier" to p.verifier,"redirect_uri" to p.callback,"resource" to resource))
        val idToken=token.optString("id_token").takeIf{it.isNotBlank()} ?: throw ClientError("Identity token missing.")
        stage("Authorization code exchanged. Verifying account identity…")
        val identity=validateIdToken(idToken,client,p.nonce)
        val sub=identity.getString("sub")
        if(old!=null&&!same(old.optString("subject"),sub))throw ClientError("Wrong account returned; saved account was not replaced.")
        val existing=records.optJSONObject(client)
        if(existing!=null&&!same(existing.optString("subject"),sub))throw ClientError("Account registration mismatch.")
        val email=identity.optString("email")
        val profile=JSONObject().put("client_id",client).put("subject",sub).put("email",email)
            .put("label",(email.ifBlank{"ChatGPT account"})+" · "+client.takeLast(6)).put("id_token",idToken)
        applyToken(profile,token,false)
        if(p.stopped.get())throw ClientError("Sign-in cancelled.")
        stage("Identity verified. Saving protected account session…")
        records.put(client,profile);r.put("active",client);vault.write(r)
        return Profile(client,profile.getString("label"),enabled(profile))
    }

    private fun validateIdToken(jwt: String, client: String, expectedNonce: String): JSONObject {
        val parts=jwt.split('.')
        if(parts.size!=3)throw ClientError("Invalid identity token.")
        val header=JSONObject(String(decode(parts[0]),Charsets.UTF_8))
        val claims=JSONObject(String(decode(parts[1]),Charsets.UTF_8))
        if(header.optString("alg")!="RS256" || header.optString("kid").isBlank())
            throw ClientError("Unsupported identity signature algorithm.")
        val discovery=getJson("$issuer/.well-known/openid-configuration")
        if(discovery.optString("issuer")!=issuer)throw ClientError("Unexpected identity issuer.")
        val keys=getJson(discovery.getString("jwks_uri")).getJSONArray("keys")
        val kid=header.getString("kid")
        val key=(0 until keys.length()).map{keys.getJSONObject(it)}.firstOrNull {
            it.optString("kid")==kid&&it.optString("kty")=="RSA"&&it.optString("use","sig")=="sig"&&it.optString("alg","RS256")=="RS256"
        } ?: throw ClientError("Identity verification key unavailable.")
        val modulus=BigInteger(1,decode(key.getString("n")))
        val exponent=BigInteger(1,decode(key.getString("e")))
        if(modulus.bitLength()<2048)throw ClientError("Invalid identity verification key.")
        val publicKey=KeyFactory.getInstance("RSA").generatePublic(RSAPublicKeySpec(modulus,exponent))
        val sig=Signature.getInstance("SHA256withRSA")
        sig.initVerify(publicKey);sig.update((parts[0]+"."+parts[1]).toByteArray(Charsets.US_ASCII))
        if(!sig.verify(decode(parts[2])))throw ClientError("Identity signature rejected.")
        val audience=claims.opt("aud")
        val validAudience=when(audience) {
            is String -> same(audience,client)
            is JSONArray -> (0 until audience.length()).any { same(audience.optString(it),client) } &&
                    (audience.length()==1 || claims.optString("azp")==client)
            else -> false
        }
        val now=System.currentTimeMillis()/1000
        if(claims.optString("iss")!=issuer||!validAudience||claims.optLong("exp",0)<=now||
            claims.optLong("nbf",0)>now+60||claims.optLong("iat",0)>now+60||
            !same(claims.optString("nonce"),expectedNonce)||claims.optString("sub").isBlank())
            throw ClientError("Identity claims rejected.")
        return claims
    }

    private fun applyToken(p:JSONObject,t:JSONObject,refresh:Boolean) {
        val access=t.optString("access_token")
        if(access.isBlank()||!t.optString("token_type","Bearer").equals("Bearer",true))throw ClientError("Access token missing or unsupported.")
        val expiration=t.optLong("expires_in",0)
        if(expiration<=0)throw ClientError("Token expiry unavailable.")
        p.put("access_token",access)
        p.put("expires_at",System.currentTimeMillis()/1000+expiration)
        if(t.has("scope"))p.put("scope",t.optString("scope"))
        else if(!refresh)p.put("scope","")
        if(t.has("refresh_token"))p.put("refresh_token",t.optString("refresh_token"))
        else if(!refresh)p.put("refresh_token","")
    }
    private fun access(): String {
        val r=root();val p=active(r) ?: throw ClientError("Continue with ChatGPT first.")
        if(!enabled(p))throw ClientError("ChatGPT plan usage was not granted. Reauthorize the account.")
        if(p.optLong("expires_at")<=System.currentTimeMillis()/1000+90) {
            val refresh=p.optString("refresh_token")
            if(refresh.isBlank())throw ClientError("Sign-in expired. Reconnect your account.")
            val next=postForm(endpoint,linkedMapOf("grant_type" to "refresh_token","client_id" to p.getString("client_id"),
                "refresh_token" to refresh,"resource" to resource))
            applyToken(p,next,true);vault.write(r)
            if(!enabled(p))throw ClientError("Plan permission is no longer available.")
        }
        return p.getString("access_token")
    }
    fun signOut(): Boolean {
        cancelResponse()
        val r=root(); val p=active(r) ?: return true
        var confirmed=true
        val refresh=p.optString("refresh_token")
        if(refresh.isNotBlank()) {
            confirmed=runCatching {
                val d=getJson("$issuer/.well-known/openid-configuration")
                postForm(d.getString("revocation_endpoint"),linkedMapOf("token" to refresh,"token_type_hint" to "refresh_token",
                    "client_id" to p.getString("client_id")),true)
            }.isSuccess
        }
        for(k in listOf("access_token","refresh_token","id_token","scope","expires_at"))p.remove(k)
        vault.write(r);return confirmed
    }
    fun models(): List<Model> {
        val rows=getJson("$resource/models",access()).optJSONArray("models") ?: throw ClientError("No account model catalogue was returned.")
        return (0 until rows.length()).mapNotNull { i ->
            val m=rows.optJSONObject(i) ?: return@mapNotNull null
            val slug=m.optString("slug")
            if(m.optString("visibility")=="list"&&slug.isNotBlank())Model(slug,m.optString("display_name",slug)) else null
        }.distinctBy { it.id }
    }
    fun cancelResponse() { inference?.disconnect() }

    fun respond(model: String, effort: String, instructions: String, history: JSONArray,
                cancelled: AtomicBoolean, onDelta: (String)->Unit): String =
        respondTurn(model,effort,instructions,history,cancelled,null,onDelta).text

    /** Direct ChatGPT plan Responses requests: stateless, streamed, no API-key fallback. */
    fun respondTurn(model:String,effort:String,instructions:String,history:JSONArray,
                    cancelled:AtomicBoolean,tools:JSONArray?,onDelta:(String)->Unit={}):ModelTurn {
        if(cancelled.get())throw ClientError("Cancelled.")
        val token=access()
        val payload=JSONObject().put("model",model).put("instructions",instructions)
            .put("input",history).put("store",false).put("stream",true)
        if(tools!=null){
            payload.put("tools",tools).put("tool_choice","auto").put("parallel_tool_calls",false)
                .put("include",JSONArray().put("reasoning.encrypted_content"))
        }
        if(effort in setOf("low","medium","high","xhigh"))
            payload.put("reasoning",JSONObject().put("effort",effort))
        val c=connection("$resource/responses","POST",token)
        inference=c
        try {
            if(cancelled.get())throw ClientError("Cancelled.")
            c.readTimeout=180_000
            c.setRequestProperty("Accept","text/event-stream")
            send(c,payload.toString(),"application/json")
            if(c.responseCode !in 200..299)throw error(c)
            val text=StringBuilder(); var completed=false;var data=StringBuilder()
            var output:JSONArray?=null
            fun event() {
                if(data.isEmpty())return
                val raw=data.toString().trim();data=StringBuilder()
                if(raw=="[DONE]")return
                val j=JSONObject(raw)
                when(j.optString("type")) {
                    "response.output_text.delta" -> {
                        val delta=j.optString("delta")
                        if(text.length+delta.length>200_000)throw ClientError("Response exceeded the local display limit.")
                        text.append(delta); if(!cancelled.get())onDelta(delta)
                    }
                    "response.completed" -> {
                        val response=j.optJSONObject("response")
                        if(response!=null&&response.optString("status","completed")!="completed")
                            throw ClientError("Response was not completed.")
                        output=response?.optJSONArray("output")
                        completed=true
                    }
                    "response.failed","response.incomplete","error" ->
                        throw ClientError("Response not completed: "+safeCode(j.optJSONObject("response")?.optJSONObject("error")?.optString("code")
                            ?:j.optString("code","incomplete"))+". No paid fallback.")
                }
            }
            c.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                while(!completed&&!cancelled.get()) {
                    val line=readLimitedLine(reader,1_000_000) ?: break
                    if(line.isEmpty())event()
                    else if(line.startsWith("data:")) {
                        if(data.length+line.length>2_000_000)throw ClientError("Stream event too large.")
                        if(data.isNotEmpty())data.append('\n')
                        data.append(line.substring(5).trimStart())
                    }
                }
                if(!completed&&!cancelled.get())event()
            }
            if(cancelled.get())throw ClientError("Cancelled.")
            if(!completed)throw ClientError("Stream ended without a completed response. No retry or paid fallback.")
            val items=output ?: if(tools!=null)throw ClientError("Completed response did not contain the full output required for safe function calling.") else JSONArray()
            // Most providers stream text deltas; recover completed message text if needed.
            if(text.isBlank()){
                for(i in 0 until items.length()){
                    val item=items.optJSONObject(i) ?: continue
                    if(item.optString("type")!="message")continue
                    val content=item.optJSONArray("content") ?: continue
                    for(k in 0 until content.length()){
                        val part=content.optJSONObject(k) ?: continue
                        val value=when(part.optString("type")){
                            "output_text"->part.optString("text")
                            "refusal"->part.optString("refusal")
                            else->""
                        }
                        if(text.length+value.length>200_000)throw ClientError("Response exceeded the local display limit.")
                        text.append(value)
                    }
                }
            }
            if(tools==null&&text.isBlank())throw ClientError("Completed response did not contain text.")
            return ModelTurn(text.toString(),items)
        } finally { inference=null;c.disconnect() }
    }

    private fun connection(address:String, method:String, token:String?=null):HttpsURLConnection {
        val url=URL(address)
        if(url.protocol!="https"||url.userInfo!=null||url.port !in listOf(-1,443)||
            (url.host !in setOf("auth.openai.com","api.openai.com"))||
            (token!=null&&url.host!="api.openai.com"))throw ClientError("Unapproved network endpoint.")
        return (url.openConnection() as HttpsURLConnection).apply {
            requestMethod=method;instanceFollowRedirects=false;connectTimeout=20_000;readTimeout=30_000
            useCaches=false;setRequestProperty("Accept","application/json")
            if(token!=null)setRequestProperty("Authorization","Bearer $token")
        }
    }
    private fun send(c:HttpsURLConnection,body:String,type:String) {
        val bytes=body.toByteArray(Charsets.UTF_8);c.doOutput=true;c.setRequestProperty("Content-Type",type)
        c.setFixedLengthStreamingMode(bytes.size);c.outputStream.use{it.write(bytes)}
    }
    private fun getJson(url:String,token:String?=null):JSONObject {
        val c=connection(url,"GET",token)
        try { if(c.responseCode !in 200..299)throw error(c);return JSONObject(readLimited(c.inputStream,2_000_000)) }
        finally {c.disconnect()}
    }
    private fun postForm(url:String,params:Map<String,String>,allowEmpty:Boolean=false):JSONObject {
        val c=connection(url,"POST")
        try {
            send(c,query(params),"application/x-www-form-urlencoded")
            if(c.responseCode !in 200..299)throw error(c)
            val body=readLimited(c.inputStream,2_000_000)
            return if(allowEmpty&&body.isBlank())JSONObject() else JSONObject(body)
        }finally{c.disconnect()}
    }
    private fun error(c:HttpsURLConnection):ClientError {
        val status=c.responseCode
        val code=runCatching {
            val body=c.errorStream?.let { readLimited(it,64_000) } ?: "{}"
            val j=JSONObject(body)
            j.optJSONObject("error")?.optString("code") ?: j.optString("error","")
        }.getOrDefault("")
        val requestId=c.getHeaderField("x-request-id")?.takeIf{it.isNotBlank()}?.let{safeCode(it)}
        val reason=when(code){
            "subscription_sharing_user_not_eligible"->"This account or workspace is not eligible for plan usage."
            "subscription_sharing_usage_limit_exceeded"->"The app or plan usage limit has been reached."
            "subscription_sharing_usage_unavailable"->"Usage availability is temporarily unavailable."
            "chatpass_v2_scope_not_authorized","chatpass_v2_invalid_authorization_context"->"The granted plan permission does not authorize this request."
            "invalid_grant","invalid_refresh_token","subscription_sharing_invalid_user"->"The authorization credential is no longer accepted."
            else->"Check authorization, model or plan allowance."
        }
        return ClientError("OpenAI HTTP $status"+(if(code.isBlank())"" else " ("+safeCode(code)+")")+". "+reason+(requestId?.let{" Request ID: "+it+"."} ?: "")+" No paid fallback.")
    }
    private fun safeCode(value:String):String=value.take(100).replace(Regex("[^A-Za-z0-9_.-]"),"_")
    private fun readLimited(stream:InputStream,max:Int):String=stream.use{
        val buffer=ByteArray(8192);val out=java.io.ByteArrayOutputStream()
        while(true){val n=it.read(buffer);if(n<0)break;if(out.size()+n>max)throw ClientError("Server response too large.");out.write(buffer,0,n)}
        out.toString("UTF-8")
    }
    private fun readLimitedLine(reader:BufferedReader,max:Int):String? {
        val s=StringBuilder()
        while(true){val c=reader.read();if(c<0)return if(s.isEmpty())null else s.toString();if(c==10)return s.toString().trimEnd('\r')
            if(s.length>=max)throw ClientError("Protocol line too large.");s.append(c.toChar())}
    }
}

/** App-private authenticated encryption with Android Keystore. */
internal class ProtectedStore(context:Context,private val alias:String,name:String) {
    private val prefs=context.applicationContext.getSharedPreferences("encrypted_$name",Context.MODE_PRIVATE)
    private fun key():SecretKey {
        val store=KeyStore.getInstance("AndroidKeyStore").apply{load(null)}
        (store.getKey(alias,null) as? SecretKey)?.let{return it}
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore").run{
            init(KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build());generateKey()
        }
    }
    @Synchronized fun read():JSONObject = prefs.getString("value",null)?.let { decode(it) } ?: JSONObject()
    @Synchronized fun decode(saved:String,binding:String?=null):JSONObject {
        val raw=Base64.decode(saved,Base64.NO_WRAP)
        require(raw.size>12+16){"Protected data invalid."}
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE,key(),GCMParameterSpec(128,raw.copyOfRange(0,12)))
        if(binding!=null)cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
        return JSONObject(String(cipher.doFinal(raw.copyOfRange(12,raw.size)),Charsets.UTF_8))
    }
    @Synchronized fun encode(value:JSONObject,binding:String?=null):String {
        val cipher=Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE,key())
        require(cipher.iv.size==12)
        if(binding!=null)cipher.updateAAD(binding.toByteArray(Charsets.UTF_8))
        val raw=cipher.iv+cipher.doFinal(value.toString().toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(raw,Base64.NO_WRAP)
    }
    @Synchronized fun write(value:JSONObject) {
        check(prefs.edit().putString("value",encode(value)).commit()){"Cannot save protected data."}
    }
}
