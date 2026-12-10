package app.polka.nativeapp

import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.graphics.RenderEffect
import android.graphics.Shader
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import kotlin.math.max

/**
 * The reader's bottom panel as the one place for its tools (approved «Читалка А: панель перестраивается через
 * размытие»): text settings, sounds and page editing open inside it instead of in windows of their own. The panel's
 * rows blur away, it takes the new height on a little spring, and the new rows come out of a blur one after another;
 * «‹» (or Back, or a tap on the page) runs it back. Pages stack («Текст» → «Ещё»).
 *
 * A page opened from the reader's rows closes downwards, so its head shows a chevron pointing down. Any page can be
 * opened to the whole reader (below the top bar) by dragging its grabber or head up; a drag down or a tap on the
 * grabber brings it back.
 */
internal class ReaderPanel(private val a:MainActivity,private val surface:LinearLayout){
    /** Every page keeps the page's colours ([MainActivity.readerTint]). [onReturn]: the page is on top again after the
     *  one over it went back; [onLeave]: the page is gone from the panel. Without a [title] there is no head (the editor's
     *  own buttons lead out). [scrolls]: a page taller than the room scrolls as a whole; [resize] gets the room a page
     *  has for its own scrolling parts (for a page that lays itself out, such as the book's contents). */
    class Page(val title:String?,val content:View,val right:View?=null,val onReturn:(()->Unit)?=null,val onLeave:(()->Unit)?=null,
               val scrolls:Boolean=true,val resize:((Int)->Unit)?=null)
    /** The reader's own rows (chapter, slider, tools). */
    val main=a.column()
    val stage=FrameLayout(a).apply{clipChildren=false;clipToPadding=false}
    private val stack=ArrayList<Pair<Page,View>>()
    val depth get()=stack.size
    val view:View get()=surface
    private var clock:ValueAnimator?=null;private var settle:(()->Unit)?=null
    /** The reader's own rows are shown again (lists in them may want to find their place anew). */
    var mainShown:(()->Unit)?=null
    /** The page is open to the whole reader (below the top bar) instead of its usual part of the screen. */
    var expanded=false;private set
    private val reduced get()=a.reducedMotion
    init{stage.addView(main,FrameLayout.LayoutParams(-1,-2,Gravity.TOP));surface.clipChildren=false;surface.clipToPadding=false}

    /** A page as built: its head, grabber and body; the body goes into a scroll when it is taller than the room. */
    private inner class Layer(val box:LinearLayout,val body:View,val page:Page,val chrome:Int){
        var scroll:SheetScroll?=null
        /** Lays the page out for the room the panel has now (the whole reader when expanded). */
        fun fit(){
            val room=cap()-chrome
            if(!page.scrolls){page.resize?.invoke(room.coerceAtLeast(a.d(200)));return}
            val natural=measured(body)
            val s=scroll
            if(natural<=room){
                if(s!=null){s.removeView(body);box.removeView(s);box.addView(body,LinearLayout.LayoutParams(-1,-2));scroll=null}
                return}
            val height=room.coerceAtLeast(a.d(120))
            if(s==null){
                box.removeView(body)
                // it cuts what scrolls past its top and foot, but reaches out to the panel's sides, where rings round chosen tiles sit
                val side=a.d(18)
                val fresh=SheetScroll(a,color,30,18).apply{isVerticalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_NEVER;clipToPadding=false;setPadding(side,0,side,foot);addView(body)
                    // its rows are cut at its own frame: with the panel's own clipping off they would run over the head
                    addOnLayoutChangeListener{v,l,t,r,b,_,_,_,_->v.clipBounds=android.graphics.Rect(0,0,r-l,b-t)}}
                box.addView(fresh,LinearLayout.LayoutParams(-1,height+foot).apply{leftMargin=-side;rightMargin=-side;bottomMargin=-foot})
                scroll=fresh
            }else{val lp=s.layoutParams as LinearLayout.LayoutParams;lp.height=height+foot;s.layoutParams=lp}
        }
    }

