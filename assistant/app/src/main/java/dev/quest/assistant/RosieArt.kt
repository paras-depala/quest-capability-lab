package dev.quest.assistant

import android.content.Context
import android.graphics.*
import android.graphics.drawable.Drawable
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Header and welcome illustration drawn at panel resolution. No textures or background renderer. */
internal class RosieOrb(context:Context) : View(context) {
    private val brush=Paint(Paint.ANTI_ALIAS_FLAG)
    private val curve=Path()
    private val aura=RadialGradient(0f,0f,110f,intArrayOf(0x886756ed.toInt(),0x354955df,0x00101322),
        floatArrayOf(0f,.56f,1f),Shader.TileMode.CLAMP)
    private val core=RadialGradient(-24f,-48f,126f,intArrayOf(0xffffdccb.toInt(),0xfffc9fd2.toInt(),
        0xff9667f2.toInt(),0xff4446d5.toInt(),0xff75dced.toInt()),floatArrayOf(0f,.25f,.55f,.83f,1f),Shader.TileMode.CLAMP)
    private val rim=LinearGradient(-70f,-50f,64f,56f,intArrayOf(0x99ffd8ee.toInt(),0xffffffff.toInt(),
        0x27e4d5ff,0xa692f6ff.toInt()),null,Shader.TileMode.CLAMP)
    private val wave=LinearGradient(-70f,0f,70f,0f,intArrayOf(0xb6ffa7d9.toInt(),0xfff7f2ff.toInt(),
        0xffbfeaff.toInt()),null,Shader.TileMode.CLAMP)
    private var listening=false
    fun listening(value:Boolean){if(listening!=value){listening=value;invalidate()}}

    override fun onDraw(canvas:Canvas){
        val scale=minOf(width,height)/220f
        canvas.save()
        canvas.translate(width/2f,height/2f)
        canvas.scale(scale,scale)
        brush.style=Paint.Style.FILL
        brush.shader=aura
        canvas.drawCircle(0f,0f,110f,brush)
        brush.shader=core
        canvas.drawCircle(0f,0f,68f,brush)
        brush.style=Paint.Style.STROKE
        brush.strokeWidth=1.4f
        brush.shader=rim
        canvas.drawCircle(0f,0f,68f,brush)
        // Several fine, tilted ellipses share a focus with the centre of the orb.
        repeat(14){ i->
            brush.strokeWidth=if(i==0)1.15f else .64f
            brush.alpha=if(i==0)205 else 80
            canvas.save()
            canvas.rotate(-24f+i*2.6f)
            val rx=89f-i*1.34f
            val ry=59f+i*1.4f
            canvas.drawOval(-rx,-ry,rx,ry,brush)
            canvas.restore()
        }
        brush.shader=wave
        repeat(28){ i->
            curve.reset()
            val t=i/27f
            for(x in -67..67 step 2){
                val u=x/67.0
                val edge=cos(u*PI/2)
                val y=(edge*(18*sin(u*PI*1.32+t*2.5)+37*(t-.5))+11*u).toFloat()
                if(x== -67)curve.moveTo(x.toFloat(),y) else curve.lineTo(x.toFloat(),y)
            }
            brush.alpha=if(i==0||i==27)168 else 50
            brush.strokeWidth=if(i==0||i==27)1.1f else .75f
            canvas.drawPath(curve,brush)
        }
        brush.shader=null
        brush.color=if(listening)0xff8effe0.toInt() else Color.WHITE
        brush.style=Paint.Style.STROKE
        brush.strokeCap=Paint.Cap.ROUND
        brush.strokeWidth=6f
        val bars=if(listening)listOf(6,19,13,24,9) else listOf(5,12,21,13,6)
        bars.forEachIndexed{i,h->
            val x=(i-2)*11f
            canvas.drawLine(x,-h.toFloat(),x,h.toFloat(),brush)
        }
        canvas.restore()
    }
}

internal enum class RosieIcon { MENU, HISTORY, NEW, VOICE, STOP, PLUS, SEND, PLAY, VIDEO, STARS, WAVE, ROOM, EXPORT, GEAR, ACCOUNT, CHECK, EYE, MIC, CHAT, WORK }

