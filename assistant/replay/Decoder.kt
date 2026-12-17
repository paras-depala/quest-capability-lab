package dev.quest.assistant

// Simulate only the native speech engine. No headset, recordings or model weights.
internal object QuietNative {
    private var fast:QuietTranscript?=null
    private var full:QuietTranscript?=null
    private var confirm:QuietTranscript?=null
    val calls=mutableListOf<String>()
    fun reset(a:QuietTranscript?,b:QuietTranscript?,c:QuietTranscript?){
        calls.clear()
        fast=a;full=b;confirm=c
    }
    private fun emit(tag:String,pcm:ShortArray,m:FloatArray,t:QuietTranscript?):String?{
        calls.add(tag)
        check(pcm.size>=32000)
        t?:return null
        m[0]=t.confidence;m[1]=t.noSpeech
        return t.text
    }
    fun decodeFast(pcm:ShortArray,m:FloatArray,context:Int):String? {
        check(context==QuietDecoder.context(pcm.size))
        return emit("fast",pcm,m,fast)
    }
    fun decode(pcm:ShortArray,m:FloatArray,short:Boolean,decision:Boolean)=
        emit(if(decision)"decision" else if(short)"short" else "full",pcm,m,full)
    fun decodeTrack(pcm:ShortArray,m:FloatArray,context:Int):String? {
        check(context>QuietDecoder.context(pcm.size)&&context*320>=pcm.size)
        return emit("beam",pcm,m,confirm)
    }
}
