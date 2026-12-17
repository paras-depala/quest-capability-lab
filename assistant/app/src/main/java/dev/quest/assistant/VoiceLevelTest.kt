package dev.quest.assistant

import android.app.Activity
import android.app.AlertDialog
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.widget.TextView
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Visible, one-shot speaker leakage comparison. No commands, focus requests or volume changes. */
internal class VoiceLevelTest(
    private val activity: Activity,
    private val allowed: () -> Boolean,
    private val register: (AlertDialog) -> Unit,
    private val stopped: (Boolean) -> Unit,
    private val finished: (String) -> Unit
) : PracticeSession {
    private val ui=Handler(Looper.getMainLooper())
    private val manager=requireNotNull(activity.getSystemService(AudioManager::class.java))
    private val stream=AudioManager.STREAM_MUSIC
    private val display=TextView(activity).apply {
        textSize=19f
        val pad=(20*resources.displayMetrics.density).toInt()
        setPadding(pad,pad,pad,pad)
    }
    private val dialog=AlertDialog.Builder(activity).setTitle("Mic test")
        .setView(display).setPositiveButton("Start test",null).setNegativeButton("Cancel",null).create()
    private val cancelled=AtomicBoolean()
    private val decoder=Executors.newSingleThreadExecutor { r -> Thread(r,"quest-level-test") }
    private val runId=SystemClock.elapsedRealtime()
    private var capture:QuietSpeechCapture?=null
    private var started=false
    private var complete=false
    private var status="Mic test cancelled. Settings unchanged."
    private val maxima=IntArray(3)
    private var emptyInput=false
    private val matches=IntArray(3)
    private val playbackLock=Any()
    private var speaker:AudioTrack?=null

    private fun active()=!cancelled.get()&&dialog.isShowing&&allowed()&&
        dialog.window?.decorView?.hasWindowFocus()==true

    override fun show() {
        display.text="Volume "+manager.getStreamVolume(stream)+" / "+manager.getStreamMaxVolume(stream)+" · About one minute. Pause other audio. Choose a comfortable volume now and keep it fixed.\n\n"+
            "1. Stay quiet during four clips.\n2. Read each phrase when you see Speak.\n3. Repeat over the same clips.\n\n"+
            "The microphone is used locally. Only numbers are logged. No player actions. Use Cancel to stop."
        dialog.setOnDismissListener { close() }
        dialog.show()
        register(dialog)
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if(started||!active())return@setOnClickListener
            started=true
            it.isEnabled=false
            display.text="Getting ready. Stay quiet for the first four clips."
            val volume=manager.getStreamVolume(stream)
            if(volume==0||manager.isStreamMute(stream)) { fail("Media is muted.");return@setOnClickListener }
            ui.postDelayed({if(!complete)fail("Test timed out.")},100_000)
            OfflineSpeech.testDialogue(VoiceLevelRounds.dialogue) { clips ->
                if(!active()){close();return@testDialogue}
                if(clips.size!=4||clips.any{it.size<4000}){fail("Test audio unavailable.");return@testDialogue}
                capture=QuietSpeechCapture(activity.applicationContext,ready={},result={},
                    failure={fail("Check microphone access and try again.")},
                    mediaNearby=true,requireUnsilenced=true,
                    levelTest={rec,alternate,echo->measure(rec,alternate,echo,volume,clips)})
                    .also{it.start()}
            }
        }
        fun watch() {
            if(cancelled.get())return
            if(!active()){close();return}
            ui.postDelayed({watch()},120)
        }
        ui.postDelayed({watch()},400)
    }

    private fun fail(detail:String) {
        if(cancelled.get())return
        status="Mic test ended. $detail"
        close()
    }

    override fun close() {
        if(!cancelled.compareAndSet(false,true))return
        ui.removeCallbacksAndMessages(null)
        synchronized(playbackLock){speaker?.let { runCatching { it.pause() } }}
        capture?.stop()
        // Pending tasks still run their finally blocks to clear their short PCM buffers.
        decoder.shutdown()
        if(started&&!complete)Log.i("QuestLevels","cancel run=$runId")
        dialog.dismiss()
        finished(status)
    }

    private fun prompt(text:String) {
        ui.post { if(active())display.text=text }
    }

    private fun prepareTrack(data:ShortArray):AudioTrack {
        val count=minOf(data.size,48_000)
        val track=AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(16_000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(count*2).build()
        try {
            check(track.write(data,0,count)==count)
            return track
        }catch(e:Exception){track.release();throw e}
    }

    // Runs on the existing recorder worker. Keep the same recorder and AEC session for
    // quiet and mixed windows. Drain during prompts so they cannot shift the next trial.
    private fun measure(rec:AudioRecord,alternate:Boolean,echo:Boolean,volume:Int,clips:List<ShortArray>) {
        val frame=ShortArray(QuietEndpoint.FRAME_SAMPLES)
        var outputRoute:Int?=null
        var inputRoute:Int?=null
        var problem="Microphone or playback unavailable."
        fun checkInput() {
            if(manager.isMicrophoneMute||rec.activeRecordingConfiguration?.isClientSilenced==true){
                problem="Microphone muted.";error("muted")
            }
            val route=rec.routedDevice?.type
            if(manager.getStreamVolume(stream)!=volume||manager.isStreamMute(stream)||
                    (inputRoute!=null&&route!=inputRoute)){
                problem="Volume or route changed. Keep them fixed.";error("route")
            }
            inputRoute=route
        }
        fun read() {
            check(!cancelled.get())
            check(rec.read(frame,0,frame.size,AudioRecord.READ_BLOCKING)==frame.size)
        }
        try {
            repeat(20){read()}
            checkInput()
            val source=rec.activeRecordingConfiguration?.audioSource?:rec.audioSource
            Log.i("QuestLevels","begin run=$runId volume=$volume max="+manager.getStreamMaxVolume(stream)+
                " source=$source echo="+(if(echo)1 else 0)+" route="+(inputRoute?:-1)+" alternate="+(if(alternate)1 else 0))
            for((phase,stage) in VoiceLevelRounds.stages.withIndex()){
                for((index,phrase) in VoiceLevelRounds.prompts.withIndex()){
                    val trial=index+1
                    val part=listOf("1 / 3    Media only","2 / 3    Voice only","3 / 3    Voice over media")[phase]
                    val header="$part     ·     $trial of 4\n\n"
                    prompt(header+if(phase==0)"Stay quiet" else "Get ready…")
                    val track=if(phase==1)null else prepareTrack(clips[index])
                    val stats=VoiceLevelStats(alternate)
                    val pcm=ShortArray(frame.size*VoiceLevelRounds.FRAMES)
                    var queued=false
                    try {
                        repeat(if(index==0)100 else 45){read();if(it%20==0)checkInput()}
                        checkInput()
                        if(track!=null)synchronized(playbackLock){
                            check(!cancelled.get())
                            speaker=track
                            track.play()
                        }
                        prompt(header+if(phase==0)"Listening to the clip. Stay quiet." else "Speak now\n$phrase")
                        var played=0
                        repeat(VoiceLevelRounds.FRAMES){ i ->
                            read()
                            stats.add(frame)
                            frame.copyInto(pcm,i*frame.size)
                            if(i%10==9){
                                checkInput()
                                if(track!=null){
                                    played=maxOf(played,track.playbackHeadPosition)
                                    track.routedDevice?.type?.let { route ->
                                        if(outputRoute!=null&&route!=outputRoute){
                                            problem="Output route changed.";error("route")
                                        }
                                        outputRoute=route
                                    }
                                }
                            }
                        }
                        checkInput()
                        if(track!=null&&played<minOf(clips[index].size,48_000)*8/10){
                            problem="The test dialogue did not play.";error("playback")
                        }
                        // AEC can suppress an entire clip. Keep the zero reading clearly flagged.
                        if(stats.nonzero==0)ui.post { emptyInput=true }
                        val summary=stats.summary()
                        val level=stats.sustained60
                        decoder.execute { analyse(phase,stage,index,pcm,summary,level) }
                        queued=true
                    }finally{
                        if(!queued)pcm.fill(0)
                        synchronized(playbackLock){speaker=null}
                        track?.release()
                    }
                }
            }
            prompt("Microphone test finished. Checking results locally…")
            decoder.execute { ui.post { if(active())finish() else close() } }
        }catch(_:Exception){
            ui.post { fail(problem) }
        }finally{frame.fill(0)}
    }

    private fun analyse(phase:Int,stage:String,index:Int,pcm:ShortArray,summary:String,level:Int) {
        try {
            if(cancelled.get())return
            val value=if(pcm.all{it.toInt()==0})null else QuietDecoder.levelSample(pcm,cancelled::get)
            if(cancelled.get())return
            val abort=AbortWords.recognized(value)
            if(abort!=null){
                ui.post{if(!cancelled.get()){close();stopped(abort.verb=="mute")}}
                return
            }
            val reading=VoiceLevelRounds.grade(index,value)
            ui.post {
                if(!active()){close();return@post}
                maxima[phase]=maxOf(maxima[phase],level)
                if(reading.match&&reading.score>=45&&reading.silence<=35)matches[phase]++
                Log.i("QuestLevels","sample run=$runId stage=$stage trial="+(index+1)+" "+summary+" "+reading.log())
            }
        }catch(_:Exception){ui.post{fail("Local recognition failed.")}}
        catch(_:LinkageError){ui.post{fail("Local recognition unavailable.")}}
        finally{pcm.fill(0)}
    }

    private fun finish() {
        complete=true
        Log.i("QuestLevels","end run=$runId")
        status="Mic test complete. Settings unchanged."
        display.text="Highest sustained mic level (60 ms)\n\nMedia only    "+maxima[0]+
            "\nVoice only    "+maxima[1]+"\nBoth together    "+maxima[2]+
            "\n\nPrompt matches at 45%\nVoice    "+matches[1]+"/4      Both    "+matches[2]+
            "/4\n\n"+if(emptyInput)"Some windows had zero input. Inconclusive." else "No commands sent. Settings unchanged."
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).text="Done"
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).visibility=android.view.View.GONE
    }
}
