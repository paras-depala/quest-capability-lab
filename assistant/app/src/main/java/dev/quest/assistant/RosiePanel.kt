package dev.quest.assistant

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.roundToInt

/** Presentation only. Resizing, rendering and previewing this view cannot grant access. */
internal class RosiePanel(context:Context) : LinearLayout(context) {
    private val ink=0xff15142b.toInt()
    private val light=0xfff6f5ff.toInt()
    private val lavender=0xffc1b7ff.toInt()
    private val muted=0xffbcbdd6.toInt()
    private val mint=0xff8ae5ce.toInt()
    private val line=0xff393951.toInt()
    private val density=resources.displayMetrics.density
    private fun dp(n:Int)=(n*density).roundToInt()
    private fun pill(color:Int,stroke:Int=0,radius:Int=30,end:Int=color)=
        GradientDrawable(GradientDrawable.Orientation.TL_BR,intArrayOf(color,end)).apply{
            cornerRadius=dp(radius).toFloat()
            if(stroke!=0)setStroke(dp(1),stroke)
        }
    private fun ripple(fill:Int,stroke:Int=0,end:Int=fill,radius:Int=30)=
        RippleDrawable(ColorStateList.valueOf(0x32ffffff),pill(fill,stroke,radius,end),null)
    private fun bar()=LinearLayout(context).apply{gravity=Gravity.CENTER_VERTICAL;orientation=HORIZONTAL}
    private fun label(value:String,size:Float,color:Int=light)=TextView(context).apply{
        text=value;textSize=size;setTextColor(color);includeFontPadding=false
    }
    private fun Button.style(title:String,desc:String=title){
        text=title;isAllCaps=false;contentDescription=desc
        typeface=Typeface.create("sans-serif-medium",Typeface.NORMAL)
        minWidth=0;minimumWidth=0;minHeight=0;minimumHeight=0
        textSize=16f;setTextColor(light);gravity=Gravity.CENTER
        stateListAnimator=null;backgroundTintList=null
        setPadding(dp(15),0,dp(15),0);compoundDrawablePadding=dp(7)
        // A horizontally scrolling TextView centres its label in a very wide virtual
        // line until Android's first pre-draw scroll. Lay out in the button itself.
        maxLines=1;setHorizontallyScrolling(false);ellipsize=TextUtils.TruncateAt.END
        background=ripple(Color.TRANSPARENT)
    }
    private fun button(title:String)=Button(context).apply{style(title)}
    private fun icon(glyph:RosieIcon,name:String):Button=object:Button(context){
        private val mark=RosieGlyph(glyph,light,dp(22))
        init{style("",name);tooltipText=name;setPadding(0,0,0,0)}
        override fun onDraw(canvas:Canvas){
            super.onDraw(canvas)
            val r=dp(11)
            mark.setBounds(width/2-r,height/2-r,width/2+r,height/2+r)
            mark.draw(canvas)
        }
    }
    private fun TextView.glyph(glyph:RosieIcon,color:Int,size:Int=19){
        setCompoundDrawablesWithIntrinsicBounds(RosieGlyph(glyph,color,dp(size)),null,null,null)
    }
    private fun flex()=LayoutParams(0,-2,1f)
    private val header=bar()
    private val brand=label("Rosie",22f).apply{
        typeface=Typeface.DEFAULT_BOLD;compoundDrawablePadding=dp(10);glyph(RosieIcon.WAVE,lavender,26)
    }
    val history=icon(RosieIcon.HISTORY,"Chat history")
    val newChat=icon(RosieIcon.NEW,"New chat")
    val menu=icon(RosieIcon.MENU,"Menu")
    val backToRoom=button("Back to avatars").apply{
        background=ripple(0xff302c52.toInt());glyph(RosieIcon.ROOM,lavender)
        visibility=GONE
    }
    val chat=button("Chat")
    val work=button("Work")
    val account=button("Connect ChatGPT").apply{
        background=ripple(0xff302c52.toInt());glyph(RosieIcon.ACCOUNT,lavender)
        visibility=GONE
    }
    val scroll=ScrollView(context).apply{isFillViewport=true;isVerticalScrollBarEnabled=false}
    val messages=LinearLayout(context).apply{orientation=VERTICAL}
    private val welcome=LinearLayout(context).apply{orientation=VERTICAL;gravity=Gravity.CENTER}
    private val orb=RosieOrb(context)
    private val greeting=label("How can I help?",33f).apply{
        typeface=Typeface.DEFAULT_BOLD;letterSpacing=-.024f;gravity=Gravity.CENTER
    }
    private val suggestions=bar()
    private val prompts=listOf(
        Triple("Play a show","Play ",RosieIcon.PLAY),
        Triple("Find a video","Search YouTube for ",RosieIcon.VIDEO),
        Triple("Tell a story","Tell me a story about ",RosieIcon.STARS)
    )
    private val workPrompts=listOf(
        Triple("Make a plan","Make a plan for ",RosieIcon.CHECK),
        Triple("Draft a reply","Draft a reply to ",RosieIcon.CHAT),
        Triple("Brainstorm","Suggest ideas for ",RosieIcon.STARS)
    )
    val status=label("",14f,lavender).apply{
        visibility=GONE;maxLines=2;ellipsize=TextUtils.TruncateAt.END
        gravity=Gravity.CENTER;setPadding(dp(6),dp(4),dp(6),dp(4))
    }
    private val micRow=bar()
    val talk=button("Start Rosie")
    val replies=button("Smart").apply{
        background=ripple(0xff302c52.toInt())
        setTextColor(lavender)
        textSize=14f
        setPadding(dp(10),0,dp(10),0)
    }
    val caption=label("",14f,muted).apply{maxLines=3;ellipsize=TextUtils.TruncateAt.END}
    val stop=button("Stop").apply{
        visibility=GONE;setTextColor(0xffffbecb.toInt())
        background=ripple(0xff462436.toInt());setPadding(dp(12),0,dp(12),0)
    }
    private val box=bar()
    val tools=icon(RosieIcon.PLUS,"Tools")
    val composer=EditText(context).apply{
        contentDescription="Message";hint="Message Rosie"
        textSize=17f;setTextColor(light);setHintTextColor(muted)
        inputType=InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or
            InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        minLines=1;maxLines=4;background=null;minWidth=0;minimumWidth=0
        setPadding(dp(6),dp(10),dp(8),dp(10))
    }
    val send=button("Send").apply{
        setTextColor(ink);background=ripple(lavender,end=0xffa99bff.toInt())
        glyph(RosieIcon.SEND,ink,18)
    }
    private var mode=""
    private var listening:Boolean?=null
    private var narrow=false
    private var short=false
    private var lastSize=-1L
    private var micState=""
    private var acrossApps=true
    private var voiceEnabled=true

