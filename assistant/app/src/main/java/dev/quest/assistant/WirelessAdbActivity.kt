package dev.quest.assistant

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Non-exported adjacent panel; no speech, logging or cloud submission of pairing secrets. */
class WirelessAdbActivity:Activity(){
    private val worker=Executors.newSingleThreadExecutor()
    private var taskCancel=AtomicBoolean(false)
    private var busy=false
    private var foreground=false
    private lateinit var status:TextView
    private lateinit var pairingPort:EditText
    private lateinit var code:EditText
    private lateinit var connectPort:EditText
    private lateinit var pairButton:Button
    private lateinit var connectButton:Button
    private val session=AssistantSession
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState);session.init(this)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        if(!allowed()){finish();return}
        val root=LinearLayout(this).apply{orientation=LinearLayout.VERTICAL;setPadding(24,20,24,20)}
        fun label(value:String)=TextView(this).apply{text=value;textSize=17f;setTextColor(Color.WHITE);setPadding(0,8,0,8)}
        fun field(hint:String,password:Boolean=false)=EditText(this).apply{
            this.hint=hint;inputType=InputType.TYPE_CLASS_NUMBER or if(password)InputType.TYPE_NUMBER_VARIATION_PASSWORD else InputType.TYPE_NUMBER_VARIATION_NORMAL
            isSingleLine=true;isSaveEnabled=false;importantForAutofill=View.IMPORTANT_FOR_AUTOFILL_NO
            if(password)filters=arrayOf(android.text.InputFilter.LengthFilter(6))
        }
        fun button(title:String,run:()->Unit)=Button(this).apply{text=title;isAllCaps=false;setOnClickListener{run()}}
        root.addView(label("Wireless ADB — pair this Quest"))
        root.addView(label("1. Open Android Developer Options in an adjacent panel. Open Wireless debugging, then Pair device with pairing code. Keep the code dialog visible.\n2. Enter the pairing port (after the colon) and six-digit code here. No IP address is needed.\n3. After pairing, enter the DIFFERENT debugging port from the main Wireless debugging page, then Connect."))
        root.addView(button("Open Android Developer Options beside this panel"){openSettings()})
        pairingPort=field("Pairing port");root.addView(pairingPort)
        code=field("Six-digit pairing code",true);root.addView(code)
        pairButton=button("Pair this headset"){pair()};root.addView(pairButton)
        connectPort=field("Wireless debugging connection port");root.addView(connectPort)
        connectButton=button("Connect and verify shell"){connect()};root.addView(connectButton)
        status=label("");root.addView(status)
        root.addView(button("Forget local authorization"){
            taskCancel.set(true);busy=false;LocalWirelessAdb.disconnect();code.text?.clear()
            status.text="Local authorization forgotten. Remove Quest Assistant from Android's Paired devices list to revoke the OS-side pairing."
            refresh()
        })
        root.addView(button("Return to Quest Assistant"){finishAndRemoveTask()})
        setContentView(ScrollView(this).apply{addView(root)})
        refresh()
    }
    private fun allowed()=session.policy!=null&&session.shellToolsAllowed&&!session.busy
    private fun refresh(){
        if(!::status.isInitialized)return
        val epoch=session.nativePermissionEpoch
        pairButton.isEnabled=!busy&&allowed()
        connectButton.isEnabled=!busy&&allowed()&&LocalWirelessAdb.paired(epoch)
        if(!busy&&status.text.isBlank())status.text=when{
            LocalWirelessAdb.ready(epoch)->"Ready — verified ADB shell."
            LocalWirelessAdb.paired(epoch)->"Paired. Enter the connection port."
            else->"Not paired. Pairing is required once per active session."
        }
    }
    private fun openSettings(){
        val intent=Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS).setPackage("com.android.settings")
            .putExtra(":settings:show_fragment_args",Bundle().apply{putString(":settings:fragment_args_key","toggle_adb_wireless")})
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK or Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT)
        try{
            val info=packageManager.resolveActivity(intent,android.content.pm.PackageManager.ResolveInfoFlags.of(0L))?.activityInfo
            if(info?.packageName!="com.android.settings"||!info.exported)error("Settings unavailable")
            startActivity(intent)
        }catch(_:Exception){status.text="Cannot open Android Developer Options. Keep this panel open and use the Android Settings panel manually."}
    }
    private fun port(field:EditText)=field.text.toString().trim().toIntOrNull()?.takeIf{it in 1..65535}
    private fun pair(){
        if(!foreground||busy||!allowed())return
        val port=port(pairingPort)?:run{pairingPort.error="Enter the pairing port";return}
        val secret=CharArray(code.text.length){code.text[it]}
        if(secret.size!=6||secret.any{it !in '0'..'9'}){secret.fill('\u0000');code.error="Enter exactly six digits";return}
        code.text.clear()
        runOperation("Pairing with the headset…","Paired. Enter the connection port from the main Wireless debugging screen."){
            epoch,cancelled->try{LocalWirelessAdb.pair(port,secret,epoch,cancelled)}finally{secret.fill('\u0000')}
        }
    }
    private fun connect(){
        if(!foreground||busy||!allowed())return
        val port=port(connectPort)?:run{connectPort.error="Enter the connection port";return}
        runOperation("Connecting to the verified local ADB shell…","Ready — ADB shell UID 2000 verified. Return to Quest Assistant."){epoch,cancelled->
            LocalWirelessAdb.connect(port,epoch,cancelled)
        }
    }
    private fun runOperation(start:String,success:String,op:(Long,AtomicBoolean)->Boolean){
        val epoch=session.nativePermissionEpoch
        val cancelled=AtomicBoolean(false);taskCancel=cancelled
        busy=true;status.text=start;refresh()
        worker.execute{
            val result=runCatching{op(epoch,cancelled)}
            runOnUiThread{
                if(isDestroyed||cancelled.get()||session.nativePermissionEpoch!=epoch||!session.shellToolsAllowed)return@runOnUiThread
                busy=false
                status.text=when{
                    result.getOrNull()==true->success
                    result.isFailure->AdbSetupDiagnostics.describe(requireNotNull(result.exceptionOrNull()))
                    else->"Failed [SESSION_OR_VERIFICATION]. Session authorization expired or the shell identity was not verified."
                }
                refresh()
            }
        }
    }
    override fun onResume(){super.onResume();foreground=true;if(!allowed()){finish();return};refresh()}
    override fun onPause(){foreground=false;super.onPause()}
    override fun onDestroy(){taskCancel.set(true);codeIfPresent();worker.shutdownNow();super.onDestroy()}
    private fun codeIfPresent(){if(::code.isInitialized)code.text?.clear()}
}