    fun push(page:Page){val from=top();val holder=layer(page,stack.isEmpty());stack.add(page to holder);switch(from,holder,false)}
    /** The top page changes for another in its place (the same move). */
    fun replace(page:Page){val old=stack.removeLastOrNull()?:return push(page);old.first.onLeave?.invoke();val holder=layer(page,stack.isEmpty());stack.add(page to holder);switch(old.second,holder,true)}
    /** The top page built anew in place, at once (a theme change: the reader's crossfade covers it). */
    fun rebuild(page:Page){val old=stack.removeLastOrNull()?:return;stage.removeView(old.second);val holder=layer(page,stack.isEmpty());stack.add(page to holder);holder.visibility=View.VISIBLE;(holder.tag as? Layer)?.fit()}
    fun back(){val old=stack.removeLastOrNull()?:return;old.first.onLeave?.invoke();switch(old.second,top(),true);stack.lastOrNull()?.first?.onReturn?.invoke()}
    /** Straight back to the reader's own rows, from however deep. */
    fun home(){if(stack.isEmpty())return;stack.forEach{it.first.onLeave?.invoke()};val old=stack.removeAt(stack.lastIndex);stack.forEach{(_,v)->stage.removeView(v)};stack.clear();switch(old.second,main,true)}
    /** A page that is the panel's whole content on its own (contents, pages): it opens from wherever the panel is, and
     *  «‹» leads straight back to the reader's own rows. */
    fun open(page:Page){if(stack.isEmpty())return push(page)
        val old=top();stack.forEach{(p,v)->p.onLeave?.invoke();if(v!==old)stage.removeView(v)};stack.clear()
        val holder=layer(page,true);stack.add(page to holder);switch(old,holder,true)}
    private fun top():View=stack.lastOrNull()?.second?:main
    /** The room a page gets at first: most of the screen less the head, the book still above. */
    fun room():Int=cap()-a.d(Size.HEADER+12)
    /** The room above the panel's rows: most of the screen, or — expanded — everything below the top bar. */
    private fun cap():Int{val host=surface.parent as? View;val h=host?.height?.takeIf{it>0}?:a.root.height
        // expanded: the panel's top (and the grabber over it) stays below the system's top bar and the camera cut-out
        return if(expanded)h-(host?.paddingTop?:0)-a.d(40)-surface.paddingTop-surface.paddingBottom else h*58/100}
    /** The panel's foot under its rows (the gap and the gesture bar): what scrolls reaches through it to the screen's edge. */
    val foot get()=surface.paddingBottom
    /** The colour under the panel's rows (for fades at a scrolling edge). */
    val color get()=a.readerTint?.panel?:a.sheetColor