    init{
        orientation=VERTICAL
        background=GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(0xff16162a.toInt(),0xff121223.toInt(),0xff0e0f1c.toInt()))
        // Keep the mode switch centred, independent of the sizes of the tool clusters.
        header.addView(bar().apply{
            addView(history,dp(46),dp(46))
            addView(brand,LayoutParams(-2,-2).apply{leftMargin=dp(12)})
        },flex())
        header.addView(bar().apply{
            background=pill(0xff202037.toInt(),line);setPadding(dp(4),dp(4),dp(4),dp(4))
            addView(chat,dp(82),dp(42));addView(work,dp(82),dp(42))
        })
        header.addView(bar().apply{
            gravity=Gravity.END or Gravity.CENTER_VERTICAL
            addView(newChat,dp(46),dp(46));addView(menu,dp(46),dp(46))
        },flex())
        addView(header,LayoutParams(-1,-2))
        addView(backToRoom,LayoutParams(-2,dp(44)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(6)})
        addView(account,LayoutParams(-2,dp(44)).apply{gravity=Gravity.CENTER_HORIZONTAL;topMargin=dp(6)})
        welcome.addView(orb,dp(208),dp(208))
        welcome.addView(greeting)
        welcome.addView(suggestions,LayoutParams(-2,-2).apply{topMargin=dp(24)})
        scroll.addView(messages,android.widget.FrameLayout.LayoutParams(-1,-2))
        addView(scroll,LayoutParams(-1,0,1f))
        addView(status,LayoutParams(-1,-2))
        micRow.addView(talk,LayoutParams(-2,dp(48)))
        micRow.addView(caption,flex().apply{leftMargin=dp(14);rightMargin=dp(6)})
        micRow.addView(replies,LayoutParams(-2,dp(44)).apply{rightMargin=dp(4)})
        micRow.addView(stop,LayoutParams(-2,dp(46)))
        addView(micRow,LayoutParams(-1,-2).apply{bottomMargin=dp(12);topMargin=dp(6)})
        box.background=pill(0xff24253b.toInt(),0xff464761.toInt(),28)
        box.setPadding(dp(7),dp(7),dp(8),dp(7))
        box.addView(tools,dp(46),dp(46))
        box.addView(composer,flex())
        box.addView(send,LayoutParams(-2,dp(46)))
        addView(box,LayoutParams(-1,-2))
        showMode("Chat");empty();voice(false,"",true)
    }

    fun empty(){
        messages.gravity=Gravity.CENTER
        if(welcome.parent==null)messages.addView(welcome,LayoutParams(-1,-2))
    }

    fun mediaReady(ready:Boolean){
        box.contentDescription=if(ready)"Media actions ready" else null
    }

    fun showMode(next:String){
        if(mode==next)return
        mode=next
        val working=mode=="Work"
        fun tab(b:Button,selected:Boolean,fill:Int){
            b.isSelected=selected;b.background=ripple(if(selected)fill else Color.TRANSPARENT)
            b.setTextColor(if(selected)light else muted)
        }
        tab(chat,!working,0xff504985.toInt());tab(work,working,0xff80462f.toInt())
        composer.hint=if(working)"Message Work" else "Message Rosie"
        greeting.text=if(working)"What are we working on?" else "How can I help?"
        suggestions.removeAllViews()
        val colors=intArrayOf(lavender,0xffffa7c6.toInt(),0xffffcc91.toInt())
        (if(working)workPrompts else prompts).forEachIndexed{i,(title,starter,kind)->
            val chip=button(title).apply{
                glyph(kind,colors[i]);textSize=15f;background=ripple(0xff1e1e34.toInt(),line)
                setOnClickListener{
                    if(composer.isEnabled){
                        if(composer.text.isBlank())composer.setText(starter)
                        composer.requestFocus();composer.setSelection(composer.text.length)
                        context.getSystemService(android.view.inputmethod.InputMethodManager::class.java)
                            ?.showSoftInput(composer,0)
                    }
                }
            }
            suggestions.addView(chip,LayoutParams(-2,dp(46)).apply{if(i>0)leftMargin=dp(10)})
        }
        suggestions.getChildAt(2).visibility=if(narrow)GONE else VISIBLE
    }

    fun voice(active:Boolean,detail:String,background:Boolean,enabled:Boolean=true){
        if(active!=listening){
            listening=active;orb.listening(active)
            val title=if(active)"Stop listening" else "Start Rosie"
            talk.text=title;talk.contentDescription=title
            talk.glyph(if(active)RosieIcon.STOP else RosieIcon.MIC,ink)
            talk.setTextColor(ink)
            talk.background=if(active)ripple(mint,end=0xff72d4c0.toInt())
                else ripple(0xffd8caff.toInt(),end=0xffb29eff.toInt())
            caption.setTextColor(if(active)mint else muted)
        }
        micState=detail;acrossApps=background;voiceEnabled=enabled
        updateCaption()
    }

    private fun updateCaption(){
        val info=when{
            listening==true -> micState
            !voiceEnabled -> "Voice is off. Select Start Rosie to open Permissions."
            !acrossApps -> "Listen in the Assistant window and avatar room only."
            narrow -> "Hands-free across apps. Say Stop listening to pause."
            else -> "Listen across apps without a wake word. Say Stop listening to pause."
        }
        if(caption.text.toString()!=info)caption.text=info
    }

    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int){
        val w=MeasureSpec.getSize(widthMeasureSpec)
        val h=MeasureSpec.getSize(heightMeasureSpec)
        val key=(w.toLong() shl 32) or h.toLong()
        if(key!=lastSize){
            lastSize=key
            narrow=w<dp(530);short=h<dp(480)
            val edge=maxOf(dp(if(narrow)12 else 28),(w-dp(856))/2)
            setPadding(edge,dp(if(short)5 else 16),edge,dp(if(short)7 else 20))
            brand.visibility=if(narrow)GONE else VISIBLE
            val compact=w<dp(392)
            listOf(newChat,menu,history).forEach{it.layoutParams.width=dp(if(w<dp(336))40 else 46)}
            listOf(chat,work).forEach{it.layoutParams.width=dp(if(compact)58 else 82)
                it.setPadding(dp(5),0,dp(5),0)}
            suggestions.getChildAt(2).visibility=if(narrow)GONE else VISIBLE
            suggestions.visibility=if(short)GONE else VISIBLE
            orb.visibility=if(h<dp(370))GONE else VISIBLE
            val diameter=dp(when{short->96;narrow||h<dp(625)->166;else->226})
            orb.layoutParams.width=diameter;orb.layoutParams.height=diameter
            greeting.textSize=when{short->22f;narrow->26f;else->33f}
            caption.textSize=if(narrow)13f else 15f
            composer.maxLines=if(short)2 else 4
            updateCaption()
        }
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
}
