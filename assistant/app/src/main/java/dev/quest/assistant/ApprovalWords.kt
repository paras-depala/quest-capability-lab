package dev.quest.assistant

import java.util.Locale

/** Never use substring matching or an LLM to decide whether a person consented. */
internal enum class VoiceDecision { APPROVE, DENY, CANCEL, STOP, REPEAT }

internal object ApprovalWords {
    private fun word(text:String):VoiceDecision?=when(text.trim().lowercase(Locale.ROOT).trimEnd('.','!','?').trim()){
        "approve","i approve","i approve this action","approve it","approve this","approve this action","yes approve","yes, approve"->VoiceDecision.APPROVE
        "deny","i deny","deny it","no deny","no, deny"->VoiceDecision.DENY
        "cancel"->VoiceDecision.CANCEL
        "stop","abort"->VoiceDecision.STOP
        "repeat"->VoiceDecision.REPEAT
        else->null
    }
    fun decisionPhrase(text:String)=word(text) in setOf(VoiceDecision.APPROVE,VoiceDecision.DENY)

    fun rejection(value:QuietTranscript?):String = when {
        value==null -> "No words detected."
        value.noSpeech>.55f -> "Too little speech detected."
        word(value.text)==null -> "Decision words did not match."
        else -> "Recognition uncertain."
    }
    fun local(value:QuietTranscript?):VoiceDecision?{
        if(value==null)return null
        AbortWords.recognized(value)?.let{return VoiceDecision.STOP}
        if(!value.confidence.isFinite()||!value.noSpeech.isFinite()||value.confidence>1f||value.noSpeech<0f)return null
        val decision=word(value.text)?:return null
        val minimum=if(decision==VoiceDecision.APPROVE).65f else .45f
        val maxNoSpeech=if(decision==VoiceDecision.APPROVE).55f else .75f
        if(value.confidence<minimum||value.noSpeech>maxNoSpeech)return null
        return decision
    }
    fun parse(hypotheses:List<String>,confidence:FloatArray?):VoiceDecision?{
        if(hypotheses.isEmpty())return null
        val decision=word(hypotheses.first()) ?: return null
        if(hypotheses.any{word(it)!=decision})return null
        val score=confidence?.firstOrNull()
        if(score!=null&&(!score.isFinite()||(score>=0f&&score<0.80f)))return null
        // Some platform recognizers provide no confidence. Only accept unanimous
        // exact final hypotheses in that case; no partial transcript ever approves.
        return decision
    }
}
