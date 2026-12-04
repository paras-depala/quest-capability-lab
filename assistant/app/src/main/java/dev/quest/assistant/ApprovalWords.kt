package dev.quest.assistant

import java.util.Locale

/** Never use substring matching or an LLM to decide whether a person consented. */
internal enum class VoiceDecision { APPROVE, DENY, CANCEL, STOP, REPEAT }

internal object ApprovalWords {
    private fun word(text:String):VoiceDecision?=when(text.trim().lowercase(Locale.ROOT).trimEnd('.','!','?').trim()){
        "approve"->VoiceDecision.APPROVE
        "deny"->VoiceDecision.DENY
        "cancel"->VoiceDecision.CANCEL
        "stop"->VoiceDecision.STOP
        "repeat"->VoiceDecision.REPEAT
        else->null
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
