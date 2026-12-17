package app.polka.nativeapp

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/** The pill of a tag in its resting look (the fill and the thin edge of an unchosen genre); [edge] and [width] for the one being edited. */
private fun pill(a:MainActivity,filled:Boolean,edge:Int=Ui.alpha(a.muted,0x70),width:Float=1f)=GradientDrawable().apply{
    if(filled)setColor(Ui.pressed(a.light)) else setColor(android.graphics.Color.TRANSPARENT)
    cornerRadius=a.d(18).toFloat();setStroke((a.resources.displayMetrics.density*width).toInt().coerceAtLeast(1),edge)}

/** «Ещё 12» / «Свернуть» after the genres: a plate like the library's filter chips («Статус ⌄»): a chevron after the name, which turns over as the list opens. */
internal class GenreMore(private val a:MainActivity,private val tap:()->Unit):LinearLayout(a){
    private val label=a.text("",Type.TEXT,a.muted).apply{typeface=PolkaFonts.sans(500);includeFontPadding=false}
    private val chevron=IconView(a,"chevdown",Ui.alpha(a.muted,0xaa))
    init{orientation=HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;minimumHeight=a.d(36);setPadding(a.d(15),0,a.d(10),0);background=GradientDrawable().apply{setColor(Ui.fill(a.light));cornerRadius=a.d(18).toFloat()}
        addView(label);addView(chevron,LayoutParams(a.d(16),a.d(16)).apply{marginStart=a.d(4)})
        isClickable=true;isFocusable=true;a.press(this);setOnClickListener{haptic(a,Haptic.SELECT);tap()}}
    /** [n] genres are held back; [open]: they are all in view. */
    fun show(open:Boolean,n:Int){label.text=if(open)"Свернуть" else "Ещё $n"
        val to=if(open)180f else 0f;if(a.reducedMotion||!isAttachedToWindow)chevron.rotation=to else chevron.animate().rotation(to).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.enter).start()}
}

/**
 * «Свой жанр»: an outlined pill with a plus, the height of a genre but empty inside, so it reads as an action. A tap turns it into a field in the same place with a clear edge; the keyboard's
 * «Готово», or a tap anywhere else, puts the typed name in (the pill goes back to its label); left empty it goes back as it was.
 */
internal class OwnGenreChip(private val a:MainActivity,private val add:(String)->Unit):FrameLayout(a){
    private val label=TextView(a).apply{text="+ Свой жанр";gravity=Gravity.CENTER_VERTICAL;textSize=Type.TEXT;typeface=PolkaFonts.sans(500);setTextColor(a.fg);includeFontPadding=false;setPadding(a.d(15),0,a.d(15),0)}
    private val field=EditText(a).apply{typeface=PolkaFonts.sans(500);textSize=Type.TEXT;setTextColor(a.fg);setHint("Название");setHintTextColor(Ui.alpha(a.muted,0x88));background=null;includeFontPadding=false
        setPadding(a.d(15),0,a.d(15),0);isSingleLine=true;gravity=Gravity.CENTER_VERTICAL;visibility=GONE;alpha=0f
        imeOptions=EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES}
    /** One outline for the whole life of the pill: it only gets a little brighter and thicker while a name is typed, it is never swapped for another. */
    private val ring=GradientDrawable().apply{setColor(android.graphics.Color.TRANSPARENT);cornerRadius=a.d(18).toFloat()}
    private var editing=false
    /** 0 = the pill at rest, 1 = the field open. */
    private var open=0f
    private var morph:ValueAnimator?=null
    init{background=ring;paint(0f);isClickable=true;isFocusable=true;a.press(this)
        addView(label,LayoutParams(-2,a.d(36),Gravity.CENTER_VERTICAL));addView(field,LayoutParams(-1,a.d(36),Gravity.CENTER_VERTICAL))
        setOnClickListener{if(!editing)begin()}
        field.setOnEditorActionListener{_,_,_->finish();true}}
    private fun paint(k:Float){val idle=Ui.alpha(a.muted,0x70);val lit=Ui.alpha(a.fg,0xB0)
        ring.setStroke(((1f+.5f*k)*a.resources.displayMetrics.density).toInt().coerceAtLeast(1),androidx.core.graphics.ColorUtils.blendARGB(idle,lit,k))}
    private fun width(w:Int){layoutParams=layoutParams?.apply{width=w};requestLayout()}
    private fun tapAway():TapAway?{var p=parent;while(p!=null&&p !is TapAway)p=p.parent;return p as? TapAway}
    /** The pill widens in its own place to the end of its row (it never drops to the next one), the label gives way to the field. */
    private fun go(to:Float,room:Int,done:()->Unit){morph?.cancel()
        val from=open;val w0=width
        fun apply(k:Float){open=k;paint(k);label.alpha=(1f-k*2f).coerceIn(0f,1f);field.alpha=((k-.35f)/.65f).coerceIn(0f,1f)}
        if(a.reducedMotion||!isAttachedToWindow||from==to){apply(to);width(room);done();return}
        morph=ValueAnimator.ofFloat(0f,1f).apply{duration=Motion.STANDARD;interpolator=MotionSpec.enter
            addUpdateListener{val q=it.animatedValue as Float;val k=from+(to-from)*q;apply(k);width((w0+(room-w0)*q).toInt().coerceAtLeast(1))}
            addListener(object:android.animation.AnimatorListenerAdapter(){var cancelled=false
                override fun onAnimationCancel(x:android.animation.Animator){cancelled=true}
                override fun onAnimationEnd(x:android.animation.Animator){if(!cancelled)done()}})
            start()}}
    private fun begin(){editing=true;haptic(a,Haptic.SELECT)
        field.setText("");field.visibility=VISIBLE
        val row=parent as? View;val room=((row?.width?:0)-left).coerceAtLeast(width)
        tapAway()?.let{t->t.guard=this;t.away={finish()}}
        // the keyboard comes up with the widening, not after it
        field.requestFocus();(a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field,0)
        go(1f,room){label.visibility=GONE}}
    fun finish(){if(!editing)return;editing=false
        tapAway()?.let{t->t.guard=null;t.away=null}
        val typed=field.text.toString();field.clearFocus();label.visibility=VISIBLE
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken,0)
        label.measure(MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
        go(0f,label.measuredWidth){field.visibility=GONE;width(ViewGroup.LayoutParams.WRAP_CONTENT)}
        if(typed.isNotBlank())add(typed)}
}

