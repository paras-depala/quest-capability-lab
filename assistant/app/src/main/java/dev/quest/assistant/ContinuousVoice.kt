package dev.quest.assistant

/** Local gate before conversation, tools, history or network. Never use recognition
 * confidence as proof of speaker identity. Media speech is treated as untrusted. */
internal object ContinuousVoice {
    private val request = Regex("""^(?:(?:hey |okay )?rosie |please |can you |could you |would you |i want to |i d like to |i wanna |let s |just |now )*(?:play|watch|put on|start playing|search|find|select|choose|go back|rewind|skip|jump|show me|pause|resume|next episode|switch to|try|open|close stremio|it s buffering|its buffering|it is buffering|it s still buffering|still buffering|the video is buffering|this is buffering|drop to|lower the quality)\b""")
    private val incidental = Regex("""^(?:thank you(?: for watching)?|thanks(?: for watching)?|subscribe|like and subscribe|you|music|applause|silence|subtitles|bye|goodbye)$""")
    private val addressed = Regex("""^(?:hey )?rosie\b""")
    fun playing(context:android.content.Context):Boolean {
        val audio=context.getSystemService(android.media.AudioManager::class.java)
        if(!audio.isMusicActive)return false
        // On Quest the idle system mixer can keep the game channel active even on a silent search page.
        val configs=runCatching{audio.activePlaybackConfigurations}.getOrNull()?:return true
        return configs.isEmpty()||configs.any{c->
            c.audioAttributes.usage!=android.media.AudioAttributes.USAGE_GAME||
                c.audioAttributes.contentType!=android.media.AudioAttributes.CONTENT_TYPE_UNKNOWN
        }
    }
    // A lower score is sufficient only for an explicit local player operation.
    // Never elevate this transcript's general confidence or forward it to chat.
    fun localPlayer(v:QuietTranscript?):MediaConversation.Step? {
        if(v==null||v.confidence !in .45f..1f||v.noSpeech !in 0f..0.35f||
            v.text.length !in 1..100||v.usableForControl())return null
        val text=clean(v.text)
        if(RoutineControls.mediaAction(text))return null
        val step=MediaConversation.parse(text)?:return null
        return when(step){
            is MediaConversation.Control->step
            is MediaConversation.Pick->step.takeIf{it.back&&it.index==null}
            is PlayerCommand->when(step.op){
                PlayerOp.SHOW,PlayerOp.LIST,PlayerOp.CURRENT,PlayerOp.RESUME,
                PlayerOp.BACK,PlayerOp.RETURN,PlayerOp.UP,PlayerOp.DOWN->step
                PlayerOp.OPEN->step.takeUnless{MediaRules.normalized(text) in
                    setOf("audio","voice","voices","dub","soundtrack")}
                PlayerOp.SET,PlayerOp.ASK->language(v,allowPickerChoice=true)
                else->null
            }
            else->null
        }
    }
    fun localScope(armed:PlaybackTarget?,current:PlaybackTarget?,answer:PlayerCommand?)=
        armed?.packageName=="com.stremio.twod"&&armed.app==MediaApp.STREMIO&&armed==current&&answer==null

    // A spoken interruption belongs to the player present when we start listening.
    // A continuous recorder can outlive many windows, so bind each queued clip
    // separately. All callbacks run on the main thread.
    class TurnPlayers(armed:PlaybackTarget?){
        var target=armed
            private set
        private val queued=linkedMapOf<Long,PlaybackTarget?>()
        private var missing=false
        // The headset can keep the same microphone open while the wearer
        // brings up YouTube with the icon. Bind at the start of this utterance.
        fun beginTurn(current:PlaybackTarget?){
            if(PlayerWindowRequest.youtube(target)||PlayerWindowRequest.youtube(current))target=current
        }
        fun queue(id:Long,player:PlaybackTarget?){
            if(queued.size>=3)queued.remove(queued.keys.first())
            queued[id]=player
        }
        fun select(id:Long){
            missing=id !in queued
            target=queued.remove(id)
        }
        fun stale(value:QuietTranscript?,current:PlaybackTarget?,answer:(String)->Boolean={false}):Boolean {
            if(value==null||(!missing&&target==current)||AbortWords.recognized(value)!=null)return false
            val text=clean(value.text)
            if(PlayerWindowRequest.parse(text)!=null||YouTubeBrowse.standalone(text)!=null||
                PlayerWindowRequest.focused(text,current)!=null||
                PlayerWindowRequest.focused(text,target)!=null||value.recoveredTrack!=null||resumeWords(value)||answer(text))return true
            // Include model-assisted follow-ups, but leave independent requests
            // such as an explicit YouTube search, Status or a new chat alone.
            return when(val step=MediaConversation.parse(text)?:MediaConversation.proposal(text)?.second){
                is MediaConversation.Search->step.contextual||step.closeStremio
                null->"next episode" in MediaRules.normalized(text)&&MediaRules.parse(text)?.episode==EpisodeSelection.Next
                else->true
            }
        }
    }

