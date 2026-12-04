package dev.quest.assistant

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.roundToInt

/** Consent-based single-frame capture; no always-on recording or network access. */
class VisionCaptureService:Service(){
    companion object{
        const val ACTION_CAPTURE="dev.quest.assistant.VISION_CAPTURE"
        const val ACTION_STOP="dev.quest.assistant.VISION_STOP"
        const val EXTRA_TICKET="ticket"
        const val EXTRA_CONSENT="consent"
        const val CHANNEL="quest_vision"
        private const val NOTIFICATION=418
    }
    private val ui=Handler(Looper.getMainLooper())
    private var projection:MediaProjection?=null
    private var display:VirtualDisplay?=null
    private var reader:ImageReader?=null
    private var ticket=-1L
    private var finished=false
    private var started=false
    private var earliest=0L
    private val timeout=Runnable{finish("No readable frame was returned by Horizon OS. Try selecting the target app or display again.")}
    private val callback=object:MediaProjection.Callback(){
        override fun onStop(){finish("Android stopped screen sharing before a frame was captured.")}
        override fun onCapturedContentResize(width:Int,height:Int){
            if(finished||display==null||width<=0||height<=0)return
            val (w,h)=size(width,height)
            if(reader?.width==w&&reader?.height==h)return
            try{
                val previous=reader
                val next=newReader(w,h)
                reader=next
                display?.resize(w,h,resources.displayMetrics.densityDpi.coerceAtLeast(1))
                display?.setSurface(next.surface)
                previous?.close()
                earliest=maxOf(earliest,SystemClock.elapsedRealtime()+500)
            }catch(_:Exception){finish("Horizon OS did not allow the captured display to be resized.")}
        }
    }
    override fun onBind(intent:Intent?):IBinder?=null
    override fun onStartCommand(intent:Intent?,flags:Int,startId:Int):Int {
        if(intent?.action==ACTION_STOP){finish("Screen capture stopped.");return START_NOT_STICKY}
        if(started)return START_NOT_STICKY
        started=true
        ticket=intent?.getLongExtra(EXTRA_TICKET,-1L)?:-1L
        val consent=intent?.getParcelableExtra(EXTRA_CONSENT,Intent::class.java)
        if(intent?.action!=ACTION_CAPTURE||consent==null||!VisionCapture.active(ticket)){
            finish("Screen capture consent expired or was cancelled.");return START_NOT_STICKY
        }
        try{
            val nm=getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL,"Quest screen capture",NotificationManager.IMPORTANCE_LOW))
            val cancel=PendingIntent.getService(this,0,Intent(this,VisionCaptureService::class.java).setAction(ACTION_STOP),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val notification=Notification.Builder(this,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_camera).setContentTitle("Quest Assistant — screen capture")
                .setContentText("One local image; review before sending.").setOngoing(true)
                .addAction(Notification.Action.Builder(android.R.drawable.ic_menu_close_clear_cancel,"Stop",cancel).build()).build()
            startForeground(NOTIFICATION,notification,ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            val manager=getSystemService(MediaProjectionManager::class.java)
            val session=requireNotNull(manager.getMediaProjection(Activity.RESULT_OK,consent))
            projection=session
            session.registerCallback(callback,ui)
            val metrics=resources.displayMetrics
            val (w,h)=size(metrics.widthPixels.coerceAtLeast(1),metrics.heightPixels.coerceAtLeast(1))
            earliest=SystemClock.elapsedRealtime()+2_000L
            val images=newReader(w,h);reader=images
            display=requireNotNull(session.createVirtualDisplay("Quest Assistant still",w,h,
                metrics.densityDpi.coerceAtLeast(1),DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                images.surface,null,ui))
            ui.postDelayed(timeout,15_000L)
        }catch(_:Exception){finish("Screen capture could not start. Horizon OS may not expose MediaProjection for this view.")}
        return START_NOT_STICKY
    }
    private fun size(w:Int,h:Int):Pair<Int,Int>{
        val scale=minOf(1.0,1280.0/maxOf(w,h))
        return Pair((w*scale).roundToInt().coerceAtLeast(1),(h*scale).roundToInt().coerceAtLeast(1))
    }
    private fun newReader(w:Int,h:Int):ImageReader=ImageReader.newInstance(w,h,PixelFormat.RGBA_8888,2).apply{
        setOnImageAvailableListener({source->
            if(finished||source!==reader)return@setOnImageAvailableListener
            if(!VisionCapture.active(ticket)){finish("Screen capture cancelled or session changed.");return@setOnImageAvailableListener}
            try{
                val image=source.acquireLatestImage()?:return@setOnImageAvailableListener
                val jpeg=image.use{if(SystemClock.elapsedRealtime()>=earliest)encode(it) else null}
                if(jpeg!=null){
                    val accepted=VisionCapture.complete(ticket,jpeg)
                    finish(if(accepted)null else "Screen capture was discarded.")
                }
            }catch(_:Exception){finish("Horizon OS returned a screen frame that could not be decoded.")}
        },ui)
    }
    private fun encode(image:Image):ByteArray? {
        val w=image.width;val h=image.height
        require(w in 1..1280&&h in 1..1280)
        val plane=image.planes.single()
        require(plane.pixelStride==4&&plane.rowStride>=w*4)
        val pixels=ByteBuffer.allocate(w*h*4)
        val source=plane.buffer.duplicate()
        val base=source.position()
        for(y in 0 until h){
            val from=base+y*plane.rowStride
            val row=source.duplicate()
            require(from+w*4<=row.limit())
            row.position(from);row.limit(from+w*4);pixels.put(row)
        }
        pixels.flip()
        val bmp=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
        try{
            bmp.copyPixelsFromBuffer(pixels)
            for(quality in listOf(82,65,45)){
                val bytes=ByteArrayOutputStream().use{out->
                    if(!bmp.compress(Bitmap.CompressFormat.JPEG,quality,out))return null
                    out.toByteArray()
                }
                if(VisionInput.valid(bytes))return bytes
                bytes.fill(0)
            }
            return null
        }finally{bmp.recycle();pixels.array().fill(0)}
    }
    private fun release(){
        ui.removeCallbacks(timeout)
        val vd=display;display=null;runCatching{vd?.release()}
        val images=reader;reader=null;runCatching{images?.close()}
        val mp=projection;projection=null
        runCatching{mp?.unregisterCallback(callback)};runCatching{mp?.stop()}
    }
    private fun finish(error:String?){
        if(finished)return
        finished=true;release()
        if(error!=null)VisionCapture.fail(ticket,error)
        stopForeground(STOP_FOREGROUND_REMOVE);stopSelf()
    }
    override fun onDestroy(){
        if(!finished){finished=true;release();VisionCapture.fail(ticket,"Screen capture stopped.")}
        super.onDestroy()
    }
}
