package dev.quest.assistant

// Simulate only the native speech engine. No headset, recordings or model weights.
internal object QuietNative {
    private var fast:QuietTranscript?=null
    private var full:QuietTranscript?=null
    private var confirm:QuietTranscript?=null
    val calls=mutableListOf<String>()
    var onPreview:((Long)->Unit)?=null
    var cancelled=0L
    var wide:QuietTranscript?=null
    var limited=false
    fun reset(a:QuietTranscript?,b:QuietTranscript?,c:QuietTranscript?){
        calls.clear();limited=false;onPreview=null
        fast=a;full=b;confirm=c;wide=null
    }
    private fun emit(tag:String,pcm:ShortArray,m:FloatArray,t:QuietTranscript?):String?{
        calls.add(tag)
        check(pcm.size>=32000)
        t?:return null
        m[0]=t.confidence;m[1]=t.noSpeech
        return t.text
    }
    fun cancelPreview(ticket:Long){check(ticket>0);cancelled=maxOf(cancelled,ticket)}
    fun decodePreview(pcm:ShortArray,m:FloatArray,context:Int,ticket:Long):String? {
        check(ticket>cancelled)
        onPreview?.invoke(ticket)
        return decodeFast(pcm,m,context)
    }
    fun decodeFast(pcm:ShortArray,m:FloatArray,context:Int):String? {
        if(context==448&&pcm.size<=64000)return emit("wide",pcm,m,wide)
        check(context==QuietDecoder.context(pcm.size))
        if(limited)m[2]=1f
        return emit("fast",pcm,m,fast)
    }
    fun decode(pcm:ShortArray,m:FloatArray,short:Boolean,decision:Boolean)=
        emit(if(decision)"decision" else if(short)"short" else "full",pcm,m,full)
    fun decodeSearch(pcm:ShortArray,m:FloatArray,context:Int):String? {
        check(context==512&&pcm.size<=64000)
        return emit("search",pcm,m,full)
    }
    fun decodeTrack(pcm:ShortArray,m:FloatArray,context:Int):String? {
        check(context>QuietDecoder.context(pcm.size)&&context*320>=pcm.size)
        return emit("beam",pcm,m,confirm)
    }
}
