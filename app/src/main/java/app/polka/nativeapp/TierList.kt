package app.polka.nativeapp

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*
import org.json.JSONObject
import kotlin.math.*

/** Ratings shown as tiers: S is five stars, D is one. Dropping a book into another row changes its rating. */
internal object Tiers {
    val letters=listOf("S","A","B","C","D")
    val names=listOf("Любимые","Понравились","Неплохо","Так себе","Не понравились")
    fun of(book:JSONObject)=Rating.halves(book).let{h->if(h>0)5-(h+1)/2 else -1}
    /** Light and deep tone of each tier's letter. Approved «Приглушённая»: the classic tier-list order (S red, A orange,
     *  B amber, C yellow, D green), quieter and denser so it sits on the app's graphite; deeper on a light page. */
    fun tone(a:MainActivity,k:Int):Pair<Int,Int> =Palette.tier(a.light,k)
    /** Finished books of [year] (all of them when null), own order inside a tier first, then the latest finished. */
    fun books(model:ReadingStatistics,year:Int?)=model.finishedAll.filter{year==null||it.date?.year==year}.map{it.book}
    fun sorted(list:List<JSONObject>)=list.sortedWith(compareBy<JSONObject>{it.optDouble("tierPos",Double.MAX_VALUE)}.thenByDescending{it.optLong("completedAt")})
    fun years(model:ReadingStatistics)=model.finishedAll.mapNotNull{it.date?.year}.distinct().sortedDescending()

    // ── a series of comics is one place in the list (approved «Веер»): its read issues fanned behind the first ──
    /** The series a comic belongs to (null for books, PDFs and comics without one). */
    fun seriesKey(b:JSONObject):String?=if(isComic(b))b.str("series").trim().lowercase().takeIf{it.isNotBlank()} else null
    /** The issues behind each series place, by the place's id. */
    val members=HashMap<String,List<JSONObject>>()
    fun isSeries(o:JSONObject)=o.str("id").startsWith("series:")
    private fun issueOrder(list:List<JSONObject>)=list.sortedWith(compareBy<JSONObject>{it.optDouble("seriesNo",Double.MAX_VALUE)}.thenBy{it.optLong("completedAt")})
    /** [list] with the comics of one series (two read issues or more) gathered into one place each. */
    fun group(a:MainActivity,list:List<JSONObject>):List<JSONObject>{
        val by=list.groupBy{seriesKey(it)};val made=HashSet<String>();val out=ArrayList<JSONObject>()
        list.forEach{b->val k=seriesKey(b);val g=k?.let{by[it]}
            if(k==null||g==null||g.size<2)out.add(b)
            else if(made.add(k)){val issues=issueOrder(g);val id="series:$k";members[id]=issues
                val store=stored(a,k)
                out.add(JSONObject().put("id",id).put("series",k).put("title",issues.first().str("series").trim()).put("completedAt",issues.maxOf{it.optLong("completedAt")})
                    .apply{store?.optDouble("pos")?.takeIf{!it.isNaN()}?.let{put("tierPos",it)}})}}
        return out}
    private fun stored(a:MainActivity,key:String)=a.prefs.optJSONObject("seriesTiers")?.optJSONObject(key)
    /** The tier of a book, or of a series: the one it was put in by hand, else the mean of its issues' stars. */
    fun tierOf(a:MainActivity,o:JSONObject):Int{val issues=members[o.str("id")]?:return of(o)
        stored(a,o.str("series"))?.takeIf{it.has("k")}?.let{return it.optInt("k",-1)}
        val rated=issues.map{Rating.halves(it)}.filter{it>0};if(rated.isEmpty())return -1
        val h=Math.round(rated.average()).toInt().coerceIn(1,10);return 5-(h+1)/2}
    /** Puts series [key] into tier [k] (-1: not rated) at place [pos] of its row. */
    fun place(a:MainActivity,key:String,k:Int?,pos:Double){val all=a.prefs.optJSONObject("seriesTiers")?:JSONObject().also{a.prefs.put("seriesTiers",it)}
        val e=all.optJSONObject(key)?:JSONObject().also{all.put(key,it)};if(k!=null)e.put("k",k);e.put("pos",pos)}
}

/** A series in the tier list: the first read issue in front, the next two fanned behind it, quieter, and how many
 *  issues were read in a small dark tag at its foot. */
