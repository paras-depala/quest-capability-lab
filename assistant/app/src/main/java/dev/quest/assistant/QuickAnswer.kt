package dev.quest.assistant

import java.math.BigDecimal
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Complete standalone questions only. Never guess a correction or carry over operands. */
internal object QuickAnswer {
    private val small=listOf("zero","one","two","three","four","five","six","seven","eight","nine",
        "ten","eleven","twelve","thirteen","fourteen","fifteen","sixteen","seventeen","eighteen","nineteen","twenty")
    private const val operand="""([0-9]{1,6}|[a-z]+)"""
    private val math=Regex("""(?:what is |what's |whats |how much is |calculate |what does )?$operand\s+(plus|minus|times|multiplied by|divided by|[+*/×÷-])\s+$operand(?: equal)?""")
    private fun read(s:String)=s.toLongOrNull()?:small.indexOf(s).takeIf{it>=0}?.toLong()

    fun answer(text:String,now:ZonedDateTime=ZonedDateTime.now()):String? {
        if(text.length !in 3..100||text.any(Char::isISOControl))return null
        val words=text.trim().lowercase(Locale.ROOT).replace('’','\'').replace(Regex(" +")," ")
            .removeSuffix("?").removeSuffix(".").removeSuffix(" please").removePrefix("please ")
        when(words){
            "what time is it","what's the time","what is the time","what time is it now" ->
                return now.format(DateTimeFormatter.ofPattern("h:mm a",Locale.ENGLISH))+"."
            "what day is it","what day is it today","what's today's date","what is today's date" ->
                return now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy",Locale.ENGLISH))+"."
        }
        val formula=words.replace(Regex("""(?<=\d)\s*([+*/×÷-])\s*(?=\d)""")," $1 ")
        // A date, range or fraction alone isn't necessarily a request for arithmetic.
        if(formula.firstOrNull()?.isDigit()==true&&formula.any{it in "-/"})return null
        val match=math.matchEntire(formula)?:return null
        val (left,op,right)=match.destructured
        val a=read(left)?:return null
        val b=read(right)?:return null
        val result=when(op){
            "plus","+"->BigDecimal.valueOf(a+b)
            "minus","-"->BigDecimal.valueOf(a-b)
            "times","multiplied by","*","×"->BigDecimal.valueOf(a*b)
            else->try{BigDecimal.valueOf(a).divide(BigDecimal.valueOf(b))}catch(_:ArithmeticException){return null}
        }
        if(result.abs()>BigDecimal.valueOf(999999)||result.scale()>5)return null
        val spoken=if(result.signum()<0)"Minus " else ""
        return spoken+result.abs().toPlainString()+"."
    }
}
