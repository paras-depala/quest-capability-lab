package dev.quest.assistant

/** The same prompts as the USB jobs, through the real gates with a player present.
 * These are supplied transcripts. No Android calls, input events or microphone. */
internal fun questScenarios() {
    scenario("room avatar selection during conversation and after a full window") {
        val room = RoomSelection()
        room.focus(true)
        val inScene = checkNotNull(room.ticket())
        check(room.choose(inScene, "Chat", 100L, 1_000L))
        val spoken = QuietTranscript("Switch to Work", .97f, .01f)
        val turn = VoiceTurnRouter.route(spoken, modal = false, busy = false, conversation = true)
        check(turn == VoiceTurn.Control(UiSpeech("click", "Work avatar")))
        check(room.choose(inScene, "Work", 500L, 1_000L))
        check(room.choose(inScene, "Chat", 750L, 1_000L))
        check(room.reactionAt("Chat") == 100L)

        // A queued pick from before opening the full window cannot fire on return.
        room.focus(false)
        check(room.ticket() == null)
        room.focus(true)
        check(!room.choose(inScene, "Work", 2_500L, 1_000L))
        check(room.reactionAt("Work") == 500L)
        check(room.choose(checkNotNull(room.ticket()), "Work", 2_600L, 1_000L))
        check(room.reactionAt("Work") == 2_600L)
        check(effects.isEmpty())
    }
    scenario("room chat with a draft, avatar change and a single spoken reply") {
        val room = RoomVoiceState()
        val replies = ReplySpeech()
        val draft = RoomDraft()
        replies.publish()
        room.update(true, false, "first", replies.serial)
        check(!room.claim(replies.serial, true, replies::claim))
        check(room.localMic(true, true))
        val messages = mutableListOf<String>()
        for (text in listOf("Tell me about the moon", "Switch to work", "And its gravity")) {
            val turn = VoiceTurnRouter.route(QuietTranscript(text,.93f,.01f), false, false, true)
            when (turn) {
                is VoiceTurn.Control -> check(turn.command == UiSpeech("click", "Work avatar"))
                is VoiceTurn.Prompt -> {
                    messages += turn.text
                    replies.publish()
                    room.update(true, false, "first", replies.serial)
                    check(room.claim(replies.serial, true, replies::claim))
                    check(!room.claim(replies.serial, true, replies::claim))
                    check(!draft.completed("private draft", replies.serial))
                }
                else -> error("Lost a room turn")
            }
        }
        check(messages == listOf("Tell me about the moon", "And its gravity"))
        check(effects.isEmpty())
    }
    scenario("room XR loss, silence, panel handoff, interruption and revocation") {
        val room = RoomVoiceState()
        val replies = ReplySpeech()
        room.update(true,false,"thread",0)
        val token = room.generation
        room.update(false,false,"thread",0)
        check(!room.localMic(true,true))
        replies.publish()
        room.update(true,false,"thread",1)
        check(room.generation != token && !room.claim(1,true,replies::claim))
        room.update(true,true,"thread",1)
        check(!room.localMic(true,true))
        replies.publish()
        check(!room.claim(2,true,replies::claim) && replies.claim(2))
        room.update(true,false,"thread",2)
        check(!room.localMic(true,false) && !room.localMic(false,true))
        check(VoiceTurnRouter.route(null,false,false,true) is VoiceTurn.Ignored)
        for ((text, verb) in listOf("Stop speaking" to "stop", "Cancel" to "stop", "Stop listening" to "mute")) {
            val turn = VoiceTurnRouter.route(QuietTranscript(text,.91f,.1f),false,true,true,true)
            check(turn == VoiceTurn.Control(UiSpeech(verb)))
        }
        check(effects.isEmpty())
    }
    scenario("foreground routing across room and window") {
        for (phrase in listOf("Bring up Stremio 2D", "Open YouTube", "Launch Netflix", "Open history", "Open tools")) {
            val voice = VoiceTurnRouter.route(QuietTranscript(phrase, .95f, .02f), false, false, true)
            val expected = when (val request = ForegroundRequest.resolve(phrase)) {
                is ForegroundRequest.Launch -> request.request.command()
                is ForegroundRequest.Navigate -> request.command
                else -> error("Missed local launch")
            }
            check(voice == VoiceTurn.Control(expected))
        }
        check(ForegroundRequest.resolve("Pause") == ForegroundRequest.Follow(MediaConversation.Control(PlaybackControl.PAUSE)))
        // This replay intentionally fails on unmocked catalogue access. A
        // pending choice must resolve before the general media-title lookup.
        val selected = MediaRequest(MediaApp.STREMIO, "Sample", true, false)
        check(ForegroundRequest.resolve("The newer one", movie = { selected }) ==
            ForegroundRequest.Media(selected))
        check(ForegroundRequest.resolve("Open YouTube", review = true) == ForegroundRequest.Unclear)
        check(effects.isEmpty())
    }
    scenario("close during playback survives short capture and stays local") {
        for ((phrase, app) in listOf("Close the YouTube app" to MediaApp.YOUTUBE,
            "Close Stremio" to MediaApp.STREMIO, "Close Stremio 2D" to MediaApp.STREMIO)) {
            val v = QuietTranscript(phrase, .45f, .10f)
            check(QuietDecoder.retain(v, 32_000, false, false, true, true))
            check(ContinuousVoice.briefAllowed(v, false))
            check(ContinuousVoice.accept(v, true, false, ""))
            check(VoiceTurnRouter.route(v, false, false, false, media = true) == VoiceTurn.Prompt(phrase))
            check(ForegroundRequest.resolve(phrase) == ForegroundRequest.Window(PlayerAppClose(app)))
            check(!ContinuousVoice.accept(v, true, false, "You can say $phrase"))
            check(!ContinuousVoice.accept(v.copy(confidence = .44f), true, false, ""))
        }
        check(effects.isEmpty())
    }
    scenario("Rosie panel and room keep repeated link selections local") {
        val player=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),101)
        val turn=ContinuousVoice.TurnPlayers(null)
        val v=QuietTranscript("Select the second link.",.45f,.1f)
        check(PlayerWindowRequest.listChoice(v.text,null)==YouTubeBrowse.Play(2))
        check(PlayerWindowRequest.listChoice("scroll down",null)==null)
        check(PlayerWindowRequest.listChoice(v.text,PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",1))==null)
        repeat(2){
            turn.beginTurn(player)
            turn.queue(it.toLong(),player)
            turn.select(it.toLong())
            check(!turn.stale(v,player))
            val cmd=checkNotNull(PlayerWindowRequest.listChoice(v.text,player))
            check(ForegroundRequest.resolve(v.text,browse=cmd)==ForegroundRequest.Window(YouTubeBrowse.Play(2)))
            check(ContinuousVoice.briefAllowed(v,false,youtube=true))
            check(turn.stale(v,player.copy(windowId=201)))
            check(turn.stale(v,null))
        }
        check(effects.isEmpty())
    }
    scenario("YouTube manually selected pre-roll waits for an actual Skip control") {
        val player=listOf(YouTubeUi.Node(viewClass="android.widget.FrameLayout"),
            YouTubeUi.Node(parent=0,viewClass="android.view.ViewGroup"),
            YouTubeUi.Node(parent=0,viewClass="android.view.ViewGroup",id="player_ui_container",
                labels=listOf("Video player"),clickable=true))
        val gate=YouTubeAdGate()
        gate.session(77)
        for(i in 6 downTo 1){
            val countdown=YouTubeUi(player+YouTubeUi.Node(parent=2,labels=listOf("Skip in $i")))
            check(countdown.adPlayer()&&countdown.skipControl(null)==null)
        }
        val ready=YouTubeUi(player+YouTubeUi.Node(parent=2,id="skip_ad_button_container",clickable=true)+
            YouTubeUi.Node(parent=3,labels=listOf("Skip"))+YouTubeUi.Node(parent=3,labels=listOf("Skip ad")))
        check(ready.adPlayer()&&ready.skipControl(null)==3)
        check(gate.canAttempt(101))
        gate.attempt(101)
        check(!gate.canAttempt(101,true))
        gate.content(101)
        gate.stop()
        check(!gate.canAttempt(101))
        val spoken=QuietTranscript("Skip the ad",.45f,.1f)
        check(VoiceTurnRouter.route(spoken,false,false,true,media=true)==VoiceTurn.Prompt(spoken.text))
        check(ForegroundRequest.resolve(spoken.text)==ForegroundRequest.Window(YouTubeSkipAd))
        check(ContinuousVoice.briefAllowed(spoken,false))
        check(!ContinuousVoice.briefAllowed(spoken.copy(confidence=.44f),false))
        check(effects.isEmpty())
    }
    scenario("YouTube six visible results after an unverified query") {
        val player=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),37)
        val query="Seaside walks"
        val list=YouTubeUi.Node(collection=true,id="results_recycler_view",scrollable=true)
        val field=YouTubeUi.Node(id="search_input_field",editable=true,labels=listOf(query))
        val tiles=(6 downTo 1).map{i->
            val x=(i-1)%3*110
            val y=(i-1)/3*60
            YouTubeUi.Node(parent=0,clickable=true,bounds=YouTubeUi.Bounds(x,y,x+100,y+50),
                labels=listOf("Coast $i - 1:02 - Example - 1K views - today - Play video"))
        }
        val view=YouTubeUi(listOf(list,field)+tiles)
        check(!view.searchMatches(query))
        val page=checkNotNull(view.browse())
        check(page.results&&page.videos.size==6)
        val clip=QuietTranscript("Select the first video.",.45f,.15f)
        val command=checkNotNull(PlayerWindowRequest.focused(clip.text,player))
        check(ContinuousVoice.briefAllowed(clip,false,youtube=true))
        check(QuietDecoder.retain(clip,32000,false,false,false,true,youtube=true))
        check(ForegroundRequest.resolve(clip.text,browse=command)==ForegroundRequest.Window(command))
        check(command.choose(page)==YouTubeBrowse.Choice.Ready(7,"Coast 1"))
        check(YouTubeBrowse.Play(7).choose(page) is YouTubeBrowse.Choice.Missing)
        check(YouTubeBrowse.Play(1,YouTubeBrowse.Surface.HOME).choose(page) is YouTubeBrowse.Choice.Missing)
        check(effects.isEmpty())
    }
    scenario("YouTube Home by icon or voice scroll then choose the current second card") {
        val player=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),38)
        val home=YouTubeUi.Node(collection=true,id="home_feed",scrollable=true)
        fun row(index:Int,y:Int)=YouTubeUi.Node(parent=0,clickable=true,bounds=YouTubeUi.Bounds(0,y,100,y+80),
            labels=listOf("Nature $index - 4:18 - Example - 32 views - yesterday - Play video"))
        fun page(first:Int)=checkNotNull(YouTubeUi(listOf(home,row(first,0),row(first+1,90),row(first+2,180))).browse())
        val first=page(1)
        val next=page(2)
        check(!first.results&&first!=next)
        for((words,down) in listOf("Scroll down" to true,"Scroll up" to false)){
            val cmd=checkNotNull(PlayerWindowRequest.focused(words,player))
            check(cmd==YouTubeBrowse.Scroll(down))
            check(cmd.choose(first)==YouTubeBrowse.Choice.Ready(0))
            check(if(down)next.movedFrom(first,down) else first.movedFrom(next,down))
            check(cmd.inSidebar()==YouTubeSidebar.Scroll(down))
        }
        val pick=checkNotNull(PlayerWindowRequest.focused("Play the 2nd video",player))
        check(pick.choose(next)==YouTubeBrowse.Choice.Ready(2,"Nature 3"))
        check(pick.choose(first)!=pick.choose(next))
        check(effects.isEmpty())
    }
    scenario("YouTube list controls keep focus and the media score boundary") {
        val player=PlaybackTarget(MediaApp.YOUTUBE,MediaApp.YOUTUBE.packages.first(),38)
        val other=PlaybackTarget(MediaApp.STREMIO,"com.stremio.twod",39)
        for(words in listOf("Scroll down","Scroll up","Select the first video","Play video number 4")){
            val turn=ContinuousVoice.TurnPlayers(player)
            val clip=QuietTranscript(words,.45f,.15f)
            check(!turn.stale(clip,player))
            check(turn.stale(clip,other)&&turn.stale(clip,null)&&turn.stale(clip,player.copy(windowId=40)))
            check(PlayerWindowRequest.focused(words,other)==null)
            check(ContinuousVoice.briefAllowed(clip,false,youtube=true))
            check(!ContinuousVoice.briefAllowed(clip.copy(confidence=.44f),false,youtube=true))
            check(!ContinuousVoice.briefAllowed(clip.copy(noSpeech=.36f),false,youtube=true))
        }
        check(YouTubeBrowse.Scroll(true,YouTubeBrowse.Surface.HOME).inSidebar()==null)
        check(YouTubeBrowse.Play(1,YouTubeBrowse.Surface.RESULTS).inSidebar()==null)
        check(effects.isEmpty())
    }
    scenario("sidebar selection cannot cross a window or become a search result") {
        val player = PlaybackTarget(MediaApp.YOUTUBE, MediaApp.YOUTUBE.packages.first(), 101)
        for ((phrase, action) in listOf("Close the sidebar" to YouTubeSidebar.Close,
            "Play the first video in the sidebar" to YouTubeSidebar.Play(1),
            "Play the 3rd video in the sidebar" to YouTubeSidebar.Play(3),
            "Scroll down in the YouTube sidebar" to YouTubeSidebar.Scroll(true))) {
            val turn = ContinuousVoice.TurnPlayers(player)
            val v = QuietTranscript(phrase, .62f, .08f)
            turn.queue(1, player)
            turn.select(1)
            check(!turn.stale(v, player))
            check(turn.stale(v, player.copy(windowId = 103)))
            check(ContinuousVoice.accept(v, true, false, ""))
            check(ForegroundRequest.resolve(phrase) == ForegroundRequest.Window(action))
            check(VoiceTurnRouter.route(v, false, true, false) is VoiceTurn.Ignored)
        }
        check(effects.isEmpty())
    }
    scenario("room low confidence player command stays bound to one window") {
        val target = PlaybackTarget(MediaApp.STREMIO, "com.stremio.twod", 31)
        val spoken = QuietTranscript("Open subtitles",.45f,.02f)
        check(ForegroundTurns.player(spoken,target,target){ null } != null)
        check(ForegroundTurns.player(spoken.copy(confidence=.449f),target,target){ null } == null)
        check(ForegroundTurns.player(spoken,target,target.copy(windowId=32)){ null } == null)
        check(ForegroundTurns.player(spoken,null,null){ null } == null)
        check(ForegroundTurns.player(spoken.copy(text="Write a poem"),target,target){ null } == null)
        check(effects.isEmpty())
    }
    val routes = listOf(
        "Open Quest settings", "Open Wi-Fi settings", "Open Bluetooth settings",
        "Open display settings", "Open sound settings", "Open storage settings",
        "Open accessibility settings", "Open battery settings", "Open app settings",
        "Open notification settings", "Open hand tracking settings", "Open Files",
        "Open Downloads", "Open media files", "Bring Rosie back"
    )
    check(routes.size == QuestCommand.Open.entries.size)
    val phrases = routes.zip(QuestCommand.Open.entries).toMap<String, QuestCommand>() + mapOf(
        "Open sounds settings" to QuestCommand.Open.SOUND,
        "Switch from Wi-Fi to sound" to QuestCommand.Open.SOUND,
        "Take me to the audio controls" to QuestCommand.Open.SOUND,
        "Where can I adjust the volume?" to QuestCommand.Open.SOUND,
        "Turn it back up" to QuestCommand.Volume(LevelChange.Adjust(null, true)),
        "Battery level" to QuestCommand.Info.BATTERY,
        "Is it charging" to QuestCommand.Info.CHARGING,
        "How much space is left" to QuestCommand.Info.STORAGE,
        "Am I online" to QuestCommand.Info.INTERNET,
        "Is WiFi on" to QuestCommand.Info.WIFI,
        "Where is my audio going" to QuestCommand.Info.AUDIO,
        "Quest status" to QuestCommand.Info.SUMMARY,
        "What is my brightness" to QuestCommand.Brightness(LevelChange.Read),
        "Set brightness to 36 percent" to QuestCommand.Brightness(LevelChange.Set(36)),
        "Dim the screen" to QuestCommand.Brightness(LevelChange.Adjust(null, false)),
        "Make it brighter" to QuestCommand.Brightness(LevelChange.Adjust(null, true)),
        "How loud is it" to QuestCommand.Volume(LevelChange.Read),
        "Volume down" to QuestCommand.Volume(LevelChange.Adjust(null, false)),
        "Volume up" to QuestCommand.Volume(LevelChange.Adjust(null, true)),
        "Set volume to 60 percent" to QuestCommand.Volume(LevelChange.Set(60)),
        "Set volume to 67 percent" to QuestCommand.Volume(LevelChange.Set(67)),
        "Mute the sound" to QuestCommand.Volume(LevelChange.Mute(true)),
        "Unmute" to QuestCommand.Volume(LevelChange.Mute(false)),
        "Recenter my view" to QuestCommand.Help.RECENTER,
        "Turn on passthrough" to QuestCommand.Help.PASSTHROUGH,
        "Restart the Quest" to QuestCommand.Help.POWER
    )
    for ((phrase, expected) in phrases) scenario("headset command $phrase") {
        val v = QuietTranscript(phrase, .97f, .01f)
        check(QuestCommand.parse(phrase) == expected)
        check(ForegroundRequest.resolve(phrase) == ForegroundRequest.Device(expected))
        check(VoiceTurnRouter.route(v, false, false, true) == VoiceTurn.Prompt(phrase))
        check(VoiceTurnRouter.route(v, false, true, true) is VoiceTurn.Ignored)
        val window = BackgroundVoiceWindow(0L, continuous = true)
        check(window.accept(v, 50L, true) == null)
        val special = window.accept(v, 50L, false)
        if (expected == QuestCommand.Info.BATTERY) {
            check(special == BackgroundVoiceWindow.Command.STATUS)
        } else {
            check(special == null)
            check(ContinuousVoice.accept(v, true, false, "", true))
            check(QuestCommand.parse(ContinuousVoice.clean(phrase)) == expected)
        }
        check(!ContinuousVoice.accept(v, true, false, phrase, true))
        for (score in listOf(0f, .49f, .55f, .79f)) {
            val weak = v.copy(confidence = score, noSpeech = .35f)
            check(QuestControl.spoken(weak, media = true) == expected)
            check(VoiceTurnRouter.route(weak, false, false, true, media = true) == VoiceTurn.Prompt(phrase))
            check(ContinuousVoice.accept(weak, true, false, "", true))
            check(!ContinuousVoice.accept(weak, true, false, phrase, true))
            check(!ContinuousVoice.accept(weak.copy(noSpeech = .36f), true, false, "", true))
            check(ContinuousVoice.briefAllowed(weak, false, true))
            check(ContinuousVoice.retryMode(weak, true, 32000, true, true, true) == null)
            check(ContinuousVoice.localPlayer(weak) == null)
        }
        check(effects.isEmpty())
    }
    scenario("Wi-Fi followed by sound during the reply and an indirect navigation request") {
        val sound = QuietTranscript("Open sounds settings", .05f, .08f)
        check(ContinuousVoice.accept(sound, true, false, "Requested Wi-Fi settings."))
        check(QuestControl.spoken(sound, true) == QuestCommand.Open.SOUND)
        val phrase = "Can you get me to wherever I can tweak how loud my headset is?"
        val indirect = QuietTranscript(phrase, .57f, .1f)
        check(QuestControl.spoken(indirect) == null && !indirect.usableForControl())
        check(QuestSettingsTool.pages(phrase) == listOf("sound"))
        check(VoiceTurnRouter.route(indirect, false, false, true) == VoiceTurn.Prompt(phrase))
        check(ContinuousVoice.accept(indirect, true, false, "Requested Wi-Fi settings."))
        check(!ContinuousVoice.accept(indirect, true, false, phrase))
        check(!ContinuousVoice.accept(indirect.copy(confidence=.49f), false, false, ""))
        check(MediaConversation.parse(phrase) == null && QuietDecoder.retain(indirect, 48000, false, false, true))
        check(effects.isEmpty())
    }
    scenario("headset command brief barge and continuous low score skip fallback") {
        val clip = ShortArray(32000)
        val heard = QuietTranscript("Unmute", .1f, .12f)
        for (barge in listOf(false, true)) {
            QuietNative.reset(heard, QuietTranscript("Status", .98f, .02f), null)
            val answer = QuietDecoder.decode(clip, false, false, true, { false },
                { v, n -> QuietDecoder.retain(v, n, false, true, barge, media = true) })
            check(answer == heard && QuietNative.calls == listOf("fast"))
            check(ContinuousVoice.retryMode(answer, true, clip.size, false, true, true) == null)
            check(QuestControl.spoken(answer, true) == QuestCommand.Volume(LevelChange.Mute(false)))
            check(QuietDecoder.finishPreview(clip, heard, { true }, null) { error("cancelled") } == null)
        }
        QuietNative.reset(heard, QuietTranscript("Stop", .95f, .1f), null)
        check(QuietDecoder.interrupt(clip) { false }?.text == "Stop")
        check(QuietNative.calls == listOf("fast", "short"))
        check(effects.isEmpty())
    }
}