internal class SeriesFan(a:MainActivity,issues:List<JSONObject>,small:Boolean):FrameLayout(a){
    init{clipChildren=false;clipToPadding=false
        val k=if(small)40f/48f else 1f;fun dp(v:Float)=(a.d(1)*v*k).toInt()
        val w=dp(48f);val h=dp(72f);val show=issues.take(3)
        for(i in show.indices.reversed()){val b=show[i];val cv=CoverView(a,b,a.cover(b))
            if(i>0){cv.pivotX=w/2f;cv.pivotY=h.toFloat();cv.rotation=if(i==1)4.5f else 9f
                val g=if(i==1)191 else 140;cv.setLayerType(View.LAYER_TYPE_HARDWARE,Paint().apply{colorFilter=LightingColorFilter(Color.rgb(g,g,g),0)})}
            addView(cv,LayoutParams(w,h).apply{leftMargin=if(i==0)dp(2f) else dp(6f);topMargin=dp(3f)})}
        addView(TextView(a).apply{text="${issues.size} вып.";textSize=maxOf(Type.CAPTION,10.5f*k);typeface=PolkaFonts.sans(600);setTextColor(Ui.ON_PICTURE);gravity=Gravity.CENTER
            includeFontPadding=false;setPadding(dp(7f),0,dp(7f),0)
            background=GradientDrawable().apply{cornerRadius=dp(10f).toFloat();setColor(Ui.alpha(Ui.sheet(false),0xe0));setStroke(1,Ui.outline(false))};elevation=a.d(3).toFloat()},
            LayoutParams(-2,dp(20f),Gravity.BOTTOM or Gravity.START).apply{leftMargin=dp(2f)})
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_YES}
    companion object{fun size(a:MainActivity,small:Boolean)=if(small)Pair(a.d(50),a.d(68)) else Pair(a.d(60),a.d(82))}
}

/** A tier letter: big serif, filled top to bottom with the tier's two tones and a soft glow of the same colour. */
internal class TierLetter(private val a:MainActivity,private val k:Int,size:Float,private val glow:Boolean=true,private val room:Int=0):TextView(a){
    /** How lit the letter is, 0..1: it grows a little and a glow of its own tone clings to its outline (the view has [room] dp round it for that). */
    var shine=0f
        set(v){field=v;val (_,c2)=Tiers.tone(a,k);scaleX=1f+.16f*v;scaleY=scaleX
            setShadowLayer(if(v<=0f)0f else a.d(6)*v,0f,0f,if(v<=0f)0 else Ui.alpha(c2,(0xff*v).toInt()))}
    // lit, the letter is drawn twice: its tight shadow, a blur of the glyph itself, doubles and the glow hugs the strokes
    override fun onDraw(c:Canvas){super.onDraw(c);if(shine>.01f)super.onDraw(c)}
    init{text=Tiers.letters[k];textSize=size;typeface=PolkaFonts.serif(a,true);includeFontPadding=false;gravity=Gravity.CENTER;if(room>0)setPadding(a.d(room),a.d(room),a.d(room),a.d(room))
        importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO;setLayerType(LAYER_TYPE_SOFTWARE,null)
        // the gradient is drawn through the text colour's alpha: the theme's default text colour is see-through and faded the letters
        setTextColor(Color.WHITE)}
    override fun onSizeChanged(w:Int,h:Int,ow:Int,oh:Int){super.onSizeChanged(w,h,ow,oh);val (c1,c2)=Tiers.tone(a,k)
        paint.shader=LinearGradient(0f,0f,0f,h.toFloat(),c1,c2,Shader.TileMode.CLAMP)
        if(glow&&!a.light)setShadowLayer(a.d(14).toFloat(),0f,0f,Ui.alpha(c2,0x66)) else setShadowLayer(0f,0f,0f,0)}
}

/** The tier screen's backdrop: the page colour with a warm golden light from the top. Baked once, like the goal road's. */
internal class TierBackdrop(private val a:MainActivity):android.graphics.drawable.Drawable(){
    private val p=Paint(Paint.FILTER_BITMAP_FLAG)
    override fun draw(c:Canvas){val b=bounds;c.drawColor(a.bg);val t=bake(a,b.width())?:return;c.drawBitmap(t,b.left.toFloat(),b.top.toFloat(),p)}
    override fun setAlpha(alpha:Int){}
    override fun setColorFilter(cf:ColorFilter?){}
    @Deprecated("Deprecated in Java") override fun getOpacity()=PixelFormat.OPAQUE
    companion object{
        private var tex:Bitmap?=null;private var key=""
        fun prepare(a:MainActivity){val w=a.resources.displayMetrics.widthPixels;val k="$w${a.light}";if(k==key)return;a.work({bake(a,w)})}
        @Synchronized fun bake(a:MainActivity,w:Int):Bitmap?{if(w<=0)return null;val k="$w${a.light}";if(k==key&&tex!=null)return tex
            val rx=w*1.05f;val h=(rx*1.1f).toInt()
            val out=Glow.face(w,h,a.bg,Palette.gold(a.light),w*.5f,0f,rx*1.5f,if(a.light).12f else .16f,2.6f*1.7f*1.7f)?:return null;tex=out;key=k;return out}
    }
}

