package app.polka.nativeapp

import android.graphics.*
import android.os.Handler
import android.os.Looper
import android.view.*
import android.widget.*
import org.json.JSONArray
import org.json.JSONObject
import org.jsoup.Jsoup
import kotlin.math.abs

@android.annotation.SuppressLint("WrongConstant")
class NativeReader(private val a:MainActivity, override val book:JSONObject, private val content:JSONObject, private val images:Map<String,ByteArray>):AutoHost {
    val view=object:FrameLayout(a){
        // the automatic reading sees every touch first: a tap is its pause (see [AutoRead])
        override fun dispatchTouchEvent(e:MotionEvent):Boolean{val au=auto
            if(au!=null&&au.intercept(e){val c=MotionEvent.obtain(e).apply{action=MotionEvent.ACTION_CANCEL};super.dispatchTouchEvent(c);c.recycle()})return true
            return super.dispatchTouchEvent(e)}
    }.apply { setBackgroundColor(a.bg);clipToPadding=false;clipChildren=false }
    private lateinit var topBar:LinearLayout
    private var titleText:TextView?=null
    // declared before init: setCalm runs while the reader is still being built
    private val chromeSprings=HashMap<View,LiquidSpring>()
    private val folio=TextView(a)
    private val bookmarkIcon by lazy{BookmarkIcon(a,a.fg)}
    private val ribbon by lazy{BookmarkRibbon(a)}
    val body:TextView=MarkedTextView(a)
    /** Custom letter/word spacing with justification: lines are stretched by [SpacedJustify] instead of by Android. */
    private var stretchLines=false;private var stretchedLayout:android.text.Layout?=null
    /** Stretches the shown page's lines right away (when its layout exists), so no frame or page picture is ever taken unstretched. */
    private fun stretchNow(){val l=body.layout
        if(stretchLines){if(l!=null&&l!==stretchedLayout){stretchedLayout=l;SpacedJustify.apply(body)}}
        else if(stretchedLayout!=null){stretchedLayout=null;(body.text as? android.text.Spannable)?.let{SpacedJustify.clear(it)}}}
    private val stretchWatch=android.view.ViewTreeObserver.OnPreDrawListener{stretchNow();true}
    val scroll=ReaderViewport(a).apply{lockPage={paged()&&!editorOpen}}
    internal val quoteSelection by lazy { ReaderQuoteSelection(a,this) }
    private val footer=TextView(a)
    private val remaining=TextView(a)
    // approved: the way back lives in the chapter row of the bottom bar, in place of «ещё N стр»
    private val backArrow by lazy{BackGlyph("back")}
    private val backLabel by lazy{TextView(a).apply{textSize=Type.SECONDARY;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;maxWidth=a.d(170);includeFontPadding=false;typeface=PolkaFonts.sans(500)}}
    private val backChip by lazy{LinearLayout(a).apply{orientation=LinearLayout.HORIZONTAL;gravity=Gravity.CENTER_VERTICAL;visibility=View.GONE;isClickable=true;setPadding(a.d(9),0,a.d(12),0)
        addView(backArrow,LinearLayout.LayoutParams(a.d(16),a.d(16)).apply{marginEnd=a.d(6)});addView(backLabel);setOnClickListener{tapBack()};a.press(this)}}
    private val chromeIcons=mutableListOf<IconView>()
    private var soundButton:SoundButton?=null
    /** While a background sound plays: a small chip with dancing bars and its name in the top bar; a tap opens «Звуки». */
    private val soundChip by lazy{SoundChip(a){sounds()}}
    private val soundWatch:()->Unit={}
    private fun paintSoundChip(){soundChip.repaint()}
    private val bottom=LinearLayout(a).apply { orientation=LinearLayout.VERTICAL; isClickable=true; setPadding(a.d(18),a.d(8),a.d(18),a.d(4)) }
    /** Text settings, sounds and page editing open inside the bottom panel (see [ReaderPanel]). */
    internal val panel=ReaderPanel(a,bottom)
    /** Set while a field in the bottom panel is in use: it gets the keyboard's height instead of the whole reader. */
    var imeFollower:((Int)->Unit)?=null
    private var readerLightTheme=false
    private val slider=ReaderRange(a)
    private val percent=TextView(a)
    private var scrubbing=false
    private val handler=Handler(Looper.getMainLooper())
    private var restoring=false
    var chapter=book.optJSONObject("progress")?.optInt("ch",0) ?: 0
    val chapters=content.getJSONArray("chapters")
    /** Chapter html, read from the per-chapter copy the first time it is needed (only the current one is loaded on open). */
    internal fun chapterHtml(i:Int):String{
        val ch=chapters.getJSONObject(i)
        synchronized(ch){if(!ch.has("html")){ch.put("html",ChapterStore.html(a.filesDir,book.str("id"),i)?:run{fillAllFromDatabase();ch.optString("html")})};return ch.str("html")}
    }
    private fun fillAllFromDatabase(){
        // The database refuses main-thread queries; this rare fallback (copy missing) reads on a worker and waits.
        val read={a.library.dao.content(book.str("id"))?.let{JSONObject(it.json).optJSONArray("chapters")}}
        val all=(if(Looper.myLooper()==Looper.getMainLooper())runCatching{java.util.concurrent.CompletableFuture.supplyAsync(read).get()}.getOrNull() else read())?:return
        for(k in 0 until minOf(all.length(),chapters.length())){val ch=chapters.getJSONObject(k);if(!ch.has("html"))ch.put("html",all.getJSONObject(k).str("html"))}
    }
    /** Before writing the whole text back (page edit), every chapter must be in memory. */
    internal fun ensureAllHtml(){for(i in 0 until chapters.length())chapterHtml(i)}
    private var openedAt=System.currentTimeMillis()
    /** Counts the time, the text and the sittings honestly (see [ReadingTracker]). */
    private val tracker=ReadingTracker(true).also{a.seedTracker(it,book.str("id"))}
    private var paused=false
    private var opening=false
    private var openingReflowPending=false
    fun openingReady()=(quickShown || (!preparing && chapterRich.isNotEmpty())) && scroll.width>0 && scroll.height>0 && !view.isLayoutRequested && !body.isLayoutRequested && !scroll.isLayoutRequested
    fun openingArea():RectF { val r=Rect(); scroll.getDrawingRect(r); view.offsetDescendantRectToMyCoords(scroll,r); return RectF((r.left+body.paddingLeft).toFloat(),(r.top+body.paddingTop).toFloat(),(r.right-body.paddingRight).toFloat(),(r.bottom-body.paddingBottom).toFloat()) }
    fun openingChrome(alpha:Float){topBar.alpha=if(calm)0f else alpha;bottom.alpha=if(calm)0f else alpha;folio.alpha=alpha}
    fun openingState(on:Boolean){ opening=on; tracker.skipTime(); tracker.touch();if(!on && openingReflowPending){openingReflowPending=false;handler.post(reflow)} }
    private var completed=false
    /** Books that were already finished when opened never ask for a rating again. */
    private val startedDone=Library.status(book)=="done"
    private var calm=false
    /** The end of the book is being shown (the window «Книга прочитана» or the question before it). */
    private var finishing=false
    private var editorOpen=false
    internal var pageEditor:ChapterEditor?=null;private set
    internal val backgroundColor get()=readerBackground
    data class PageDraft(val chapter:Int,val start:Int,val end:Int,val text:CharSequence,val rich:android.text.Spanned,val images:Map<String,ByteArray>,val calm:Boolean)
    private var lastTouchY=0f
    private var lastTouchX=0f
    private var chapterRich:CharSequence=""
    private var chapterAnchors:Map<String,Int> = emptyMap()
    private var pageStarts=listOf(0)
    private var pageIndex=0
    private val heartbeat=object:Runnable { override fun run() { if(!paused) { save(); handler.postDelayed(this,5000) } } }
    private val saveTask=Runnable { save() }
    private val engine=ReaderLayoutEngine.shared
    private var layoutJob:java.util.concurrent.Future<*>?=null
    private var layoutGeneration=0
    private var preparing=false
    /** The page being opened is already on screen (laid out on its own) while the rest of the chapter is paginated. */
    private var quickShown=false
    private var disposed=false
    private var requestKey=""
    private var committedKey=""
    private var loadedChapter=-1
    private var pendingOffset:Int?=null
    private var pendingFraction:Double?=null
    private var pendingLastPage=false
    private var pendingAnchor:String?=null
    var lastLayoutWorker="";private set
    // While a setting is dragged the chapter is laid out again at a steady pace (not only once the finger stops), and
    // a change that arrives while a layout is still running waits for it instead of cancelling it over and over.
    private var reflowQueued=false;private var reflowAgain=false
    private val reflow=Runnable { reflowQueued=false; if(opening){openingReflowPending=true}else if(!editorOpen && !disposed){if(preparing&&loadedChapter==chapter)reflowAgain=true else paintChapter()} }
    private fun reflowAfterLayout(){if(reflowAgain){reflowAgain=false;handler.post(reflow)}}

    private var readerBackground=a.bg
    private var curl:PageCurlView?=null
    private var turnClock:android.animation.ValueAnimator?=null
    private var pageSlidePending=false
    private var pagePreDraw:ViewTreeObserver.OnPreDrawListener?=null
    private var touchDragging=false;private var touchHeld=false;private var touchDirection=0
    private var velocity:VelocityTracker?=null
    private var dragProgress=0f;private var dragY=0f;private var gestureTurn=false
    private var released:Boolean?=null;private var releaseVelocity=0f
    private var targetPage:TurnPage?=null;private var curlToken=0;private var targetCommitted=false
    private var selectionTurnDone:((Boolean)->Unit)?=null
    private data class TurnPage(val chapter:Int,val index:Int,val rich:CharSequence,val starts:List<Int>,val anchors:Map<String,Int>,val key:String,val worker:String)
    private val previewEngine=ReaderLayoutEngine.preview
    private val previewPages=mutableMapOf<Int,Pair<String,ReaderLayoutEngine.PageData>>()
    private val previewJobs=mutableMapOf<Int,java.util.concurrent.Future<*>>()
    private var previewGeneration=0
    private var cachedNext:Pair<String,Bitmap>?=null
    private var snapshotWarm:Runnable?=null

