package android.util
object Log {
    var last=""
    fun i(tag:String,message:String){check(tag=="QuestContinuous");last=message}
}
