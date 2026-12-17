#include <jni.h>
#include <sched.h>
#include <whisper.h>
#include <algorithm>
#include <atomic>
#include <cmath>
#include <mutex>
#include <string>
#include <vector>

namespace {
// GGML synchronizes all workers at each barrier. In the immersive room
// Horizon restricts the app to at most three CPUs shared with the renderer.
// Re-read the calling thread's allowed set for each pass, never change it.
constexpr int workers_for(int cpus) {
    return cpus == 1 ? 1 : (cpus == 2 || cpus == 3) ? 2 : 4;
}
static_assert(workers_for(1) == 1 && workers_for(2) == 2 && workers_for(3) == 2);
static_assert(workers_for(0) == 4 && workers_for(4) == 4 && workers_for(6) == 4);
int decode_workers() {
    cpu_set_t cpus{};
    return workers_for(sched_getaffinity(0, sizeof(cpus), &cpus) == 0 ? CPU_COUNT(&cpus) : 0);
}
thread_local int last_workers = 0;
std::mutex mutex;
whisper_context *model=nullptr;

// Only speculative Stremio jobs have a positive ticket. The microphone owner
// invalidates a preview when speech continues, even if inference has started.
// Never take the model mutex in the cancellation path.
std::atomic<jlong> cancelled_preview{0};
constexpr int short_token_limit=48;
struct DecodeGuard {
    jlong preview;
    std::atomic<bool> limited{false};
    explicit DecodeGuard(jlong id):preview(id) {}
    bool cancelled() const {
        return preview>0 && preview<=cancelled_preview.load();
    }
};
bool abort_decode(void *opaque) {
    auto &job=*static_cast<DecodeGuard *>(opaque);
    return job.cancelled() || job.limited.load();
}
// max_tokens alone returns a plausible *prefix*. Discard the entire pass
// when a decoder reaches the limit, including any apparent command.
void observe_length(whisper_context *,whisper_state *,const whisper_token_data *,int n,float *,void *opaque) {
    if(n>=short_token_limit)static_cast<DecodeGuard *>(opaque)->limited.store(true);
}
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

// Debug timing reads this on the same worker, independent of queued turns.
extern "C" JNIEXPORT jint JNICALL
Java_dev_quest_assistant_QuietNative_lastWorkers(JNIEnv *,jobject) {
    return last_workers;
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
static jstring transcribe(JNIEnv *env,jshortArray pcm,jfloatArray metrics,bool short_command,bool decision,int context,jlong preview=0) {
    if (!pcm||!metrics||env->GetArrayLength(metrics)<2) return nullptr;
    const jsize n=env->GetArrayLength(pcm);
    if(n<32000||n>480000) return nullptr;
    std::lock_guard<std::mutex> guard(mutex);
    DecodeGuard job(preview);
    if (!model || job.cancelled()) return nullptr;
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
        // Four seconds of speech should never consume 48 model tokens.
        // Do not crop longer speech or apply a vocabulary or language hint.
        if(n<=64000) {
            p.max_tokens=short_token_limit;
            p.logits_filter_callback=observe_length;
            p.logits_filter_callback_user_data=&job;
        }
        if(preview>0) {
            p.abort_callback=abort_decode;
            p.abort_callback_user_data=&job;
        }
        p.audio_ctx=context;
        last_workers=decode_workers();
        p.n_threads=last_workers;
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
        if(job.cancelled())return nullptr;
        if(job.limited.load()){
            if(env->GetArrayLength(metrics)>=3){
                const jfloat limited=1.0f;
                env->SetFloatArrayRegion(metrics,2,1,&limited);
            }
            return nullptr;
        }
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

extern "C" JNIEXPORT void JNICALL
Java_dev_quest_assistant_QuietNative_cancelPreview(JNIEnv *,jobject,jlong ticket) {
    jlong last=cancelled_preview.load();
    while(last<ticket && !cancelled_preview.compare_exchange_weak(last,ticket)) {}
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodePreview(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context,jlong ticket) {
    if(ticket<=0 || context<=0)return nullptr;
    return transcribe(env,pcm,metrics,false,false,context,ticket);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodeTrack(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context) {
    if(!pcm||env->GetArrayLength(pcm)>64000||context!=512)return nullptr;
    return transcribe(env,pcm,metrics,true,true,context);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodeSearch(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context) {
    if(!pcm||env->GetArrayLength(pcm)>64000||context!=512)return nullptr;
    return transcribe(env,pcm,metrics,true,false,context);
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_QuietNative_decodeFast(JNIEnv *env,jobject,jshortArray pcm,jfloatArray metrics,jint context) {
    return transcribe(env,pcm,metrics,false,false,context);
}