    init {
        chapter=chapter.coerceIn(0,chapters.length()-1)
        val bar=LinearLayout(a).apply { gravity=Gravity.CENTER_VERTICAL; setPadding(a.d(8),a.d(4),a.d(8),a.d(4)) }
        fun action(label:String,kind:String,fn:(View)->Unit) { bar.addView(IconView(a,kind,a.fg).apply { chromeIcons.add(this);a.press(this);contentDescription=label; setOnClickListener { fn(this) } },LinearLayout.LayoutParams(a.d(48),a.d(48))) }
        topBar=bar
        // fading the bars must not render them into a layer clipped to their bounds: their soft shade lies outside
        // them, so it popped in only once the fade had ended
        topBar.forceHasOverlappingRendering(false);bottom.forceHasOverlappingRendering(false)
        action("Закрыть книгу","chevdown") { a.closeReader() }
        val metadata=a.column();metadata.addView(a.text(book.str("title"),Type.TEXT,bold=true).also{titleText=it}.apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END});metadata.addView(a.text(MainActivity.authors(book),Type.SECONDARY,a.muted).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END});bar.addView(metadata,LinearLayout.LayoutParams(0,-2,1f))
         bar.addView(soundChip,LinearLayout.LayoutParams(-2,a.d(Size.TOUCH)).apply{marginEnd=a.d(2);marginStart=a.d(6)})
         action("Меню книги","more") { readerMenu(it) }; view.addView(bar,FrameLayout.LayoutParams(-1,a.d(52),Gravity.TOP))
        body.setTextColor(a.fg); body.setTextSize(a.prefs.optDouble("size",a.prefs.optDouble("fontSize",19.0)).toFloat()); body.typeface=PolkaFonts.reader(a,a.prefs.str("font","literata")); body.setLineSpacing(0f,1f); body.includeFontPadding=false; body.setPadding(margin(),a.d(22),margin(),a.d(42)); body.breakStrategy=android.text.Layout.BREAK_STRATEGY_HIGH_QUALITY; applySpacing(); body.setTextIsSelectable(true); body.defaultFocusHighlightEnabled=false; body.background=null; body.foreground=null; body.linksClickable=true; body.movementMethod=android.text.method.LinkMovementMethod.getInstance();body.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{override fun onViewAttachedToWindow(v:View){v.viewTreeObserver.addOnPreDrawListener(stretchWatch)};override fun onViewDetachedFromWindow(v:View){v.viewTreeObserver.removeOnPreDrawListener(stretchWatch)}})
        body.customSelectionActionModeCallback=object:ActionMode.Callback {
            override fun onCreateActionMode(mode:ActionMode,menu:Menu):Boolean { menu.add(0,700,0,"Цитата").setShowAsAction(MenuItem.SHOW_AS_ACTION_ALWAYS); menu.add(0,701,1,"Заметка"); return true }
            override fun onPrepareActionMode(mode:ActionMode,menu:Menu)=false
            override fun onActionItemClicked(mode:ActionMode,item:MenuItem):Boolean { if(item.itemId !in 700..701) return false; val start=minOf(body.selectionStart,body.selectionEnd); val end=maxOf(body.selectionStart,body.selectionEnd); if(start>=0 && end>start) { val text=body.text.subSequence(start,end).toString(); if(item.itemId==700) addQuote(start+pageBase(),end+pageBase(),text) else noteOn(start+pageBase(),end+pageBase(),text) }; mode.finish(); return true }
            override fun onDestroyActionMode(mode:ActionMode) {}
        }
        scroll.defaultFocusHighlightEnabled=false;scroll.isVerticalScrollBarEnabled=false;scroll.overScrollMode=View.OVER_SCROLL_NEVER;scroll.isFillViewport=true;scroll.addView(body);view.addView(scroll,0,FrameLayout.LayoutParams(-1,-1))
        scroll.addOnLayoutChangeListener { _,l,t,r,b,ol,ot,or,ob -> if(r-l!=or-ol || b-t!=ob-ot) { handler.removeCallbacks(reflow); handler.post(reflow) } }
        scroll.accessibilityDelegate=object:View.AccessibilityDelegate(){
            override fun onInitializeAccessibilityNodeInfo(v:View,info:android.view.accessibility.AccessibilityNodeInfo){super.onInitializeAccessibilityNodeInfo(v,info);if(paged()){info.isScrollable=true;info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,"Следующая страница"));info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD,"Предыдущая страница"))}}
            override fun performAccessibilityAction(v:View,action:Int,args:android.os.Bundle?):Boolean {if(paged()&&action in listOf(android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)){turn(if(action==android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)1 else -1);return true};return super.performAccessibilityAction(v,action,args)}
        }
        scroll.setOnScrollChangeListener { _,_,_,_,_ -> if(!restoring && !editorOpen) { tracker.touch(); handler.removeCallbacks(saveTask); handler.postDelayed(saveTask,600) }; updateFooter() }
        val positionRow=a.line()
        val chapterButton=a.line().apply{contentDescription="Оглавление";minimumHeight=a.d(44);setOnClickListener{navigation()}}
        chapterButton.addView(IconView(a,"toc",a.fg).apply{chromeIcons.add(this)},LinearLayout.LayoutParams(a.d(20),a.d(20)))
        footer.setTextColor(a.fg);footer.gravity=Gravity.CENTER_VERTICAL;footer.textSize=Type.TEXT;footer.maxLines=1;footer.ellipsize=android.text.TextUtils.TruncateAt.END;footer.setPadding(a.d(12),0,a.d(6),0);footer.setOnClickListener{navigation()}
        chapterButton.addView(footer,LinearLayout.LayoutParams(0,a.d(44),1f));positionRow.addView(chapterButton,LinearLayout.LayoutParams(0,a.d(44),1f))
        remaining.setTextColor(a.muted);remaining.textSize=Type.SECONDARY;remaining.gravity=Gravity.CENTER_VERTICAL;positionRow.addView(remaining,LinearLayout.LayoutParams(-2,a.d(44)).apply{leftMargin=a.d(12)});positionRow.addView(backChip,LinearLayout.LayoutParams(-2,a.d(30)).apply{leftMargin=a.d(12);gravity=Gravity.CENTER_VERTICAL});panel.main.addView(positionRow)
        footer.setOnLongClickListener { settings(); true }
        slider.max=1000; slider.progressTintList=android.content.res.ColorStateList.valueOf(a.fg); slider.thumbTintList=android.content.res.ColorStateList.valueOf(a.fg)
        slider.setOnSeekBarChangeListener(object:SeekBar.OnSeekBarChangeListener { override fun onProgressChanged(s:SeekBar?,v:Int,user:Boolean) { if(user) percent.text="${v/10}% от всей книги" }; override fun onStartTrackingTouch(s:SeekBar?) { scrubbing=true }; override fun onStopTrackingTouch(s:SeekBar?) { scrubbing=false; jumpProgress((s?.progress ?: 0)/1000.0) } }); panel.main.addView(slider,LinearLayout.LayoutParams(-1,a.d(28)))
        percent.setTextColor(a.muted); percent.textSize=Type.SECONDARY; percent.gravity=Gravity.CENTER; panel.main.addView(percent)
        val tools=a.line().apply { gravity=Gravity.CENTER;setPadding(0,a.d(4),0,0) }
        listOf("contents" to "Оглавление и заметки","bm" to "Добавить закладку","play" to "Автолистание","aa" to "Настройки текста","pen" to "Править текущую страницу").forEachIndexed { i,p -> tools.addView((if(p.first=="bm")bookmarkIcon else IconView(a,p.first,a.fg)).apply { chromeIcons.add(this);contentDescription=p.second; setOnClickListener { when(i) { 0->navigation(); 1->addBookmark(); 2->autoRead(); 3->settings(); 4->editChapter() } }; a.press(this) },LinearLayout.LayoutParams(0,a.d(48),1f)) }; soundButton=SoundButton(a,a.fg).apply{isClickable=true;setOnClickListener{sounds()};a.press(this)};tools.addView(soundButton,4,LinearLayout.LayoutParams(0,a.d(48),1f));panel.main.addView(tools);bottom.addView(panel.stage,LinearLayout.LayoutParams(-1,-2));view.addView(bottom,FrameLayout.LayoutParams(-1,-2,Gravity.BOTTOM));folio.setTextColor(a.muted);folio.textSize=Type.CAPTION;folio.gravity=Gravity.CENTER;folio.importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO;view.addView(folio,1,FrameLayout.LayoutParams(-1,a.d(16),Gravity.BOTTOM).apply{bottomMargin=a.d(14)});view.addView(ribbon,2,FrameLayout.LayoutParams(-1,-1));calm=paged()&&a.prefs.optBoolean("seenReader",false);setCalm(calm,false)

        val gestures=object:GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e:MotionEvent)=true
            override fun onLongPress(e:MotionEvent){auto?.held();if(paged()&&!isTurning()&&!preparing&&!editorOpen){quoteSelection.begin(selectionOffset(e.x,e.y));touchHeld=true}}
            override fun onSingleTapConfirmed(e:MotionEvent):Boolean {
                if(touchHeld||quoteSelection.active)return true
                if(openPageLink(e.x,e.y))return true
                if(e.x in body.width*.25f..body.width*.75f&&!isTurning()){val off=selectionOffset(e.x,e.y);if(openWordAt(off))return true;quoteAt(off)?.let{quoteSelection.select(it.second);return true}}
                if(e.x<body.width*.25f)turn(-1)else if(e.x>body.width*.75f)turn(1)else toggleChrome();return true
            }
        }
        val detector=GestureDetector(a,gestures)
        var tapAt=0f to 0f;var tapOn=false
        fun pageTouch(e:MotionEvent):Boolean {
            // a panel is open: the page keeps no gesture of its own (no turning, no pull for a bookmark); only a tap on it closes the panel
            if(panel.depth>0&&!editorOpen){when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{tapAt=e.rawX to e.rawY;tapOn=true}
                MotionEvent.ACTION_MOVE->if(abs(e.rawX-tapAt.first)>a.d(10)||abs(e.rawY-tapAt.second)>a.d(10))tapOn=false
                MotionEvent.ACTION_UP->{if(tapOn)panel.home();tapOn=false}
                else->tapOn=false}
                return true}
            if(!paged()&&!editorOpen)pullPastEnd(e)
            if(!paged()||editorOpen)return false
            tracker.touch()
            when(e.actionMasked){
                MotionEvent.ACTION_DOWN->{if(isTurning())return true;lastTouchX=e.x;lastTouchY=e.y;pullZone=true;pulling=false;touchHeld=false;touchDragging=false;touchDirection=0;velocity?.recycle();velocity=VelocityTracker.obtain();velocity?.addMovement(e);detector.onTouchEvent(e);return true}
                MotionEvent.ACTION_MOVE->{velocity?.addMovement(e);if(touchHeld){quoteSelection.continueHold(e);return true};if(quoteSelection.active)return true
                    val dx=e.x-lastTouchX;val dy=e.y-lastTouchY
                    if(pulling){pullTo(dy,e);return true}
                    if(pullZone&&!touchDragging&&dy>a.d(10)&&dy>abs(dx)*1.3f){val cancelTap=MotionEvent.obtain(e);cancelTap.action=MotionEvent.ACTION_CANCEL;detector.onTouchEvent(cancelTap);cancelTap.recycle();startPull();pullTo(dy,e);return true}
                    if(!touchDragging&&abs(dx)>a.d(10)&&abs(dx)>abs(dy)*1.1f){touchDragging=true;touchDirection=if(dx<0)1 else -1;body.cancelLongPress();val cancel=MotionEvent.obtain(e);cancel.action=MotionEvent.ACTION_CANCEL;detector.onTouchEvent(cancel);cancel.recycle();scroll.parent.requestDisallowInterceptTouchEvent(true);beginCurl(touchDirection,true,lastTouchY)}
                    if(touchDragging){dragProgress=(-dx*touchDirection/scroll.width.coerceAtLeast(1)).coerceIn(0f,1f);dragY=e.y;curl?.pose(dragProgress,dragY+scroll.top,lastTouchY+scroll.top)}else detector.onTouchEvent(e);return true}
                MotionEvent.ACTION_POINTER_DOWN->{if(pulling)endPull(false);if(touchDragging)releaseCurl(false);touchDragging=false;touchHeld=true;scroll.parent.requestDisallowInterceptTouchEvent(false);val cancel=MotionEvent.obtain(e);cancel.action=MotionEvent.ACTION_CANCEL;detector.onTouchEvent(cancel);cancel.recycle();return true}
                MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->{if(pulling){endPull(e.actionMasked==MotionEvent.ACTION_UP);velocity?.recycle();velocity=null;scroll.parent.requestDisallowInterceptTouchEvent(false);return true};velocity?.addMovement(e);velocity?.computeCurrentVelocity(1000);val vx=velocity?.xVelocity?:0f
                    if(touchDragging){dragProgress=(-(e.x-lastTouchX)*touchDirection/scroll.width.coerceAtLeast(1)).coerceIn(0f,1f);dragY=e.y;curl?.pose(dragProgress,dragY+scroll.top,lastTouchY+scroll.top);val commit=e.actionMasked==MotionEvent.ACTION_UP && (if(abs(vx)>a.d(650)) -vx*touchDirection>0 else dragProgress>.32f);releaseCurl(commit,vx);scroll.parent.requestDisallowInterceptTouchEvent(false)}else if(touchHeld)quoteSelection.continueHold(e)else detector.onTouchEvent(e)
                    velocity?.recycle();velocity=null;touchDragging=false;return true}
            };return true
        }
        body.setOnTouchListener { _,e -> pageTouch(e) }
        scroll.setOnTouchListener { _,e -> pageTouch(e) }
        view.addView(quoteSelection,1,FrameLayout.LayoutParams(-1,-1))
        scroll.addOnLayoutChangeListener { _,_,_,_,_,_,_,_,_->positionSelection() }
        applyTypography()

    }
    fun safeArea(left:Int,top:Int,right:Int,bottom:Int){if(view.paddingLeft!=left||view.paddingTop!=top||view.paddingRight!=right||view.paddingBottom!=bottom){stopPageMotion();view.setPadding(left,top,right,bottom);ribbon.insetTop=top;ribbon.insetRight=right;(ribbon.layoutParams as? FrameLayout.LayoutParams)?.let{it.leftMargin=-left;it.topMargin=-top;it.rightMargin=-right;it.bottomMargin=-bottom;ribbon.layoutParams=it}
        topBar.layoutParams=(topBar.layoutParams as FrameLayout.LayoutParams).apply{height=a.d(52)+top;topMargin=-top;leftMargin=-left;rightMargin=-right}
        topBar.setPadding(a.d(8)+left,a.d(4)+top,a.d(8)+right,a.d(4))
        this.bottom.layoutParams=(this.bottom.layoutParams as FrameLayout.LayoutParams).apply{bottomMargin=-bottom;leftMargin=-left;rightMargin=-right}
        this.bottom.setPadding(a.d(18)+left,a.d(8),a.d(18)+right,a.d(4)+bottom)
        positionSelection()}}
    fun start() {
        ReaderWindow.configure(a.window,true,readerBackground);a.root.requestApplyInsets()
        book.put("openedAt",openedAt);a.prefs.put("seenReader",true);val preferenceSnapshot=a.prefs.copyJson();a.work({a.library.savePrefs(preferenceSnapshot)})
        val progress=book.optJSONObject("progress")
        // opened at a quote from outside the book: the place being read is where «Назад» leads
        progress?.optJSONObject("returnTo")?.takeIf{r->progress.remove("returnTo");!(r.optInt("ch")==progress.optInt("ch")&&r.has("nativeOffset")&&abs(r.optInt("nativeOffset")-progress.optInt("nativeOffset"))<400)}?.let{r->backForward=false
            backPoint=if(r.has("nativeOffset"))JSONObject().put("ch",r.optInt("ch")).put("off",r.optInt("nativeOffset")) else JSONObject().put("ch",r.optInt("ch")).put("frac",r.optDouble("nativeFraction",0.0))
            book.put("readBack",JSONObject().put("p",backPoint).put("fwd",false))}
            ?:book.optJSONObject("readBack")?.let{backPoint=it.optJSONObject("p");backForward=it.optBoolean("fwd")}
        if(backPoint!=null){backSettle=System.currentTimeMillis()+2500;view.postDelayed({if(!disposed&&backPoint!=null)showBack()},600)}
        pendingOffset=if(progress?.has("nativeOffset")==true)progress.optInt("nativeOffset")else null
        pendingFraction=if(progress?.has("nativeFraction")==true)progress.optDouble("nativeFraction")else{
            val before=(0 until chapter).sumOf{chapters.getJSONObject(it).optInt("len")};val total=chapters.objects().sumOf{it.optInt("len")}.coerceAtLeast(1)
            (((progress?.optDouble("pct",0.0)?:0.0)*total-before)/chapters.getJSONObject(chapter).optInt("len",1).coerceAtLeast(1)).coerceIn(0.0,1.0)
        }
        view.post{if(!disposed)paintChapter()};handler.postDelayed(heartbeat,5000);persist()
    }
    /** Parse + image/table preparation + whole-chapter line breaking run off the main looper. */
    fun paintChapter() {
        if(disposed || editorOpen)return
        val top=if(paged())22 else 84;val bottomInset=if(paged())42 else 110;if(body.paddingTop!=a.d(top)||body.paddingBottom!=a.d(bottomInset)||body.paddingLeft!=margin()||body.paddingRight!=margin())body.setPadding(margin(),a.d(top),margin(),a.d(bottomInset))
        val width=(scroll.width-body.paddingLeft-body.paddingRight).takeIf{it>0}?: (a.resources.displayMetrics.widthPixels-a.d(48))
        val height=(scroll.height-body.paddingTop-body.paddingBottom-a.d(6)).takeIf{it>a.d(100)}?: (a.resources.displayMetrics.heightPixels-a.d(230))
        val html=chapterHtml(chapter);val size=body.textSize;val ink=body.currentTextColor;val leading=lineHeight();val paint=android.text.TextPaint(body.paint);val justify=body.justificationMode;val trim=trimEmpty();val hyph=hyphenFreq();val gapScale=WordGap.scale(paint,a.prefs.optDouble("ws",0.0).toFloat())
        val quoteSnapshot=book.optJSONArray("quotes")?.toString()?:"[]";val marks=Words.index(a);val key="${marks.hashCode()}:$chapter:$width:$height:$size:$ink:$leading:${a.prefs.str("font")}:$justify:${paged()}:${html.hashCode()}:${quoteSnapshot.hashCode()}:${typoKey()}"
        if(key==requestKey && preparing)return
        if(key==committedKey && loadedChapter==chapter){val offset=pendingAnchor?.let{chapterAnchors[it]} ?: pendingOffset;pendingAnchor=null;pendingOffset=null;pendingFraction=null;if(offset!=null)jumpOffset(offset);return}
        if(!preparing && loadedChapter==chapter && pendingOffset==null && pendingFraction==null)pendingOffset=if(paged())pageBase()else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0
        layoutJob?.cancel(true);val generation=++layoutGeneration;requestKey=key;preparing=true;tracker.skipTime();footer.text="Подготовка главы…"
        val targetChapter=chapter;val quotes=JSONArray(quoteSnapshot).objects();val maxImage=(height-size*3).toInt().coerceAtLeast(a.d(80))
        // First open of a chapter in page mode: show the page the reader stopped on as soon as the chapter text is parsed.
        val quickFrom=if(paged()&&chapterRich.isEmpty()&&!pendingLastPage&&pendingAnchor==null)pendingOffset else null;val quickFraction=if(quickFrom==null&&paged()&&chapterRich.isEmpty()&&!pendingLastPage&&pendingAnchor==null)pendingFraction else null
        val quickPaint=android.text.TextPaint(paint)
        val early:((ReadingText.Result)->Unit)?=if(quickFrom==null&&quickFraction==null)null else {rendered->
            val text=rendered.text;val from=(quickFrom?:((quickFraction?:0.0)*text.length).toInt()).coerceIn(0,text.length)
            if(quickFraction==null||from==0){val end=engine.pageEnd(text,from,quickPaint,width,height,justify,hyph);val page=pageText(text,listOf(from,end),0)
                handler.post{if(!disposed&&generation==layoutGeneration&&preparing&&chapter==targetChapter){body.text=page;stretchNow();scroll.scrollTo(0,0);quickShown=true;view.postInvalidateOnAnimation()}}}
        }
        layoutJob=a.compute({engine.prepare(key,{
            val rendered=ReadingText(a,size,width,maxImage,images,ink,leading,trimEmpty=trim).render(html);val rich=rendered.text
            WordGap.apply(rich,gapScale)
            quotes.filter{it.optInt("ch")==targetChapter}.forEach{q->val raw=q.str("rawText",q.str("text"));val range=TextAnchors.locate(rich.toString(),raw,q.optInt("start"));if(range!=null)rich.setSpan(QuoteInk(QuoteColors.ink(q.optString("color"))),range.first,range.last+1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}
            // the words being learned are underlined, and each one's sentence here joins its other sentences
            val met=Words.mark(rich,marks);if(met.isNotEmpty())handler.post{if(!disposed)Words.meet(a,met,book.str("id"),book.str("title"))}
            rendered
        },paint,width,height,justify,hyph,early)},failed={if(generation==layoutGeneration){preparing=false;view.alpha=1f;reflowAfterLayout()}},done={result->
            if(!disposed && generation==layoutGeneration && chapter==targetChapter){
                chapterRich=android.text.SpannableStringBuilder(result.text);chapterAnchors=result.anchors;pageStarts=result.starts;lastLayoutWorker=result.worker;committedKey=key;loadedChapter=chapter
                val rich=chapterRich as android.text.SpannableStringBuilder
                activateLinks(rich)
                val offset=if(pendingLastPage)rich.length else pendingAnchor?.let{chapterAnchors[it]} ?: pendingOffset ?: ((pendingFraction?:0.0)*rich.length).toInt();pendingOffset=null;pendingAnchor=null;pendingFraction=null;pendingLastPage=false;preparing=false
                restoring=true;body.animate().cancel();body.alpha=1f;body.translationX=0f
                if(paged()){pageIndex=pageStarts.indexOfLast{it<=offset}.coerceAtLeast(0);paintPage();revealPage()}else{body.text=rich;stretchNow();body.post{jumpOffset(offset)}}
                body.post{restoring=false;tracker.rebase(position(),pageChars());tracker.skipTime();updateFooter()}
            }
            reflowAfterLayout()
        })
    }
    fun pageBase()=if(paged()) pageStarts.getOrElse(pageIndex) { 0 } else 0
    fun fraction():Double = if(paged()) pageBase().toDouble()/maxOf(1,chapterRich.length) else if(body.height<=scroll.height) 0.0 else (scroll.scrollY.toDouble()/(body.height-scroll.height)).coerceIn(0.0,1.0)
    /**
     * The last page of the last chapter IS the end of the book. Paged progress is measured from the START of the
     * current page, so on the final page it used to stop at ~99% and the book could never become "read".
     */
    override fun atEnd():Boolean {
        if(disposed||preparing||restoring||opening||chapters.length()==0||chapter!=chapters.length()-1||chapterRich.isEmpty()||scroll.width<=0||scroll.height<=0)return false
        return if(paged())pageStarts.isNotEmpty()&&pageIndex>=pageStarts.lastIndex else body.height<=scroll.height||scroll.scrollY>=body.height-scroll.height-a.d(4)
    }
    /**
     * The reader went on past the last page (turned it, or pulled the end of the scroll up): the book is read. Never on
     * coming to the last page — it is still being read then. A book not even half read here is asked about first.
     */
    private fun pastEnd(){
        if(finishing||completed||startedDone||disposed||editorOpen||!atEnd())return
        // the reading up to here counts; the time over the end window does not
        save();finishing=true
        val go:()->Unit={
            if(disposed)finishing=false
            else{markFinished();BookFinish(a,book){leave->finishing=false;tracker.skipTime();if(leave&&!disposed)a.closeReader()}.show()}
            Unit}
        if(!tracker.seeded||tracker.share()>=.5)go()
        // the end comes once the question has gone away (it no longer vanishes at once from under the page)
        else{Alert(a,"Книга прочитана?","Отметить книгу прочитанной?","Прочитана",cancel="Нет",onClose={chosen->if(chosen)go() else{finishing=false;tracker.skipTime()}}).show()}
    }
    /** In the scroll: a pull up of the end of the book, once it is in view, goes past it. */
    private var pullFrom=-1f
    private fun pullPastEnd(e:MotionEvent){when(e.actionMasked){
        MotionEvent.ACTION_DOWN->pullFrom=if(atEnd())e.rawY else -1f
        MotionEvent.ACTION_UP->{if(pullFrom>=0f&&atEnd()&&pullFrom-e.rawY>a.d(72))pastEnd();pullFrom=-1f}
        MotionEvent.ACTION_CANCEL->pullFrom=-1f}}
    /** Marks the book read now, with its last page counted as read when it was on the screen long enough for it. */
    private fun markFinished(){completed=true;book.put("completedAt",System.currentTimeMillis());save(true)}
    /**
     * Closing the book on its last page after reading it (it was on the screen for at least half the usual time of a
     * page, and the book was really read here) finishes it too; the window is shown once the book is closed.
     */
    internal fun finishOnClose():Boolean{
        if(finishing||completed||startedDone||!tracker.seeded||!atEnd()||tracker.share()<.5)return false
        val page=pageChars()/tracker.pace
        if(tracker.dwellNow()<maxOf(8_000.0,page*.5))return false
        markFinished();return true
    }
    fun progress():Double { if(atEnd())return 1.0; val total=chapters.objects().sumOf { it.optInt("len") }.coerceAtLeast(1); val before=(0 until chapter).sumOf { chapters.getJSONObject(it).optInt("len") }; return ((before+chapters.getJSONObject(chapter).optInt("len")*fraction())/total).coerceIn(0.0,1.0) }
    fun updateFooter() { countBackTurns();syncBookmark(false);folio.text=if(paged())"${pageIndex+1} из ${pageStarts.size}" else "";if(!scrubbing) slider.progress=(progress()*1000).toInt(); percent.text="${(progress()*100).toInt()}% от всей книги"; footer.text=prettyTitle(chapters.getJSONObject(chapter).str("title"));remaining.text=if(paged()){val left=pageStarts.size-pageIndex-1;if(left>0)"ещё $left стр" else "конец главы"}else "${(fraction()*100).toInt()}% главы";}
    fun changeChapter(next:Int) { if(next !in 0 until chapters.length())return;quoteSelection.clear();save();stopPageMotion();chapter=next;pendingOffset=0;pendingFraction=null;paintChapter() }
    fun persist() { val snap=book.copyJson(); a.saveBook(snap) {} }
    fun pause() { auto?.appPaused();Ambience.pause(a);save();paused=true;handler.removeCallbacks(heartbeat) }
    fun dispose(){if(disposed)return;auto?.stop();Ambience.unlisten(soundWatch);Ambience.stop(a);if(a.window.attributes.screenBrightness!=android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE)a.window.attributes=a.window.attributes.apply{screenBrightness=android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE};quoteSelection.clear();cachedNext=null;previewGeneration++;previewJobs.values.forEach{it.cancel(true)};previewJobs.clear();pageEditor?.detach();pause();disposed=true;layoutGeneration++;layoutJob?.cancel(true);handler.removeCallbacksAndMessages(null);body.animate().cancel();stopPageMotion()}
    fun resume() { Ambience.resume(a);ReaderWindow.configure(a.window,true,readerBackground);a.root.requestApplyInsets();paused=false; tracker.skipTime(); tracker.touch(); handler.removeCallbacks(heartbeat); handler.postDelayed(heartbeat,5000) }
    /** Characters on a page as it is laid out now: the chapter's pages, or one screen when scrolling. */
    private fun pageChars():Int{
        if(paged())return if(pageStarts.size>=2)(pageStarts.last()-pageStarts.first())/(pageStarts.size-1) else chapterRich.length.coerceAtLeast(1)
        return if(body.height>0&&scroll.height>0)(chapterRich.length.toLong()*scroll.height/body.height).toInt().coerceIn(1,maxOf(1,chapterRich.length)) else PAGE_CHARS.toInt()}
    /** The page size to remember for the statistics, only from a chapter long enough to tell it. */
    private fun calibration():Int=if(paged()){if(pageStarts.size>=4)pageChars() else 0}else if(body.height>scroll.height*3)pageChars() else 0
    /** [endOfBook] — the book was just finished: the last page counts as read up to the end. */
    fun save(endOfBook:Boolean=false) {
        handler.removeCallbacks(saveTask)
        if(restoring || editorOpen || opening || preparing || disposed) return
        val before=Library.status(book)
        val p=book.optJSONObject("progress")?.copyJson() ?: JSONObject(); p.put("ch",chapter).put("pct",if(completed) 1.0 else minOf(progress(),.999)).put("nativeFraction",fraction()).put("nativeOffset",if(paged()) pageBase() else body.layout?.let { it.getLineStart(it.getLineForVertical(scroll.scrollY)) } ?: 0).put("block",0).put("off",0); book.put("progress",p)
        val now=System.currentTimeMillis(); val total=chapters.objects().sumOf { it.optInt("len") }; val calib=calibration()
        val credit=tracker.tick(now,if(endOfBook) total else position(),pageChars(),paused||finishing); tracker.noteCredit(credit,total)
        // the status moves only forward by itself: real reading makes «Хочу»/«Отложено» into «Читаю», the end makes it «Прочитано»
        if(completed&&!startedDone)book.put("state","done")
        else if((before=="want"||before=="paused")&&credit.chars>0){book.put("state","reading");if(book.optLong("startedAt")==0L)book.put("startedAt",now)}
        val snap=book.copyJson()
        a.work({
            a.library.db.runInTransaction {
                a.library.save(snap)
                val raw=a.library.dao.meta("stats") ?: return@runInTransaction
                val meta=JSONObject(raw.json); val data=meta.getJSONObject("data"); val id=snap.getString("id")
                recordReading(data,id,snap.str("title"),total,credit,now,calib)
                a.library.dao.putMeta(MetaRow("stats",meta.toString()))
            }
        }) { a.checkpointSoon(); }
    }
    /** Saved quotes of the current chapter with where they sit in its text. */
    internal fun quoteRanges():List<Pair<JSONObject,IntRange>> { val text=chapterRich.toString(); return book.optJSONArray("quotes")?.objects().orEmpty().filter { it.optInt("ch")==chapter }.mapNotNull { q -> TextAnchors.locate(text,q.str("rawText",q.str("text")),q.optInt("start"))?.let { q to it } } }
    internal fun quoteAt(offset:Int)=quoteRanges().firstOrNull { offset in it.second }
    /** The saved quote that the selection mostly covers (or that covers it), if any. */
    internal fun quoteOverlapping(start:Int,end:Int):Pair<JSONObject,IntRange>? = quoteRanges().map { it to (minOf(end,it.second.last+1)-maxOf(start,it.second.first)) }.filter { it.second>0 && it.second*2>=minOf(end-start,it.first.second.last+1-it.first.second.first) }.maxByOrNull { it.second }?.first
    /** Marks the quote in place: the page's text, line breaks and position stay exactly as they are. */
    fun addQuote(start:Int,end:Int,text:String,color:String=QuoteColors.last(a)):JSONObject { val quotes=book.optJSONArray("quotes") ?: JSONArray(); val q=quotes.objects().firstOrNull { it.optInt("ch")==chapter && it.str("text")==text } ?: JSONObject().put("id",uid()).put("ch",chapter).put("start",start).put("end",end).put("block",0).put("text",text).put("rawText",text).put("color",color).put("chTitle",chapterName(chapter)).put("at",System.currentTimeMillis()).also { quotes.put(it) }; book.put("quotes",quotes)
        val rich=chapterRich as? android.text.Spannable
        if(rich==null){ val offset=pageBase(); paintChapter(); body.post { jumpOffset(offset) } } else { rich.setSpan(QuoteInk(QuoteColors.ink(q.optString("color",color))),start.coerceIn(0,rich.length),end.coerceIn(0,rich.length),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE); repaintMarks() }
        persist(); return q }
    /** Gives a saved quote another highlight colour, in place. */
    /** Recolours a saved quote: the colour glides from the old ink to the new one on every span drawn for it (chapter text and the shown page). */
    fun recolorQuote(quote:JSONObject,range:IntRange,color:String,animate:Boolean=true,fromInk:Int=QuoteColors.ink(color),save:Boolean=true) { book.optJSONArray("quotes")?.objects()?.firstOrNull { it.str("id")==quote.str("id") }?.put("color",color); quote.put("color",color)
        val rich=chapterRich as? android.text.Spannable; val to=QuoteColors.ink(color)
        if(rich==null){ val offset=pageBase(); paintChapter(); body.post { jumpOffset(offset) }; if(save) persist(); return }
        val s=range.first; val e=(range.last+1).coerceAtMost(rich.length)
        val mine=rich.getSpans(s,e,QuoteInk::class.java).filter { rich.getSpanStart(it)==s && rich.getSpanEnd(it)==e }
        mine.drop(1).forEach { rich.removeSpan(it) }
        if(mine.isEmpty()) rich.setSpan(QuoteInk(fromInk),s,e,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        rich.getSpans(s,e,QuoteInk::class.java).filter { rich.getSpanStart(it)==s && rich.getSpanEnd(it)==e }.forEach { it.color=fromInk }
        repaintMarks() // the page shows the quote's span at its old colour; from here only colours change. Re-setting the span on the shown text tells the selectable TextView to redraw its cached text blocks.
        fun paint(c:Int) { rich.getSpans(s,e,QuoteInk::class.java).forEach { if(rich.getSpanStart(it)==s&&rich.getSpanEnd(it)==e) it.color=c }
            val base=pageBase(); (body.text as? android.text.Spanned)?.let { t -> t.getSpans(0,t.length,QuoteInk::class.java).forEach { sp -> val ss=t.getSpanStart(sp); val se=t.getSpanEnd(sp); if(ss+base>=s && se+base<=e) { sp.color=c; (t as? android.text.Spannable)?.setSpan(sp,ss,se,t.getSpanFlags(sp)) } } }
            body.invalidate() }
        recolorAnim?.cancel()
        if(!animate||fromInk==to){ paint(to); repaintMarks() }
        else recolorAnim=android.animation.ValueAnimator.ofObject(android.animation.ArgbEvaluator(),fromInk,to).apply { duration=Motion.STANDARD; interpolator=MotionSpec.enter
            addUpdateListener { paint(it.animatedValue as Int) }
            addListener(object:android.animation.AnimatorListenerAdapter(){ override fun onAnimationEnd(x:android.animation.Animator){ paint(to); recolorAnim=null; repaintMarks() } }); start() }
        if(save) persist() }
    private var recolorAnim:android.animation.ValueAnimator?=null
    fun removeQuote(quote:JSONObject,range:IntRange) { val quotes=book.optJSONArray("quotes")?.objects().orEmpty().filterNot { it.str("id")==quote.str("id") }; book.put("quotes",JSONArray(quotes))
        val rich=chapterRich as? android.text.Spannable
        if(rich==null){ val offset=pageBase(); paintChapter(); body.post { jumpOffset(offset) } } else { rich.getSpans(range.first,range.last+1,QuoteInk::class.java).filter { rich.getSpanStart(it)==range.first && rich.getSpanEnd(it)==range.last+1 }.forEach { rich.removeSpan(it) }; repaintMarks() }
        persist() }
    /** Same page, same breaks: only the page text is re-set so the new marks show; stale page pictures are dropped. */
    private fun repaintMarks() { cachedCurrent=null; cachedNext=null; previewPages.clear(); body.text=pageText(chapterRich,pageStarts,pageIndex);stretchNow(); quoteSelection.invalidate(); warmSnapshot() }
    /** «Заметка»: the fragment is kept as a quote (or the saved one is taken) and its note opens right away. */
    fun noteOn(start:Int,end:Int,text:String,prefill:String="") { val q=quoteOverlapping(start,end)?.first ?: addQuote(start,end,text); a.editQuoteNote(book,q,prefill) }
    private var pulling=false;private var pullZone=false;private var pullReached=false
    /** Pulling down anywhere on the page draws the ribbon out on the right: past the threshold the bookmark is added (or removed if the page already has one). */
    private fun startPull(){pulling=true;pullReached=false;body.cancelLongPress();scroll.parent.requestDisallowInterceptTouchEvent(true)}
    /** The ribbon slides out of the top of the screen at its own place on the right, following the pull with a limited, springy length. */
    private fun pullTo(dy:Float,e:MotionEvent){
        val base=if(hasBookmark())ribbon.rest else ribbon.insetTop.toFloat();val span=a.d(BookmarkRibbon.PULL_DP).toFloat()
        val raw=(dy*.7f).coerceAtLeast(0f);val extra=if(raw<=span)raw else span+(raw-span)*.12f
        ribbon.set(base+extra,ribbon.restX())
        val reached=dy>=a.d(BookmarkRibbon.THRESHOLD_DP)
        if(reached!=pullReached){pullReached=reached;view.haptic(a,Haptic.THRESHOLD)}
    }
    private fun endPull(commit:Boolean){
        pulling=false;val reached=pullReached;pullReached=false
        if(commit&&reached)addBookmark() else ribbon.settle(if(hasBookmark())ribbon.rest else 0f,false,true)
    }
    /** Bookmarks that belong to the current page (paged: anywhere on the page; scroll mode: near the top line). */
    private fun pageBookmarks(ch:Int,index:Int,starts:List<Int>):List<JSONObject> {
        val start=starts.getOrElse(index){0};val end=starts.getOrElse(index+1){Int.MAX_VALUE}
        return book.optJSONArray("bookmarks")?.objects().orEmpty().filter{it.optInt("ch")==ch&&it.optInt("nativeOffset",0) in start until end}
    }
    private fun currentBookmarks():List<JSONObject> = if(paged()) pageBookmarks(chapter,pageIndex,pageStarts) else { val offset=body.layout?.let { it.getLineStart(it.getLineForVertical(scroll.scrollY)) } ?: 0; book.optJSONArray("bookmarks")?.objects().orEmpty().filter{ it.optInt("ch")==chapter && abs(it.optInt("nativeOffset",0)-offset)<100 } }
    fun hasBookmark()=currentBookmarks().isNotEmpty()
    fun refreshBookmark(){syncBookmark(false)}
    /** Keeps the toolbar icon and the ribbon in step with the page being read. */
    private fun syncBookmark(animate:Boolean) {
        val on=hasBookmark();bookmarkIcon.mark(on,animate);bookmarkIcon.contentDescription=if(on)"Убрать закладку" else "Добавить закладку"
        ribbon.visibility=if(paged()&&!editorOpen&&curl==null)View.VISIBLE else View.INVISIBLE
        if(!pulling)ribbon.settle(if(on)ribbon.rest else 0f,on,animate)
    }
    fun addBookmark() { view.haptic(a,Haptic.CONFIRM); val list=book.optJSONArray("bookmarks")?.objects().orEmpty().toMutableList(); val offset=if(paged()) pageBase() else body.layout?.let { it.getLineStart(it.getLineForVertical(scroll.scrollY)) } ?: 0; val existing=currentBookmarks().map{it.str("id")}.toSet(); if(existing.isNotEmpty()) list.removeAll{it.str("id") in existing} else list.add(JSONObject().put("id",uid()).put("ch",chapter).put("block",0).put("nativeOffset",offset).put("text",chapters.getJSONObject(chapter).str("title")).put("nativeFraction",fraction()).put("page",if(paged())pageIndex+1 else 0).put("at",System.currentTimeMillis())); book.put("bookmarks",JSONArray(list)); persist(); syncBookmark(true); view.haptic(a,Haptic.SELECT) }
    fun jumpProgress(pct:Double) { markJump(); val total=chapters.objects().sumOf { it.optInt("len") }.coerceAtLeast(1); var at=(pct*total).toInt(); var next=0; while(next<chapters.length()-1 && at>=chapters.getJSONObject(next).optInt("len")) { at-=chapters.getJSONObject(next).optInt("len"); next++ }; changeChapter(next); val offset=at; body.post { jumpOffset(offset); save() } }
    fun navigation(tab:Int=0){ReaderNavigation(a,this,tab).show()}
    fun contents()=content.optJSONArray("toc")?.objects().orEmpty().ifEmpty{chapters.objects().mapIndexed{index,ch->ch.copyJson().put("ch",index)}}
    fun chapterName(index:Int)=chapters.optJSONObject(index)?.str("title")?.let{prettyTitle(it)}?:"Книга"
    /** «11» in the table of contents reads as «Глава 11». */
    internal fun prettyTitle(t:String)=ChapterTitles.pretty(t,bookLocale().language=="en")
    /** Page of [offset] in chapter [ch] (from the laid-out pages when known, else the page saved with the bookmark). */
    fun pageOf(ch:Int,offset:Int,saved:Int=0):Int?{
        val starts=if(ch==chapter&&pageStarts.isNotEmpty())pageStarts else previewPages[ch]?.second?.starts
        if(paged()&&starts!=null&&starts.isNotEmpty())return starts.indexOfLast{it<=offset}.coerceAtLeast(0)+1
        return saved.takeIf{it>0}}
    fun goToLocation(next:Int,offset:Int=0,anchor:String=""){
        if(next !in 0 until chapters.length())return
        markJump();goRaw(next,offset,anchor)
    }
    private fun goRaw(next:Int,offset:Int=0,anchor:String=""){
        if(next !in 0 until chapters.length())return
        quoteSelection.clear();save();stopPageMotion();chapter=next;pendingOffset=offset;pendingFraction=null;pendingAnchor=anchor.takeIf{it.isNotBlank()};paintChapter()
    }
    override fun paged()=a.prefs.str("mode","paged")=="paged"
    // «Назад» after a jump (approved): the place being read is kept until three pages are read at the new place
    private var backPoint:JSONObject?=null
    private var backForward=false
    private var backTurns=0;private var backSeen=-1;private var backSettle=0L
    private fun herePoint()=JSONObject().put("ch",chapter).put("off",if(paged())pageBase() else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0)
    private fun keepBack(){val p=backPoint;if(p==null)book.remove("readBack") else book.put("readBack",JSONObject().put("p",p).put("fwd",backForward))}
    /** Before any jump: remember where the reading was (a chain of jumps keeps the first place). */
    private fun markJump(){if(disposed||loadedChapter!=chapter)return
        if(backPoint==null||backForward)backPoint=herePoint()
        backForward=false;backTurns=0;backSeen=-1;backSettle=System.currentTimeMillis()+1500;keepBack();showBack()}
    private fun goPoint(p:JSONObject){val ch=p.optInt("ch")
        if(p.has("off"))goRaw(ch,p.optInt("off"))
        else if(ch in 0 until chapters.length()){quoteSelection.clear();save();stopPageMotion();chapter=ch;pendingOffset=null;pendingFraction=p.optDouble("frac",0.0);pendingAnchor=null;paintChapter()}}
    private fun tapBack(){val target=backPoint?:return;backPoint=herePoint();backForward=!backForward
        backTurns=0;backSeen=-1;backSettle=System.currentTimeMillis()+1500;keepBack();goPoint(target);showBack()}
    private fun clearBack(){backPoint=null;backForward=false;keepBack();backChip.visibility=View.GONE;remaining.visibility=View.VISIBLE}
    private fun countBackTurns(){if(backPoint==null||preparing||System.currentTimeMillis()<backSettle)return;val p=position()
        if(backSeen<0){backSeen=p;return}
        if(paged()){if(p!=backSeen){backTurns++;backSeen=p}}else if(abs(p-backSeen)>1500){backTurns++;backSeen=p}
        if(backTurns>=3)clearBack()}
    private inner class BackGlyph(var kind:String):View(a){
        var ink=Color.WHITE
        override fun onDraw(c:Canvas){val s=minOf(width,height)/24f;c.save();c.translate((width-24*s)/2,(height-24*s)/2);c.scale(s,s)
            if(kind=="fwd"){c.scale(-1f,1f,12f,12f)};IosIcons.draw(c,if(kind=="x")"x" else "undo",ink);c.restore()}}
    private fun showBack(){val point=backPoint?:return
        backChip.background=a.shape(Ui.alpha(a.fg,0x14),15);backLabel.setTextColor(a.fg)
        backArrow.kind=if(backForward)"fwd" else "back";backArrow.ink=a.fg;backArrow.invalidate()
        val ch=point.optInt("ch");val page=if(point.has("off"))pageOf(ch,point.optInt("off")) else null
        backLabel.text=chapterName(ch)+(page?.let{", стр. $it"}?:"")
        backChip.contentDescription=(if(backForward)"Вперёд: " else "Назад: ")+backLabel.text
        remaining.visibility=View.GONE;backChip.visibility=View.VISIBLE}
    fun pageHeight()=maxOf(1,scroll.height-a.d(18))
    override fun position():Int { val before=(0 until chapter).sumOf { chapters.getJSONObject(it).optInt("len") }; val offset=if(paged()) pageBase() else body.layout?.let { it.getLineStart(it.getLineForVertical(scroll.scrollY)) } ?: 0; return before+offset }
    fun paginate(offset:Int=pageBase()) {pendingOffset=offset;paintChapter()}
    private fun pageText(rich:CharSequence,starts:List<Int>,index:Int):CharSequence {
        val start=starts.getOrElse(index){0};val end=starts.getOrElse(index+1){rich.length};val page=android.text.SpannableStringBuilder(rich,start,end)
        val full=rich as? android.text.Spanned
        if(full!=null) {
            full.getSpans(start,end,android.text.style.LeadingMarginSpan::class.java).forEach { margin -> if(full.getSpanStart(margin)<start) { page.removeSpan(margin); page.setSpan(android.text.style.LeadingMarginSpan.Standard(margin.getLeadingMargin(false)),0,(full.getSpanEnd(margin)-start).coerceIn(0,page.length),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
            full.getSpans(start,end,ParagraphSpace::class.java).forEach { spacing -> val from=full.getSpanStart(spacing); val spanEnd=full.getSpanEnd(spacing); val trimBefore=(from < start); val trimAfter=(spanEnd > end); if(trimBefore || trimAfter) { page.removeSpan(spacing); page.setSpan(spacing.continuation(trimBefore,trimAfter),(from-start).coerceIn(0,page.length),(spanEnd-start).coerceIn(0,page.length),android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) } }
        }
        // A word broken across the page edge keeps its hyphen, as in print.
        if(end in 1 until rich.length&&rich[end-1].isLetter()&&rich[end].isLetter()&&hyphenFreq()!=android.text.Layout.HYPHENATION_FREQUENCY_NONE)page.append("-")
        return page
    }
    fun paintPage() {body.text=pageText(chapterRich,pageStarts,pageIndex);stretchNow();scroll.scrollTo(0,0);updateFooter();positionSelection();quoteSelection.invalidate();warmPages();warmSnapshot();auto?.pageShown()}
    internal fun selectionFullText()=chapterRich
    /** A tap on an underlined word opens its dictionary card. */
    private fun openWordAt(offset:Int):Boolean{val t=chapterRich as? android.text.Spanned?:return false;if(t.isEmpty())return false
        val m=t.getSpans((offset-1).coerceAtLeast(0),(offset+1).coerceAtMost(t.length),LearnMark::class.java).firstOrNull{t.getSpanStart(it)<=offset&&offset<t.getSpanEnd(it)}?:return false
        val s=t.getSpanStart(m);val e=t.getSpanEnd(m)
        LookupSheet(a,backgroundColor,t.subSequence(s,e).toString(),WordSource(Words.sentence(t,s,e),book.str("id"),book.str("title"))){noteOn(s,e,t.subSequence(s,e).toString(),it)}.dictionary();return true}
    /** Words were added or removed: lay the chapter out again with the new underlines. */
    fun refreshWordMarks(){if(disposed)return;previewPages.clear();paintChapter()}
    internal fun pageLimit()=pageStarts.getOrElse(pageIndex+1){chapterRich.length}
    internal fun selectionOffset(x:Float,y:Float):Int {val layout=body.layout?:return pageBase();val line=layout.getLineForVertical((y-body.paddingTop).toInt());return (pageBase()+JustifiedGeometry.offset(body,layout,line,x-body.paddingLeft).coerceIn(0,body.length())).coerceAtMost(pageLimit())}
    private fun positionSelection(){if(quoteSelection.parent!=view)return;quoteSelection.layoutParams=(quoteSelection.layoutParams as FrameLayout.LayoutParams).apply{width=scroll.width; height=scroll.height;leftMargin=scroll.left-view.paddingLeft;topMargin=scroll.top-view.paddingTop}}
    private fun openPageLink(x:Float,y:Float):Boolean {
        val layout=body.layout?:return false;val sp=body.text as? android.text.Spanned?:return false
        val localY=y-body.totalPaddingTop+body.scrollY;val localX=x-body.totalPaddingLeft+body.scrollX;val line=layout.getLineForVertical(localY.toInt());val offset=JustifiedGeometry.offset(body,layout,line,localX).coerceIn(0,sp.length)
        var hit=sp.getSpans(offset,minOf(sp.length,offset+1),android.text.style.ClickableSpan::class.java).firstOrNull()
        // a footnote's mark is small: a finger next to it still finds it
        if(hit==null)for(dx in intArrayOf(-1,1,-2,2)){val o=JustifiedGeometry.offset(body,layout,line,localX+dx*a.d(9)).coerceIn(0,sp.length)
            hit=sp.getSpans(o,minOf(sp.length,o+1),NoteClick::class.java).firstOrNull();if(hit!=null)break}
        hit?.let{h->val b=IntArray(2);body.getLocationInWindow(b);val v=IntArray(2);view.getLocationInWindow(v);val dy=(b[1]-v[1]+body.totalPaddingTop-body.scrollY).toFloat()
            val at=sp.getSpanStart(h).coerceIn(0,sp.length)
            noteAt=floatArrayOf(b[0]-v[0]+body.totalPaddingLeft+JustifiedGeometry.x(body,layout,at),layout.getLineTop(line)+dy,layout.getLineBottom(line)+dy)
            h.onClick(body);return true}
        val first=layout.getLineStart(line);val table=sp.getSpans(first,minOf(sp.length,first+1),TableRowSpan::class.java).firstOrNull()
        if(table!=null){val bottom=layout.getLineBaseline(line)+body.paint.fontMetricsInt.descent.coerceAtLeast(0);table.linkAt(localX-layout.getLineLeft(line),localY-(bottom-table.sliceHeight))?.let{openLink(it);return true}};return false
    }
    private fun jumpAnchor(id:String){if(preparing){pendingAnchor=id;pendingOffset=null}else jumpOffset(chapterAnchors[id]?:0)}
    fun jumpOffset(offset:Int) { if(preparing || loadedChapter!=chapter){pendingOffset=offset;pendingFraction=null;return};if(paged()) { pageIndex=pageStarts.indexOfLast { it<=offset }.coerceAtLeast(0); paintPage() } else { val layout=body.layout ?: return; val at=offset.coerceIn(0,body.text.length); scroll.scrollTo(0,layout.getLineTop(layout.getLineForOffset(at))) }; tracker.rebase(position(),pageChars()) }
    fun lineHeight()=if(a.prefs.has("lhv"))a.prefs.optDouble("lhv",1.6).toFloat() else when(a.prefs.str("lh","normal")) { "tight"->1.42f; "loose"->1.82f; else->1.6f }
    private fun isTurning()=pageSlidePending||turnClock!=null||curl!=null
    fun stopPageMotion(){
        curlToken++;pagePreDraw?.let{if(view.viewTreeObserver.isAlive)view.viewTreeObserver.removeOnPreDrawListener(it)};pagePreDraw=null
        turnClock?.removeAllListeners();turnClock?.cancel();turnClock=null;scroll.translationX=0f
        val hadCurl=curl!=null;curl?.let{view.removeView(it)};curl=null;if(hadCurl)syncBookmark(false);pageSlidePending=false;targetPage=null;gestureTurn=false;released=null;dragProgress=0f;targetCommitted=false
        selectionTurnDone?.also{selectionTurnDone=null;it(false)}
    }
    private fun chapterKey(index:Int):String {
        val width=(scroll.width-body.paddingLeft-body.paddingRight).coerceAtLeast(1);val height=(scroll.height-body.paddingTop-body.paddingBottom-a.d(6)).coerceAtLeast(1)
        return "${Words.index(a).hashCode()}:$index:${view.width}:${view.height}:${scroll.left}:${scroll.top}:$width:$height:${body.textSize}:${body.currentTextColor}:${lineHeight()}:${a.prefs.str("font")}:${body.justificationMode}:${paged()}:${chapterHtml(index).hashCode()}:${(book.optJSONArray("quotes")?.toString()?:"[]").hashCode()}:${typoKey()}"
    }
    private fun preparePreview(index:Int,done:(ReaderLayoutEngine.PageData,String)->Unit={_,_->}){
        if(index !in 0 until chapters.length()||disposed)return
        val key=chapterKey(index);previewPages[index]?.takeIf{it.first==key}?.let{done(it.second,key);return}
        val generation=previewGeneration;val width=(scroll.width-body.paddingLeft-body.paddingRight).coerceAtLeast(1);val height=(scroll.height-body.paddingTop-body.paddingBottom-a.d(6)).coerceAtLeast(1)
        val paint=android.text.TextPaint(body.paint);val size=body.textSize;val ink=body.currentTextColor;val leading=lineHeight();val justify=body.justificationMode;val html=chapterHtml(index);val quotes=book.optJSONArray("quotes")?.toString()?:"[]";val marks=Words.index(a);val trim=trimEmpty();val hyph=hyphenFreq();val previewGap=WordGap.scale(paint,a.prefs.optDouble("ws",0.0).toFloat())
        // Warm jobs can share the engine cache; completion is keyed by geometry,
        // theme, chapter content and quote revision, never by page index alone.
        previewJobs[index]=a.compute({previewEngine.prepare(key,{
            ReadingText(a,size,width,(height-size*3).toInt().coerceAtLeast(a.d(80)),images,ink,leading,trimEmpty=trim).render(html).also{WordGap.apply(it.text,previewGap)}.also{rendered->JSONArray(quotes).objects().filter{it.optInt("ch")==index}.forEach{q->TextAnchors.locate(rendered.text.toString(),q.str("rawText",q.str("text")),q.optInt("start"))?.let{range->rendered.text.setSpan(QuoteInk(QuoteColors.ink(q.optString("color"))),range.first,range.last+1,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}};Words.mark(rendered.text,marks)}
        },paint,width,height,justify,hyph)},failed={previewJobs.remove(index);if(isTurning())stopPageMotion()},done={data->previewJobs.remove(index);if(!disposed&&generation==previewGeneration&&chapterKey(index)==key){previewPages[index]=key to data;previewPages.keys.filter{abs(it-chapter)>1}.toList().forEach{previewPages.remove(it)};done(data,key)}})
    }
    private fun warmPages(){if(!paged()||scroll.width<=0)return;if(pageIndex==0&&chapter>0&&!previewJobs.containsKey(chapter-1))preparePreview(chapter-1);if(pageIndex==pageStarts.lastIndex&&chapter<chapters.length()-1&&!previewJobs.containsKey(chapter+1))preparePreview(chapter+1)}
    private fun snapshotKey(target:TurnPage)="${chapterKey(target.chapter)}:${target.index}"
    private fun warmSnapshot(){
        snapshotWarm?.let{handler.removeCallbacks(it)}
        if(!paged()||disposed||preparing||a.reducedMotion||scroll.width<=0)return
        val fromChapter=chapter;val fromPage=pageIndex
        snapshotWarm=Runnable{if(!disposed&&!isTurning()&&chapter==fromChapter&&pageIndex==fromPage)findTarget(1){target->
            if(target!=null&&!disposed&&!isTurning()&&chapter==fromChapter&&pageIndex==fromPage){val key=snapshotKey(target);if(cachedNext?.first!=key){activateLinks(target.rich);cachedNext=key to snapshot(pageText(target.rich,target.starts,target.index),folioLabel(target.index,target.starts.size),pageBookmarks(target.chapter,target.index,target.starts).isNotEmpty())}}
        }}.also{handler.postDelayed(it,72)}
    }
    private fun findTarget(direction:Int,done:(TurnPage?)->Unit){
        val index=pageIndex+direction
        if(index in pageStarts.indices){done(TurnPage(chapter,index,chapterRich,pageStarts,chapterAnchors,committedKey,lastLayoutWorker));return}
        val next=chapter+direction;if(next !in 0 until chapters.length()){done(null);return}
        preparePreview(next){data,key->done(TurnPage(next,if(direction>0)0 else data.starts.lastIndex,data.text,data.starts,data.anchors,key,data.worker))}
    }
    /** A bookmarked page carries its ribbon, so it turns with the sheet. */
    private fun drawRibbon(canvas:Canvas){if(ribbon.width<=0)return;canvas.save();canvas.translate(ribbon.left+ribbon.restX()-a.d(BookmarkRibbon.WIDTH_DP)/2f,ribbon.top.toFloat());BookmarkRibbon.draw(canvas,a,ribbon.rest);canvas.restore()}
    /** Picture of the current page exactly as shown with the bars hidden, for an instant reopen. */
    internal fun pageImage():Pair<String,Bitmap>?{
        if(!paged()||preparing||editorOpen||chapterRich.isEmpty()||view.width<=0||view.height<=0)return null
        return runCatching{PageImages.signature(a,view.width,view.height,chapter,pageBase()) to snapshot(null,folioLabel(pageIndex,pageStarts.size),hasBookmark())}.getOrNull()
    }
    private fun folioLabel(index:Int,count:Int)=if(paged())"${index+1} из $count" else null
    /** The page number belongs to the sheet: it is drawn into the snapshot, so it turns with the page like printed folio. */
    private fun drawFolio(canvas:Canvas,label:String?){
        if(label==null||folio.width<=0||folio.height<=0)return
        val tv=TextView(a).apply{text=label;setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,folio.textSize);typeface=folio.typeface;gravity=folio.gravity;includeFontPadding=folio.includeFontPadding;setTextColor(Ui.alpha(folio.currentTextColor,(Color.alpha(folio.currentTextColor)*folio.alpha).toInt()))}
        tv.measure(View.MeasureSpec.makeMeasureSpec(folio.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(folio.height,View.MeasureSpec.EXACTLY));tv.layout(0,0,folio.width,folio.height)
        canvas.save();canvas.translate(folio.left.toFloat(),folio.top.toFloat());tv.draw(canvas);canvas.restore()
    }
    private fun snapshot(text:CharSequence?=null,label:String?=null,marked:Boolean=false):Bitmap {
        // Paper occupies the whole physical reader, including safe-area bands. Text keeps its
        // existing viewport/padding; only the sheet geometry extends to the screen edges.
        val b=Bitmap.createBitmap(view.width,view.height,Bitmap.Config.ARGB_8888);val canvas=Canvas(b);canvas.drawColor(readerBackground)
        canvas.save();canvas.translate(scroll.left.toFloat(),scroll.top.toFloat());canvas.clipRect(0,0,scroll.width,scroll.height)
        body.isPressed=false;scroll.isPressed=false;body.cancelLongPress()
        if(text==null){stretchNow();scroll.draw(canvas)}else{
            val preview=MarkedTextView(a);preview.paint.set(body.paint);preview.setTextColor(body.currentTextColor);preview.typeface=body.typeface;preview.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX,body.textSize);preview.includeFontPadding=body.includeFontPadding;preview.setLineSpacing(0f,1f);preview.breakStrategy=body.breakStrategy;preview.hyphenationFrequency=body.hyphenationFrequency;preview.justificationMode=body.justificationMode;preview.textDirection=body.textDirection;preview.setPadding(body.paddingLeft,body.paddingTop,body.paddingRight,body.paddingBottom);preview.layoutParams=ViewGroup.LayoutParams(scroll.width,ViewGroup.LayoutParams.WRAP_CONTENT);if(stretchLines)preview.setTextIsSelectable(true);preview.setText(text,TextView.BufferType.SPANNABLE)
            preview.measure(View.MeasureSpec.makeMeasureSpec(scroll.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED));preview.layout(0,0,scroll.width,preview.measuredHeight);if(stretchLines)SpacedJustify.apply(preview);preview.draw(canvas)
        };canvas.restore();drawFolio(canvas,label);if(marked&&paged())drawRibbon(canvas);return b
    }
    private fun beginCurl(direction:Int,interactive:Boolean,y:Float):Boolean {
        if(preparing||disposed||editorOpen||isTurning()||!paged()||scroll.width<=0||scroll.height<=0)return false
        val next=pageIndex+direction;if(next<0&&chapter==0)return false
        if(next>pageStarts.lastIndex&&chapter==chapters.length()-1){if(direction>0)handler.post{pastEnd()};return false}
        if(direction>0&&!calm&&selectionTurnDone==null&&panel.depth==0)setCalm(true,true)
        pageSlidePending=true;gestureTurn=interactive;released=null;targetCommitted=false;dragProgress=0f;dragY=y
        val token=++curlToken;val currentKey="${chapterKey(chapter)}:$pageIndex:${hasBookmark()}"
        val source=cachedCurrent?.takeIf{it.first==currentKey}?.second ?: snapshot(null,folioLabel(pageIndex,pageStarts.size),hasBookmark())
        findTarget(direction){target->if(token!=curlToken||disposed)return@findTarget;if(target==null){stopPageMotion();return@findTarget};targetPage=target;activateLinks(target.rich)
            val upcoming=cachedNext?.takeIf{it.first==snapshotKey(target)}?.second ?: snapshot(pageText(target.rich,target.starts,target.index),folioLabel(target.index,target.starts.size),pageBookmarks(target.chapter,target.index,target.starts).isNotEmpty())
            val overlay=PageCurlView(a,source,upcoming,direction,readerBackground,a.reducedMotion).apply{style=a.prefs.str("turn","curl")};curl=overlay
            arrivingKey="${snapshotKey(target)}:${pageBookmarks(target.chapter,target.index,target.starts).isNotEmpty()}" to upcoming
            view.clipToPadding=false
            view.addView(overlay,(view.indexOfChild(ribbon)+1).coerceAtLeast(1),FrameLayout.LayoutParams(view.width,view.height).apply{leftMargin=-view.paddingLeft;topMargin=-view.paddingTop})
            overlay.measure(View.MeasureSpec.makeMeasureSpec(view.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(view.height,View.MeasureSpec.EXACTLY));overlay.layout(0,0,view.width,view.height);ribbon.visibility=View.INVISIBLE;overlay.pose(dragProgress,dragY+scroll.top,y+scroll.top)
            if(!interactive){commitTarget();revealPage()}else{pageSlidePending=false;released?.let{releaseCurl(it,releaseVelocity)}}
        };return true
    }
    /** A tapped footnote mark (its colour stays the mark's own). */
    private inner class NoteClick(val href:String):android.text.style.ClickableSpan(){override fun onClick(v:View){openLink(href,true)};override fun updateDrawState(ds:android.text.TextPaint){ds.isUnderlineText=false}}
    private fun activateLinks(rich:CharSequence){val sp=rich as? android.text.Spannable?:return;sp.getSpans(0,sp.length,android.text.style.URLSpan::class.java).forEach{span->val start=sp.getSpanStart(span);val end=sp.getSpanEnd(span);val href=span.url;val note=span is NoteRef;sp.removeSpan(span)
        sp.setSpan(if(note)NoteClick(href) else object:android.text.style.ClickableSpan(){override fun onClick(v:View){openLink(href)};override fun updateDrawState(ds:android.text.TextPaint){ds.color=a.accent;ds.isUnderlineText=false}},start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)}}
    private fun commitTarget(){val target=targetPage?:return;if(targetCommitted)return
        save();targetCommitted=true
        if(target.chapter!=chapter){chapter=target.chapter;chapterRich=target.rich;pageStarts=target.starts;chapterAnchors=target.anchors;committedKey=target.key;requestKey=target.key;loadedChapter=chapter;lastLayoutWorker=target.worker;activateLinks(chapterRich)}
        pageIndex=target.index;paintPage();if(selectionTurnDone==null)quoteSelection.clear()
    }
    private fun releaseCurl(commit:Boolean,vx:Float=0f){
        released=commit;releaseVelocity=vx;if(curl==null)return
        if(commit){commitTarget();animateCurl(true)}else animateCurl(false)
    }
    private fun revealPage(){
        if(curl==null)return
        pageSlidePending=true;pagePreDraw?.let{if(view.viewTreeObserver.isAlive)view.viewTreeObserver.removeOnPreDrawListener(it)}
        val listener=object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{
            if(disposed){stopPageMotion();return true}
            if(body.isLayoutRequested||body.layout==null||body.layout.text.toString()!=body.text.toString()){view.postInvalidateOnAnimation();return true}
            if(view.viewTreeObserver.isAlive)view.viewTreeObserver.removeOnPreDrawListener(this);pagePreDraw=null;pageSlidePending=false;animateCurl(true);return true
        }};pagePreDraw=listener;view.viewTreeObserver.addOnPreDrawListener(listener);view.postInvalidateOnAnimation()
    }
    private fun animateCurl(commit:Boolean){
        val overlay=curl?:return;turnClock?.removeAllListeners();turnClock?.cancel()
        val start=overlay.progress;val end=if(commit)1f else 0f
        if(a.reducedMotion||overlay.style=="none"){overlay.pose(end,dragY+scroll.top);completeCurl(commit);return}
        val remaining=abs(end-start).coerceAtLeast(.001f)
        // After a release the sheet must leave at exactly the finger's speed and then settle: a cubic whose start slope
        // equals the release velocity (in page-widths per second) and whose end slope is zero. No jump, no stall.
        val towardEnd=((-releaseVelocity*touchDirection/scroll.width.coerceAtLeast(1))*(if(commit)1f else -1f)).coerceAtLeast(0f)
        val flight=if(towardEnd>0f)(1.6f*remaining/towardEnd*1000f).toLong().coerceIn(200L,520L) else (remaining*560f).toLong().coerceIn(220L,480L)
        val slope=(towardEnd*flight/1000f/remaining).coerceIn(0f,2.6f)
        turnClock=android.animation.ValueAnimator.ofFloat(start,end).apply{duration=if(gestureTurn)flight else Motion.TURN;interpolator=if(gestureTurn)android.animation.TimeInterpolator{u->slope*u+(3f-2f*slope)*u*u+(slope-2f)*u*u*u} else MotionSpec.move
            addUpdateListener{overlay.pose(it.animatedValue as Float,dragY+scroll.top)}
            addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(anim:android.animation.Animator){whenPageReady{completeCurl(commit)}}});start()}
    }
    private fun whenPageReady(done:()->Unit){
        if(!body.isLayoutRequested&&body.layout!=null&&body.layout.text.toString()==body.text.toString()){done();return}
        val o=view.viewTreeObserver;o.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{
            if(disposed){if(o.isAlive)o.removeOnPreDrawListener(this);return true}
            if(body.isLayoutRequested||body.layout==null){view.postInvalidateOnAnimation();return true}
            if(o.isAlive)o.removeOnPreDrawListener(this);done();return true}});view.postInvalidateOnAnimation()
    }
    private var cachedCurrent:Pair<String,android.graphics.Bitmap>?=null;private var arrivingKey:Pair<String,android.graphics.Bitmap>?=null
    private fun completeCurl(commit:Boolean){if(commit)cachedCurrent=arrivingKey;arrivingKey=null;val done=selectionTurnDone;selectionTurnDone=null;stopPageMotion();if(commit){handler.removeCallbacks(saveTask);handler.post(saveTask)};warmSnapshot();done?.invoke(commit)}
    internal fun turnWithSelection(direction:Int,done:(Boolean)->Unit){
        if(pageIndex+direction !in pageStarts.indices||isTurning()){done(false);return}
        selectionTurnDone=done
        if(!beginCurl(direction,false,scroll.height*.9f)){selectionTurnDone=null;done(false)}
    }
    override fun turn(direction:Int) {
        tracker.touch();if(preparing||disposed||editorOpen||isTurning())return
        if(!paged()){if(direction>0&&atEnd())pastEnd() else scroll.smoothScrollBy(0,direction*pageHeight());return}
        quoteSelection.clear()
        if(a.reducedMotion||a.prefs.str("turn","curl")=="none"){
            if(direction>0&&panel.depth==0)setCalm(true,false)
            findTarget(direction){target->if(target!=null){targetPage=target;commitTarget();targetPage=null;targetCommitted=false;save()}else if(direction>0)pastEnd()};return
        }
        beginCurl(direction,false,scroll.height*.9f)
    }
    /** Change how the page looks under a soft crossfade from the old picture, so nothing jumps. */
    internal fun crossfade(change:()->Unit)=view.crossfadeColours(a,change)
    /** The text is laid out anew (not its colours): only the page behind the panel melts from the old lines to the new, the panel stays still. */
    internal fun crossfadeText(change:()->Unit){if(!a.reducedMotion)crossfadePage();change()}
    /** While a setting is being dragged the reader's bars fade away (only their opacity: the calm state is not touched). */
    internal fun fadeChrome(hide:Boolean){if(calm)return;val reduced=a.reducedMotion;(if(panel.depth>0)listOf(topBar) else listOf(topBar,bottom)).forEach{v->v.animate().cancel();v.translationY=0f;if(reduced)v.alpha=if(hide)0f else 1f else v.animate().alpha(if(hide)0f else 1f).setDuration(if(hide)Motion.FAST else Motion.STANDARD).setInterpolator(MotionSpec.enter).start()}}
    /** A tap on the page: with a page open in the panel it goes back to the reader's own rows, else the bars come and go. */
    /** Lifts the bottom panel over the keyboard ([ime] px high, its own foot already under it); returns by how much. */
    fun liftPanel(ime:Int):Int{val by=(ime-(bottom.paddingBottom-a.d(4))).coerceAtLeast(0);bottom.translationY=-by.toFloat();return by}
    fun toggleChrome(){if(editorOpen)return;if(panel.depth>0){panel.home();return};setCalm(!calm,true)}
    internal fun sounds()=panel.push(AmbienceSheet(a).page())

    // ── Автолистание (see [AutoRead]) ──
    internal var auto:AutoRead?=null;private set
    private fun autoRead(){if(auto!=null||preparing||editorOpen)return;auto=AutoRead(a,this).also{it.start()}}
    override val autoView:FrameLayout get()=view
    override val autoScroll:View get()=scroll
    override val pictures=false
    override fun autoBg()=readerBackground
    override fun autoInk()=body.currentTextColor
    override fun autoWindow():android.view.Window?=a.window
    override fun autoInset()=0
    override fun autoEnded(){auto=null}
    override fun autoBusy()=preparing||disposed||editorOpen||opening||finishing||restoring||isTurning()
    override fun calmForAuto(){if(!calm)setCalm(true,true)}
    /** The page on the screen, told apart from any other (its chapter, its start and the chapter's layout). */
    override fun pageKey()="$chapter:${pageBase()}:${pageStarts.size}"
    override fun pageCharsNow()=(pageLimit()-pageBase()).coerceAtLeast(0)
    override fun pageImagesNow()=(chapterRich as? android.text.Spanned)?.getSpans(pageBase(),pageLimit(),android.text.style.ImageSpan::class.java)?.size?:0
    /** Letters a pixel on the screen of the scroll now. */
    override fun scrollCharsPerPx():Float{val l=body.layout?:return 0f;val h=scroll.height;if(h<=0)return 0f
        val top=(scroll.scrollY-body.paddingTop).coerceAtLeast(0);val first=l.getLineForVertical(top);val last=l.getLineForVertical(top+h)
        return (l.getLineEnd(last)-l.getLineStart(first)).coerceAtLeast(0).toFloat()/h}
    override fun quoteActive()=quoteSelection.active
    /** The reader's own speed (words a minute), from the statistics. */
    override fun readerWpm()=(tracker.pace*60000/ReadingTracker.CHARS_PER_WORD).toInt()
    override fun herePointNow()=herePoint()
    override fun pageLabel(p:JSONObject):String?=if(p.optInt("ch")==chapter)pageOf(chapter,p.optInt("off"))?.let{"стр. $it"} else "«${chapterName(p.optInt("ch"))}»"
    override fun autoReturn(p:JSONObject){markJump();goPoint(p)}
    override fun nextChapterAuto(){changeChapter(chapter+1)}
    private fun setCalm(value:Boolean,animate:Boolean){calm=value;chromeSprings.values.forEach{it.stop()};val reduced=!animate||a.reducedMotion;listOf(topBar to -1,bottom to 1).forEach{(v,sign)->v.animate().cancel();if(reduced){v.alpha=if(value)0f else 1f;v.translationY=if(value)sign*v.height.toFloat() else 0f;v.visibility=if(value)View.INVISIBLE else View.VISIBLE;if(value)v.post{if(calm&&v.visibility==View.INVISIBLE)v.translationY=sign*v.height.toFloat()}}else{v.visibility=View.VISIBLE
            // the same spring as the sheets that rise from below: the bars glide in and out instead of fading on a curve
            val h=v.height.toFloat().coerceAtLeast(1f);val off=sign*h;val start=(v.translationY/off).coerceIn(0f,1f)
            val sp=chromeSprings.getOrPut(v){LiquidSpring{k,_->v.translationY=off*k;v.alpha=(1f-k*1.25f).coerceIn(0f,1f);if(k>=.999f&&calm)v.visibility=View.INVISIBLE}}
            sp.snap(start);sp.to(if(value)1f else 0f)}};folio.visibility=if(paged()&&value)View.VISIBLE else View.INVISIBLE}
    fun applyTypography() {
        quoteSelection.clear();stopPageMotion();cachedNext=null;cachedCurrent=null;snapshotWarm?.let{handler.removeCallbacks(it)};previewGeneration++;previewPages.clear();previewJobs.values.forEach{it.cancel(true)};previewJobs.clear()
        val savedOffset=if(paged())pageBase()else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0
        applyColors()
        body.textSize=a.prefs.optDouble("size",19.0).toFloat(); body.typeface=PolkaFonts.reader(a,a.prefs.str("font","literata")); body.setLineSpacing(0f,1f); body.includeFontPadding=false; stretchLines=SpacedJustify.needed(a); body.justificationMode=if(a.prefs.optBoolean("justify",true)&&!stretchLines) android.text.Layout.JUSTIFICATION_MODE_INTER_WORD else android.text.Layout.JUSTIFICATION_MODE_NONE; stretchedLayout=null; applySpacing(); if(body.paddingLeft!=margin())body.setPadding(margin(),body.paddingTop,margin(),body.paddingBottom); applyBrightness(); if(chapterRich.isNotEmpty()){pendingOffset=savedOffset;if(!reflowQueued){reflowQueued=true;handler.postDelayed(reflow,90)}} 
    }
    /** The reader's own colours (theme): background, bars, icons, text ink. */
    private fun applyColors(){
        // the page's own colours are the app's while the book is open: its panel, pages and sheets take them too
        val tint=ReaderTint.book(a.prefs.str("rt"),a.appLight);a.readerTint=tint;val pair=tint.page to tint.ink
        readerBackground=pair.first;readerLightTheme=tint.light;a.root.setBackgroundColor(pair.first);ReaderWindow.configure(a.window,true,pair.first);view.setBackgroundColor(pair.first);listOf(topBar to 22f,bottom to 26f).forEach{(bar,radius)->a.controlSurface(bar,radius,sheet=true).apply{float=true;themeLight=readerLightTheme;this.tint=tint.panel;flushTop=bar===topBar;flushBottom=bar===bottom;refresh()}}; slider.foreground=pair.second;slider.invalidate();chromeIcons.forEach{it.ink=pair.second;it.invalidate()};soundButton?.ink=pair.second;paintSoundChip();footer.setTextColor(pair.second);body.setTextColor(pair.second);titleText?.setTextColor(pair.second);
    }
    /** A theme change only recolours the page: no reflow (the layout is the same), so the crossfade over it is clean.
     *  Tables keep their ink inside their own layouts, so a chapter with tables is reflowed once the fade is over. */
    internal fun applyTheme(){
        quoteSelection.clear();stopPageMotion();cachedNext=null;cachedCurrent=null;snapshotWarm?.let{handler.removeCallbacks(it)};previewGeneration++;previewPages.clear();previewJobs.values.forEach{it.cancel(true)};previewJobs.clear()
        applyColors();body.invalidate();quoteSelection.invalidate()
        val rich=chapterRich
        if(rich is android.text.Spanned&&rich.getSpans(0,rich.length,TableRowSpan::class.java).isNotEmpty()){
            pendingOffset=if(paged())pageBase()else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0
            handler.removeCallbacks(reflow);handler.postDelayed(reflow,520)}
        else warmSnapshot()
    }
    fun settings()=ReaderSettings(a,this).show()
    internal fun setReadingMode(pagedMode:Boolean){if(pagedMode==paged())return;val offset=if(paged())pageBase()else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0; a.prefs.put("mode",if(pagedMode) "paged" else "scroll"); a.savePreferences(); pendingOffset=offset; pendingFraction=null; setCalm(false,false); paintChapter()}
    internal fun margin()=a.d(a.prefs.optInt("margin",24))
    internal fun hyphenFreq()=if(a.prefs.optBoolean("hyph",true))android.text.Layout.HYPHENATION_FREQUENCY_NORMAL else android.text.Layout.HYPHENATION_FREQUENCY_NONE
    internal fun trimEmpty()=a.prefs.optBoolean("trimEmpty",false)
    private fun typoKey()="${a.prefs.optDouble("ls",0.0)}:${a.prefs.optDouble("ws",0.0)}:${hyphenFreq()}:${trimEmpty()}:${margin()}"
    /** Letter and word spacing plus hyphenation, all carried by the body paint so layout, snapshots and previews agree. */
    /** Hyphenation follows the text's language, not the phone's: Russian books hyphenate with Russian rules even on an English phone. */
    // A function, not a property: applySpacing() runs from init before later properties exist.
    internal fun bookLocale():java.util.Locale{val lang=book.str("lang").trim().lowercase().take(2);return if(lang.isNotBlank())java.util.Locale(lang) else if((book.str("title")+chapters.optJSONObject(0)?.str("title").orEmpty()).any{it in '\u0400'..'\u04ff'})java.util.Locale("ru") else java.util.Locale.getDefault()}
    internal fun applySpacing(){body.textLocale=bookLocale();body.letterSpacing=a.prefs.optDouble("ls",0.0).toFloat();if(android.os.Build.VERSION.SDK_INT>=29)body.paint.wordSpacing=0f;body.textScaleX=1f;body.hyphenationFrequency=hyphenFreq()}
    internal fun applyBrightness(){val v=a.prefs.optDouble("bright",-1.0).toFloat();val target=if(v<0f)android.view.WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE else v.coerceIn(.01f,1f);if(a.window.attributes.screenBrightness!=target)a.window.attributes=a.window.attributes.apply{screenBrightness=target}}
    fun readerMenu(anchor:View) { BarMenu(a,topBar,anchor,listOf(ButtonMenu.Item("search","Поиск по книге"){navigation(2)},ButtonMenu.Item("notebook","Блокнот"){notebook()},
        ButtonMenu.Item("pen","Данные книги"){a.metadataEditor(book)},
        // the two formats are two rows, as in the book's own menu (a menu does not open a second window)
        ButtonMenu.Item("download","Скачать FB2"){a.exportBook(book,"fb2")},ButtonMenu.Item("download","Скачать EPUB"){a.exportBook(book,"epub")})).open() }
    fun notebook()=navigation(1)
    fun searchEntries(term:String,done:(List<Triple<Int,Int,String>>)->Unit){
        val width=(scroll.width-body.paddingLeft-body.paddingRight).coerceAtLeast(a.d(100));val height=(scroll.height-body.paddingTop-body.paddingBottom-body.textSize*3f).toInt().coerceAtLeast(a.d(80));val fontSize=body.textSize;val ink=body.currentTextColor;val leading=lineHeight();val trim=trimEmpty()
        a.compute({
            val results=mutableListOf<Triple<Int,Int,String>>()
            for((index,ch) in chapters.objects().withIndex()){
                if(results.size>=500)break
                val text=ReadingText(a,fontSize,width,height,images,ink,leading,true,trim).render(chapterHtml(index)).text.toString();var offset=0
                while(results.size<500){val at=text.indexOf(term,offset,true);if(at<0)break;results.add(Triple(index,at,prettyTitle(ch.str("title"))+"\n…"+text.substring(maxOf(0,at-35),minOf(text.length,at+term.length+70)).replace('\n',' ')+"…"));offset=at+term.length}
            };results.toList()
        },done={if(!disposed)done(it)})
    }
    /** Where the tapped footnote mark is: its x, and its line's top and bottom, in the reader's coordinates. */
    private var noteAt:FloatArray?=null
    private var noteCard:FootnoteCard?=null
    fun openLink(href:String,isNote:Boolean=false) {
        if(!href.contains(":")) {
            val path=href.substringBefore('#'); val id=href.substringAfter('#',"")
            // in the notes themselves a mark leads back to the text: that is a jump, not a note
            val asNote=isNote && chapters.optJSONObject(chapter)?.optBoolean("notes")!=true
            val candidates=chapters.objects().mapIndexedNotNull { index,ch ->
                if(path.isNotBlank() && ch.str("path").isNotBlank() && ch.str("path")!=path) return@mapIndexedNotNull null
                val element=if(id.isNotBlank()) Jsoup.parse(chapterHtml(index)).getElementById(id) else null
                val saved=ch.optJSONObject("anchors")?.str(id)
                if(element!=null) Triple(index,element,asNote || element.attr("epub:type").contains("note") || element.attr("role")=="doc-footnote" || ch.optBoolean("notes"))
                else if(!saved.isNullOrBlank()) Triple(index,org.jsoup.nodes.Element("p").text(saved),asNote || ch.optBoolean("notes"))
                else if(id.isBlank() && ch.str("path")==path) Triple(index,null,false) else null
            }
            val found=candidates.firstOrNull { it.first==chapter } ?: candidates.firstOrNull() ?: run { noteAt=null; return }
            fun jump() { markJump(); changeChapter(found.first); jumpAnchor(id) }
            val el=found.second
            if(found.third && el!=null) {
                val note=FootnoteCard.noteText(el)
                val text=ReadingText(a,body.textSize*.9f,(view.width-a.d(68)).coerceAtLeast(a.d(120)),a.d(240),images,body.currentTextColor,1.5f,false,true).render(note.second).text
                while(text.isNotEmpty()&&text[text.length-1].isWhitespace())text.delete(text.length-1,text.length)
                activateLinks(text)
                noteCard?.close(false)
                noteCard=FootnoteCard(a,view,readerBackground,body.currentTextColor,body.typeface,body.textSize*.9f,note.first,text,noteAt,{noteCard=null}) { jump() }
                noteCard?.show()
                noteAt=null
            } else { noteAt=null; jump() }
        } else if(href.startsWith("https://") || href.startsWith("http://") || href.startsWith("mailto:")) a.confirm("Открыть ссылку?",href) { try { a.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,android.net.Uri.parse(href))) } catch(_:android.content.ActivityNotFoundException) { a.dialog().setMessage("Нет приложения для открытия ссылки").setPositiveButton("Закрыть",null).show() } }
    }
    fun editChapter() {
        if(editorOpen||preparing||disposed||pageSlidePending||turnClock!=null||chapterRich.isEmpty())return
        save();stopPageMotion();val full=android.text.SpannableStringBuilder(chapterRich)
        val start=if(paged())pageBase()else body.layout?.let{it.getLineStart(it.getLineForVertical(scroll.scrollY))}?:0
        val end=if(paged())pageStarts.getOrElse(pageIndex+1){full.length}else body.layout?.let{it.getLineEnd(it.getLineForVertical(scroll.scrollY+scroll.height-body.paddingTop-body.paddingBottom))}?:full.length
        // The page view may end with a typographic hyphen that is not part of the book text.
        val draft=PageDraft(chapter,start,end,android.text.SpannableStringBuilder(body.text,if(paged())0 else start,if(paged())minOf(body.text.length,end-start) else end),full,images,calm)
        editShift=if(paged())0 else body.layout?.let{scroll.scrollY-it.getLineTop(it.getLineForVertical(scroll.scrollY))}?:0
        editorOpen=true;handler.removeCallbacks(reflow);reflowQueued=false;pageEditor=ChapterEditor(a,this,book,content,draft).also{it.show()}
    }
    private var editShift=0
    /** Edit mode swaps the page for its editable twin in place; only the chrome changes, with a soft crossfade. */
    /** Picture of the page as it is now, laid over it and faded out, so swapping page ↔ editor (spacing changes) melts instead of snapping. */
    private fun crossfadePage(){
        if(scroll.width<=0||scroll.height<=0)return
        val bmp=runCatching{android.graphics.Bitmap.createBitmap(scroll.width,scroll.height,android.graphics.Bitmap.Config.ARGB_8888)}.getOrNull()?:return
        val c=android.graphics.Canvas(bmp);c.drawColor(readerBackground);c.translate(-scroll.scrollX.toFloat(),-scroll.scrollY.toFloat());scroll.draw(c)
        val ghost=android.widget.ImageView(a).apply{setImageBitmap(bmp);isClickable=false;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        view.addView(ghost,view.indexOfChild(scroll)+1,FrameLayout.LayoutParams(scroll.width,scroll.height).apply{leftMargin=scroll.left-view.paddingLeft;topMargin=scroll.top-view.paddingTop})
        ghost.animate().alpha(0f).setStartDelay(Motion.LEAD).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.move).withEndAction{view.removeView(ghost);bmp.recycle()}.start()
    }
    private val editorInset=View.OnLayoutChangeListener{_,_,_,_,_,_,_,_,_->if(!editorOpen)return@OnLayoutChangeListener;val lp=scroll.layoutParams as FrameLayout.LayoutParams;val inset=(bottom.height-view.paddingBottom+a.d(12)).coerceAtLeast(0);if(lp.bottomMargin!=inset){lp.bottomMargin=inset;scroll.layoutParams=lp}}
    private var topAway:LiquidSpring?=null
    internal fun mountEditor(editor:EditText,toolbar:View){
        val reduced=a.reducedMotion
        // the top bar glides up and away on the same spring it comes back on (it used to fade in a blink and vanish)
        topBar.animate().cancel();topAway?.stop()
        if(topBar.visibility!=View.VISIBLE||reduced)topBar.visibility=View.INVISIBLE
        else{val sp=LiquidSpring{k,_->topBar.translationY=-topBar.height*k;topBar.alpha=(1f-k*1.25f).coerceIn(0f,1f);if(k>=.999f&&editorOpen)topBar.visibility=View.INVISIBLE};topAway=sp;sp.snap(0f);sp.to(1f)}
        folio.animate().cancel();if(folio.visibility!=View.VISIBLE||reduced)folio.visibility=View.INVISIBLE else folio.animate().alpha(0f).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.exit).withEndAction{folio.visibility=View.INVISIBLE;folio.alpha=1f}.start()
        // the bottom panel stays (brought back if the bars were away) and turns into the editor's buttons
        chromeSprings[bottom]?.stop();bottom.animate().cancel();bottom.visibility=View.VISIBLE;bottom.alpha=1f;bottom.translationY=0f
        ribbon.animate().cancel();if(reduced||ribbon.visibility!=View.VISIBLE)ribbon.visibility=View.INVISIBLE else ribbon.animate().alpha(0f).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.exit).withEndAction{ribbon.visibility=View.INVISIBLE;ribbon.alpha=1f}.start()
        if(!reduced)crossfadePage()
        val y=scroll.scrollY
        scroll.removeView(body);scroll.addView(editor,FrameLayout.LayoutParams(-1,-2));scroll.scrollTo(0,if(paged())0 else editShift)
        if(!paged())editor.post{scroll.scrollTo(0,editShift)}
        panel.push(ReaderPanel.Page(null,toolbar))
        // Reserve the panel's height so the caret is never hidden under it; the width never changes, so lines never re-break.
        bottom.addOnLayoutChangeListener(editorInset)
        if(y<0)scroll.scrollTo(0,0)
    }
    internal fun unmountEditor(editor:EditText,toolbar:View,draft:PageDraft,changed:Boolean){
        fun restore(){
            if(!a.reducedMotion)crossfadePage()
            scroll.removeView(editor);scroll.layoutParams=(scroll.layoutParams as FrameLayout.LayoutParams).apply{topMargin=0;bottomMargin=0};scroll.addView(body,FrameLayout.LayoutParams(-1,-2));editorOpen=false;scroll.scrollTo(0,0);pageEditor=null;tracker.skipTime();tracker.touch()
            setCalm(draft.calm,true);if(changed){committedKey="";pendingOffset=draft.start;paintChapter()}else if(paged())paintPage()else body.post{jumpOffset(draft.start)}
            syncBookmark(false)
        }
        // Reader state is restored at once (Back, close and turns work immediately); only the panel fades out on its own.
        topAway?.stop();topAway=null
        restore()
        bottom.removeOnLayoutChangeListener(editorInset);toolbar.isEnabled=false;panel.home()
    }
    fun requestClose():Boolean {noteCard?.let{it.close(true);return false};val edit=pageEditor?:return true;edit.cancel();return false}
    /** Back with a page open in the panel (not the editor, which Back cancels as before): one page back. */
    fun panelBack():Boolean{if(pageEditor!=null||noteCard!=null||panel.depth==0)return false;panel.back();return true}
}
