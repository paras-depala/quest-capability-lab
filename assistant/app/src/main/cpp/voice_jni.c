#include <jni.h>
#include <string.h>
#include "flite.h"
#include "cst_error.h"

extern cst_voice *register_cmu_us_slt(const char *dir);

// Called on the single speech worker. Flite has global voice and error state.
JNIEXPORT jshortArray JNICALL
Java_dev_quest_assistant_BundledSynth_render(JNIEnv *env, jobject self, jstring input) {
    (void)self;
    static cst_voice *voice;
    if (!input) return NULL;
    int size = (*env)->GetStringUTFLength(env, input);
    if (size <= 0 || size > 240) return NULL;
    char text[241] = {0};
    (*env)->GetStringUTFRegion(env, input, 0, (*env)->GetStringLength(env, input), text);
    if ((*env)->ExceptionCheck(env)) return NULL;
    for (int i = 0; i < size; ++i) if (text[i] < 32 || text[i] > 126) return NULL;
    jmp_buf handler;
    if (setjmp(handler)) {
        cst_errjmp = NULL;
        return NULL;
    }
    cst_errjmp = &handler;
    if (!voice) {
        flite_init();
        voice = register_cmu_us_slt(NULL);
    }
    cst_wave *wave = voice ? flite_text_to_wave(text, voice) : NULL;
    jshortArray result = NULL;
    if (wave) {
        if (wave->num_channels == 1 && wave->sample_rate == 16000 && wave->num_samples > 0 &&
            wave->num_samples <= 16000 * 60 && wave->samples) {
            result = (*env)->NewShortArray(env, wave->num_samples);
            if (result) (*env)->SetShortArrayRegion(env, result, 0, wave->num_samples, wave->samples);
        }
        delete_wave(wave);
    }
    cst_errjmp = NULL;
    return result;
}
