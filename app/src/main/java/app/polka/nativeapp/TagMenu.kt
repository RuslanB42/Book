package app.polka.nativeapp

import android.animation.ValueAnimator
import android.graphics.*
import android.view.*
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.core.graphics.ColorUtils
import org.json.JSONObject
import kotlin.math.*

/**
 * The book card's «Статус» and «Полки» tags join into one menu (same family as [AddMenu] and [BarMenu]): the two pills
 * run together and stretch into a card with a little spring, their words blur away, and the rows of the tapped one come
 * out of a blur. The other tag is a tab of the same card: a tap on it slides the pill across and the rows change through
 * a blur while the card finds its new height. Changes show at once everywhere and are saved when the card is back in the
 * tags, so nothing heavy runs under the motion.
 */
internal class TagMenu(private val a:MainActivity,private val host:FrameLayout,private val statusTag:View,private val shelfTag:View,private val book:JSONObject,private val first:Int):MenuClosable{
    private var view:MenuView?=null
    private var clock:ValueAnimator?=null
    private var closing=false
    private var pending:JSONObject?=null
    private val reduced get()=a.reducedMotion
    private fun latest()=a.books.firstOrNull{it.str("id")==book.str("id")}?:book
    private fun flush(){pending?.let{pending=null;a.saveBook(it)}}

