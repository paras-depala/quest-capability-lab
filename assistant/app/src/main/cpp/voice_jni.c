#include <jni.h>
#include <string.h>
#include "flite.h"
#include "cst_error.h"

extern cst_voice *register_cmu_us_slt(const char *dir);

// Called on the single speech worker. Flite has global voice and error state.
static cst_voice *local_voice(void) {
    static cst_voice *voice;
    if (!voice) {
        flite_init();
        voice = register_cmu_us_slt(NULL);
    }
    return voice;
}

JNIEXPORT jshortArray JNICALL
Java_dev_quest_assistant_BundledSynth_render(JNIEnv *env, jobject self, jstring input) {
    (void)self;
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
    cst_voice *voice=local_voice();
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

// Flite's text-analysis pipeline stops after lexical insertion. Use its English
// numbers, dictionary and letter-to-sound rules without generating an SLT wave.
extern cst_utterance *utt_synth_text2segs(cst_utterance *u);

JNIEXPORT jstring JNICALL
Java_dev_quest_assistant_BundledSynth_phones(JNIEnv *env, jobject self, jstring input) {
    (void)self;
    if (!input) return NULL;
    int n = (*env)->GetStringUTFLength(env, input);
    if (n < 1 || n > 240) return NULL;
    char text[241] = {0};
    (*env)->GetStringUTFRegion(env, input, 0, (*env)->GetStringLength(env, input), text);
    if ((*env)->ExceptionCheck(env)) return NULL;
    for (int i = 0; i < n; i++) if (text[i] < 32 || text[i] > 126) return NULL;

    jmp_buf handler;
    if (setjmp(handler)) {
        cst_errjmp = NULL;
        return NULL;
    }
    cst_errjmp = &handler;
    cst_voice *v = local_voice();
    if (!v) { cst_errjmp = NULL; return NULL; }
    cst_utterance *u = new_utterance();
    utt_set_input_text(u, text);
    u = flite_do_synth(u, v, utt_synth_text2segs);
    if (!u) { cst_errjmp = NULL; return NULL; }

    char buffer[8192] = {0};
    size_t pos = 0;
    jstring result = NULL;
    cst_relation *words = utt_relation(u, "SylStructure");
    for (const cst_item *word = words ? relation_head(words) : NULL; word; word = item_next(word)) {
        for (const cst_item *syl = item_daughter(word); syl; syl = item_next(syl)) {
            int stressed = item_feat_present(syl,"stress") && !strcmp(item_feat_string(syl,"stress"),"1");
            for (const cst_item *seg = item_daughter(syl); seg; seg = item_next(seg)) {
                const char *name = item_name(seg);
                if (!name || !*name || strlen(name) > 8 || pos + 12 >= sizeof(buffer)) goto cleanup;
                for (; *name; ++name) buffer[pos++] = *name;
                if (stressed) buffer[pos++] = '1';
                buffer[pos++] = ' ';
            }
        }
        if (pos + 4 >= sizeof(buffer)) goto cleanup;
        const cst_item *child = item_as(word,"Token");
        const cst_item *token = child ? item_parent(child) : NULL;
        if (token && !item_next(child) && item_feat_present(token,"punc")) {
            const char *p = strpbrk(item_feat_string(token,"punc"), ",.?!:;");
            if (p) buffer[pos++] = *p;
        }
        buffer[pos++] = '|';
    }
    if (pos) result = (*env)->NewStringUTF(env, buffer);
cleanup:
    delete_utterance(u);
    cst_errjmp = NULL;
    return result;
}