internal class RosieGlyph(private val kind:RosieIcon,ink:Int,private val size:Int) : Drawable(){
    private val p=Paint(Paint.ANTI_ALIAS_FLAG).apply{
        color=ink;style=Paint.Style.STROKE;strokeWidth=1.85f;strokeJoin=Paint.Join.ROUND;strokeCap=Paint.Cap.ROUND
    }
    private val path=Path()
    override fun getIntrinsicWidth()=size
    override fun getIntrinsicHeight()=size
    override fun setAlpha(value:Int){p.alpha=value;invalidateSelf()}
    override fun setColorFilter(value:ColorFilter?){p.colorFilter=value;invalidateSelf()}
    @Deprecated("Drawable opacity") override fun getOpacity()=PixelFormat.TRANSLUCENT
    override fun draw(canvas:Canvas){
        canvas.save()
        canvas.translate(bounds.left.toFloat(),bounds.top.toFloat())
        canvas.scale(bounds.width()/24f,bounds.height()/24f)
        fun line(x:Int,y:Int,u:Int,v:Int)=canvas.drawLine(x.toFloat(),y.toFloat(),u.toFloat(),v.toFloat(),p)
        fun dot(x:Int,y:Int,r:Float)=canvas.drawCircle(x.toFloat(),y.toFloat(),r,p)
        fun box(x:Float,y:Float,u:Float,v:Float,r:Float)=canvas.drawRoundRect(x,y,u,v,r,r,p)
        fun star(x:Int,y:Int,r:Int){
            line(x,y-r,x,y+r);line(x-r,y,x+r,y)
        }
        when(kind){
            RosieIcon.PLUS->star(12,12,8)
            RosieIcon.NEW->{box(3f,3f,21f,21f,5f);star(12,12,4)}
            RosieIcon.MENU,RosieIcon.GEAR->{
                line(3,7,6,7);dot(9,7,3f);line(12,7,21,7)
                line(3,17,12,17);dot(15,17,3f);line(18,17,21,17)
            }
            RosieIcon.HISTORY->{
                canvas.drawArc(3f,3f,21f,21f,212f,297f,false,p)
                line(3,4,3,9);line(3,9,8,9);line(12,7,12,12);line(12,12,16,14)
            }
            RosieIcon.STOP->{p.style=Paint.Style.FILL;box(5f,5f,19f,19f,3f)}
            RosieIcon.VOICE,RosieIcon.MIC->{
                box(9f,2f,15f,15f,3f);canvas.drawArc(5f,5f,19f,19f,0f,180f,false,p)
                line(12,19,12,22)
            }
            RosieIcon.SEND->{line(12,20,12,4);line(5,11,12,4);line(12,4,19,11)}
            RosieIcon.PLAY,RosieIcon.VIDEO->{
                if(kind==RosieIcon.VIDEO)box(2f,5f,22f,19f,4f) else dot(12,12,9.5f)
                path.reset();path.moveTo(10f,8.5f);path.lineTo(15.5f,12f);path.lineTo(10f,15.5f);path.close()
                p.style=Paint.Style.FILL;canvas.drawPath(path,p)
            }
            RosieIcon.STARS->{
                path.reset();path.moveTo(10f,4f);path.quadTo(10f,13f,2f,13f)
                path.quadTo(10f,13f,10f,22f);path.quadTo(10f,13f,18f,13f)
                path.quadTo(10f,13f,10f,4f);canvas.drawPath(path,p);star(19,5,3)
            }
            RosieIcon.WAVE->{line(3,10,3,14);line(8,6,8,18);line(13,3,13,21);line(18,8,18,16);line(22,11,22,13)}
            RosieIcon.ROOM->{line(3,10,12,3);line(12,3,21,10);line(5,9,5,20);line(5,20,19,20);line(19,20,19,9)}
            RosieIcon.EXPORT->{line(12,3,12,15);line(7,10,12,15);line(17,10,12,15);line(4,16,4,20);line(4,20,20,20);line(20,20,20,16)}
            RosieIcon.ACCOUNT->{dot(12,8,4f);canvas.drawArc(4f,15f,20f,27f,180f,180f,false,p)}
            RosieIcon.CHECK->{dot(12,12,9f);line(7,12,11,16);line(11,16,17,9)}
            RosieIcon.EYE->{canvas.drawOval(2f,5f,22f,19f,p);dot(12,12,3f)}
            RosieIcon.CHAT->{box(3f,4f,21f,18f,5f);line(5,17,5,21);line(5,21,10,18)}
            RosieIcon.WORK->{box(3f,7f,21f,20f,3f);box(9f,3f,15f,7f,1f);line(3,12,21,12)}
        }
        p.style=Paint.Style.STROKE
        canvas.restore()
    }
}
