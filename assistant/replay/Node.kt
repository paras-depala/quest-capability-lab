package android.view.accessibility

import android.graphics.Rect

/** Fresh objects compare by virtual view id and window, as in an accessibility tree. */
class AccessibilityNodeInfo(val key:String, val windowId:Int, val text:String?=null,
    val children:List<AccessibilityNodeInfo> = emptyList(), val actions:List<Int> = emptyList(),
    val width:Int=500, val height:Int=60, var onAction:(Int)->Boolean={error("Unbound action")}){
    class AccessibilityAction(val id:Int){
        companion object{
            val ACTION_SCROLL_DOWN=AccessibilityAction(0x102003a)
            val ACTION_SCROLL_UP=AccessibilityAction(0x1020038)
        }
    }
    companion object{
        const val ACTION_CLICK=16
        const val ACTION_FOCUS=1
        const val ACTION_SCROLL_FORWARD=4096
        const val ACTION_SCROLL_BACKWARD=8192
    }
    var packageName="com.stremio.twod"
    var className="android.widget.TextView"
    var contentDescription:String?=null
    var stateDescription:String?=null
    val viewIdResourceName:String?=null
    var isPassword=false
    var isEditable=false
    var isVisibleToUser=true
    var isEnabled=true
    var isChecked=false
    var isSelected=false
    var isFocused=false
    var isLongClickable=false
    var missingChild=false
    val isClickable get()=ACTION_CLICK in actions
    val isFocusable get()=ACTION_FOCUS in actions
    val isScrollable get()=actions.any{it>=4096}
    val actionList get()=actions.map(::AccessibilityAction)
    val childCount get()=children.size
    class Item(val isSelected:Boolean)
    class Range(val current:Float,val max:Float)
    val collectionItemInfo:Item?=null
    val rangeInfo:Range?=null
    fun getBoundsInScreen(r:Rect){r.w=width;r.h=height}
    fun getChild(i:Int,flags:Int):AccessibilityNodeInfo?{
        check(flags==0)
        return if(missingChild)null else children.getOrNull(i)
    }
    fun performAction(id:Int):Boolean{
        check(id in actions&&isEnabled&&isVisibleToUser)
        return onAction(id)
    }
    override fun equals(other:Any?)=other is AccessibilityNodeInfo&&key==other.key&&windowId==other.windowId
    override fun hashCode()=31*windowId+key.hashCode()
}