    private fun layer(page:Page,root:Boolean):LinearLayout{
        val box=a.column().apply{clipChildren=false;clipToPadding=false}
        val ink=a.fg
        // the one window head, as on every sheet: «‹» on the left (a chevron down for a page that closes to the reader's rows), the title centred on the whole panel
        if(page.title!=null){(page.right?.parent as? ViewGroup)?.removeView(page.right)
            ensureGrip()
            val head=a.windowHead(page.title,false,ink,Ui.fill(a.light),{back()},page.right,down=root)
            head.setOnTouchListener(drag(false))
            box.addView(head,LinearLayout.LayoutParams(-1,a.d(Size.HEADER)).apply{leftMargin=-a.d(4);rightMargin=-a.d(4);topMargin=a.d(8);bottomMargin=a.d(12)})}
        (page.content.parent as? ViewGroup)?.removeView(page.content)
        box.addView(page.content,LinearLayout.LayoutParams(-1,-2))
        box.measure(View.MeasureSpec.makeMeasureSpec(stageWidth(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
        val chrome=box.measuredHeight-page.content.measuredHeight
        val layer=Layer(box,page.content,page,chrome)
        box.tag=layer
        stage.addView(box,FrameLayout.LayoutParams(-1,-2,Gravity.TOP))
        box.visibility=View.INVISIBLE
        return box
    }

    /** The grabber over a page's head: a short pill; a tap or a drag opens the page to the whole reader and back. */
    private var grip:SheetGrip?=null;private var gripShown=0f
    /** The grabber floats above the panel's top edge, outside the panel, over the reader's page; only a page has one. */
    private fun ensureGrip(){if(grip!=null)return;val host=surface.parent as? ViewGroup?:return
        // a page with a head (not the text editor, which cannot be pulled open or shut) has the grabber; it fades in and out with the page
        grip=SheetGrip(a,surface,{a.bg}){val want=if(stack.lastOrNull()?.first?.title!=null)surface.alpha else 0f;gripShown+=(want-gripShown).coerceIn(-.14f,.14f);gripShown}.apply{isClickable=true;isFocusable=true;contentDescription="Развернуть на весь экран"
            setOnTouchListener(drag(true));setOnClickListener{setExpanded(!expanded)}}
        host.addView(grip,SheetGrip.params(a,34))}

    /** A drag up opens the page to the whole reader, a drag down brings it back; a tap ([tap]) toggles it. */
    private fun drag(tap:Boolean):View.OnTouchListener{var y0=0f
        return View.OnTouchListener{_,e->
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->y0=e.rawY
                MotionEvent.ACTION_UP->{val dy=e.rawY-y0;val slop=a.d(12)
                    if(dy<-slop)setExpanded(true) else if(dy>slop)setExpanded(false) else if(tap)setExpanded(!expanded)}
            }
            true}}

    private fun stageWidth()=stage.width.takeIf{it>0}?:(surface.width-surface.paddingLeft-surface.paddingRight)
    private fun measured(v:View):Int{v.measure(View.MeasureSpec.makeMeasureSpec(stageWidth(),View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));return v.measuredHeight}

    /** Opens the top page to the whole reader, or closes it back to its usual part of the screen (the rows follow on the spring). */
    fun setExpanded(on:Boolean){
        val shown=top();if(on==expanded||shown===main)return
        expanded=on;surface.haptic(a,Haptic.THRESHOLD)
        clock?.cancel();settle?.invoke();settle=null
        val lp=stage.layoutParams;val startH=stage.height
        (shown.tag as? Layer)?.fit()
        val target=measured(shown)
        if(reduced||startH<=0||!surface.isShown){lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;stage.layoutParams=lp;return}
        // the stage reveals the page from its top as it grows, so the rows below never show past the panel's foot
        stage.clipChildren=true;lp.height=startH;stage.layoutParams=lp
        val spring=Motion.expand
        clock=ValueAnimator.ofFloat(0f,spring.duration.toFloat()).apply{duration=spring.duration;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                lp.height=(startH+(target-startH)*spring.interpolator.getInterpolation((ms/spring.duration).coerceIn(0f,1f))).toInt().coerceAtLeast(0);stage.layoutParams=lp}
            addListener(object:AnimatorListenerAdapter(){var cancelled=false
                override fun onAnimationCancel(x:android.animation.Animator){cancelled=true}
                override fun onAnimationEnd(x:android.animation.Animator){if(!cancelled){stage.clipChildren=false;lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;stage.layoutParams=lp}}})
            start()}
    }

    /** The rows that come and go one after another: the main rows, or a page's head and its content's rows. */
    private fun rows(layer:View):List<View>{
        if(layer===main)return (0 until main.childCount).map{main.getChildAt(it)}.filter{it.visibility==View.VISIBLE}
        val box=layer as ViewGroup;val out=ArrayList<View>()
        for(i in 0 until box.childCount){val c=box.getChildAt(i)
            if(c is LinearLayout&&c.orientation==LinearLayout.VERTICAL&&c.childCount in 2..8)for(j in 0 until c.childCount)c.getChildAt(j).takeIf{it.visibility==View.VISIBLE}?.let{out.add(it)}
            else out.add(c)}
        return out}

    private fun blur(v:View,r:Float){if(android.os.Build.VERSION.SDK_INT<31)return;v.setRenderEffect(if(r<.5f)null else RenderEffect.createBlurEffect(r,r,Shader.TileMode.DECAL))}
    private fun pose(v:View,shown:Float,dy:Float,radius:Float){v.alpha=shown;v.translationY=dy;blur(v,radius)}

    private fun switch(from:View,to:View,drop:Boolean){
        clock?.cancel();settle?.invoke();settle=null
        // the surface takes the page's colours (or the reader's again); the reader's own rows are never expanded
        to.visibility=View.VISIBLE
        if(to===main){expanded=false;mainShown?.invoke()}
        val lp=stage.layoutParams
        val startH=stage.height
        (to.tag as? Layer)?.fit()
        val target=measured(to)
        val out=rows(from);val come=rows(to)
        fun end(){out.forEach{pose(it,1f,0f,0f)};come.forEach{pose(it,1f,0f,0f)};from.visibility=View.GONE;if(drop)stage.removeView(from)
            lp.height=ViewGroup.LayoutParams.WRAP_CONTENT;stage.layoutParams=lp}
        if(reduced||startH<=0||!surface.isShown){end();return}
        settle={end()}
        come.forEach{pose(it,0f,a.d(8).toFloat(),a.d(8).toFloat())}
        lp.height=startH;stage.layoutParams=lp
        val spring=Motion.expand
        val total=max(spring.duration,Motion.FAST+Motion.STEP*come.size+Motion.STANDARD)
        var hidden=false
        clock=ValueAnimator.ofFloat(0f,total.toFloat()).apply{duration=total;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                if(!hidden){val k=MotionSpec.exit.getInterpolation((ms/160f).coerceIn(0f,1f));out.forEach{v->pose(v,1f-k,-a.d(6)*k,a.d(6)*k)}
                    if(ms>=160f){hidden=true;from.visibility=View.GONE}}
                lp.height=(startH+(target-startH)*spring.interpolator.getInterpolation((ms/spring.duration).coerceIn(0f,1f))).toInt().coerceAtLeast(0);stage.layoutParams=lp
                come.forEachIndexed{i,v->val u=MotionSpec.enter.getInterpolation(((ms-Motion.FAST-Motion.STEP*i)/Motion.STANDARD.toFloat()).coerceIn(0f,1f));pose(v,u,a.d(8)*(1f-u),a.d(8)*(1f-u))}}
            addListener(object:AnimatorListenerAdapter(){var cancelled=false
                override fun onAnimationCancel(x:android.animation.Animator){cancelled=true}
                override fun onAnimationEnd(x:android.animation.Animator){if(!cancelled){settle=null;end()}}})
            start()}
    }
}