/** One tier on the full screen: the letter with its name on the left, the covers on the right, a hairline above. */
internal class TierRow(private val a:MainActivity,val k:Int,val covers:FlowRow):LinearLayout(a){
    private val hair=Paint().apply{color=Ui.fill(a.light)}
    private var letter:TierLetter?=null
    private var anim:android.animation.ValueAnimator?=null
    var lit=false;private set
    init{orientation=HORIZONTAL;clipChildren=false;clipToPadding=false;setWillNotDraw(false)
        setPadding(a.d(8),a.d(14),a.d(8),a.d(14));minimumHeight=a.d(100)
        val label=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;clipChildren=false}
        if(k<5){val room=16
            val l=TierLetter(a,k,40f,false,room).also{letter=it}
            label.addView(l,LinearLayout.LayoutParams(-2,a.d(48+2*room)).apply{setMargins(-a.d(room),-a.d(room),-a.d(room),-a.d(room))})
            // the name takes the letter's own tone; the longest («Не понравились») shrinks to the label's width instead of being cut
            label.addView(a.text(Tiers.names[k],Type.CAPTION,Tiers.tone(a,k).second).apply{maxLines=1;gravity=Gravity.CENTER;setPadding(0,a.d(2),0,0)
                androidx.core.widget.TextViewCompat.setAutoSizeTextTypeUniformWithConfiguration(this,8,Type.CAPTION.toInt(),1,android.util.TypedValue.COMPLEX_UNIT_SP)},LinearLayout.LayoutParams(-1,-2))}
        addView(label,LayoutParams(a.d(84),-2))
        addView(covers,LayoutParams(0,-2,1f).apply{marginStart=a.d(4)})}
    /** The row under a lifted book: its letter lights up. */
    fun light(on:Boolean,motion:Boolean){if(on==lit)return;lit=on;invalidate()
        val l=letter?:return;anim?.cancel()
        if(!motion){l.shine=if(on)1f else 0f;return}
        anim=android.animation.ValueAnimator.ofFloat(l.shine,if(on)1f else 0f).apply{duration=Motion.STANDARD;interpolator=MotionSpec.enter;addUpdateListener{l.shine=it.animatedValue as Float};start()}}
    override fun onDraw(c:Canvas){super.onDraw(c);if(k in 1..4)c.drawRect(a.d(100).toFloat(),0f,(width-a.d(18)).toFloat(),a.d(1).toFloat(),hair)}
}

/**
 * Тир-лист — opened from its card in the statistics. Rows S…D are the ratings 5…1; a long press lifts a cover,
 * the row under the finger lights up in its colour and opens a place, letting go puts the book there and saves the
 * new rating. A short tap opens the book card.
 */
internal class TierListOverlay(private val a:MainActivity,private val model:ReadingStatistics,startYear:Int?,private val source:()->View?,private val onClose:()->Unit):SwipeClosable{
    private val motion get()=!a.reducedMotion
    private val years=Tiers.years(model)
    private var year:Int?=startYear?.takeIf{it in years}?:years.firstOrNull()
    private val initialYear=year
    private val frame=Frame()
    private val col=a.column()
    private val scroll=ScrollView(a).apply{isVerticalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_IF_CONTENT_SCROLLS;clipToPadding=false;isVerticalFadingEdgeEnabled=true;setFadingEdgeLength(a.d(24))}
    private val page=a.column().apply{clipChildren=false;clipToPadding=false}
    // one list for everything, narrowed by the filters behind one button in the bar — the year, books or comics, the genre;
    // the button turns white while a filter is on
    private var kind:String?=null
    private var genre:String?=null
    private var filterButton:FrameLayout?=null
    private var menu:FrameLayout?=null
    private val rowsBox=a.column().apply{clipChildren=false;clipToPadding=false}
    private val rows=mutableListOf<TierRow>()
    private var closing=false
    private val shown=HashMap<String,Int>()
    // it grows out of its card on the statistics and folds back into it (see CardMorph)
    private val morph=CardMorph(a,frame,col,source,24)

    private inner class Frame:FrameLayout(a){
        var lastX=0f;var lastY=0f;private var cancelled=false
        /** The finger that lifted the cover: no other finger moves it or lets it go. */
        var downId=-1
        override fun dispatchTouchEvent(e:MotionEvent):Boolean{
            // a new touch while a lift is still held means the old one lost its end: the book goes back, it is not put anywhere
            if(e.actionMasked==MotionEvent.ACTION_DOWN){downId=e.getPointerId(0);if(drag?.scripted==false)cancelDrag()}
            val pi=e.findPointerIndex(downId).takeIf{it>=0}?:0;lastX=e.getX(pi);lastY=e.getY(pi)
            if(drag!=null){if(!cancelled){cancelled=true;val c=MotionEvent.obtain(e).apply{action=MotionEvent.ACTION_CANCEL};super.dispatchTouchEvent(c);c.recycle()}
                dragEvent(e);return true}
            cancelled=false;return super.dispatchTouchEvent(e)}
    }

