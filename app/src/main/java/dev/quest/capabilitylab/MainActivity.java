package dev.quest.capabilitylab;

import android.Manifest;
import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.hardware.camera2.CameraManager;
import android.media.*;
import android.net.*;
import android.os.*;
import android.provider.OpenableColumns;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.webkit.*;
import org.json.*;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Native Android panel: packaged assets only, no remote pages can reach the bridge. */
public final class MainActivity extends Activity {
    private static final String SCENE="com.oculus.permission.USE_SCENE", HEADSET_CAMERA="horizonos.permission.HEADSET_CAMERA";
    private static final int PERMISSION=11, EXPORT=12, OPEN=13, SPEECH=14;
    private static final String HOME="file:///android_asset/index.html";
    private WebView web;
    private volatile boolean resumed=false, destroyed=false;
    private String activeId, pendingPermission, exportData;
    private TextToSpeech tts;
    private boolean ttsReady=false;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private static JSONObject data(Object... pairs) {
        JSONObject j=new JSONObject();
        try {for(int i=0;i<pairs.length;i+=2) j.put((String)pairs[i],pairs[i+1]);}catch(JSONException e){throw new IllegalArgumentException(e);}
        return j;
    }
    @Override public void onCreate(Bundle state){
        super.onCreate(state);
        web=new WebView(this);
        WebSettings s=web.getSettings();s.setJavaScriptEnabled(true);s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);s.setAllowContentAccess(false);s.setAllowFileAccessFromFileURLs(false);
        s.setAllowUniversalAccessFromFileURLs(false);s.setBlockNetworkLoads(true);
        s.setJavaScriptCanOpenWindowsAutomatically(false);s.setSupportMultipleWindows(false);
        web.setWebViewClient(new WebViewClient(){
            @Override public boolean shouldOverrideUrlLoading(WebView v,WebResourceRequest r){return !HOME.equals(r.getUrl().toString());}
        });
        web.setWebChromeClient(new WebChromeClient(){@Override public void onPermissionRequest(PermissionRequest request){request.deny();}});
        web.addJavascriptInterface(new Bridge(),"QuestNative");
        setContentView(web);web.loadUrl(HOME);
    }
    private void js(String code){if(!destroyed&&web!=null)web.evaluateJavascript(code,null);}
    private void result(String id,String state,Object detail){runOnUiThread(()->js("window.nativeResult && window.nativeResult("+JSONObject.quote(id)+","+data("state",state,"detail",detail)+");"));}
    private void complete(String state,Object detail){String id=activeId;activeId=null;pendingPermission=null;exportData=null;if(id!=null)result(id,state,detail);}
    private boolean reserve(String id){if(activeId!=null){result(id,"UNTESTED","Another native operation is still in progress");return false;}activeId=id;return true;}
    private boolean granted(String p){return checkSelfPermission(p)==PackageManager.PERMISSION_GRANTED;}
    private void permission(String id,String p){
        if(granted(p)){result(id,"PASS",data("permission",p,"granted",true));return;}
        try {getPackageManager().getPermissionInfo(p,0);}catch(PackageManager.NameNotFoundException e){result(id,"RESTRICTED","Permission not exposed by OS: "+p);return;}
        if(!reserve(id))return;
        pendingPermission=p;
        try {requestPermissions(new String[]{p},PERMISSION);}catch(Exception e){complete("RESTRICTED",e.toString());}
    }
    @Override public void onRequestPermissionsResult(int code,String[] permissions,int[] grants){
        super.onRequestPermissionsResult(code,permissions,grants);
        if(code==PERMISSION&&activeId!=null&&pendingPermission!=null){boolean ok=granted(pendingPermission);complete(ok?"PASS":"RESTRICTED",data("permission",pendingPermission,"granted",ok,"scope","grant only, not feature access"));}
    }
    @Override protected void onResume(){super.onResume();resumed=true;js("window.nativeLifecycle && window.nativeLifecycle('resume')");}
    @Override protected void onPause(){resumed=false;if(tts!=null)tts.stop();js("window.nativeLifecycle && window.nativeLifecycle('pause')");super.onPause();}
    @Override protected void onDestroy(){destroyed=true;resumed=false;if(tts!=null){tts.stop();tts.shutdown();}if(web!=null){web.removeJavascriptInterface("QuestNative");web.destroy();web=null;}super.onDestroy();}
    private void launch(String id,Intent i){try{startActivity(i);result(id,"UNTESTED","Launch requested; confirm target is visible and return to Lab.");}catch(ActivityNotFoundException|SecurityException e){result(id,"RESTRICTED",e.toString());}}
    private void startExternal(String id,int code,Intent intent){try{startActivityForResult(intent,code);}catch(Exception e){complete("RESTRICTED",e.toString());}}
    private void probe(String id,String cmd,JSONObject payload){
        if(!resumed){result(id,"UNTESTED","Bring Lab into foreground first.");return;}
        try{switch(cmd){
            case "device":result(id,"PASS",data("manufacturer",Build.MANUFACTURER,"model",Build.MODEL,"androidRelease",Build.VERSION.RELEASE,"api",Build.VERSION.SDK_INT));break;
            case "network":{ConnectivityManager c=getSystemService(ConnectivityManager.class);Network n=c.getActiveNetwork();NetworkCapabilities caps=n==null?null:c.getNetworkCapabilities(n);result(id,"PASS",data("active",n!=null,"validated",caps!=null&&caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),"scope","OS-reported state only; no remote request"));break;}
            case "permissions":result(id,"PASS",data("microphone",granted(Manifest.permission.RECORD_AUDIO),"camera",granted(Manifest.permission.CAMERA),"headsetCamera",granted(HEADSET_CAMERA),"scene",granted(SCENE),"notifications",getSystemService(NotificationManager.class).areNotificationsEnabled()));break;
            case "micPermission":permission(id,Manifest.permission.RECORD_AUDIO);break;
            case "scenePermission":permission(id,SCENE);break;
            case "cameraPermission":permission(id,HEADSET_CAMERA);break;
            case "cameras":{CameraManager m=getSystemService(CameraManager.class);String[] ids=m.getCameraIdList();result(id,"UNTESTED",data("visibleCameraCount",ids.length,"headsetPermission",granted(HEADSET_CAMERA),"scope","enumeration only; no camera open or frames; verify whether any are passthrough cameras"));break;}
            case "micSignal":mic(id);break;
            case "speechSupport":{boolean ok=SpeechRecognizer.isRecognitionAvailable(this);result(id,ok?"PASS":"RESTRICTED",data("recognitionService",ok,"scope","availability only"));break;}
            case "speech":{new AlertDialog.Builder(this).setTitle("Speech recognition test").setMessage("The system speech service may send audio to its provider. Say only: Capability Lab test. No transcript will be retained by the Lab.").setNegativeButton("Cancel",(d,w)->result(id,"UNTESTED","Declined")).setPositiveButton("Continue",(d,w)->{if(reserve(id))startExternal(id,SPEECH,new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL,RecognizerIntent.LANGUAGE_MODEL_FREE_FORM).putExtra(RecognizerIntent.EXTRA_PROMPT,"Say: Capability Lab test").putExtra(RecognizerIntent.EXTRA_LANGUAGE,"en-GB"));}).show();break;}
            case "ttsSupport":case "tts":synthesis(id,cmd.equals("tts"));break;
            case "notifications":if(Build.VERSION.SDK_INT>=33)permission(id,Manifest.permission.POST_NOTIFICATIONS);else result(id,getSystemService(NotificationManager.class).areNotificationsEnabled()?"PASS":"RESTRICTED","OS notification setting");break;
            case "notify":{NotificationManager nm=getSystemService(NotificationManager.class);if(!nm.areNotificationsEnabled()){result(id,"RESTRICTED","Notifications disabled; request permission first.");break;}nm.createNotificationChannel(new NotificationChannel("lab-test","Capability Lab tests",NotificationManager.IMPORTANCE_DEFAULT));nm.notify(1,new Notification.Builder(this,"lab-test").setContentTitle("Capability Lab").setContentText("Explicitly requested test notification").setSmallIcon(android.R.drawable.ic_dialog_info).setAutoCancel(true).build());result(id,"UNTESTED","Notification submitted; confirm delivery in headset.");break;}
            case "launchChatGPT":launch(id,new Intent(Intent.ACTION_VIEW,Uri.parse("https://chatgpt.com/")));break;
            case "settings":launch(id,new Intent(Settings.ACTION_SETTINGS));break;
            case "clipboard":{ClipboardManager c=getSystemService(ClipboardManager.class);String marker="Quest capability test";c.setPrimaryClip(ClipData.newPlainText("Capability Lab",marker));ClipData got=c.getPrimaryClip();boolean ok=got!=null&&got.getItemCount()>0&&marker.contentEquals(got.getItemAt(0).coerceToText(this));result(id,ok?"PASS":"RESTRICTED","Disposable clipboard marker round trip; clipboard was replaced.");break;}
            case "export":{String value=payload.optString("data","");if(value.isEmpty()||value.length()>2_000_000){result(id,"UNTESTED","Invalid or oversized export");break;}if(reserve(id)){exportData=value;startExternal(id,EXPORT,new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/json").putExtra(Intent.EXTRA_TITLE,"quest-capability-evidence.json"));}break;}
            case "openFile":if(reserve(id))startExternal(id,OPEN,new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"));break;
            case "battery":{Intent b=registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));if(b==null){result(id,"RESTRICTED","Battery state unavailable");break;}int level=b.getIntExtra(BatteryManager.EXTRA_LEVEL,-1),scale=b.getIntExtra(BatteryManager.EXTRA_SCALE,-1),temp=b.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1);result(id,"PASS",data("percent",level>=0&&scale>0?100.0*level/scale:JSONObject.NULL,"temperatureC",temp==-1?JSONObject.NULL:temp/10.0,"plugged",b.getIntExtra(BatteryManager.EXTRA_PLUGGED,0)!=0));break;}
            case "memory":{Debug.MemoryInfo m=new Debug.MemoryInfo();Debug.getMemoryInfo(m);result(id,"PASS",data("processPssKiB",m.getTotalPss(),"javaHeapUsedBytes",Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory(),"scope","activity process, not necessarily WebView renderer"));break;}
            default:result(id,"RESTRICTED","Command not in native whitelist");
        }}catch(Exception e){if(id.equals(activeId))complete("UNTESTED",e.toString());else result(id,"UNTESTED",e.toString());}
    }
    private void mic(String id){
        if(!granted(Manifest.permission.RECORD_AUDIO)){result(id,"RESTRICTED","Grant microphone permission with B01 first.");return;}
        if(!reserve(id))return;
        new Thread(()->{AudioRecord r=null;String state="UNTESTED";Object detail;
            try{int rate=16000,min=AudioRecord.getMinBufferSize(rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT);if(min<=0)throw new IllegalStateException("Unsupported audio format");if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)!=PackageManager.PERMISSION_GRANTED)throw new SecurityException("Microphone permission denied or revoked");r=new AudioRecord(MediaRecorder.AudioSource.MIC,rate,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,Math.max(min,4096));if(r.getState()!=AudioRecord.STATE_INITIALIZED)throw new IllegalStateException("AudioRecord not initialized");r.startRecording();short[] samples=new short[512];long end=SystemClock.elapsedRealtime()+2200;double peak=0;int blocks=0;while(resumed&&!destroyed&&SystemClock.elapsedRealtime()<end){int n=r.read(samples,0,samples.length,AudioRecord.READ_NON_BLOCKING);if(n<0)throw new IllegalStateException("AudioRecord read error "+n);if(n>0){double sum=0;for(int i=0;i<n;i++){double x=samples[i]/32768.0;sum+=x*x;}peak=Math.max(peak,Math.sqrt(sum/n));blocks++;}else SystemClock.sleep(15);}Arrays.fill(samples,(short)0);detail=data("peakRms",peak,"blocks",blocks,"scope","short foreground capture; audio discarded; speak during probe and confirm response");}
            catch(SecurityException e){state="RESTRICTED";detail=e.toString();}catch(Exception e){detail=e.toString();}finally{if(r!=null){try{r.stop();}catch(Exception ignored){}r.release();}}
            final Object response=detail;final String outcome=state;runOnUiThread(()->{if(id.equals(activeId))complete(outcome,response);});
        },"lab-microphone").start();
    }
    private void synthesis(String id,boolean play){
        if(!reserve(id))return;
        if(ttsReady){speak(play);return;}
        if(tts!=null){tts.shutdown();tts=null;}
        tts=new TextToSpeech(this,status->ui.post(()->{if(destroyed||!id.equals(activeId))return;ttsReady=status==TextToSpeech.SUCCESS;if(ttsReady){tts.setLanguage(Locale.UK);speak(play);}else complete("RESTRICTED","TTS engine initialization failed");}));
        ui.postDelayed(()->{if(id.equals(activeId))complete("UNTESTED","TTS initialization timed out");},10000);
    }
    private void speak(boolean play){if(!play){complete("PASS","TTS engine initialized; playback not tested.");return;}int code=tts.speak("Capability Lab voice playback test",TextToSpeech.QUEUE_FLUSH,null,"lab-test");complete(code==TextToSpeech.SUCCESS?"UNTESTED":"RESTRICTED","Playback request status: "+code+". Listen and manually verify intelligibility.");}
    @Override protected void onActivityResult(int request,int response,Intent intent){super.onActivityResult(request,response,intent);if(activeId==null||request!=EXPORT&&request!=OPEN&&request!=SPEECH)return;if(response!=RESULT_OK||intent==null){complete("UNTESTED","Cancelled or no result");return;}
        try{if(request==SPEECH){ArrayList<String> values=intent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);boolean match=values!=null&&values.stream().anyMatch(v->v.toLowerCase(Locale.ROOT).replaceAll("[^a-z ]","").trim().equals("capability lab test"));complete(match?"PASS":"UNTESTED",data("alternatives",values==null?0:values.size(),"testPhraseMatched",match,"scope","transcript not retained"));return;}
            Uri uri=intent.getData();if(uri==null){complete("UNTESTED","No document selected");return;}
            if(request==EXPORT){try(OutputStream out=getContentResolver().openOutputStream(uri,"w")){if(out==null)throw new IllegalStateException("Cannot open export");out.write(exportData.getBytes(StandardCharsets.UTF_8));}complete("UNTESTED","Evidence written; inspect exported file manually.");}
            else{long size=-1;try(Cursor c=getContentResolver().query(uri,new String[]{OpenableColumns.SIZE},null,null,null)){if(c!=null&&c.moveToFirst()&&!c.isNull(0))size=c.getLong(0);}complete("PASS",data("size",size,"mimeType",getContentResolver().getType(uri),"scope","user-selected document metadata only"));}
        }catch(Exception e){complete("UNTESTED",e.toString());}
    }
    private final class Bridge {
        private boolean allowedKey(String k){return "quest.capability.lab.v1".equals(k)||"ruleDraft".equals(k)||"capability.test.marker".equals(k);}
        @JavascriptInterface public String load(String k){return allowedKey(k)?getPreferences(MODE_PRIVATE).getString(k,null):null;}
        @JavascriptInterface public void save(String k,String v){if(allowedKey(k)&&v!=null&&v.length()<=2_000_000)getPreferences(MODE_PRIVATE).edit().putString(k,v).apply();}
        @JavascriptInterface public void remove(String k){if(allowedKey(k))getPreferences(MODE_PRIVATE).edit().remove(k).apply();}
        @JavascriptInterface public void run(String id,String cmd,String payload){if(id==null||!id.matches("[0-9]{1,10}")||cmd==null||payload==null||payload.length()>2_100_000)return;runOnUiThread(()->{try{probe(id,cmd,new JSONObject(payload));}catch(Exception e){result(id,"UNTESTED",e.toString());}});}
    }
}
