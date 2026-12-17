#include <jni.h>
#include <whisper.h>
#include <algorithm>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

namespace {
std::mutex mutex;
whisper_context *model=nullptr;
void quiet_log(enum ggml_log_level, const char *, void *) {}
jstring utf8_string(JNIEnv *env,const std::string &s) {
    jbyteArray bytes=env->NewByteArray(static_cast<jsize>(s.size()));
    if (!bytes) return nullptr;
    env->SetByteArrayRegion(bytes,0,static_cast<jsize>(s.size()),reinterpret_cast<const jbyte*>(s.data()));
    jclass cls=env->FindClass("java/lang/String");
    if (!cls) return nullptr;
    jmethodID ctor=env->GetMethodID(cls,"<init>","([BLjava/lang/String;)V");
    if (!ctor) return nullptr;
    jstring charset=env->NewStringUTF("UTF-8");
    if (!charset) return nullptr;
    jstring out=static_cast<jstring>(env->NewObject(cls,ctor,bytes,charset));
    env->DeleteLocalRef(bytes);env->DeleteLocalRef(charset);env->DeleteLocalRef(cls);
    return out;
}
}

extern "C" JNIEXPORT jboolean JNICALL
Java_dev_quest_assistant_QuietNative_prepare(JNIEnv *env,jobject,jstring path) {
    if (!path) return JNI_FALSE;
    std::lock_guard<std::mutex> guard(mutex);
    if (model) return JNI_TRUE;
    const char *p=env->GetStringUTFChars(path,nullptr);
    if (!p) return JNI_FALSE;
    try {
        whisper_log_set(quiet_log,nullptr);
        auto params=whisper_context_default_params();
        params.use_gpu=false;
        params.flash_attn=false;
        model=whisper_init_from_file_with_params(p,params);
    } catch (...) {
        model=nullptr;
    }
    env->ReleaseStringUTFChars(path,p);
    return model?JNI_TRUE:JNI_FALSE;
}
static jstring transcribe(JNIEnv *env,jshortArray pcm,jfloatArray metrics,bool short_command,bool decision,int context) {
    if (!pcm||!metrics||env->GetArrayLength(metrics)<2) return nullptr;
    const jsize n=env->GetArrayLength(pcm);
    if(n<32000||n>480000) return nullptr;
    std::lock_guard<std::mutex> guard(mutex);
    if (!model) return nullptr;
    try {
        std::vector<jshort> shorts(n);
        env->GetShortArrayRegion(pcm,0,n,shorts.data());
        if(env->ExceptionCheck())return nullptr;
        std::vector<float> audio(n);
        for(jsize i=0;i<n;i++)audio[i]=shorts[i]/32768.0f;
        std::fill(shorts.begin(),shorts.end(),0);
        // For decisions or a second track decode search several unprompted
        // transcripts. Never restrict the vocabulary or force a command to fit.
        auto p=whisper_full_default_params(decision ? WHISPER_SAMPLING_BEAM_SEARCH : WHISPER_SAMPLING_GREEDY);
        if(decision)p.beam_search.beam_size=3;
        // One encoder position per 20 ms. Never crop any recorded speech.
        if(context && (context < (n+319)/320 || context>whisper_n_audio_ctx(model)))return nullptr;
        p.audio_ctx=context;
        p.n_threads=4;
        p.language="en";
        p.translate=false;
        p.no_context=true;
        p.no_timestamps=true;
        p.single_segment=false;
        p.print_progress=false;
        p.print_realtime=false;
        p.print_special=false;
        p.print_timestamps=false;
        p.suppress_blank=true;
        p.suppress_nst=true;
        p.temperature=0.0f;
        p.temperature_inc=0.0f;
        // Short commands can otherwise fail the normal dictation gate.
        // Exact-word and action-specific confidence checks still run in Kotlin.
        p.no_speech_thold=short_command?0.70f:0.45f;
        p.logprob_thold=short_command?-1.1f:-0.7f;
        const int rc=whisper_full(model,p,audio.data(),n);
        std::fill(audio.begin(),audio.end(),0.0f);
        if(rc!=0)return nullptr;
        std::string text;
        double sum=0.0;
        int count=0;
        float no_speech=0.0f;
        for(int i=0;i<whisper_full_n_segments(model);i++){
            const char *seg=whisper_full_get_segment_text(model,i);
            if(seg)text+=seg;
            no_speech=std::max(no_speech,whisper_full_get_segment_no_speech_prob(model,i));
            for(int j=0;j<whisper_full_n_tokens(model,i);j++){
                if(whisper_full_get_token_id(model,i,j)>=whisper_token_eot(model))continue;
                float probability=whisper_full_get_token_p(model,i,j);
                if(!std::isfinite(probability)||probability<=0)return nullptr;
                sum+=std::log(std::min(1.0f,probability));count++;
            }
        }
        if(count==0||text.empty()||text.size()>16000)return nullptr;
        jfloat values[2]={static_cast<jfloat>(std::exp(sum/count)),no_speech};
        env->SetFloatArrayRegion(metrics,0,2,values);
        return utf8_string(env,text);
    }catch(...){return nullptr;}
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decode(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jboolean short_command,jboolean decision) {
    return transcribe(env,pcm,metrics,short_command,decision,0);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodeTrack(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context) {
    if(!pcm||env->GetArrayLength(pcm)>64000||context!=512)return nullptr;
    return transcribe(env,pcm,metrics,true,true,context);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodeFast(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context) {
    return transcribe(env,pcm,metrics,false,false,context);
}