    // Confidence describes the decoder, not the reason a turn was dropped.
    // Return only closed categories, never the transcript or a proposed action.
    enum class Rejection { EMPTY, METRICS, SCORE, LENGTH, INCIDENTAL, DECISION, ABORT, ECHO, MEDIA }
    fun accept(value:QuietTranscript?,media:Boolean,followUp:Boolean,previous:String,stremio:Boolean=false)=
        rejection(value,media,followUp,previous,stremio)==null

    fun rejection(value:QuietTranscript?,media:Boolean,followUp:Boolean,previous:String,stremio:Boolean=false):Rejection? {
        if(value==null)return Rejection.EMPTY
        if(value.confidence !in 0f..1f||value.noSpeech !in 0f..1f)return Rejection.METRICS
        if(stremio&&localPlayer(value)!=null)
            return if(previous.isNotEmpty()&&VoiceTurnRouter.echo(value.text,previous))Rejection.ECHO else null
        val headset=QuestCommand.parse(value.text)!=null
        val direct=RoutineControls.mediaAction(value.text)||SpeechMode.command(value.text)!=null
        if(!direct&&!headset&&!value.usableForPrompt())return Rejection.SCORE
        val words=MediaRules.normalized(value.text)
        if(words.isEmpty())return Rejection.EMPTY
        if(words.length>500)return Rejection.LENGTH
        if(incidental.matches(words)&&!(stremio&&words=="subtitles"&&value.usableForControl()&&value.noSpeech<=.35f))
            return Rejection.INCIDENTAL
        if(ApprovalWords.decisionPhrase(value.text))return Rejection.DECISION
        if(AbortWords.command(value.text)!=null)return Rejection.ABORT
        if(previous.isNotEmpty()&&VoiceTurnRouter.echo(value.text,previous))return Rejection.ECHO
        if(direct)return if(RoutineControls.clear(value,media))null else Rejection.SCORE
        if(headset)return if(QuestControl.spoken(value,media)!=null)null else Rejection.SCORE
        if(QuestSettingsTool.pages(value.text).isNotEmpty())
            return if(QuestControl.settingsPrompt(value,media))null else Rejection.SCORE
        if(MediaConversation.searchOnly(value.text))return null
        if(media){
            if(!value.usableForControl()||value.noSpeech>.35f)return Rejection.SCORE
            if(!request.containsMatchIn(words)&&!addressed.containsMatchIn(words)&&!followUp&&
                MediaConversation.parse(value.text)==null&&MediaConversation.proposal(value.text)==null)return Rejection.MEDIA
        }
        return if(value.usableForControl()||(!media&&value.confidence>=.65f&&!request.containsMatchIn(words)))null else Rejection.SCORE
    }
    // Only after a verified pause in the same player. Never send these short
    // contextual alternatives to an app or apply them to a different window.
    fun resumeWords(v:QuietTranscript?):Boolean {
        if(v==null)return false
        val words=MediaRules.normalized(clean(v.text)).removePrefix("please ").removeSuffix(" please")
        return MediaConversation.control(v.text)==PlaybackControl.RESUME||words in setOf("resume","resume playback","resume video","resume the video","resume media",
            "résumé","résume","resumé","re sume","continue playback","continue playing","keep playing")
    }
    fun resumeMatch(v:QuietTranscript?)=v!=null&&resumeWords(v)&&v.confidence in .55f..1f&&v.noSpeech in 0f..0.55f
    // Read-only and local. A short battery check must not need a longer utterance
    // or end up in conversation just because a player has audio focus.
    fun statusRequest(v:QuietTranscript?):Boolean {
        if(v==null||!v.usableForPrompt()||v.confidence !in .55f..1f||v.noSpeech !in 0f..0.55f)return false
        val words=MediaRules.normalized(clean(v.text)).removePrefix("please ").removeSuffix(" please")
        return words in setOf("status","status status","assistant status","battery status","battery level",
            "what s my battery level","what is my battery level","what s the battery level","are you listening")
    }
    fun retryLocalStatus(v:QuietTranscript?):Boolean {
        if(v==null||statusRequest(v)||AbortWords.command(v.text)!=null||ApprovalWords.decisionPhrase(v.text))return false
        val words=MediaRules.normalized(v.text)
        return words.matches(Regex("[a-z]{3,14}"))&&!incidental.matches(words)&&
            !request.containsMatchIn(words)&&!addressed.containsMatchIn(words)&&
            !resumeWords(v)&&MediaConversation.control(v.text)==null&&
            words !in setOf("battery","no","deny","cancel","abort","sleep","yes","never","back","not")
    }
    // The alternate decode can only produce a read-only battery response.
    fun recoverStatus(first:QuietTranscript?,second:QuietTranscript?)=
        if(second!=null&&second.usableForControl()&&second.noSpeech<=.35f&&statusRequest(second))second else first

