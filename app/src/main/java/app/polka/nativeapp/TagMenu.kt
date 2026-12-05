package app.polka.nativeapp

import android.animation.ValueAnimator
import android.graphics.*
import android.view.*
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.core.graphics.ColorUtils
import kotlin.math.*

/**
 * A choice that grows out of the tag that was tapped («Статус», «Полки» on a book's card; same family as [AddMenu] and
 * [BarMenu]): the tag itself stretches into the menu with a little spring, its own words blur away and the rows come out
 * of a blur. Closing runs it all back into the tag. No sheet opens. [build] gives the rows; it gets this menu to close it.
 */
internal class TagMenu(private val a:MainActivity,private val host:FrameLayout,private val anchor:View,private val build:(TagMenu)->View):MenuClosable{
    private var view:MenuView?=null
    private var clock:ValueAnimator?=null
    private var closing=false
    private val reduced get()=a.reducedMotion

    fun open(){
        if(anchor.width==0||!anchor.isShown)return
        a.buttonMenu?.close();a.buttonMenu=this
        val v=MenuView();view=v
        host.addView(v,FrameLayout.LayoutParams(-1,-1))
        anchor.visibility=View.INVISIBLE
        if(reduced){v.pose(1f,1f,1f);return}
        val spring=Motion.expand;val total=max(spring.duration,620L)
        clock=ValueAnimator.ofFloat(0f,total.toFloat()).apply{duration=total;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                v.pose(spring.interpolator.getInterpolation((ms/spring.duration).coerceIn(0f,1f)),
                    MotionSpec.enter.getInterpolation(((ms-120f)/Motion.STANDARD.toFloat()).coerceIn(0f,1f)),
                    MotionSpec.enter.getInterpolation((ms/(.6f*Motion.STANDARD.toFloat())).coerceIn(0f,1f)))}
            start()}
    }

    override fun close(then:(()->Unit)?){if(closing)return;closing=true
        if(a.buttonMenu===this)a.buttonMenu=null
        val v=view?:run{then?.invoke();return}
        clock?.cancel()
        fun done(){(v.parent as? ViewGroup)?.removeView(v);anchor.visibility=View.VISIBLE;then?.invoke()}
        if(reduced){done();return}
        val t0=v.t;val rows0=v.rowsShown;val out0=v.outShown
        var fresh=false
        clock=ValueAnimator.ofFloat(0f,Motion.STANDARD.toFloat()).apply{duration=Motion.STANDARD;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float;val d=Motion.STANDARD.toFloat()
                // the tag's words are taken again once the choice has changed them (a new status), just before they come back
                if(!fresh&&ms>.4f*d){fresh=true;v.retake()}
                val back=MotionSpec.move.getInterpolation(((ms-.1f*d)/(.85f*d)).coerceIn(0f,1f))
                val rowsOut=MotionSpec.exit.getInterpolation((ms/(.35f*d)).coerceIn(0f,1f))
                val wordsIn=MotionSpec.enter.getInterpolation(((ms-.45f*d)/(.5f*d)).coerceIn(0f,1f))
                v.pose(t0*(1f-back),rows0*(1f-rowsOut),out0*(1f-wordsIn))}
            addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(x:android.animation.Animator){done()}})
            start()}
    }

    private inner class MenuView:FrameLayout(a){
        private val light=a.light
        private val from:RectF
        private val to:RectF
        private val rowsBox=FrameLayout(a)
        private val snapshot=ImageView(a)
        private val fill=Paint(Paint.ANTI_ALIAS_FLAG);private val now=RectF();private val path=Path()
        private val r0=a.d(Radius.R16).toFloat();private val r1=a.d(22).toFloat()
        var t=0f;var rowsShown=0f;var outShown=0f

        init{
            setWillNotDraw(false);clipChildren=false;isClickable=true
            outlineProvider=null;elevation=a.d(48).toFloat()
            val at=IntArray(2);val me=IntArray(2);host.getLocationOnScreen(me);anchor.getLocationOnScreen(at)
            val tl=(at[0]-me[0]).toFloat();val tt=(at[1]-me[1]).toFloat()
            from=RectF(tl,tt,tl+anchor.width,tt+anchor.height)
            // the menu keeps the tag's left edge, as wide as its rows need, and stays inside the sheet
            val gap=a.d(16);val w=min(host.width-2*gap,a.d(280))
            val left=tl.coerceIn(gap.toFloat(),(host.width-gap-w).toFloat().coerceAtLeast(gap.toFloat()))
            val content=build(this@TagMenu)
            val inner=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;setPadding(a.d(8),a.d(6),a.d(8),a.d(6));addView(content,LinearLayout.LayoutParams(-1,-2))}
            inner.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
            val room=(host.height-tt-gap).toInt()
            val h=min(inner.measuredHeight,room)
            to=RectF(left,tt,left+w,tt+h)
            val scroll=ScrollView(a).apply{isVerticalScrollBarEnabled=false;overScrollMode=OVER_SCROLL_NEVER;addView(inner)}
            rowsBox.addView(scroll,LayoutParams(w,h))
            addView(rowsBox,LayoutParams(w,h).apply{leftMargin=left.toInt();topMargin=tt.toInt()})
            snapshot.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(snapshot,LayoutParams(anchor.width,anchor.height).apply{leftMargin=tl.toInt();topMargin=tt.toInt()})
            retake()
            rowsBox.alpha=0f
        }

        /** The tag as it is now, without its ground (the menu draws that). */
        fun retake(){runCatching{Bitmap.createBitmap(anchor.width,anchor.height,Bitmap.Config.ARGB_8888)}.getOrNull()?.let{bmp->
            val bg=anchor.background;anchor.background=null;anchor.draw(Canvas(bmp));anchor.background=bg;snapshot.setImageBitmap(bmp)}}

        private fun blur(v:View,r:Float){if(android.os.Build.VERSION.SDK_INT<31)return
            v.setRenderEffect(if(r<.5f)null else RenderEffect.createBlurEffect(r,r,Shader.TileMode.DECAL))}

        /** [morph]: tag 0 → menu 1 (a spring passes 1 a little); [rows]: the rows out of their blur; [words]: how much of the tag's own words is gone. */
        fun pose(morph:Float,rows:Float,words:Float){
            t=morph;rowsShown=rows;outShown=words
            rowsBox.alpha=rows;rowsBox.translationY=a.d(6)*(1f-rows);blur(rowsBox,a.d(8)*(1f-rows))
            // the tag's words give way as the rows come: at 0 they stand, at 1 they are gone
            snapshot.alpha=1f-words.coerceIn(0f,1f);blur(snapshot,a.d(8)*words)
            invalidate()}

        private fun current():RectF{now.set(from.left+(to.left-from.left)*t,from.top,from.right+(to.right-from.right)*t,from.bottom+(to.bottom-from.bottom)*t);return now}
        private fun shape(r:RectF,k:Float){val rad=r0+(r1-r0)*k.coerceIn(0f,1f);path.rewind();path.addRoundRect(r,rad,rad,Path.Direction.CW)}

        override fun onDraw(c:Canvas){
            val r=current();val k=t.coerceIn(0f,1f)
            if(k>0f)FloatShade.draw(c,a,r,r0+(r1-r0)*k,light,(255*k).roundToInt(),lift=Lift.OVER,bakeAs=to)
            shape(r,k);fill.color=ColorUtils.blendARGB(Ui.fill(light),Ui.menu(light),k);c.drawPath(path,fill)}

        override fun dispatchDraw(c:Canvas){shape(current(),t);c.save();c.clipPath(path);super.dispatchDraw(c);c.restore()}

        // a tap off the menu closes it
        override fun onTouchEvent(e:MotionEvent):Boolean{if(e.actionMasked==MotionEvent.ACTION_UP&&!current().contains(e.x,e.y))close();return true}
        override fun onDetachedFromWindow(){if(view===this){clock?.cancel();anchor.visibility=View.VISIBLE;if(a.buttonMenu===this@TagMenu)a.buttonMenu=null};super.onDetachedFromWindow()}
    }
}