/** A column that tells when a touch begins outside of [guard] (a field being edited), so the field can be finished first; the touch goes on as usual. */
internal class TapAway(a:MainActivity):LinearLayout(a){
    var guard:View?=null
    var away:(()->Unit)?=null
    init{orientation=VERTICAL}
    override fun dispatchTouchEvent(e:MotionEvent):Boolean{
        if(e.actionMasked==MotionEvent.ACTION_DOWN){val g=guard;val f=away
            if(g!=null&&f!=null){val at=IntArray(2);g.getLocationOnScreen(at)
                if(e.rawX<at[0]||e.rawX>at[0]+g.width||e.rawY<at[1]||e.rawY>at[1]+g.height)f()}}
        return super.dispatchTouchEvent(e)}
}

/**
 * The genres' flow that folds: the chips in [hidden] are the ones that show only when it is open. They do not move: the box
 * grows over them, and they come in the way the app's menus do (fading in from a little below, out of a blur) while the
 * height follows on the same curve; whatever stands under the box goes down with it.
 */
internal class FoldBox(private val a:MainActivity,private val flow:FlowRow,private val rows:Int=5):ViewGroup(a){
    private var hidden:Set<View> = emptySet()
    var isOpen=false;private set
    /** Told how many tags lie below the visible lines. */
    var onFold:((Int)->Unit)?=null
    private var p=0f
    private var revealOk=false
    private var shown=-1;private var goal=-1
    private val revealing=HashSet<View>()
    private var pAnim:ValueAnimator?=null;private var hAnim:ValueAnimator?=null
    init{clipChildren=true;clipToPadding=true;addView(flow)}
    /** [k] 0 → gone (a little low, blurred), 1 → in its place. */
    private fun look(c:View,k:Float){c.alpha=k;c.translationY=a.d(8)*(1f-k)
        if(android.os.Build.VERSION.SDK_INT>=31){val r=a.d(8)*(1f-k);c.setRenderEffect(if(r<.5f)null else android.graphics.RenderEffect.createBlurEffect(r,r,android.graphics.Shader.TileMode.DECAL))}}
    fun setOpen(v:Boolean,animate:Boolean){
        if(v==isOpen)return
        isOpen=v;val to=if(v)1f else 0f;pAnim?.cancel()
        if(!animate||a.reducedMotion||!isLaidOut)p=to
        else pAnim=ValueAnimator.ofFloat(p,to).apply{duration=Motion.EMPHASIS;interpolator=MotionSpec.enter;addUpdateListener{p=it.animatedValue as Float;fade();requestLayout()};start()}
        fade();requestLayout()}
    /** The tags were put in another order: those that come out of the fold with it may come in softly. */
    fun refreshed(animate:Boolean){revealOk=animate;requestLayout()}
    private fun fade(){for(i in 0 until flow.childCount){val c=flow.getChildAt(i)
        if(c in hidden)look(c,p) else if(c !in revealing&&c.alpha!=1f)look(c,1f)}}
    override fun onMeasure(ws:Int,hs:Int){val w=MeasureSpec.getSize(ws)
        flow.measure(MeasureSpec.makeMeasureSpec(w,MeasureSpec.EXACTLY),MeasureSpec.makeMeasureSpec(0,MeasureSpec.UNSPECIFIED))
        val full=flow.measuredHeight
        // the fold always falls between two lines, so nothing that is hidden stands in a line that is shown
        val (edge,below)=flow.fold(rows,w)
        if(below!=hidden){
            val becoming=if(revealOk&&!a.reducedMotion&&p<=0.01f&&!isOpen)hidden-below else emptySet()
            hidden=below;fade()
            becoming.forEach{v->revealing.add(v)
                ValueAnimator.ofFloat(0f,1f).apply{duration=Motion.STANDARD;interpolator=MotionSpec.enter;addUpdateListener{look(v,it.animatedValue as Float)}
                    addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(an:android.animation.Animator){revealing.remove(v);look(v,1f)}});start()}}
            post{onFold?.invoke(below.size)}}
        revealOk=false
        val folded=if(below.isEmpty())full else edge
        val target=folded+((full-folded)*p).toInt()
        if(shown<0||!isLaidOut){shown=target;goal=target}
        else if(pAnim?.isRunning==true){hAnim?.cancel();shown=target;goal=target}
        else if(target!=goal){goal=target;val from=shown;hAnim?.cancel()
            if(a.reducedMotion)shown=target else hAnim=ValueAnimator.ofInt(from,target).apply{duration=Motion.STANDARD;interpolator=MotionSpec.enter;addUpdateListener{shown=it.animatedValue as Int;requestLayout()};start()}}
        setMeasuredDimension(w,shown)}
    override fun onLayout(changed:Boolean,l:Int,t:Int,r:Int,b:Int){flow.layout(0,0,r-l,flow.measuredHeight)}
}
