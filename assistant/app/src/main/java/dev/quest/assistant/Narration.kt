package dev.quest.assistant

/** Append-only chat text. No tool output, provisional action, or approval is spoken. */
internal class Narration {
    companion object {
        private val story=Regex("""\b(?:tell|write|read|narrate|make up|give|hear|continue|share)\b.{0,65}\b(?:story|stories|tale|fairy tale|fairytale|bedtime story|poem|fable)\b""")
        fun requested(text:String):Boolean {
            val words=MediaRules.normalized(text)
            return story.containsMatchIn(words)&&!Regex("""\b(?:play|stream|open|launch|stremio|youtube|netflix|cast|send|post|download)\b""").containsMatchIn(words)
        }

        // A short opening clause keeps the first synthesis job small. The
        // remainder uses longer phrases, rendered ahead of the audio track.
        fun boundary(text:String,first:Boolean,done:Boolean):Int {
            val limit=if(first)28 else 78
            val min=if(first)12 else 34
            if(done&&text.length<=limit)return text.length
            val end=minOf(limit,text.lastIndex)
            if(end<min)return 0
            val punctuation=(min..end).firstOrNull{ i->
                text[i].isWhitespace()&&text[i-1] in ".?!,;:"
            }
            if(punctuation!=null)return punctuation
            if(text.length<=limit)return 0
            // Wait for a complete word, including numeric strings and units.
            return text.lastIndexOf(' ',limit).takeIf{it>=min/2}
                ?: text.indexOf(' ',limit).takeIf{it>=0}
                ?: if(done)text.length else 0
        }

        fun opening(text:String):String? {
            val n=boundary(text,true,false)
            return if(n>0)RosieEnglish.parts(text.take(n)).singleOrNull() else null
        }

        fun quickParts(text:String):Sequence<String> =
            // Keep the speed reference in one take, without pauses at the quick-start cuts.
            if (text == RosieEnglish.PREVIEW) sequenceOf(text)
            else Narration().apply{update(text,true)}.parts{true}
    }

    @Volatile private var snapshot=""
    @Volatile private var finished=false
    fun update(value:String,complete:Boolean=false) {
        if(finished)return
        snapshot=value.take(114_000)
        if(complete||snapshot.length>=114_000)finished=true
    }

    fun parts(current:()->Boolean):Sequence<String> = sequence {
        var offset=0
        var clips=0
        while(current()){
            val done=finished
            val text=snapshot
            if(offset>=text.length){
                if(done)break
                Thread.sleep(25)
                continue
            }
            val rest=text.substring(offset).trimStart()
            val n=boundary(rest,clips<2,done)
            if(n==0){
                if(done)break
                Thread.sleep(25)
                continue
            }
            offset=text.length-rest.length+n
            for(part in RosieEnglish.parts(rest.take(n))){
                if(!current())return@sequence
                yield(part)
                clips++
            }
        }
    }
}
