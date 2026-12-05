package app.polka.nativeapp

import android.animation.ValueAnimator
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.Shader
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView

/**
 * A quote's note written in place. Opened from a quote's card, that card itself is rebuilt where it stands: its buttons
 * and old note blur away while the field, the photos and «Готово» unfold under the quote and the list below makes room.
 * Without a card (a quote just made in the reader) the same card floats over the blurred page. «Готово» or Back keeps
 * what was written. [source]: the card it was opened from, if any.
 */
internal class NoteFocus(private val a:MainActivity,private val fragment:String,private val ink:Int,private val value:String,
                         private val saved:String,private val savedPhotos:List<String>,private val source:View?,
                         private val done:(String,List<NotePhotos.Photo>)->Unit){
    private val light=a.light
    private val reduced get()=a.reducedMotion
    private val layer=object:FrameLayout(a){
        // a tap on the blurred page puts the note away (kept, as everywhere a note is written)
        override fun onTouchEvent(e:MotionEvent):Boolean{if(e.actionMasked==MotionEvent.ACTION_UP)finish();return true}}
    private val card=a.column()
    /** The note's own part (field, photos, «Готово»): it grows out of the card. */
    private val extra=a.column()
    /** The quote's own card in its list, if it was opened from there: it is rebuilt where it stands. */
    private val host=(source as? LinearLayout)?.takeIf{it.isAttachedToWindow&&it.width>0&&it.childCount>=4&&it.getChildAt(it.childCount-1) is LinearLayout}
    private lateinit var input:EditText
    private val photos=savedPhotos.map{NotePhotos.Photo(it,null)}.toMutableList()
    private val strip=a.line().apply{clipChildren=false;clipToPadding=false}
    private lateinit var stripScroll:HorizontalScrollView
    private val behind=ArrayList<View>()
    private val olds=ArrayList<View>()
    /** The card's footer row: the round buttons move into [btnRow] (beside «Готово», which takes their place) and come back. */
    private val btnRow=a.line()
    private val btns=ArrayList<Pair<View,android.view.ViewGroup.LayoutParams>>()
    private var wrap:FrameLayout?=null
    private val doneBtn=a.text("Готово",Type.TEXT,a.bg,true).apply{gravity=Gravity.CENTER;setPadding(a.d(18),0,a.d(18),0);background=a.shape(a.fg,Radius.R20);isClickable=true;isFocusable=true;a.press(this);setOnClickListener{finish()}}
    private val keepVisible=android.view.ViewTreeObserver.OnGlobalLayoutListener{ensureVisible()}
    private val oldBox=a.column()
    private var oldH=0
    private var extraH=0
    private var clock:ValueAnimator?=null
    private var shown=0f
    private var closing=false
    /** How far below its place the floating card (no source) starts. */
    private var fromY=0f

    fun show(){
        a.releaseTextFocus()
        // the reader keeps its page as it is while the keyboard is up (the card is above the keyboard anyway)
        a.reader?.imeFollower={}
        build()
        val h=host
        if(h!=null){
            // the note and the photos between the quote and the rule fold away; the field and the photos unfold in their place
            val w=View.MeasureSpec.makeMeasureSpec(h.width-h.paddingLeft-h.paddingRight,View.MeasureSpec.EXACTLY);val any=View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED)
            repeat(h.childCount-4){val v=h.getChildAt(2);h.removeViewAt(2);olds.add(v);oldBox.addView(v,v.layoutParams)}
            oldBox.measure(w,any);oldH=oldBox.measuredHeight
            extra.measure(w,any);extraH=extra.measuredHeight
            h.addView(oldBox,2,LinearLayout.LayoutParams(-1,oldH));h.addView(extra,3,LinearLayout.LayoutParams(-1,0))
            // the footer keeps the chapter and the date; «Готово» takes the place of the round buttons
            val foot=h.getChildAt(h.childCount-1) as LinearLayout
            while(foot.childCount>1){val v=foot.getChildAt(1);foot.removeViewAt(1);btns.add(v to v.layoutParams);btnRow.addView(v,v.layoutParams)}
            val box=FrameLayout(a).apply{addView(btnRow,FrameLayout.LayoutParams(-2,-2,Gravity.END or Gravity.CENTER_VERTICAL));addView(doneBtn,FrameLayout.LayoutParams(-2,a.d(38),Gravity.END or Gravity.CENTER_VERTICAL))}
            foot.addView(box,LinearLayout.LayoutParams(-2,-2));wrap=box
            doneBtn.alpha=0f;doneBtn.visibility=View.INVISIBLE
            a.noteFocus=this
            h.viewTreeObserver.addOnGlobalLayoutListener(keepVisible)
            focusInput();run(true){}
            return}
        layer.isClickable=true;layer.elevation=a.d(60).toFloat();layer.clipChildren=false
        val side=a.d(16);val top=topInset()+a.d(12)
        val lp=FrameLayout.LayoutParams(-1,-2,Gravity.TOP).apply{leftMargin=side;rightMargin=side;topMargin=top}
        fromY=a.d(48).toFloat()
        layer.addView(card,lp)
        for(i in 0 until a.root.childCount)a.root.getChildAt(i).let{if(it.visibility==View.VISIBLE)behind.add(it)}
        a.root.addView(layer,FrameLayout.LayoutParams(-1,-1))
        a.noteFocus=this
        focusInput();run(true){}
    }

    /** The keyboard comes with the card's first frame, not after its motion. */
    private fun focusInput(){input.post{if(closing)return@post;input.requestFocus();(a.getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(input,android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)}}

    /** With the keyboard up, the card is scrolled so that its foot stays above it. */
    private fun ensureVisible(){val h=host?:return;if(!h.isAttachedToWindow||closing)return
        val ime=androidx.core.view.ViewCompat.getRootWindowInsets(h)?.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom?:0;if(ime<=0)return
        val at=IntArray(2);h.getLocationOnScreen(at);val over=at[1]+h.height-(h.rootView.height-ime-a.d(12))
        var p:View?=h.parent as? View;while(p!=null&&p !is ScrollView)p=p.parent as? View
        (p as? ScrollView)?.let{if(over>0)it.scrollBy(0,minOf(over,(at[1]-topInset()-a.d(8)).coerceAtLeast(0)))}}

    /** Keeps what was written and puts the note away. */
    fun finish(){if(closing)return;closing=true;a.noteFocus=null
        val v=input.text.toString().trim();val changed=v!=saved.trim()||photos.any{it.id==null}||photos.mapNotNull{it.id}!=savedPhotos
        a.releaseTextFocus()
        run(false){a.reader?.imeFollower=null
            host?.let{h->h.viewTreeObserver.removeOnGlobalLayoutListener(keepVisible);h.removeView(extra);h.removeView(oldBox);oldBox.removeAllViews();olds.forEachIndexed{i,o->h.addView(o,2+i,o.layoutParams)}
                (h.getChildAt(h.childCount-1) as? LinearLayout)?.let{foot->wrap?.let{foot.removeView(it)};btnRow.removeAllViews();btns.forEach{(v,lp)->foot.addView(v,lp)}}}
            if(host==null)(layer.parent as? android.view.ViewGroup)?.removeView(layer)
            if(changed)done(v,photos.toList())}
    }

    private fun topInset()=androidx.core.view.ViewCompat.getRootWindowInsets(a.root)?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top?:a.d(24)

    private fun build(){
        if(host==null){a.quoteSurface(card);card.setPadding(a.d(18),a.d(14),a.d(14),a.d(10));card.isClickable=true
        // the quote as on its card: the mark in its colour, the line in the margin
        card.addView(a.text("“",Type.NUMBER,ink,true,true).apply{includeFontPadding=false;gravity=Gravity.TOP;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO},LinearLayout.LayoutParams(a.d(30),a.d(26)).apply{topMargin=a.d(4)})
        val body=a.line().apply{gravity=Gravity.TOP}
        body.addView(View(a).apply{background=a.shape(ink,2)},LinearLayout.LayoutParams(a.d(3),-1).apply{rightMargin=a.d(14)})
        body.addView(a.text(fragment,Type.TITLE,serif=true).apply{cssLeading(1.55f);maxLines=4;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,0,a.d(4),0)},LinearLayout.LayoutParams(0,-2,1f))
        card.addView(body,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(6)})}
        // the note, written where it stands on the card: plain text under the fragment
        input=EditText(a).apply{typeface=PolkaFonts.sans(400);setText(value);hint="Ваша заметка";setTextColor(a.fg);setHintTextColor(a.muted);textSize=Type.BODY;background=null
            isSingleLine=false;minLines=2;maxLines=6;gravity=Gravity.TOP or Gravity.START;setLineSpacing(0f,1.3f);setPadding(0,a.d(4),a.d(4),a.d(4))
            imeOptions=android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
            if(Build.VERSION.SDK_INT>=29){textCursorDrawable=android.graphics.drawable.GradientDrawable().apply{setColor(a.fg);setSize(a.d(2),a.d(20))};highlightColor=Ui.alpha(a.fg,0x33)}
            setSelection(text.length)}
        extra.addView(input,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(12)})
        stripScroll=HorizontalScrollView(a).apply{isHorizontalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_NEVER;clipToPadding=false;addView(strip)}
        extra.addView(stripScroll,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(8)})
        fillStrip()
        // floating (no card to keep): its own rule and footer; in a card the card's own are used
        if(host==null){
            extra.addView(View(a).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(-1,1).apply{topMargin=a.d(12)})
            val foot=a.line().apply{gravity=Gravity.CENTER_VERTICAL or Gravity.END;setPadding(0,a.d(10),0,a.d(2))}
            foot.addView(doneBtn,LinearLayout.LayoutParams(-2,a.d(38)))
            extra.addView(foot,LinearLayout.LayoutParams(-1,-2))}
        if(host==null)card.addView(extra,LinearLayout.LayoutParams(-1,-2))
    }

    /** The note's photos: small squares with a cross, «Фото» last (to add one). */
    private fun fillStrip(){strip.removeAllViews();val size=a.d(56)
        photos.forEachIndexed{_,p->val cell=FrameLayout(a)
            val img=NotePhotos.tile(a,size,a.d(10));cell.addView(img,FrameLayout.LayoutParams(size,size))
            if(p.id!=null)NotePhotos.load(a,p.id,size){bmp->img.setImageBitmap(bmp)} else img.setImageBitmap(NotePhotos.preview(p,size))
            img.setOnClickListener{p.id?.let{NotePhotos.show(a,photos.mapNotNull{it.id},photos.filter{it.id!=null}.indexOf(p))}}
            cell.addView(FrameLayout(a).apply{background=android.graphics.drawable.GradientDrawable().apply{shape=android.graphics.drawable.GradientDrawable.OVAL;setColor(Ui.OVER_PICTURE)};isClickable=true;contentDescription="Убрать фото"
                addView(IconView(a,"x",Color.WHITE),FrameLayout.LayoutParams(a.d(10),a.d(10),Gravity.CENTER))
                setOnClickListener{photos.remove(p);fillStrip()}},FrameLayout.LayoutParams(a.d(20),a.d(20),Gravity.TOP or Gravity.END).apply{setMargins(0,a.d(4),a.d(4),0)})
            strip.addView(cell,LinearLayout.LayoutParams(size,size).apply{marginEnd=a.d(8)})}
        if(photos.size<NotePhotos.MAX){val add=a.line().apply{gravity=Gravity.CENTER;isClickable=true;isFocusable=true;contentDescription="Добавить фото"
                background=a.shape(Ui.fill(light),Radius.R20);setPadding(a.d(14),0,a.d(16),0);a.press(this)
                addView(IconView(a,"camera",a.muted),LinearLayout.LayoutParams(a.d(18),a.d(18)))
                addView(a.text("Фото",Type.SECONDARY,a.muted).apply{typeface=PolkaFonts.sans(500);setPadding(a.d(8),0,0,0)})
                setOnClickListener{NotePhotos.pick(a,NotePhotos.MAX-photos.size){got->got.take(NotePhotos.MAX-photos.size).forEach{photos.add(NotePhotos.Photo(null,it))};fillStrip()
                    stripScroll.post{stripScroll.fullScroll(View.FOCUS_RIGHT)}}}}
            strip.addView(add,LinearLayout.LayoutParams(-2,a.d(38)))}}

    /** In ([on]) or out: the page blurs and dims, the card flies between its place in the list and the top; [then] at the end. */
    private fun run(on:Boolean,then:()->Unit){
        clock?.cancel()
        val target=if(on)1f else 0f
        if(reduced){pose(target);then();return}
        val start=shown
        val sp=Motion.expand
        clock=ValueAnimator.ofFloat(0f,1f).apply{duration=if(on)sp.duration else Motion.STANDARD;interpolator=if(on)sp.interpolator else MotionSpec.move
            addUpdateListener{pose(start+(target-start)*(it.animatedValue as Float))}
            addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(x:android.animation.Animator){then()}})
            start()}}

    /** [k]: 0 the card as it was (or in its list) and the page sharp, 1 the note open. */
    private fun pose(k:Float){shown=k
        val c=k.coerceIn(0f,1f)
        val inner=((k-.2f)/.8f).coerceIn(0f,1f)
        extra.alpha=inner
        (extra.layoutParams as? LinearLayout.LayoutParams)?.let{val hh=if(host!=null)(if(k>=1f)-2 else (extraH*c).toInt()) else -2;if(it.height!=hh){it.height=hh;extra.layoutParams=it}}
        if(Build.VERSION.SDK_INT>=31){val er=a.d(10)*(1f-inner);extra.setRenderEffect(if(er<.5f)null else RenderEffect.createBlurEffect(er,er,Shader.TileMode.CLAMP))}
        if(host!=null){
            val gone=(c/.55f).coerceIn(0f,1f)
            oldBox.alpha=1f-gone
            (oldBox.layoutParams as LinearLayout.LayoutParams).let{val hh=if(k<=0f)oldH else (oldH*(1f-c)).toInt();if(it.height!=hh){it.height=hh;oldBox.layoutParams=it}}
            if(Build.VERSION.SDK_INT>=31){val gr=a.d(10)*gone;oldBox.setRenderEffect(if(gr<.5f)null else RenderEffect.createBlurEffect(gr,gr,Shader.TileMode.CLAMP))}
            // the round buttons blur away and «Готово» comes in their place
            btnRow.alpha=1f-gone;btnRow.visibility=if(gone>=1f)View.INVISIBLE else View.VISIBLE
            doneBtn.alpha=inner;doneBtn.visibility=if(inner<=0f)View.INVISIBLE else View.VISIBLE
            if(Build.VERSION.SDK_INT>=31){val dr=a.d(8)*(1f-inner);doneBtn.setRenderEffect(if(dr<.5f)null else RenderEffect.createBlurEffect(dr,dr,Shader.TileMode.CLAMP));val br=a.d(8)*gone;btnRow.setRenderEffect(if(br<.5f)null else RenderEffect.createBlurEffect(br,br,Shader.TileMode.CLAMP))}
            return}
        layer.setBackgroundColor(Ui.scrim(light,c))
        card.translationY=fromY*(1f-k)
        card.alpha=c
        if(Build.VERSION.SDK_INT>=31){val r=a.d(18)*c
            behind.forEach{it.setRenderEffect(if(r<.5f)null else RenderEffect.createBlurEffect(r,r,Shader.TileMode.CLAMP))}}}
}

/** Writes or changes a quote's note in place (see [NoteFocus]). */
internal fun MainActivity.noteFocus(fragment:String,ink:Int,value:String,saved:String,savedPhotos:List<String>,source:View?,done:(String,List<NotePhotos.Photo>)->Unit)=
    NoteFocus(this,fragment,ink,value,saved,savedPhotos,source,done).show()