    fun briefAllowed(v:QuietTranscript?,paused:Boolean,stremio:Boolean=false,youtube:Boolean=false):Boolean {
        if(youtube&&v!=null&&RoutineControls.clear(v,true)&&YouTubeBrowse.parse(v.text,focused=true)!=null)return true
        if(RoutineControls.retain(v,true)||QuestControl.spoken(v,media=true)!=null)return true
        if(stremio&&v!=null&&v.noSpeech in 0f..0.35f&&v.confidence in .45f..1f){
            // A menu can pause playback before a verified paused target exists.
            // Keep the same short commands at either recognition score.
            val step=if(v.usableForControl())MediaConversation.parse(clean(v.text)) else localPlayer(v)
            if(step is MediaConversation.Control||step is MediaConversation.Pick&&step.back&&step.index==null||
                step is PlayerCommand&&step.op in setOf(PlayerOp.BACK,PlayerOp.RETURN,PlayerOp.SHOW,PlayerOp.OPEN,PlayerOp.RESUME))return true
        }
        if(statusRequest(v))return true
        if(AbortWords.recognized(v)!=null)return true
        if(paused&&resumeMatch(v))return true
        if(v!=null&&v.usableForControl()&&v.noSpeech in 0f..0.35f&&PlayerWords.parse(v.text)?.op in setOf(PlayerOp.SHOW,PlayerOp.OPEN,PlayerOp.RESUME))return true
        return v!=null&&v.usableForControl()&&v.noSpeech in 0f..0.35f&&
            MediaConversation.control(v.text)==if(paused)PlaybackControl.RESUME else PlaybackControl.PAUSE
    }
    // Never spend a third native pass on a stale clip when a newer turn is waiting.
    fun recoveryBudget(age:Long,queued:Boolean,fallback:Boolean,pass:Retry?=null):Boolean {
        // A short 512-frame check can still fit after a cold full fallback.
        // Never delay a newer turn for a third decode or extend the owner deadline.
        val cutoff=if(trackCheck(pass))6500L else 4500L
        return age in 0L..9500L&&(!fallback||!queued&&age<cutoff)
    }
    fun finishEarly(value:QuietTranscript?,paused:Boolean):Boolean {
        if(value==null)return false
        if(statusRequest(value)||paused&&resumeMatch(value))return true
        return value.usableForPrompt()&&value.confidence in .70f..1f&&value.noSpeech in 0f..0.35f&&
            MediaConversation.searchOnly(value.text)
    }
    enum class Retry { STATUS, PAUSED, PICKER, LANGUAGE, SEARCH }

    // An early weak match is only a candidate for a second, independent decode.
    // It must never become a command without confirmation by the local decoder.
    fun retainPreview(value:QuietTranscript?,paused:Boolean,stremio:Boolean,samples:Int)=
        finishEarly(value,paused)||stremio&&samples in 32_000..64_000&&
            (localPlayer(value)!=null||trackRetry(value)!=null)

