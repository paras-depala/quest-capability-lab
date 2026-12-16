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
            val limit=if(first)48 else 86
            val min=if(first)15 else 38
            if(done&&text.length<=limit)return text.length
            val end=minOf(limit,text.lastIndex)
            if(end<min)return 0
            val punctuation=(min..end).firstOrNull{ i->
                text[i].isWhitespace()&&text[i-1] in ".?!,;:"
            }
            if(punctuation!=null)return punctuation
            if(text.length<=limit)return 0
            return text.lastIndexOf(' ',limit).takeIf{it>=min/2}?:limit
        }

        fun quickParts(text:String):Sequence<String> = sequence {
            val n=boundary(text,true,true)
            if(n>0)yieldAll(RosieEnglish.parts(text.take(n)))
            if(n<text.length)yieldAll(RosieEnglish.parts(text.drop(n)))
        }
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
        var first=true
        while(current()){
            val done=finished
            val text=snapshot
            if(offset>=text.length){
                if(done)break
                Thread.sleep(25)
                continue
            }
            val rest=text.substring(offset).trimStart()
            val n=boundary(rest,first,done)
            if(n==0){
                if(done)break
                Thread.sleep(25)
                continue
            }
            offset=text.length-rest.length+n
            for(part in RosieEnglish.parts(rest.take(n))){
                if(!current())return@sequence
                yield(part)
                first=false
            }
        }
    }
}