    fun open(){
        if(statusTag.width==0||shelfTag.width==0||!statusTag.isShown)return
        a.buttonMenu?.close();a.buttonMenu=this
        val v=MenuView();view=v
        host.addView(v,FrameLayout.LayoutParams(-1,-1))
        statusTag.visibility=View.INVISIBLE;shelfTag.visibility=View.INVISIBLE
        if(reduced){v.pose(1f,1f,1f);return}
        val spring=Motion.expand;val total=max(spring.duration,620L)
        clock=ValueAnimator.ofFloat(0f,total.toFloat()).apply{duration=total;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                v.pose(spring.interpolator.getInterpolation((ms/spring.duration).coerceIn(0f,1f)),
                    MotionSpec.enter.getInterpolation(((ms-120f)/Motion.STANDARD.toFloat()).coerceIn(0f,1f)),
                    MotionSpec.enter.getInterpolation((ms/(.6f*Motion.STANDARD.toFloat())).coerceIn(0f,1f)))}
            start()}
    }

    /** [then] runs once the card is back in the tags (after what was changed has been saved). */
    override fun close(then:(()->Unit)?){if(closing)return;closing=true
        if(a.buttonMenu===this)a.buttonMenu=null
        val v=view?:run{flush();then?.invoke();return}
        clock?.cancel()
        fun done(){(v.parent as? ViewGroup)?.removeView(v);statusTag.visibility=View.VISIBLE;shelfTag.visibility=View.VISIBLE;flush();then?.invoke()}
        if(reduced){done();return}
        val t0=v.t;val rows0=v.rowsShown;val out0=v.outShown
        var fresh=false
        clock=ValueAnimator.ofFloat(0f,Motion.STANDARD.toFloat()).apply{duration=Motion.STANDARD;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float;val d=Motion.STANDARD.toFloat()
                // the tags have taken the change by now (they may have got wider or narrower): their words and places are read again
                if(!fresh&&ms>.1f*d){fresh=true;v.retake(true)}
                v.shift=MotionSpec.move.getInterpolation(((ms-.1f*d)/(.8f*d)).coerceIn(0f,1f))
                val back=MotionSpec.move.getInterpolation(((ms-.1f*d)/(.85f*d)).coerceIn(0f,1f))
                val rowsOut=MotionSpec.exit.getInterpolation((ms/(.35f*d)).coerceIn(0f,1f))
                val wordsIn=MotionSpec.enter.getInterpolation(((ms-.45f*d)/(.5f*d)).coerceIn(0f,1f))
                v.pose(t0*(1f-back),rows0*(1f-rowsOut),out0*(1f-wordsIn))}
            addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(x:android.animation.Animator){done()}})
            start()}
    }

    private inner class MenuView:FrameLayout(a){
        private val light=a.light
        private val r0=a.d(Radius.R16).toFloat();private val r1=a.d(22).toFloat()
        private val headH=a.d(32);private val padX=a.d(8);private val gapY=a.d(6);private val padB=a.d(8)
        // the two tags where they stand (and, while closing, where they will stand: [shift] 0 → 1)
        private var oldA=RectF();private var oldB=RectF();private var newA=RectF();private var newB=RectF()
        private val menuLeft:Float;private val menuTop:Float;private val menuW:Int
        private val bodyH=IntArray(2)
        private val bodies=arrayOfNulls<ScrollView>(2)
        private val bodyHost=FrameLayout(a)
        private val header:Header
        private val snapshot=ImageView(a)
        private val tabIcon:StatusIcon;private val tabText=arrayOfNulls<TextView>(2)
        private val start=ColorUtils.compositeColors(Ui.fill(light),a.sheetColor)
        private val fill=Paint(Paint.ANTI_ALIAS_FLAG);private val path=Path();private val other=Path();private val tmp=RectF();private val cur=RectF()
        var t=0f;var rowsShown=0f;var outShown=0f;var shift=0f
        private var secFrom=first;private var secTo=first;private var sw=1f
        private var switching:ValueAnimator?=null

        init{
            setWillNotDraw(false);clipChildren=false;isClickable=true;outlineProvider=null;elevation=a.d(48).toFloat()
            readTags();newA.set(oldA);newB.set(oldB)
            val gap=a.d(16);menuW=min(host.width-2*gap,a.d(300))
            menuLeft=((host.width-menuW)/2f);menuTop=min(oldA.top,oldB.top)
            val bw=menuW-2*padX
            val room=(host.height-menuTop-headH-gapY-padB-gap).toInt()
            val boxes=listOf(a.column().also{a.statusRows(book,it,{c->pending=c;refreshTabs()}){close()}},a.column().also{a.shelfRows(book,it){c->pending=c;refreshTabs()}})
            boxes.forEachIndexed{i,box->
                box.measure(MeasureSpec.makeMeasureSpec(bw,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
                bodyH[i]=min(box.measuredHeight,room)
                val sv=ScrollView(a).apply{isVerticalScrollBarEnabled=false;overScrollMode=OVER_SCROLL_NEVER;addView(box)}
                bodies[i]=sv;bodyHost.addView(sv,LayoutParams(bw,bodyH[i]))}
            addView(bodyHost,LayoutParams(bw,max(bodyH[0],bodyH[1])).apply{leftMargin=(menuLeft+padX).toInt();topMargin=(menuTop+headH+gapY).toInt()})
            tabIcon=StatusIcon(a,BookStatus.icon(Library.status(latest())),a.fg)
            header=Header(bw)
            addView(header,LayoutParams(bw,headH).apply{leftMargin=(menuLeft+padX).toInt();topMargin=menuTop.toInt()})
            snapshot.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(snapshot,LayoutParams(1,1))
            retake(false)
            applySwitch()
            bodyHost.alpha=0f;header.alpha=0f
        }

        private fun readTags(){val at=IntArray(2);val me=IntArray(2);host.getLocationOnScreen(me)
            fun rect(v:View)=RectF().also{v.getLocationOnScreen(at);val l=(at[0]-me[0]).toFloat();val tp=(at[1]-me[1]).toFloat();it.set(l,tp,l+v.width,tp+v.height)}
            oldA=rect(statusTag);oldB=rect(shelfTag)}

        /** The tags' words as they are now, without their ground (the card draws that). [closing]: the places they will have. */
        fun retake(closing:Boolean){
            val prevA=RectF(oldA);val prevB=RectF(oldB)
            readTags();newA.set(oldA);newB.set(oldB)
            if(closing){oldA.set(prevA);oldB.set(prevB);shift=0f}
            val u=RectF(min(newA.left,newB.left),min(newA.top,newB.top),max(newA.right,newB.right),max(newA.bottom,newB.bottom))
            runCatching{Bitmap.createBitmap(u.width().toInt(),u.height().toInt(),Bitmap.Config.ARGB_8888)}.getOrNull()?.let{bmp->
                val c=Canvas(bmp)
                for((tg,r) in listOf(statusTag to newA,shelfTag to newB)){val bg=tg.background;tg.background=null
                    c.save();c.translate(r.left-u.left,r.top-u.top);tg.draw(c);c.restore();tg.background=bg}
                snapshot.setImageBitmap(bmp)
                snapshot.layoutParams=LayoutParams(bmp.width,bmp.height).apply{leftMargin=u.left.toInt();topMargin=u.top.toInt()}}}

        private fun lerp(x:RectF,y:RectF,k:Float)=RectF(x.left+(y.left-x.left)*k,x.top+(y.top-x.top)*k,x.right+(y.right-x.right)*k,x.bottom+(y.bottom-x.bottom)*k)

        private fun refreshTabs(){val s=Library.status(latest());tabIcon.kind=BookStatus.icon(s)
            tabText[0]?.text=BookStatus.name(s);tabText[1]?.text=BookShelves.of(latest()).joinToString(", ").ifBlank{"Без полки"}}

        private fun blur(v:View,r:Float){if(android.os.Build.VERSION.SDK_INT<31)return
            v.setRenderEffect(if(r<.5f)null else RenderEffect.createBlurEffect(r,r,Shader.TileMode.DECAL))}

        /** The tabs: the tapped tag and the other one; a pill under the chosen one slides across. */
        private inner class Header(private val w:Int):FrameLayout(a){
            private val pill=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Ui.fill(light)}
            init{clipChildren=false
                for(i in 0..1){val tab=a.line().apply{gravity=Gravity.CENTER;isClickable=true;isFocusable=true;setPadding(a.d(8),0,a.d(8),0)
                        contentDescription=if(i==0)"Статус" else "Полки";setOnClickListener{switchTo(i)};a.press(this)}
                    tab.addView(if(i==0)tabIcon else IconView(a,"shelves",a.fg),LinearLayout.LayoutParams(a.d(16),a.d(16)))
                    val tx=a.text("",Type.SECONDARY).apply{typeface=PolkaFonts.sans(500);setPadding(a.d(7),0,0,0);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END}
                    tabText[i]=tx;tab.addView(tx,LinearLayout.LayoutParams(-2,-2))
                    addView(tab,LayoutParams(w/2,-1).apply{leftMargin=i*(w/2)})}
                refreshTabs()}
            override fun dispatchDraw(c:Canvas){
                val at=secFrom+(secTo-secFrom)*sw;val half=w/2f
                tmp.set(at*half,0f,at*half+half,height.toFloat());c.drawRoundRect(tmp,a.d(Radius.R16).toFloat(),a.d(Radius.R16).toFloat(),pill)
                super.dispatchDraw(c)}
            fun tint(){for(i in 0..1){val on=if(i==secTo)sw else if(i==secFrom)1f-sw else 0f;tabText[i]?.setTextColor(ColorUtils.blendARGB(a.muted,a.fg,on))};invalidate()}
        }

        private fun switchTo(i:Int){if(i==secTo||closing)return
            switching?.cancel()
            // from wherever a switch under way had got to
            secFrom=secTo;secTo=i;sw=0f;applySwitch()
            if(reduced){sw=1f;applySwitch();return}
            switching=ValueAnimator.ofFloat(0f,1f).apply{duration=Motion.STANDARD;interpolator=MotionSpec.move
                addUpdateListener{sw=it.animatedValue as Float;applySwitch()};start()}}

        private fun applySwitch(){
            val from=bodies[secFrom]!!;val to=bodies[secTo]!!
            if(secFrom==secTo){from.alpha=1f;from.visibility=VISIBLE;blur(from,0f);bodies[1-secTo]?.visibility=GONE}
            else{val out=(sw/.5f).coerceIn(0f,1f);val inn=((sw-.3f)/.7f).coerceIn(0f,1f)
                from.visibility=if(sw>=1f)GONE else VISIBLE;to.visibility=VISIBLE
                from.alpha=1f-out;blur(from,a.d(8)*out);to.alpha=inn;blur(to,a.d(8)*(1f-inn))}
            header.tint();invalidate()}

        /** [morph]: tags 0 → card 1 (a spring passes 1 a little); [rows]: the rows and tabs out of their blur; [words]: how much of the tags' words is gone. */
        fun pose(morph:Float,rows:Float,words:Float){
            t=morph;rowsShown=rows;outShown=words
            bodyHost.alpha=rows;bodyHost.translationY=a.d(6)*(1f-rows);blur(bodyHost,a.d(8)*(1f-rows))
            header.alpha=rows;blur(header,a.d(8)*(1f-rows))
            snapshot.alpha=1f-words.coerceIn(0f,1f);blur(snapshot,a.d(8)*words)
            invalidate()}

        private fun cardBottom()=menuTop+headH+gapY+(bodyH[secFrom]+(bodyH[secTo]-bodyH[secFrom])*sw)+padB
        private fun card():RectF{cur.set(menuLeft,menuTop,menuLeft+menuW,cardBottom());return cur}
        override fun onDraw(c:Canvas){
            val m=RectF(card());val k=t.coerceIn(0f,1f)
            val fa=lerp(oldA,newA,shift);val fb=lerp(oldB,newB,shift)
            // the two pills first run together (their inner ends meet in the middle), then both stretch to the card
            val join=(t/.3f).coerceIn(0f,1f);val e=((t-.2f)/.8f).coerceIn(0f,1f);val mid=(fa.right+fb.left)/2f;val ov=a.d(6).toFloat()
            fun mix(x:Float,y:Float,q:Float)=x+(y-x)*q
            val a1=RectF(mix(fa.left,m.left,t),mix(fa.top,m.top,t),mix(mix(fa.right,mid+ov,join),m.right,e),mix(fa.bottom,m.bottom,t))
            val b1=RectF(mix(mix(fb.left,mid-ov,join),m.left,e),mix(fb.top,m.top,t),mix(fb.right,m.right,t),mix(fb.bottom,m.bottom,t))
            val rad=r0+(r1-r0)*k
            path.rewind();path.addRoundRect(a1,rad,rad,Path.Direction.CW);other.rewind();other.addRoundRect(b1,rad,rad,Path.Direction.CW);path.op(other,Path.Op.UNION)
            if(k>0f)FloatShade.draw(c,a,RectF(min(a1.left,b1.left),min(a1.top,b1.top),max(a1.right,b1.right),max(a1.bottom,b1.bottom)),rad,light,(255*k).roundToInt(),lift=Lift.OVER,bakeAs=m)
            // opaque all the way: the tags' own tint over the sheet turns into the menu's colour, nothing shows through
            fill.color=ColorUtils.blendARGB(start,Ui.menu(light),k);c.drawPath(path,fill)}

        override fun dispatchDraw(c:Canvas){
                val at=secFrom+(secTo-secFrom)*sw;val half=w/2f
                tmp.set(at*half,0f,at*half+half,height.toFloat());c.drawRoundRect(tmp,a.d(Radius.R16).toFloat(),a.d(Radius.R16).toFloat(),pill)
                super.dispatchDraw(c)}
            fun tint(){for(i in 0..1){val on=if(i==secTo)sw else if(i==secFrom)1f-sw else 0f;tabText[i]?.setTextColor(ColorUtils.blendARGB(a.muted,a.fg,on))};invalidate()}
        }

        private fun switchTo(i:Int){if(i==secTo||closing)return
            switching?.cancel()
            // from wherever a switch under way had got to
            secFrom=secTo;secTo=i;sw=0f;applySwitch()
            if(reduced){sw=1f;applySwitch();return}
            switching=ValueAnimator.ofFloat(0f,1f).apply{duration=Motion.STANDARD;interpolator=MotionSpec.move
                addUpdateListener{sw=it.animatedValue as Float;applySwitch()};start()}}

        private fun applySwitch(){
            val from=bodies[secFrom]!!;val to=bodies[secTo]!!
            if(secFrom==secTo){from.alpha=1f;from.visibility=VISIBLE;blur(from,0f);bodies[1-secTo]?.visibility=GONE}
            else{val out=(sw/.5f).coerceIn(0f,1f);val inn=((sw-.3f)/.7f).coerceIn(0f,1f)
                from.visibility=if(sw>=1f)GONE else VISIBLE;to.visibility=VISIBLE
                from.alpha=1f-out;blur(from,a.d(8)*out);to.alpha=inn;blur(to,a.d(8)*(1f-inn))}
            header.tint();invalidate()}

        /** [morph]: tags 0 → card 1 (a spring passes 1 a little); [rows]: the rows and tabs out of their blur; [words]: how much of the tags' words is gone. */
        fun pose(morph:Float,rows:Float,words:Float){
            t=morph;rowsShown=rows;outShown=words
            bodyHost.alpha=rows;bodyHost.translationY=a.d(6)*(1f-rows);blur(bodyHost,a.d(8)*(1f-rows))
            header.alpha=rows;blur(header,a.d(8)*(1f-rows))
            snapshot.alpha=1f-words.coerceIn(0f,1f);blur(snapshot,a.d(8)*words)
            invalidate()}

        private fun cardBottom()=menuTop+headH+gapY+(bodyH[secFrom]+(bodyH[secTo]-bodyH[secFrom])*sw)+padB
        private fun card():RectF{cur.set(menuLeft,menuTop,menuLeft+menuW,cardBottom());return cur}
        private fun pillAt(from:RectF,k:Float,m:RectF)=RectF(from.left+(m.left-from.left)*k,from.top+(m.top-from.top)*k,from.right+(m.right-from.right)*k,from.bottom+(m.bottom-from.bottom)*k)

        override fun onDraw(c:Canvas){
            val m=RectF(card());val k=t.coerceIn(0f,1f)
            val a1=pillAt(lerp(oldA,newA,shift),t,m);val b1=pillAt(lerp(oldB,newB,shift),t,m)
            val rad=r0+(r1-r0)*k
            path.rewind();path.addRoundRect(a1,rad,rad,Path.Direction.CW);other.rewind();other.addRoundRect(b1,rad,rad,Path.Direction.CW);path.op(other,Path.Op.UNION)
            if(k>0f)FloatShade.draw(c,a,RectF(min(a1.left,b1.left),min(a1.top,b1.top),max(a1.right,b1.right),max(a1.bottom,b1.bottom)),rad,light,(255*k).roundToInt(),lift=Lift.OVER,bakeAs=m)
            fill.color=ColorUtils.blendARGB(Ui.fill(light),Ui.menu(light),k);c.drawPath(path,fill)}

        override fun dispatchDraw(c:Canvas){c.save();c.clipPath(path);super.dispatchDraw(c);c.restore()}

        // a tap off the card closes it
        override fun onTouchEvent(e:MotionEvent):Boolean{if(e.actionMasked==MotionEvent.ACTION_UP&&!card().contains(e.x,e.y))close();return true}
        override fun onDetachedFromWindow(){if(view===this){clock?.cancel();switching?.cancel();statusTag.visibility=View.VISIBLE;shelfTag.visibility=View.VISIBLE;flush();if(a.buttonMenu===this@TagMenu)a.buttonMenu=null};super.onDetachedFromWindow()}
    }
}