    private fun language(v:QuietTranscript?,allowPickerChoice:Boolean=false):PlayerCommand?{
        if(v==null||v.confidence !in 0f..1f||v.noSpeech !in 0f..0.70f)return null
        val step=PlayerWords.parse(v.text)?:return null
        val track=step.track?:return null
        val words=MediaRules.normalized(v.text)
        // Two-letter ISO codes include ordinary speech such as "no" and "it".
        if(track.code in words.split(" ")||"turn off" in words)return null
        return step.takeIf{(it.op==PlayerOp.SET&&it.kind!=null||allowPickerChoice&&it.op==PlayerOp.ASK)&&it.other==null&&
            track.code !in setOf("on","off","original")}
    }
    private fun trackRetry(v:QuietTranscript?):Retry?=when{
        retryPicker(v)->Retry.PICKER
        v!=null&&(!v.usableForControl()||v.noSpeech>.35f)&&language(v)!=null->Retry.LANGUAGE
        else->null
    }
    fun trackCheck(pass:Retry?)=pass==Retry.PICKER||pass==Retry.LANGUAGE
    fun recoveryInScope(v:QuietTranscript,armed:PlaybackTarget?,current:PlaybackTarget?,
                        clarification:PlayerCommand?):Boolean {
        val wanted=v.recoveredTrack?:return false
        return localScope(armed,current,clarification)&&MediaConversation.parse(clean(v.text))==wanted
    }
    fun retryMode(first:QuietTranscript?,stremio:Boolean,samples:Int,paused:Boolean,brief:Boolean,statusBudget:Boolean):Retry?{
        // Neither a local request nor an unsafe rendition of one should be
        // reinterpreted as a status check, resume, search or player selection.
        if(first!=null&&(SpeechMode.command(first.text)!=null||RoutineControls.mediaAction(first.text)||
            QuestCommand.parse(first.text)!=null||QuestSettingsTool.pages(first.text).isNotEmpty()))return null
        if(stremio&&samples<=64_000){
            if(localPlayer(first)!=null||clearPicker(first))return null
            trackRetry(first)?.let{return it.takeUnless{brief&&it==Retry.LANGUAGE}}
        }
        return when{
            paused->if(retryPaused(first))Retry.PAUSED else null
            statusBudget&&retryLocalStatus(first)->Retry.STATUS
            !brief&&needsSearchRetry(first)->Retry.SEARCH
            else->null
        }
    }
    fun resolveRetry(pass:Retry,first:QuietTranscript?,second:QuietTranscript?)=when(pass){
        Retry.STATUS->recoverStatus(first,second)
        Retry.PAUSED->recoverPaused(first,second)
        Retry.PICKER->recoverPicker(first,second)
        Retry.LANGUAGE->when{
            AbortWords.recognized(second)!=null->second
            second!=null&&second.usableForControl()&&second.noSpeech in 0f..0.35f&&
                trackRetry(first)==Retry.LANGUAGE&&language(first)==language(second)->second
            else->null
        }
        Retry.SEARCH->recover(first,second)
    }
    // Recovery may show a named picker only when two independent passes agree.
    // Never grant a track change, Back, exit, selection or agent action here.
    private fun picker(v:QuietTranscript?):TrackKind?{
        if(v==null||!v.confidence.isFinite()||!v.noSpeech.isFinite())return null
        val step=PlayerWords.parse(v.text)?:return null
        return step.kind.takeIf{step.op==PlayerOp.OPEN}
    }
    fun clearPicker(v:QuietTranscript?)=v!=null&&v.usableForControl()&&v.noSpeech in 0f..0.35f&&
        v.confidence in 0.80f..1f&&picker(v)!=null
    fun retryPicker(v:QuietTranscript?)=v!=null&&v.confidence in 0f..1f&&v.noSpeech in 0f..0.70f&&
        picker(v)!=null&&!clearPicker(v)
    fun recoverPicker(first:QuietTranscript?,second:QuietTranscript?):QuietTranscript?{
        if(AbortWords.recognized(second)!=null)return second
        return if(retryPicker(first)&&clearPicker(second)&&picker(first)==picker(second))second else null
    }
    fun retryPaused(v:QuietTranscript?)=needsSearchRetry(v)||v!=null&&
        (MediaRules.normalized(v.text).isBlank()||resumeWords(v)&&!resumeMatch(v))
    fun recoverPaused(first:QuietTranscript?,second:QuietTranscript?):QuietTranscript?{
        if(!retryPaused(first))return first
        if(AbortWords.recognized(second)!=null||resumeMatch(second)&&second?.usableForControl()==true)return second
        return recover(first,second)
    }
    fun kind(v:QuietTranscript?):String=when{
        v==null->"empty"
        AbortWords.recognized(v)!=null->"stop"
        resumeWords(v)->if(resumeMatch(v))"resume_word" else "weak_resume"
        MediaRules.normalized(v.text).isBlank()->"nonverbal"
        !v.usableForPrompt()->"unclear"
        incidental.matches(MediaRules.normalized(v.text))->"incidental"
        MediaConversation.searchOnly(v.text)->"search"
        v.usableForControl()->"control_score"
        else->"conversation_score"
    }
    fun needsSearchRetry(value:QuietTranscript?)=kind(value) in setOf("empty","unclear","incidental","nonverbal")
    fun recover(first:QuietTranscript?,second:QuietTranscript?):QuietTranscript?{
        if(!needsSearchRetry(first)||second==null)return first
        if(AbortWords.recognized(second)!=null)return second
        return if(second.usableForPrompt()&&MediaConversation.searchOnly(second.text))second else first
    }
    fun clean(text:String) = text.trim().replace(Regex("""^(?:hey\s+)?rosie[,\s:]+""",RegexOption.IGNORE_CASE),"").trim()
}