    fun show(){
        frame.isClickable=true;frame.setBackgroundColor(a.bg);frame.elevation=a.d(30).toFloat()
        val bar=a.line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(a.d(16),a.d(8),a.d(16),0)}
        fun round(kind:String,desc:String,click:()->Unit)=FrameLayout(a).apply{isClickable=true;contentDescription=desc;setOnClickListener{click()}
            addView(Glyph(a,kind,a.fg),FrameLayout.LayoutParams(a.d(19),a.d(19),Gravity.CENTER));a.press(this)}
        bar.addView(a.backButton("Назад"){close()},LinearLayout.LayoutParams(a.d(Size.TOUCH),a.d(Size.TOUCH)))
        bar.addView(a.text("ТИР-ЛИСТ",Type.SECONDARY,a.muted,true).apply{letterSpacing=.06f;gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))
        val filters=round("sliders","Фильтры"){openFilters()};filterButton=filters
        bar.addView(filters,LinearLayout.LayoutParams(a.d(46),a.d(46)))
        col.addView(bar)
        col.addView(View(a),LinearLayout.LayoutParams(-1,a.d(10)))
        page.addView(rowsBox)
        scroll.addView(page,ViewGroup.LayoutParams(-1,-2))
        col.addView(scroll,LinearLayout.LayoutParams(-1,0,1f))
        frame.addView(col,FrameLayout.LayoutParams(-1,-1))
        a.followInsets(frame){i->col.setPadding(i.left,i.top,i.right,0);scroll.setPadding(0,0,0,i.bottom+a.d(28))}
        a.root.addView(frame,FrameLayout.LayoutParams(-1,-1))
        a.tierList=this
        bind(false)
        if(!motion)return
        morph.open()
    }

    private fun cell(b:JSONObject,small:Boolean=false):View{
        if(Tiers.isSeries(b)){val issues=Tiers.members[b.str("id")].orEmpty()
            return SeriesFan(a,issues,small).apply{tag=b;contentDescription="${b.str("title")}, ${issues.size} вып.";isClickable=true;isLongClickable=true;if(small)alpha=.6f
                setOnClickListener{if(tierOf(b)<0)placeMenu(this,b) else openSeries(b)};setOnLongClickListener{startDrag(this,b);true};a.press(this)}}
        val cv=CoverView(a,b,a.cover(b)).apply{tag=b;contentDescription=b.str("title");isClickable=true;isLongClickable=true;if(small)alpha=.6f}
        cv.setOnClickListener{if(tierOf(b)<0)placeMenu(cv,b) else a.detail(b,cv)}
        cv.setOnLongClickListener{startDrag(cv,b);true}
        a.press(cv)
        a.observeBook(cv,b.str("id")){fresh->replaceJson(b,fresh);if(drag==null&&shown[b.str("id")]!=Tiers.of(b))frame.removeCallbacks(rebindTask).also{frame.postDelayed(rebindTask,120)}}
        return cv}
    /** Where the statistics page under the list was scrolled to: the page is rebuilt behind the list when a rating is saved, and must be put back. */
    private val statsY=(a.profileOverlay as? ScrollView)?.scrollY?:0
    private fun keepStats(){val sv=a.profileOverlay as? ScrollView?:return;if(statsY==0&&sv.scrollY==0)return;sv.scrollTo(0,statsY)
        sv.viewTreeObserver.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{sv.viewTreeObserver.removeOnPreDrawListener(this)
            if(sv.scrollY==statsY)return true;sv.scrollTo(0,statsY);return false}})}
    private val rebindTask=Runnable{if(drag==null&&!closing)bind(true)}
    private fun cellSize(small:Boolean)=if(small)Pair(a.d(40),a.d(60)) else Pair(a.d(48),a.d(72))
    private fun sizeOf(b:JSONObject,small:Boolean)=if(Tiers.isSeries(b))SeriesFan.size(a,small) else cellSize(small)
    private fun tierOf(b:JSONObject)=Tiers.tierOf(a,b)
    /** The series' sheet: its read issues with their numbers and stars, how many there are, the series' letter. */
    private fun openSeries(item:JSONObject){val issues=Tiers.members[item.str("id")]?:return
        val total=a.books.count{Tiers.seriesKey(it)==item.str("series")}
        val box=a.column().apply{setPadding(a.d(20),a.d(4),a.d(20),a.d(12))}
        val head=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
        head.addView(a.text("${total} ${if(total%100 in 11..14)"выпусков" else when(total%10){1->"выпуск";2,3,4->"выпуска";else->"выпусков"}}, прочитано ${issues.size}",Type.SECONDARY,a.muted),LinearLayout.LayoutParams(0,-2,1f))
        tierOf(item).takeIf{it>=0}?.let{k->head.addView(TierLetter(a,k,34f,false),LinearLayout.LayoutParams(a.d(44),a.d(44)))}
        box.addView(head,LinearLayout.LayoutParams(-1,-2))
        var dialog:android.app.AlertDialog?=null
        issues.chunked(4).forEach{chunk->val rowL=a.line().apply{gravity=Gravity.TOP}
            chunk.forEach{b->val c=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL}
                val cover=FrameLayout(a)
                cover.addView(CoverView(a,b,a.cover(b)).apply{isClickable=true;contentDescription=b.str("title");setOnClickListener{dialog?.dismiss();a.detail(b,this)};a.press(this)},FrameLayout.LayoutParams(-1,-1))
                b.optDouble("seriesNo").takeIf{!it.isNaN()}?.let{n->cover.addView(a.text("#"+(if(n%1.0==0.0)n.toLong().toString() else n.toString()),Type.CAPTION,Ui.ON_PICTURE,true).apply{setPadding(a.d(6),a.d(1),a.d(6),a.d(1))
                    background=GradientDrawable().apply{cornerRadius=a.d(9).toFloat();setColor(Ui.OVER_PICTURE)};elevation=a.d(2).toFloat()},FrameLayout.LayoutParams(-2,-2).apply{leftMargin=a.d(5);topMargin=a.d(5)})}
                c.addView(cover,LinearLayout.LayoutParams(a.d(68),a.d(102)))
                val h=Rating.halves(b)
                c.addView(a.text(if(h>0)"★ ${Rating.text(h)}" else "",Type.CAPTION,StarRow.starYellow(a),true).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,a.d(20)).apply{topMargin=a.d(4)})
                rowL.addView(c,LinearLayout.LayoutParams(0,-2,1f))}
            repeat(4-chunk.size){rowL.addView(View(a),LinearLayout.LayoutParams(0,1,1f))}
            box.addView(rowL,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(14)})}
        dialog=a.dialog().setTitle(item.str("title")).setView(ScrollView(a).apply{addView(box)}).show()}

    // ───── filters ─────
    private fun genresOf(b:JSONObject)=b.optJSONArray("genres")?.strings().orEmpty().mapNotNull{Genres.name(it)}.distinct()
    /** The finished books the filters let through. */
    private fun filteredBy(y:Int?,k:String?,g:String?)=Tiers.books(model,y).filter{b->(k==null||(k=="comic")==isComic(b))&&(g==null||g in genresOf(b))}
    private fun filtered()=filteredBy(year,kind,genre)
    private val kinds=listOf<String?>(null,"book","comic")
    private val kindNames=listOf("Книги и комиксы","Книги","Комиксы")
    /** The button wears the page's own ink while some filter is on. */
    private fun paintFilterButton(){val b=filterButton?:return;val on=kind!=null||genre!=null||year!=initialYear
        b.background=if(on)GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(a.fg)} else null
        (b.getChildAt(0) as? Glyph)?.let{b.removeView(it)};b.addView(Glyph(a,"sliders",if(on)a.bg else a.fg),FrameLayout.LayoutParams(a.d(19),a.d(19),Gravity.CENTER))}
    private fun refilter(){scroll.scrollTo(0,0);bind(true)}
    /** The filters in the app's own sheet: the year, books or comics (only when there are both), the genre (only when
     *  the books have any) as chips; nothing changes until «Показать …», whose count follows the chips. */
    private fun openFilters(){if(menu!=null||drag!=null||closing)return
        var y=year;var k=kind;var g=genre
        val all=Tiers.books(model,null)
        val gs=all.flatMap{genresOf(it)}.distinct().sortedWith(compareBy(java.text.Collator.getInstance(java.util.Locale("ru"))){it})
        val body=a.column().apply{setPadding(0,0,0,a.d(8))}
        val button=a.button("Показать",true){}
        var sheet:android.app.AlertDialog?=null
        fun count(){val n=filteredBy(y,k,g).size
            button.text=if(n==0)"Ничего не найдено" else "Показать ${MainActivity.countBooks(n)}";button.isEnabled=n>0;button.alpha=if(n>0)1f else .4f}
        fun fill(){body.removeAllViews()
            fun group(title:String,names:List<String>,chosen:Int,pick:(Int)->Unit){
                body.addView(a.text(title,Type.SECONDARY,a.muted,true),LinearLayout.LayoutParams(-2,-2).apply{topMargin=a.d(if(body.childCount>0)22 else 10)})
                val flow=FlowRow(a,a.d(8),a.d(8),false,false){false}
                names.forEachIndexed{i,n->val on=i==chosen
                    flow.addView(a.text(n,Type.TEXT,if(on)a.bg else a.fg,on).apply{gravity=Gravity.CENTER;minHeight=a.d(40);setPadding(a.d(16),0,a.d(16),0);maxLines=1;isClickable=true;contentDescription=n
                        background=GradientDrawable().apply{cornerRadius=a.d(Radius.R20).toFloat();setColor(if(on)a.fg else Ui.fill(a.light))}
                        setOnClickListener{if(i!=chosen){frame.haptic(a,Haptic.SELECT);pick(i);fill();count()}};a.press(this)})}
                body.addView(flow,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(10)})}
            val ys=listOf<Int?>(null)+years
            group("Год",ys.map{it?.toString()?:"Все годы"},ys.indexOf(y)){i->y=ys[i]}
            if(all.any{isComic(it)}&&all.any{!isComic(it)}||k!=null)group("Тип",kindNames,kinds.indexOf(k)){i->k=kinds[i]}
            if(gs.isNotEmpty()||g!=null){val opts=listOf<String?>(null)+gs
                group("Жанр",listOf("Все жанры")+gs,opts.indexOf(g).coerceAtLeast(0)){i->g=opts[i]}}}
        fill();count()
        button.setOnClickListener{if(!button.isEnabled)return@setOnClickListener;year=y;kind=k;genre=g;sheet?.dismiss();refilter()}
        val foot=a.column().apply{setPadding(a.d(20),a.d(10),a.d(20),a.d(16));addView(button,LinearLayout.LayoutParams(-1,-2))}
        sheet=a.dialog().setTitle("Фильтры").setView(ScrollView(a).apply{isVerticalScrollBarEnabled=false;overScrollMode=View.OVER_SCROLL_NEVER;addView(body)}).setFooter(foot)
            .setHeaderAction("Сбросить"){y=initialYear;k=null;g=null;fill();count()}.show()}
    private fun closeMenu(){val layer=menu?:return;menu=null;val card=layer.getChildAt(0)
        if(motion)card.animate().scaleX(.96f).scaleY(.96f).alpha(0f).setDuration(MotionSpec.ASK_OUT).setInterpolator(MotionSpec.exit).withEndAction{frame.removeView(layer)}.start() else frame.removeView(layer)}

    /** Lays the filtered books out: five rows and the tray of books without a rating. */
    private fun bind(animated:Boolean){
        val list=Tiers.group(a,filtered())
        paintFilterButton()
        shown.clear();list.forEach{shown[it.str("id")]=tierOf(it)}
        fun build(){fill(rowsBox,list)}
        if(animated&&motion){rowsBox.animate().cancel();rowsBox.animate().alpha(0f).setDuration(Motion.FAST).withEndAction{build();rowsBox.translationY=a.d(8).toFloat()
            rowsBox.animate().alpha(1f).translationY(0f).setDuration(Motion.EMPHASIS).setInterpolator(MotionSpec.enter).start()}.start()} else build()
    }
    /** Lays five rows (and the tray) into [box]. */
    private fun fill(box:LinearLayout,list:List<JSONObject>){box.removeAllViews();rows.clear()
            for(k in 0..5){val small=k==5;val items=Tiers.sorted(list.filter{tierOf(it)==(if(k==5)-1 else k)})
                if(k==5&&items.isEmpty())continue
                val flow=FlowRow(a,a.d(if(small)8 else 7),a.d(8),true){motion}
                items.forEach{b->val (w,h)=sizeOf(b,small);flow.addView(cell(b,small),ViewGroup.LayoutParams(w,h))}
                val row=TierRow(a,k,flow)
                if(k==5){row.minimumHeight=0;row.setPadding(a.d(14),a.d(12),a.d(14),a.d(14));(row.getChildAt(0)).visibility=View.GONE
                    (flow.layoutParams as LinearLayout.LayoutParams).apply{marginStart=0;topMargin=a.d(28)}
                    val tray=FrameLayout(a).apply{clipChildren=false;clipToPadding=false
                        background=GradientDrawable().apply{cornerRadius=a.d(Radius.R24).toFloat();setStroke(a.d(1)+a.d(1)/2,Ui.outline(a.light),a.d(5).toFloat(),a.d(4).toFloat())}}
                    tray.addView(a.text("ЕЩЁ НЕ ОЦЕНЕНЫ",Type.CAPTION,Ui.ink2(a.light),true).apply{letterSpacing=.08f},FrameLayout.LayoutParams(-2,-2).apply{leftMargin=a.d(14);topMargin=a.d(12)})
                    tray.addView(row,FrameLayout.LayoutParams(-1,-2))
                    box.addView(tray,LinearLayout.LayoutParams(-1,-2).apply{leftMargin=a.d(16);rightMargin=a.d(16);topMargin=a.d(14)})}
                else box.addView(row,LinearLayout.LayoutParams(-1,-2))
                rows.add(row)}
    }

    // ───── dragging ─────
    private class Drag(val book:JSONObject,val float:View,val hole:View,val dx:Float,val dy:Float,var row:TierRow,val from:Int,val homeX:Float,val homeY:Float,val scroll0:Int){var scripted=false}
    private var drag:Drag?=null
    private fun where(v:View):RectF{val l=IntArray(2);v.getLocationInWindow(l);val f=IntArray(2);frame.getLocationInWindow(f)
        val x=(l[0]-f[0]).toFloat();val y=(l[1]-f[1]).toFloat();return RectF(x,y,x+v.width,y+v.height)}
    private fun startDrag(cv:View,b:JSONObject){if(drag!=null||closing)return
        val flow=cv.parent as? FlowRow?:return;val row=rows.firstOrNull{it.covers===flow}?:return
        val r=where(cv);val idx=flow.indexOfChild(cv)
        val (w,h)=sizeOf(b,row.k==5)
        val hole=View(a)
        flow.removeView(cv);flow.addView(hole,idx,ViewGroup.LayoutParams(w,h))
        val fl=(if(Tiers.isSeries(b))SeriesFan(a,Tiers.members[b.str("id")].orEmpty(),row.k==5) else CoverView(a,b,a.cover(b))).apply{elevation=a.d(16).toFloat();pivotX=r.width()/2;pivotY=r.height()/2}
        frame.addView(fl,FrameLayout.LayoutParams(r.width().toInt(),r.height().toInt()));fl.translationX=r.left;fl.translationY=r.top
        val sc=if(row.k==5)1.45f else 1.2f
        if(motion)fl.animate().scaleX(sc).scaleY(sc).rotation(-4f).setDuration(Motion.FAST).setInterpolator(MotionSpec.enter).start() else {fl.scaleX=sc;fl.scaleY=sc}
        frame.haptic(a,Haptic.LIFT)
        drag=Drag(b,fl,hole,frame.lastX-r.left,frame.lastY-r.top,row,row.k,r.left,r.top,scroll.scrollY)
        if(row.k<5)row.light(true,motion)
        frame.postOnAnimation(edgeScroll)
    }
    private fun dragEvent(e:MotionEvent){val d=drag?:return;if(d.scripted)return
        val i=e.findPointerIndex(frame.downId)
        when(e.actionMasked){
            MotionEvent.ACTION_MOVE->if(i>=0){val x=e.getX(i);val y=e.getY(i);d.float.translationX=x-d.dx;d.float.translationY=y-d.dy;aim(x,y)}
            // only the finger that lifted the cover puts it down; a touch the system takes away (an edge gesture, a notification) puts nothing anywhere
            MotionEvent.ACTION_POINTER_UP->if(e.getPointerId(e.actionIndex)==frame.downId)drop()
            MotionEvent.ACTION_UP->drop()
            MotionEvent.ACTION_CANCEL->cancelDrag()}}
    /** The lift is called off: the cover goes back where it was lifted from and nothing is rated or moved. */
    private fun cancelDrag(){val d=drag?:return;d.row.light(false,motion)
        fun finish(){frame.removeView(d.float);if(drag===d)drag=null;bind(false)}
        if(!motion){finish();return}
        d.float.animate().translationX(d.homeX).translationY(d.homeY-(scroll.scrollY-d.scroll0)).scaleX(1f).scaleY(1f).rotation(0f)
            .setDuration(Motion.STANDARD).setInterpolator(MotionSpec.enter).withEndAction{finish()}.start()}
    /** Finds the row under the finger and the place in it, and moves the empty place there. */
    private fun aim(x:Float,y:Float){val d=drag?:return
        val target=rows.firstOrNull{val r=where(if(it.k==5)it.parent as View else it);y>=r.top&&y<=r.bottom}?:return
        val flow=target.covers;var idx=0
        for(i in 0 until flow.childCount){val ch=flow.getChildAt(i);if(ch===d.hole)continue;val r=where(ch)
            if(y>r.bottom+a.d(4)||(y>=r.top-a.d(4)&&x>r.centerX()))idx++}
        goTo(target,idx)}
    /** Moves the empty place to place [at] of [target]'s row. */
    private fun goTo(target:TierRow,at:Int){val d=drag?:return;val flow=target.covers
        if(target!==d.row){d.row.light(false,motion);d.row=target;if(target.k<5)target.light(true,motion);frame.haptic(a,Haptic.SELECT)
            val small=target.k==5;d.float.animate().scaleX(if(small)1.45f else 1.2f).scaleY(if(small)1.45f else 1.2f).setDuration(Motion.FAST).setInterpolator(MotionSpec.enter).start()}
        val cur=d.hole.parent as? FlowRow
        if(cur!==flow||cur.indexOfChild(d.hole)!=at){cur?.removeView(d.hole);val (w,h)=sizeOf(d.book,target.k==5)
            flow.addView(d.hole,at.coerceAtMost(flow.childCount),ViewGroup.LayoutParams(w,h));if(cur===flow)frame.haptic(a,Haptic.SELECT)}}
    /** Near the top or bottom edge the list scrolls under the lifted cover. */
    private val edgeScroll=object:Runnable{override fun run(){val d=drag?:return;if(d.scripted){frame.postOnAnimation(this);return}
        val r=where(scroll);val y=frame.lastY;val edge=a.d(90).toFloat();val top=r.top+edge;val bottom=r.bottom-edge
        val v=when{y<top->-((top-y)/edge).coerceIn(0f,1f)*a.d(14);y>bottom->((y-bottom)/edge).coerceIn(0f,1f)*a.d(14);else->0f}
        if(v!=0f){scroll.scrollBy(0,v.toInt());aim(frame.lastX,frame.lastY)}
        frame.postOnAnimation(this)}}
    private fun drop(){val d=drag?:return;frame.haptic(a,Haptic.DROP)
        val flow=d.hole.parent as? FlowRow;val target=d.row
        val r=where(d.hole)
        fun settle(){val f=d.hole.parent as? FlowRow;val i=f?.indexOfChild(d.hole)?:-1
            f?.removeView(d.hole);frame.removeView(d.float);d.row.light(false,motion);drag=null
            if(f==null||i<0){bind(false);return}
            val small=target.k==5;val (w,h)=sizeOf(d.book,small);f.addView(cell(d.book,small),i,ViewGroup.LayoutParams(w,h))
            commit(d.book,target,f)}
        if(flow==null){settle();return}
        if(!motion){settle();return}
        val small=target.k==5;val w=d.float.width.coerceAtLeast(1).toFloat();val hgt=d.float.height.coerceAtLeast(1).toFloat();val sw=r.width()/w
        // the scale pivots on the middle, so aim the middle of the cover at the middle of its place
        d.float.animate().translationX(r.left-(w-r.width())/2).translationY(r.top-(hgt-r.height())/2).scaleX(sw).scaleY(sw).rotation(0f).alpha(if(small).6f else 1f)
            .setDuration(Motion.STANDARD).setInterpolator(MotionSpec.enter).withEndAction{settle()}.start()
    }
    /** A book without a rating, tapped: the five tiers to put it in (it flies there), or its card. */
    private fun placeMenu(cv:View,b:JSONObject){if(menu!=null||drag!=null||closing)return
        val layer=FrameLayout(a).apply{isClickable=true;setOnClickListener{closeMenu()}}
        val card=FrameLayout(a).apply{background=GradientDrawable().apply{setColor(Ui.card(a.light));cornerRadius=a.d(Radius.R20).toFloat()};elevation=a.d(16).toFloat();isClickable=true}
        val inner=a.column().apply{setPadding(a.d(8),a.d(8),a.d(8),a.d(4))}
        val letters=a.line().apply{gravity=Gravity.CENTER}
        for(k in 0..4){val l=FrameLayout(a).apply{isClickable=true;contentDescription="${Tiers.letters[k]}, ${Tiers.names[k]}";a.press(this);setOnClickListener{closeMenu();put(cv,b,k)}}
            l.addView(TierLetter(a,k,26f,false),FrameLayout.LayoutParams(-1,-1));letters.addView(l,LinearLayout.LayoutParams(a.d(44),a.d(48)))}
        inner.addView(letters)
        inner.addView(View(a).apply{setBackgroundColor(Ui.line(a.light))},LinearLayout.LayoutParams(-1,1).apply{topMargin=a.d(2)})
        inner.addView(a.text("Открыть книгу",Type.TEXT,a.fg).apply{gravity=Gravity.CENTER;minHeight=a.d(44);isClickable=true;a.press(this)
            setOnClickListener{closeMenu();if(Tiers.isSeries(b))openSeries(b) else a.detail(b,cv)}},LinearLayout.LayoutParams(-1,-2))
        card.addView(inner)
        val r=where(cv);val w=a.d(44*5+16);val h=a.d(8+48+2+1+44+4)
        val x=(r.centerX()-w/2f).toInt().coerceIn(a.d(16),maxOf(a.d(16),frame.width-a.d(16)-w))
        val below=r.bottom+a.d(8);val y=if(below+h>frame.height-a.d(16))(r.top-a.d(8)-h).toInt() else below.toInt()
        layer.addView(card,FrameLayout.LayoutParams(w,h).apply{leftMargin=x;topMargin=y})
        frame.addView(layer,FrameLayout.LayoutParams(-1,-1));menu=layer
        if(motion){card.pivotX=r.centerX()-x;card.pivotY=if(y>r.top)0f else h.toFloat();card.scaleX=.94f;card.scaleY=.94f;card.alpha=0f
            card.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(MotionSpec.ASK_IN).setInterpolator(MotionSpec.enter).start()}}
    /** Puts [b] at the end of tier [k]'s row as if it were dragged there: it flies from where it lay. */
    private fun put(cv:View,b:JSONObject,k:Int){startDrag(cv,b);val d=drag?:return;d.scripted=true
        val row=rows.firstOrNull{it.k==k}?:run{drop();return};goTo(row,row.covers.childCount);drop()}

    /** Saves the new rating and the order inside the row the book landed in. */
    private fun commit(book:JSONObject,row:TierRow,flow:FlowRow){
        val before=tierOf(book);val now=if(row.k==5)-1 else row.k
        // a series is put in its row by hand (its issues keep their own stars); a book gets the row's stars
        if(Tiers.isSeries(book))Tiers.place(a,book.str("series"),now,book.optDouble("tierPos",0.0))
        else if(now!=before){Rating.put(book,if(now<0)0 else (5-now)*2)}
        shown[book.str("id")]=now
        var prefs=Tiers.isSeries(book)
        for(i in 0 until flow.childCount){val b=flow.getChildAt(i).tag as? JSONObject?:continue
            if(Tiers.isSeries(b)){b.put("tierPos",i.toDouble());Tiers.place(a,b.str("series"),if(b===book)now else null,i.toDouble());prefs=true}
            else if(b.optDouble("tierPos",-1.0)!=i.toDouble()||b===book){b.put("tierPos",i.toDouble());a.saveBook(b){}}}
        if(prefs)a.savePreferences()
        if(now!=before)frame.haptic(a,Haptic.SELECT)
    }

    /** The main screen is rebuilt when a book is saved (a rating set here): the list stays open on top of it. */
    fun reattach(){keepStats();if(closing||frame.parent===a.root)return;(frame.parent as? ViewGroup)?.removeView(frame);a.root.addView(frame,FrameLayout.LayoutParams(-1,-1))}
    fun back(){if(menu!=null)closeMenu() else close()}
    fun close(){if(closing)return;closing=true;closeMenu()
        val d=drag;if(d!=null){frame.removeView(d.float);drag=null}
        fun done(){(frame.parent as? ViewGroup)?.removeView(frame);if(a.tierList===this)a.tierList=null}
        // the card under the list is brought up to date first, so the list folds back into the new picture
        keepStats();onClose();keepStats()
        if(!motion){done();return}
        morph.close{done()}}
    // a swipe back: only over the list itself (no menu or dragged book over it)
    override val swipeView:View get()=frame
    override fun swipeReady()=!closing&&motion&&menu==null&&drag==null
    override fun swipeMove(dx:Float)=morph.hold(dx)
    override fun swipeEnd(go:Boolean){if(go)close() else morph.settle()}

}
