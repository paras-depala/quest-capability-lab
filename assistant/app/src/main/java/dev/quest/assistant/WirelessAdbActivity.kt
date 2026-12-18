package dev.quest.assistant

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.WindowManager
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Non-exported adjacent panel. Android's consent stays manual; the setup
 * uses only its own UI and the advertised local ADB service ports. */
class WirelessAdbActivity:Activity(){
    private val worker=Executors.newSingleThreadExecutor()
    private var taskCancel=AtomicBoolean(false)
    private var busy=false
    private var foreground=false
    private var openedSettings=false
    private var autoConnectAttempted=false
    private var discovered=AdbDiscoveredPorts()
    private var autoPairPort:Int?=null
    private var autoConnectionPort:Int?=null
    private lateinit var discovery:LocalAdbDiscovery
    private lateinit var discoveryStatus:TextView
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
            else filters=arrayOf(android.text.InputFilter.LengthFilter(5))
        }
        fun button(title:String,run:()->Unit)=Button(this).apply{text=title;isAllCaps=false;setOnClickListener{run()}}
        root.addView(label("Wireless ADB — automatic setup"))
        root.addView(label("Pairing lasts for this session. A request to close YouTube or Stremio may stop the entire player, including playback and unsaved activity."))
        root.addView(label("Android Settings opens beside this panel. Select Wireless debugging, then Pair device with pairing code. Keep that Android dialog open. Enter the six-digit code here; when the pairing port is detected, pairing and connection run automatically. Android's authorization code is never read from another app or sent online."))
        root.addView(button("Open Android Developer Options beside this panel"){openSettings()})
        discoveryStatus=label("Discovering this headset's advertised ports…");root.addView(discoveryStatus)
        code=field("Six-digit pairing code",true);root.addView(code)
        root.addView(label("Manual fallback — only enter ports if automatic discovery cannot find them."))
        pairingPort=field("Pairing port");root.addView(pairingPort)
        pairButton=button("Pair this headset"){pair()};root.addView(pairButton)
        connectPort=field("Wireless debugging connection port");root.addView(connectPort)
        connectButton=button("Connect and verify shell"){connect()};root.addView(connectButton)
        root.addView(button("Refresh automatic port discovery"){
            if(!busy&&allowed()){
                autoConnectAttempted=false
                discovery.start()
                discoveryStatus.text="Discovering this headset's advertised ports…"
            }
        })
        status=label("");root.addView(status)
        root.addView(button("Forget local authorization"){
            taskCancel.set(true);busy=false;autoConnectAttempted=true
            LocalWirelessAdb.disconnect();code.text?.clear()
            status.text="Local authorization forgotten. Remove Quest Assistant from Android's Paired devices list to revoke the OS-side pairing."
            refresh()
        })
        root.addView(button("Return to Quest Assistant"){finishAndRemoveTask()})
        setContentView(ScrollView(this).apply{addView(root)})
        discovery=LocalAdbDiscovery(this,::updatePorts)
        code.addTextChangedListener(object:TextWatcher{
            override fun beforeTextChanged(s:CharSequence?,start:Int,count:Int,after:Int)=Unit
            override fun onTextChanged(s:CharSequence?,start:Int,before:Int,count:Int)=Unit
            override fun afterTextChanged(s:Editable?){maybeAutomate()}
        })
        refresh()
    }
    private fun allowed()=session.policy!=null&&session.shellToolsAllowed&&!session.busy
    private fun refresh(){
        if(!::status.isInitialized)return
        val epoch=session.nativePermissionEpoch
        val paired=LocalWirelessAdb.paired(epoch)
        val ready=LocalWirelessAdb.ready(epoch)
        code.isEnabled=!busy&&allowed()&&!paired
        pairButton.isEnabled=!busy&&allowed()&&!paired
        connectButton.isEnabled=!busy&&allowed()&&paired&&!ready
        pairingPort.isEnabled=!busy&&!paired
        connectPort.isEnabled=!busy&&!ready
        if(!busy&&status.text.isBlank())status.text=when{
            ready->"Ready — verified ADB shell. Return to Quest Assistant."
            paired->"Paired. Discovering the connection port; enter it manually if needed."
            else->"Waiting for the Android pairing code."
        }
    }
    private fun fillPort(field:EditText,previous:Int?,next:Int?):Int? {
        val typed=field.text.toString()
        // Never overwrite manually entered information.
        if(typed.isBlank()||typed==previous?.toString()){
            val value=next?.toString().orEmpty()
            if(typed!=value)field.setText(value)
            return next
        }
        return null
    }
    private fun updatePorts(value:AdbDiscoveredPorts){
        if(isDestroyed||!::status.isInitialized)return
        discovered=value
        if(!busy){
            autoPairPort=fillPort(pairingPort,autoPairPort,value.pairing)
            autoConnectionPort=fillPort(connectPort,autoConnectionPort,value.connection)
        }
        discoveryStatus.text=when{
            LocalWirelessAdb.ready(session.nativePermissionEpoch)->"Verified local ADB connection."
            !value.active->"Automatic discovery unavailable or timed out. Use the manual ports or Refresh."
            else->"Pairing port: "+(if(value.pairing!=null)"detected" else "waiting for Android dialog")+
                "  |  Connection port: "+(if(value.connection!=null)"detected" else "searching")
        }
        maybeAutomate()
    }
    private fun maybeAutomate(){
        if(!foreground||busy||!::status.isInitialized||!allowed()||isFinishing||isDestroyed)return
        val epoch=session.nativePermissionEpoch
        if(LocalWirelessAdb.ready(epoch))return
        if(LocalWirelessAdb.paired(epoch)){
            val found=discovered.connection
            if(!autoConnectAttempted&&found!=null&&port(connectPort)==found&&found!=discovered.pairing){
                autoConnectAttempted=true;connect()
            }
        }else{
            val found=discovered.pairing
            if(found!=null&&port(pairingPort)==found&&code.text.length==6&&code.text.all{it in '0'..'9'})pair()
        }
    }
    private fun openSettings(){
        if(!foreground||!allowed()||busy)return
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
        if(!foreground||busy||!allowed()||LocalWirelessAdb.paired(session.nativePermissionEpoch))return
        val port=port(pairingPort)?:run{pairingPort.error="Enter the pairing port from the Android dialog";return}
        val secret=CharArray(code.text.length){code.text[it]}
        if(secret.size!=6||secret.any{it !in '0'..'9'}){secret.fill('\u0000');code.error="Enter exactly six digits";return}
        code.text.clear();autoConnectAttempted=false
        runOperation("Pairing with the headset…","Paired. Connecting automatically if the connection port is detected."){
            epoch,cancelled->try{LocalWirelessAdb.pair(port,secret,epoch,cancelled)}finally{secret.fill('\u0000')}
        }
    }
    private fun connect(){
        if(!foreground||busy||!allowed()||!LocalWirelessAdb.paired(session.nativePermissionEpoch)||LocalWirelessAdb.ready(session.nativePermissionEpoch))return
        val port=port(connectPort)?:run{connectPort.error="Enter the connection port";return}
        autoConnectAttempted=true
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
                if(isDestroyed||cancelled.get()||taskCancel!==cancelled||session.nativePermissionEpoch!=epoch||!session.shellToolsAllowed)return@runOnUiThread
                busy=false
                status.text=when{
                    result.getOrNull()==true->success
                    result.isFailure->AdbSetupDiagnostics.describe(requireNotNull(result.exceptionOrNull()))
                    else->"Failed [SESSION_OR_VERIFICATION]. Session authorization expired or the shell identity was not verified."
                }
                refresh()
                if(result.getOrNull()==true){
                    if(LocalWirelessAdb.ready(epoch)){
                        discovery.stop()
                        discoveryStatus.text="Verified local ADB connection."
                        session.report("Wireless ADB: Ready — verified local shell. Shizuku is optional.")
                    }else updatePorts(discovered)
                }
            }
        }
    }
    override fun onStart(){
        super.onStart()
        if(::discovery.isInitialized&&allowed()&&!LocalWirelessAdb.ready(session.nativePermissionEpoch))discovery.start()
    }
    override fun onResume(){
        super.onResume();foreground=true
        if(!allowed()){finish();return}
        refresh();maybeAutomate()
        if(!openedSettings&&!LocalWirelessAdb.paired(session.nativePermissionEpoch)){
            openedSettings=true
            window.decorView.post{if(foreground&&!busy&&!isFinishing&&!isDestroyed)openSettings()}
        }
    }
    override fun onPause(){foreground=false;super.onPause()}
    override fun onStop(){
        if(::discovery.isInitialized)discovery.stop()
        discovered=AdbDiscoveredPorts()
        if(busy){taskCancel.set(true);busy=false;status.text="Setup paused. Return and use a fresh pairing code if required."}
        if(::code.isInitialized)code.text?.clear()
        super.onStop()
    }
    override fun onDestroy(){
        taskCancel.set(true);if(::discovery.isInitialized)discovery.stop()
        if(::code.isInitialized)code.text?.clear()
        worker.shutdownNow();super.onDestroy()
    }
}
