package app.polka.nativeapp

import android.app.*
import android.os.*
import android.content.*
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.view.*
import android.widget.*
import org.json.*
import java.io.*
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class MainActivity : Activity() {
    lateinit var library: Library
    private val cpu=Executors.newFixedThreadPool(2)
    /** Reading only (a book's facts, a cover): the database reads while it is being written or copied (WAL), so these do
     *  not stand in the queue behind a save or the library's copy (that held a card's numbers back for seconds). */
    private val reads=Executors.newFixedThreadPool(2)
    val screenMotion by lazy { ScreenMotion(this) }
    /** Which quote is on top of each book's deck on the «Цитаты» tab. */
    internal val quoteDeckIndex=mutableMapOf<String,Int>()
    private val tabScroll=mutableMapOf<String,Int>()
    private val io = Executors.newSingleThreadScheduledExecutor()
    private var checkpointTask: java.util.concurrent.ScheduledFuture<*>? = null
    private var initialized = false
    private var bootFinished = false
    var prefs = JSONObject()
    var books = listOf<JSONObject>()
    /** Books just marked read: their check on the cover comes in with a motion, once. */
    internal val freshRead=mutableSetOf<String>()
    val covers = object:android.util.LruCache<String,Bitmap>((Runtime.getRuntime().maxMemory()/1024/4).toInt().coerceAtLeast(16*1024)) { override fun sizeOf(key:String,value:Bitmap)=value.allocationByteCount/1024
        // a shelf with many books pushes the others' covers out; they stay reachable until memory is really short
        override fun entryRemoved(evicted:Boolean,key:String,old:Bitmap,new:Bitmap?){if(evicted)synchronized(pushedOut){pushedOut[key]=java.lang.ref.SoftReference(old)}} }
    private val pushedOut=HashMap<String,java.lang.ref.SoftReference<Bitmap>>()
    /** A cover that the cache pushed out but memory still holds: it comes back at once, not decoded again (leaving a shelf
     *  rebuilt the list, and its cards' covers blinked in one by one). */
    private fun pushedOutCover(id:String):Bitmap?=synchronized(pushedOut){pushedOut[id]?.get()}?.takeIf{!it.isRecycled}?.also{covers.put(id,it)}
    lateinit var root: FrameLayout
    lateinit var page: LinearLayout
    internal lateinit var scroll: ScrollView
    internal var nativeNavigation:PolkaNavigation?=null
    internal var tab = "home"
    internal var shelf: String? = null
    internal var auto: String? = null
    var bookDetailSheet:BookDetailSheet?=null
    var query = ""
    internal var searchOpen=false
    internal var librarySearch:LibrarySearchBar?=null
    internal var appInsets=androidx.core.graphics.Insets.NONE
    /** The system's own bottom bar (the gesture line or the three buttons), without the wider swipe zone. */
    internal var barsBottom=0
    /** Where the floating bottom bar and the «＋» stand: 8dp above the system's bar, as in Telegram. */
    internal fun floatingBottom()=barsBottom+d(8)
    private val insetConsumers=linkedMapOf<View,(androidx.core.graphics.Insets)->Unit>()
    internal fun followInsets(view:View,consume:(androidx.core.graphics.Insets)->Unit) {
        insetConsumers[view]=consume;consume(appInsets)
        view.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View){insetConsumers[v]=consume;consume(appInsets)}
            override fun onViewDetachedFromWindow(v:View){insetConsumers.remove(v)}
        })
    }
    /** Safe area without the keyboard, and the keyboard's height as it is right now (it follows the keyboard's own
     *  slide frame by frame, so nothing jumps when it opens or closes). */
    internal var baseInsets=androidx.core.graphics.Insets.NONE
    internal var imeBottom=0
    internal var imeAnimating=false
    /** The keyboard's height on screen this very frame, whoever follows it. */
    internal var imeNow=0
    /** Whether the library page makes room for the keyboard: only when it types into the page itself (search), never
     *  for a sheet over it (a shelf name, a note) — the page then stays exactly where it is. */
    internal var pageIme=false
    /** The keyboard's height the last time it was fully open (0 until it has been). */
    /** Whether the keyboard types into the reader's own page (the inline chapter editor). A sheet or dialog over the
     *  reader (a note, a search) is another window: the page must not give the keyboard room then, or it re-lays its
     *  text out and jumps each time the keyboard opens and closes. */
    internal fun readerTyping()=window.decorView.hasWindowFocus()&&currentFocus is android.widget.EditText
    /** While comics are open (their own full-screen window), sheets keep the system bars hidden too. */
    internal var immersiveSheets=false
    /** The reader's safe area without the keyboard, so its keyboard room can follow the slide. */
    internal var readerBase=intArrayOf(0,0,0,0)
    /** While set, it gets the keyboard's height on every frame of its slide and moves what it needs with a transform;
     *  the page is not re-padded or laid out again at all. Dropped when the keyboard has fully gone. */
    internal var imeFollower:((Int)->Unit)?=null
    private var imeShown=false
    internal fun pushInsets(){val s=baseInsets;updateAppInsets(androidx.core.graphics.Insets.of(s.left,s.top,s.right,maxOf(s.bottom,imeBottom)))}
    internal fun setIme(bottom:Int){if(bottom!=imeBottom){imeBottom=bottom;pushInsets()}}
    /** The keyboard went away (back, swipe, «готово»): the text field lets go too, so no caret keeps blinking. */
    internal fun imeVisible(shown:Boolean){if(imeShown&&!shown)root.post{releaseTextFocus()};imeShown=shown}
    internal fun releaseTextFocus(){if(isFinishing||isDestroyed)return;val f=currentFocus as? android.widget.EditText?:return;if(!f.isAttachedToWindow)return
        (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(f.windowToken,0)
        androidx.core.view.WindowCompat.getInsetsController(window,f).hide(androidx.core.view.WindowInsetsCompat.Type.ime())
        root.isFocusableInTouchMode=true;root.requestFocus();f.clearFocus()}
    internal fun updateAppInsets(safe:androidx.core.graphics.Insets){
        appInsets=safe
        // Backgrounds, scrims and scroll viewports ALWAYS occupy the entire window.
        root.setPadding(0,0,0,0)
        insetConsumers.values.toList().forEach{it(safe)}
    }
    internal var shelvesEditing=false
    internal var shelfEditor:ShelfEditor?=null
    /** Adds a just-created shelf to the «Полки» page in place (it grows in at the end). */
    internal var addShelfRow:((String)->Unit)?=null
    /** Removes a shelf from the «Полки» page in place (it slides away and the gap closes); false if it is not shown. */
    internal var removeShelfRow:((String)->Boolean)?=null
    internal var settingsPage:View?=null
    /** The section opened over the settings list, and its name. */
    internal var settingsSub:View?=null;internal var settingsKey:String?=null
    /** The editor of a book's data, a page over everything. */
    internal var metaPage:View?=null
    internal var wordPage:View?=null
    internal var addMenu:AddMenu?=null
    internal var buttonMenu:MenuClosable?=null
    /** A quote's note being written in place (see [NoteFocus]). */
    internal var noteFocus:NoteFocus?=null
    internal var addButton:View?=null
    internal var shelvesTopBarLabel:TextView?=null
    internal var shelfReorder:ShelfReorder?=null
    var sort = "manual"
    internal var importDialog: Notice? = null
    /** Books deleted a moment ago that can still be brought back («Вернуть»): hidden, removed when the notice goes. */
    internal val pendingDeletes=mutableSetOf<String>()
    /** Books deleted while one «Книга удалена» notice is up: they share it (one «Вернуть» brings them all back). */
    internal var deleteBatch=mutableListOf<JSONObject>();internal var deleteNotice:Notice?=null
    internal var freshBookIds=mutableSetOf<String>()
    /** Set by add/delete: the next render animates the grid from its old layout. */
    internal var gridMotion=false
    internal fun hasScroll()=::scroll.isInitialized
    internal var bookCalendar:BookCalendarDialog?=null
    internal var goalRoad:GoalRoadOverlay?=null
    internal var tierList:TierListOverlay?=null
    /** The statistics' tier list and year cards (the pages fold back into them, even after the statistics are rebuilt). */
    internal var tierCard:View?=null;internal var goalCard:View?=null
    /** The tier-list card on the statistics screen now (the screen is rebuilt when a book is saved). */
    var pendingCalendarImage:File?=null
    var profileOverlay:View?=null
    var profileStats:JSONObject?=null
    var profileRange=0
    var statisticsGoalYear:Int?=null
    private val bookObservers=linkedMapOf<View,Pair<String,(JSONObject)->Unit>>()
    fun observeBook(owner:View,id:String,changed:(JSONObject)->Unit) {
        bookObservers[owner]=id to changed
        owner.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener { override fun onViewAttachedToWindow(v:View) {} ; override fun onViewDetachedFromWindow(v:View) { bookObservers.remove(owner) } })
    }
    fun publishBook(saved:JSONObject) {
        val current=books.firstOrNull { it.str("id")==saved.str("id") }
        if(current!=null && current!==saved) replaceJson(current,saved)
        else if(current==null) books=books+saved.copyJson()
        reader?.book?.takeIf { it.str("id")==saved.str("id") && it!==saved }?.let { replaceJson(it,saved) }
        bookObservers.values.toList().filter { it.first==saved.str("id") }.forEach { it.second(saved.copyJson()) }
    }
    /** After a file or cover changed in the database: decode the new cover first, then update every open view of the book at once. */
    fun refreshBookViews(id:String?,then:()->Unit={}) {
        val fresh=books.firstOrNull { it.str("id")==id }
        fun publish() { if(fresh!=null){ bookObservers.values.toList().filter { it.first==fresh.str("id") }.forEach { it.second(fresh.copyJson()) }; coverEditorBook?.takeIf { it.str("id")==fresh.str("id") }?.let { e-> fresh.optJSONObject("cover")?.let { e.put("cover",it) } ?: e.remove("cover"); coverEditorView?.invalidate() } }; then() }
        if(fresh?.optJSONObject("cover")?.str("__polkaBlob").isNullOrBlank()) publish() else requestCover(fresh!!) { publish() }
    }
    fun refreshProfile() { val data=profileStats ?: return; val y=(profileOverlay as? ScrollView)?.scrollY ?: 0; profileOverlay?.let { root.removeView(it) }; showProfile(data,profileRange,false); profileOverlay?.post { (profileOverlay as? ScrollView)?.scrollTo(0,y) } }
    /** Less motion: the app's «Меньше анимаций», or the system's «Удалить анимацию» — whichever is on. */
    val reducedMotion get()=prefs.str("motion")=="reduced"||!android.animation.ValueAnimator.areAnimatorsEnabled()
    var coverTarget:String?=null
    var coverEditorBook:JSONObject?=null
    var coverEditorView:View?=null
    var pendingExport:Pair<JSONObject,String>?=null
    private var pendingActivityResult:Triple<Int,Int,Intent>?=null
    var reader: NativeReader? = null
    /** The comic/PDF reader on screen, for pausing its count with the app. */
    internal var pageReading:PageReader?=null
    internal var bookClosing=false
    /** The app's own theme, whatever is open. */
    val appLight get() = when(prefs.str("ui",prefs.str("theme","dark"))) { "light" -> true; "system" -> resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK != android.content.res.Configuration.UI_MODE_NIGHT_YES; else -> false }
    /** While a book or a comic is open, the colours are its page's: its panel, pages, sheets and questions match it. */
    internal var readerTint:ReaderTint?=null
    val light get() = readerTint?.light ?: appLight
    val bg get() = readerTint?.page ?: Ui.bg(light)
    val surface get() = readerTint?.card ?: Ui.card(light)
    val fg get() = readerTint?.ink ?: Ui.ink(light)
    val muted get() = readerTint?.ink2 ?: Ui.ink2(light)
    /** No coloured accent: highlights use the interface's own ink (near-black / near-white). */
    val accent get() = fg
    /** Sheets and panels: in a reader, its panel's colour. */
    val sheetColor get() = readerTint?.panel ?: Ui.sheet(light)
    fun d(value: Int): Int = (value * resources.displayMetrics.density + .5f).toInt()
    fun shape(color: Int, radius: Int = 16): GradientDrawable = GradientDrawable().apply { setColor(color); cornerRadius=d(radius).toFloat() }
    @android.annotation.SuppressLint("WrongConstant")
    fun text(value: String, size: Float=Type.BODY, color: Int=fg, bold: Boolean=false, serif: Boolean=false): TextView = TextView(this).apply { text=value; textSize=size; setTextColor(color); typeface=if(serif) PolkaFonts.serif(this@MainActivity,bold) else PolkaFonts.sans(if(bold)600 else 400); includeFontPadding=false; cssLeading(1.2f); if(serif) breakStrategy=android.text.Layout.BREAK_STRATEGY_BALANCED }
    fun button(value: String, primary: Boolean=false, onClick: () -> Unit): TextView = text(value,Type.BODY, if(primary) bg else fg,true).apply { gravity=Gravity.CENTER; minHeight=d(48); setPadding(d(16),d(12),d(16),d(12)); background=if(primary)shape(fg,Radius.R28)else this@MainActivity.controlSurface(this,28f); setOnClickListener { onClick() }; press(this) }
    fun icon(kind:String, label:String, selected:Boolean=false, action:()->Unit): View = IconView(this,kind,if(selected) bg else fg).apply { contentDescription=label; isClickable=true; isFocusable=true; background=if(selected)shape(fg,Radius.R28)else null; setOnClickListener { action() };press(this) }
    fun col()=LinearLayout(this).apply { orientation=LinearLayout.VERTICAL }
    fun row()=LinearLayout(this).apply { orientation=LinearLayout.HORIZONTAL; gravity=Gravity.CENTER_VERTICAL }
    fun space(parent: LinearLayout, height: Int) { parent.addView(View(this),LinearLayout.LayoutParams(1,d(height))) }
    fun addIcon(parent: LinearLayout, kind:String,label:String,action:()->Unit) { parent.addView(icon(kind,label,action=action),LinearLayout.LayoutParams(d(46),d(46)).apply { marginStart=if(parent.childCount==0) -d(4) else d(8) }) }
    /** Called with every finger-down anywhere in the window — lets a popover close on a tap outside of it. */
    /** Taps inside these do not take focus away from the text field being typed in. */
    internal val focusKeepers=java.util.Collections.newSetFromMap(java.util.WeakHashMap<View,Boolean>())
    internal val touchWatchers=java.util.concurrent.CopyOnWriteArrayList<(android.view.MotionEvent)->Unit>()
    private val swipeBack by lazy{SwipeBack(this)}
    private var wasDeep=false
    /** The list under a shelf / a book's quotes, as it was when it was left (see render), and where it was scrolled. */
    internal var backdrop:android.graphics.Bitmap?=null
    internal var backdropY=0
    private var backdropTab="shelves"
    internal fun captureBackdrop(){wasDeep=true;if(!::scroll.isInitialized||root.width<=0||root.height<=0)return
        // the whole screen as it is, the navigation included: it goes with the list it belongs to
        backdrop=try{val b=android.graphics.Bitmap.createBitmap(root.width,root.height,android.graphics.Bitmap.Config.ARGB_8888)
            val c=android.graphics.Canvas(b);c.drawColor(bg);root.draw(c);backdropY=scroll.scrollY;backdropTab=tab;b}catch(e:Throwable){null}}
    override fun dispatchTouchEvent(ev:android.view.MotionEvent):Boolean{if(ev.actionMasked==android.view.MotionEvent.ACTION_DOWN)touchWatchers.forEach{it(ev)}
        if(::scroll.isInitialized&&swipeBack.handle(ev){val now=android.os.SystemClock.uptimeMillis();val c=android.view.MotionEvent.obtain(now,now,android.view.MotionEvent.ACTION_CANCEL,ev.x,ev.y,0);super.dispatchTouchEvent(c);c.recycle()})return true
        return super.dispatchTouchEvent(ev)}
    /** An overlay (settings, profile) was swiped off the screen: it goes without a second animation. */
    internal fun swipedAway(v:View){when{v===metaPage->{metaPage=null;hideKeyboard(v)};v===settingsSub->{settingsSub=null;settingsKey=null;WatchedFolder.changed=null};v===settingsPage->settingsPage=null;v===wordPage->wordPage=null;v===profileOverlay->{profileOverlay=null;profileStats=null}};root.removeView(v)}
    /** A swipe back finished: the list this page came from is already uncovered; it is built live where it was. */
    internal fun swipedBack(){if(shelf==null&&auto==null)return;navRevealed=true;shelfMorph=null
        val y=backdropY;val back=if(backdrop!=null)backdropTab else "shelves";shelf=null;auto=null;query="";tab=back;render(false,false);restoreScroll(y)}
    /** The rebuilt page stays where it was: scrolled to [y] before its first frame is drawn, and that frame is skipped
     *  so the rows for the place are laid out first (a posted scroll showed one frame of the page's top: after the book's
     *  data was changed, closing its card flashed the top of the shelf). */
    private fun keepScroll(y:Int){val sv=scroll;sv.viewTreeObserver.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{sv.viewTreeObserver.removeOnPreDrawListener(this)
        if(sv.scrollY==y)return true;sv.scrollTo(0,y);return false}})}
    /** Scrolls the new page to [y] after its layout but before its first frame (a posted scroll showed a frame at the top). */
    private fun restoreScroll(y:Int){val sv=scroll;sv.viewTreeObserver.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{sv.viewTreeObserver.removeOnPreDrawListener(this);sv.scrollTo(0,y);return true}})}
    /** Into a shelf (yours or a status one). From its card on «Полки» ([from]) the card opens into the shelf (see
     *  [ShelfMorph]); otherwise see [Depth]: the shelf's page comes in from the right over the list (a picture of it,
     *  the navigation in it), which moves left and darkens. */
    internal fun enterShelf(from:ShelfRow?=null,change:()->Unit){if(ShelfMorph.busy)return
        val before=if(::scroll.isInitialized)scroll else null;val trip=from?.trip()
        change();render(false,false);shelfMorph=null
        val b=backdrop;val page=scroll;if(b==null||page===before||reducedMotion)return
        if(trip!=null){shelfMorph=ShelfMorph(this,trip){backToList()}.also{it.open()};return}
        val img=ImageView(this).apply{setImageBitmap(b);scaleType=ImageView.ScaleType.MATRIX;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        root.addView(img,0,FrameLayout.LayoutParams(b.width,b.height))
        // the page is see-through (the window colour shows through it); over the list it must be solid
        val bgWas=page.background;page.setBackgroundColor(bg)
        Depth(this,page).enter{root.removeView(img);page.background=bgWas}}
    /** The open shelf's way back into its card, when it was opened from one. */
    internal var shelfMorph:ShelfMorph?=null
    /** The list the open shelf came from, built live where it was left. */
    private fun backToList(){navRevealed=true;shelfMorph=null
        val y=backdropY;val back=if(backdrop!=null)backdropTab else "shelves";shelf=null;auto=null;query="";tab=back;render(false,false);restoreScroll(y)}
    /** Out of a shelf by its back button or the system back. Opened from its card: back into the card, the same
     *  motion reversed; otherwise the shelf's page goes to the right and the list comes back from the left. */
    fun leaveShelf(){if(ShelfMorph.busy)return
        val key=shelf?.let{"s:$it"}?:auto?.let{"a:$it"}
        val m=shelfMorph?.takeIf{it.trip.key==key&&backdrop!=null&&backdropTab=="shelves"&&!reducedMotion}
        if(m!=null){m.close();return}
        val pic=if(reducedMotion||root.width<=0||root.height<=0)null else try{android.graphics.Bitmap.createBitmap(root.width,root.height,android.graphics.Bitmap.Config.ARGB_8888).also{val c=android.graphics.Canvas(it);c.drawColor(bg);root.draw(c)}}catch(e:Throwable){null}
        backToList()
        if(pic==null)return
        val img=ImageView(this).apply{setImageBitmap(pic);isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}
        root.addView(img,FrameLayout.LayoutParams(-1,-1))
        Depth(this,img).leave{root.removeView(img);img.setImageDrawable(null);pic.recycle()}}
    override fun onCreate(savedInstanceState: Bundle?) {
        PolkaFonts.init(this)
        setTheme(R.style.AppTheme)
        super.onCreate(savedInstanceState)
        coverTarget=savedInstanceState?.getString("coverTarget")
        window.statusBarColor=Color.TRANSPARENT; window.navigationBarColor=Color.TRANSPARENT
        library=Library(LibraryDb.open(applicationContext))
        root=FrameLayout(this).apply{clipChildren=false}; root.setBackgroundColor(bg)
        ReaderWindow.configure(window,false,bg)
        SafeArea.bind(root) { insets -> ReaderWindow.apply(this,insets.toWindowInsets()!!) }
        // follow the keyboard's slide instead of jumping to its final height
        androidx.core.view.ViewCompat.setWindowInsetsAnimationCallback(root,object:androidx.core.view.WindowInsetsAnimationCompat.Callback(DISPATCH_MODE_CONTINUE_ON_SUBTREE){
            private fun isIme(list:List<androidx.core.view.WindowInsetsAnimationCompat>)=list.any{it.typeMask and androidx.core.view.WindowInsetsCompat.Type.ime()!=0}
            override fun onPrepare(animation:androidx.core.view.WindowInsetsAnimationCompat){if(animation.typeMask and androidx.core.view.WindowInsetsCompat.Type.ime()!=0){imeAnimating=true;if(imeBottom==0)pageIme=readerTyping()}}

            override fun onProgress(insets:androidx.core.view.WindowInsetsCompat,running:List<androidx.core.view.WindowInsetsAnimationCompat>):androidx.core.view.WindowInsetsCompat{
                if(isIme(running)){val h=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime()).bottom;imeNow=h;val r=reader
                    if(r==null){val f=imeFollower;if(f!=null)f(h) else setIme(if(pageIme)h else 0)}else if(readerTyping()){val f=r.imeFollower;if(f!=null)f(h) else{val b=readerBase;r.safeArea(b[0],b[1],b[2],maxOf(b[3],h))}}};return insets}
            override fun onEnd(animation:androidx.core.view.WindowInsetsAnimationCompat){if(animation.typeMask and androidx.core.view.WindowInsetsCompat.Type.ime()==0)return
                imeAnimating=false;val now=androidx.core.view.ViewCompat.getRootWindowInsets(root);val ime=now?.getInsets(androidx.core.view.WindowInsetsCompat.Type.ime())?.bottom?:0
                imeNow=ime;val r=reader
                if(r==null){val f=imeFollower;if(f!=null){f(ime);if(ime==0)imeFollower=null}else setIme(if(pageIme)ime else 0)}else{val f=r.imeFollower;if(f!=null)f(ime) else{val b=readerBase;r.safeArea(b[0],b[1],b[2],maxOf(b[3],if(readerTyping())ime else 0))}};imeVisible(ime>0)}})
        ImeKeeper(root,d(20)){imeNow}.attach()
        // a tap anywhere outside the focused text field closes the keyboard and lets the field go
        touchWatchers.add{e->val f=currentFocus as? android.widget.EditText;if(f!=null&&reader==null){val r=android.graphics.Rect();f.getGlobalVisibleRect(r);val x=e.rawX.toInt();val y=e.rawY.toInt();if(!r.contains(x,y)&&focusKeepers.none{k->k.isAttachedToWindow&&android.graphics.Rect().also{q->k.getGlobalVisibleRect(q)}.contains(x,y)})root.post{releaseTextFocus()}}}
        setContentView(root)
        root.requestApplyInsets()
        root.addView(bootLogo(),FrameLayout.LayoutParams(-1,-1))
        work({ bootLoad() }) { initialized=true; bootFinished=true; savedInstanceState?.getString("calendarImage")?.let{pendingCalendarImage=File(File(cacheDir,"calendar-share"),it)}; savedInstanceState?.getString("exportId")?.let { id -> books.firstOrNull { it.str("id")==id }?.let { pendingExport=it to (savedInstanceState.getString("exportFormat") ?: "fb2") } }; tab=savedInstanceState?.getString("tab") ?: "home"; shelf=savedInstanceState?.getString("shelf"); auto=savedInstanceState?.getString("auto"); query=savedInstanceState?.getString("query").orEmpty();searchOpen=savedInstanceState?.getBoolean("searchOpen",query.isNotEmpty()) ?: false; val bootView=root.findViewWithTag<View>("polka-boot-logo"); render(); revealFromBoot(bootView); savedInstanceState?.getString("readerId")?.let { id -> books.firstOrNull { it.str("id")==id }?.let { openBook(it) } }; pendingActivityResult?.let { pendingActivityResult=null; onActivityResult(it.first,it.second,it.third) }; root.postDelayed({ PhoneBooks.checkNew(this) },2500) }
        if(savedInstanceState==null)openIncoming(intent)
    }
    override fun onNewIntent(intent:Intent) { super.onNewIntent(intent); setIntent(intent); openIncoming(intent) }
    /** A book opened from another app («Открыть с помощью» in Telegram, a file manager…) is added like a picked one. */
    @Suppress("DEPRECATION")
    private fun openIncoming(incoming:Intent?) {
        if(incoming?.action!=Intent.ACTION_VIEW)return
        val uri=incoming.data?:return
        incoming.action=null
        if(reader!=null)closeReader()
        onActivityResult(10,RESULT_OK,Intent().setData(uri))
    }
    /** A failed first read is tried again before the user is told anything: most failures are momentary (the database still
     *  busy with the previous run, the system short of memory) and pass on their own. */
    private fun bootLoad() {
        var last:Exception?=null
        for(attempt in 0 until 3) {
            try { library.initialize(); File(filesDir,"recs.json").delete(); loadData(); return }
            catch(e:Exception) { last=e; if(attempt<2) Thread.sleep(500L*(attempt+1)) }
        }
        throw last!!
    }
    fun loadData() {
        prefs=library.prefs(); if(!prefs.has("size")) prefs.put("size",prefs.optInt("fontSize",19)); if(!prefs.has("ui")) prefs.put("ui",prefs.str("theme","dark")); prefs.optString("comicTurn").takeIf { it.isNotEmpty() }?.let { t -> if(!prefs.has("turn")) prefs.put("turn",t); prefs.remove("comicTurn") }; books=library.allBooks().filterNot { it.str("id") in pendingDeletes || it.optBoolean("noFile") }.onEach { if(QuoteNotes.fold(it)) library.save(it) }.also { AuthorPhotos.prefetch(this,it);GenreFinder.prefetch(this,it) }; sort=prefs.str("sort","manual")
        // once: the comics that came without a series get theirs from their titles
        // (it never stands in the way of the library: whatever goes wrong there, the library opens as it is)
        if(!prefs.optBoolean("seriesGuessed"))try{books.forEach{b->if(SeriesGuess.fill(b,books))library.save(b)};prefs.put("seriesGuessed",true);library.savePrefs(prefs)}catch(_:Exception){}
        slimCovers()
    }
    /** Once: covers stored before 2.21.6 kept their original files, several MB each, and were slow to load; they are
     *  stored again at the size a cover is ever shown (1800 px), in the background. */
    private fun slimCovers(){
        if(prefs.optBoolean("coversSlim"))return
        val ids=books.mapNotNull{it.optJSONObject("cover")?.str("__polkaBlob")?.takeIf{s->s.isNotBlank()}}.distinct()
        Thread{try{
            for(id in ids){if(library.dao.assetSize(id)<600_000)continue
                val row=library.dao.asset(id)?:continue
                val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true};BitmapFactory.decodeByteArray(row.bytes,0,row.bytes.size,bounds)
                if(bounds.outWidth<=0||maxOf(bounds.outWidth,bounds.outHeight)<=1800&&row.bytes.size<1_500_000)continue
                val b=BookImages.decode(row.bytes,1800)?:continue
                val png=b.hasAlpha();val out=ByteArrayOutputStream();b.compress(if(png)Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,90,out);b.recycle()
                if(out.size()<row.bytes.size)library.dao.putAsset(AssetRow(id,if(png)"image/png" else "image/jpeg",out.toByteArray()))}
            runOnUiThread{prefs.put("coversSlim",true);savePreferences()}
        }catch(_:Throwable){}}.start()
    }
    fun requestCover(book:JSONObject,done:(Bitmap?)->Unit) {
        val id=book.optJSONObject("cover")?.str("__polkaBlob")?.takeIf { it.isNotBlank() } ?: return
        (covers.get(id)?:pushedOutCover(id))?.let { done(it); return }
        look({
            val bytes=library.dao.asset(id)?.bytes
            val bitmap=bytes?.let { BookImages.decode(it,900) }
            if(bitmap!=null) covers.put(id,bitmap)
            runOnUiThread { if(!isDestroyed) done(bitmap) }
        })
    }

    /** The cover in its original resolution (up to 2400 px) for large views; a tiny cache of its own. */
    private val fullCovers = object:android.util.LruCache<String,Bitmap>(3) {}
    fun requestFullCover(book:JSONObject,done:(Bitmap?)->Unit) {
        val id=book.optJSONObject("cover")?.str("__polkaBlob")?.takeIf { it.isNotBlank() } ?: return
        fullCovers.get(id)?.let { done(it); return }
        work({ val bitmap=library.dao.asset(id)?.bytes?.let { BookImages.decode(it,2400) }; if(bitmap!=null) fullCovers.put(id,bitmap); runOnUiThread { if(!isDestroyed) done(bitmap) } })
    }
    /** A picked picture as a cover: turned upright and kept at 1800 px as a JPEG of a few hundred KB. A phone photo is
     *  several MB, and every later look at the cover would decode all of it again. */
    private fun pickedCover(uri:Uri):Pair<AssetRow,Bitmap> {
        val bytes=readLimited(uri)
        val raw=BookImages.decode(bytes,1800) ?: error("Неверный формат изображения")
        val turn=try { when(android.media.ExifInterface(bytes.inputStream()).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION,1)) { 6->90; 3->180; 8->270; else->0 } } catch(_:Exception) { 0 }
        val up=if(turn==0) raw else Bitmap.createBitmap(raw,0,0,raw.width,raw.height,Matrix().apply { postRotate(turn.toFloat()) },true).also { if(it!==raw) raw.recycle() }
        val png=up.hasAlpha(); val out=ByteArrayOutputStream(); up.compress(if(png) Bitmap.CompressFormat.PNG else Bitmap.CompressFormat.JPEG,90,out)
        return AssetRow(uid(),if(png) "image/png" else "image/jpeg",out.toByteArray()) to up
    }
    fun cover(book:JSONObject): Bitmap? = book.optJSONObject("cover")?.str("__polkaBlob")?.let { covers.get(it)?:pushedOutCover(it) }
    fun <T> compute(action:()->T,failed:((Exception)->Unit)?=null,done:(T)->Unit):java.util.concurrent.Future<*> = cpu.submit { try { val result=action();runOnUiThread { if(!isFinishing && !isDestroyed)done(result) } }catch(e:Exception){if(e !is InterruptedException && !Thread.currentThread().isInterrupted)runOnUiThread { if(!isFinishing && !isDestroyed){failed?.invoke(e);errorDialog(e)} }} }
    fun work(action:()->Unit, failed:((Exception)->Unit)?=null, done:()->Unit={}) { if(io.isShutdown) return; io.execute { try { action(); runOnUiThread { if(!isFinishing && !isDestroyed) done() } } catch(e:Exception) { runOnUiThread { importDialog?.dismiss(); importDialog=null; if(!isFinishing && !isDestroyed) { failed?.invoke(e); if(!initialized) { bootFinished=true; recoveryScreen(e) } else errorDialog(e) } } } } }
    fun dialog() = PolkaSheetBuilder(this)
    /** A failure said in plain words (see [ErrorText]); the system's own text stays under «Подробности». */
    fun errorDialog(e:Throwable) { val t=ErrorText.of(e); Alert(this,t.title,t.text,"Закрыть",cancel=null,details="${e.javaClass.simpleName}: ${e.message.orEmpty()}").show() }
    fun look(action:()->Unit,done:()->Unit={}){if(reads.isShutdown)return;reads.execute{try{action();runOnUiThread{if(!isFinishing&&!isDestroyed)done()}}catch(_:Exception){}}}
    fun reload() { work({loadData()}) { initialized=true; books.forEach { fresh -> bookObservers.values.toList().filter { it.first==fresh.str("id") }.forEach { it.second(fresh.copyJson()) } }; render(true,false); if(profileOverlay!=null) refreshProfile(); checkpointSoon() } }
    fun checkpointSoon() { checkpointTask?.cancel(false); checkpointTask=io.schedule({ try { ArchiveIO.checkpoint(library,File(filesDir,"checkpoints")); getSharedPreferences("health",0).edit().remove("checkpointError").apply() } catch(e:Exception) { getSharedPreferences("health",0).edit().putString("checkpointError",e.message).apply() } }, 3, TimeUnit.SECONDS) }
    fun saveBook(book:JSONObject, done:()->Unit={}) { val copy=book.copyJson().put("modifiedAt",System.currentTimeMillis()); reader?.book?.takeIf { it.str("id")==copy.str("id") && it!==book }?.let { replaceJson(it,copy) }; work({library.save(copy)}) { publishBook(copy); if(reader==null) { render(true,false); if(profileOverlay!=null) refreshProfile() }; checkpointSoon(); done() } }
    fun savePreferences() { val copy=prefs.copyJson(); work({ library.savePrefs(copy) }) { checkpointSoon() } }
    fun title():String = when { query.isNotBlank() -> "Поиск"; shelf!=null -> shelf!!; auto!=null -> autoTitle(auto!!); tab=="shelves" -> "Полки"; tab=="quotes" -> "Цитаты"; tab=="words" -> "Слова"; else -> "Мои книги" }
    fun homeBooks()=books.toList()
    fun currentBooks():List<JSONObject> {
        if(query.isNotBlank())return searchBooks()
        var list=when { shelf!=null -> books.filter { BookShelves.on(it,shelf!!) }; auto!=null -> books.filter { Library.status(it)==auto }; else -> LibraryFilters.apply(this,homeBooks()) }
        if(query.isNotBlank()) list=list.filter { (it.str("title")+" "+authors(it)).contains(query,true) }
        // a series chosen in the filters: its books stand in their order
        if(shelf==null&&auto==null&&LibraryFilters.selected(this,"series").isNotEmpty()) return list.sortedWith(compareBy<JSONObject>({ it.str("series").lowercase() },{ it.optDouble("seriesNo",0.0) }))
        return sortBooks(list)
    }
    /** One order for a shelf everywhere: inside it (where books can be dragged into place) and on its row on «Полки». */
    /** The chosen order; «sortReverse» turns it (titles and authors А→Я first, dates newest first). «Прочитаны»: the
     *  read books by when they were finished, the rest after them by title. */
    fun sortBooks(list:List<JSONObject>):List<JSONObject> { val rev=prefs.optBoolean("sortReverse")
        fun <T:Comparable<T>> by(asc:Boolean,key:(JSONObject)->T)=if(asc!=rev) list.sortedBy(key) else list.sortedByDescending(key)
        return when(sort) { "title" -> by(true) { it.str("title").lowercase() }; "author" -> by(true) { LibraryFilters.surnameFirst(authors(it)).lowercase() }
            "recent" -> by(false) { maxOf(it.optLong("openedAt"),it.optLong("addedAt")) }; "added" -> by(false) { it.optLong("addedAt") }
            "done" -> { val (read,rest)=list.partition { it.optLong("completedAt")>0 }; (if(rev) read.sortedBy { it.optLong("completedAt") } else read.sortedByDescending { it.optLong("completedAt") })+rest.sortedBy { it.str("title").lowercase() } }
            else -> list.sortedWith(compareBy<JSONObject> { it.optDouble("pos",it.optLong("addedAt").toDouble()) }.thenBy { it.str("title") }) } }
    private var renderDeferred=false
    private var destroying=false
    fun flushDeferredRender(){if(!destroying&&!bookClosing&&!loadingReader&&renderDeferred&&reader==null&&bookDetailSheet==null&&shelfReorder==null&&!isFinishing&&!isDestroyed){renderDeferred=false;render(true,false)}}
    fun render(preservePosition:Boolean=false,animateEntry:Boolean=true,preparingBookReturn:Boolean=false) {
        if(reader!=null||destroying||!initialized)return
        if(bookClosing&&!preparingBookReturn){renderDeferred=true;return}
        if(loadingReader){renderDeferred=true;return}
        // Going one level in (a shelf, a status shelf, a book's quotes): keep a picture of the list being left, so a
        // swipe back uncovers it under the finger, the same way the settings and the profile uncover the page below.
        val deep=shelf!=null||auto!=null
        if(deep&&!wasDeep)captureBackdrop()
        if(!deep)backdrop=null
        wasDeep=deep
        if(shelfReorder!=null || bookDetailSheet?.isShowing==true){renderDeferred=true;return}
        renderDeferred=false
        val oldY=if(preservePosition && ::scroll.isInitialized) scroll.scrollY else 0
        val gridSnap=pendingGrid?.also { pendingGrid=null; gridMotion=false } ?: if((gridMotion||android.os.SystemClock.uptimeMillis()<gridMovingUntil) && ::scroll.isInitialized && root.width>0) { gridMotion=false; captureGrid(books.map { it.str("id") }.toSet()) } else { gridMotion=false; null }
        val overlay=profileOverlay;val words=wordPage
        screenMotion.stop(); root.removeAllViews(); addMenu=null; root.setBackgroundColor(bg)
        if(!preparingBookReturn){ReaderWindow.configure(window,false,bg); root.requestApplyInsets()}
        if(!preparingBookReturn&&Build.VERSION.SDK_INT>=30) window.insetsController?.setSystemBarsAppearance(if(light) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0,WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS)
        scroll=ScrollView(this).apply { isFillViewport=true; clipToPadding=false; clipChildren=false }
        val wrapper=col().apply { clipChildren=false; clipToPadding=false; setPadding(d(20),d(8),d(20),d(112)) };page=wrapper
        followInsets(wrapper){i->wrapper.setPadding(d(20)+i.left,d(8)+i.top,d(20)+i.right,d(80)+floatingBottom())}
        scroll.addView(wrapper); root.addView(scroll,FrameLayout.LayoutParams(-1,-1))
        // The top bar depends on the screen: search, profile and filters only where they mean something.
        val inShelf=shelf!=null||auto!=null
        if(!(tab=="shelves"&&!inShelf))shelvesEditing=false
        librarySearch=null
        when{
            tab=="home"&&!inShelf->{val top=LibrarySearchBar(this).apply{elevation=d(12).toFloat()};librarySearch=top;page.addView(top,LinearLayout.LayoutParams(-1,d(48)))
                // the filters under the search, edge to edge (they scroll sideways)
                LibraryFilters.row(this)?.let{r->space(page,6);(r as ViewGroup).apply{setPadding(d(20),0,d(20),0);clipToPadding=false};page.addView(r,LinearLayout.LayoutParams(-1,d(Size.TOUCH)).apply{leftMargin=-d(20);rightMargin=-d(20)})};space(page,14)}
            tab=="quotes"->{val head=row();head.addView(text("Цитаты",Type.H1,fg,true,serif=true).apply{setPadding(d(2),0,d(14),0)},LinearLayout.LayoutParams(-2,-2))
                val top=LibrarySearchBar(this,compact=true).apply{elevation=d(12).toFloat()};librarySearch=top;head.addView(top,LinearLayout.LayoutParams(0,d(48),1f));page.addView(head,LinearLayout.LayoutParams(-1,d(48)));space(page,20)}
            tab=="shelves"&&!inShelf->{query="";searchOpen=false;page.addView(shelvesTopBar(),LinearLayout.LayoutParams(-1,d(48)));space(page,12)}
            tab=="words"->{query="";searchOpen=false;page.addView(text("Слова",Type.H1,fg,true,serif=true).apply{setPadding(d(2),0,0,0);gravity=Gravity.CENTER_VERTICAL},LinearLayout.LayoutParams(-1,d(48)));space(page,14)}
            else->{query="";searchOpen=false;space(page,6)}
        }
        // The entry fade must not render the page into an offscreen layer: such a layer is clipped to the page,
        // which cut off the shelf glass (it reaches into the side margins) until the fade ended.
        page=col().apply{clipChildren=false;clipToPadding=false;forceHasOverlappingRendering(false)};wrapper.addView(page,LinearLayout.LayoutParams(-1,-2))
        renderLibraryResults()
        navigation(); overlay?.let { root.addView(it,FrameLayout.LayoutParams(-1,-1)) }; words?.let { root.addView(it,FrameLayout.LayoutParams(-1,-1)) }; tierList?.reattach(); if(preservePosition) keepScroll(oldY); gridSnap?.let { playGrid(it,if(preservePosition) oldY else null) }; if(gridSnap==null&&animateEntry)screenMotion.play(page,MotionPose(1f,y=d(10).toFloat()),MotionSpec.PAGE_IN)
    }
    internal fun searchBooks():List<JSONObject> {val q=query.trim();return (if(tab=="home")LibraryFilters.apply(this,homeBooks())else books).filter{(it.str("title")+" "+authors(it)+" "+it.str("series")+" "+BookShelves.of(it).joinToString(" ")).contains(q,true)}.sortedByDescending{maxOf(it.optLong("openedAt"),it.optLong("addedAt"))}}
    internal fun renderLibraryResults(){
        if(reader!=null || !::page.isInitialized)return
        screenMotion.stop();page.removeAllViews()

        when {
            tab=="words" -> wordsPage()
            tab=="quotes" -> quotes()
            query.isNotBlank() -> {val found=searchBooks();if(found.isEmpty()){space(page,96);page.addView(emptyView("search","Ничего не нашлось","Попробуйте название, автора или серию."),LinearLayout.LayoutParams(-1,-2))}else{val row=line();row.addView(text("Найдено",Type.TITLE,bold=true),LinearLayout.LayoutParams(0,-2,1f));row.addView(text(countBooks(found.size),Type.TEXT,muted));page.addView(row);space(page,14);bookGrid(found)}}
            shelf!=null || auto!=null -> { val list=currentBooks(); shelfHead(list); if(list.isEmpty()){space(page,96);page.addView(if(auto=="reading")emptyView("open","Ничего не читаете","Откройте любую книгу — она появится здесь.") else emptyView("shelf","Полка пустая","Добавьте книги через «О книге» или в режиме редактирования."),LinearLayout.LayoutParams(-1,-2))} else shelfGrid(list) }
            tab=="shelves" && query.isBlank() -> shelfRows()
            tab=="quotes" -> quotes()
            else -> {
                if(query.isBlank()&&!LibraryFilters.active(this)) continueCard()
                val list=currentBooks()
                if(list.isEmpty()) { space(page,96); page.addView(if(query.isNotBlank()) emptyView("search","Ничего не нашлось","Попробуйте название, автора или серию.") else if(LibraryFilters.active(this)) emptyView("search","Ничего не нашлось","Попробуйте другие фильтры.") else emptyView("books","Нет книг","EPUB, FB2, PDF и комиксы.",action="Найти на телефоне",second="Выбрать файлы" to { pickBooks() }){ findPhoneBooks() },LinearLayout.LayoutParams(-1,-2)) } else bookGrid(list)
            }
        }

    }
    /** An open shelf's head (approved «Полка открыта»): back and filters in the corners, the shelf's name in the middle,
     *  how many books are on it, and a search through this shelf only. */
    private fun shelfHead(list:List<JSONObject>) { val head=FrameLayout(this)
        head.addView(backButton("Назад к полкам") { leaveShelf() },FrameLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH),Gravity.START or Gravity.CENTER_VERTICAL).apply{marginStart=-d(4)})
        head.addView(text(title(),Type.H1,fg,true,serif=true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;gravity=Gravity.CENTER},FrameLayout.LayoutParams(-1,-2,Gravity.CENTER).apply{leftMargin=d(52);rightMargin=d(52)})
        head.addView(icon("sort","Сортировка",action={ sortSheet() }),FrameLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH),Gravity.END or Gravity.CENTER_VERTICAL))
        page.addView(head,LinearLayout.LayoutParams(-1,d(46)))
        if(list.isEmpty()){space(page,18);return}
        page.addView(text(countBooks(list.size),Type.SECONDARY,muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(4)})
        shelfSearch=null
        val field=EditText(this).apply{hint="Найти на полке";setHintTextColor(muted);setTextColor(fg);textSize=Type.TEXT;typeface=PolkaFonts.sans(400);background=null;setSingleLine(true);setPadding(0,0,0,0)
            imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH;setOnEditorActionListener{v,_,_->(getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken,0);true}}
        val bar=row().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(d(16),0,d(16),0);background=shape(Ui.fill(light),Radius.R24)}
        bar.addView(IconView(this,"search",muted),LinearLayout.LayoutParams(d(18),d(18)).apply{marginEnd=d(10)});bar.addView(field,LinearLayout.LayoutParams(0,-2,1f))
        page.addView(bar,LinearLayout.LayoutParams(-1,d(44)).apply{topMargin=d(16);bottomMargin=d(22)})
        shelfSearch=field }
    private var shelfSearch:EditText?=null
    /** The open shelf's books; its search narrows them in place (no dragging into a new order while it does). */
    private fun shelfGrid(list:List<JSONObject>) { val host=col().apply{clipChildren=false;clipToPadding=false};page.addView(host,LinearLayout.LayoutParams(-1,-2))
        fun show(q:String){host.removeAllViews();val found=if(q.isBlank())list else list.filter{(it.str("title")+" "+authors(it)+" "+it.str("series")).contains(q,true)}
            if(found.isEmpty())host.addView(text("Ничего не нашлось",Type.TEXT,muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(40)})
            else bookGrid(found,host,reorder=q.isBlank())}
        show("");shelfSearch?.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){}
            override fun afterTextChanged(s:android.text.Editable?){show(s?.toString()?.trim().orEmpty())}}) }
    internal var continueBookId:String?=null
    private var continueCarousel:ContinueReading?=null
    fun continueCard() {
        if(ReadingQueue.books(books).isEmpty())return
        val carousel=continueCarousel?.takeIf{it.matches(books)}?:ContinueReading(this,books).also{continueCarousel=it}
        (carousel.parent as? ViewGroup)?.removeView(carousel)
        page.addView(carousel,LinearLayout.LayoutParams(-1,-2));space(page,30)
    }

    fun progressRow(parent:LinearLayout,book:JSONObject,stacked:Boolean=false) {
        val pct=(book.optJSONObject("progress")?.optDouble("pct",0.0) ?: 0.0).coerceIn(0.0,1.0)
        val bar=ThinProgress(this,pct,fg,Ui.press(light))
        if(stacked) { parent.addView(bar,LinearLayout.LayoutParams(-1,d(3))); space(parent,6); parent.addView(text("${(pct*100).toInt()}%",Type.CAPTION,muted).apply { gravity=Gravity.END },LinearLayout.LayoutParams(-1,d(17))) }
        else { val row=row(); row.addView(bar,LinearLayout.LayoutParams(0,d(3),1f)); row.addView(text("${(pct*100).toInt()}%",Type.SECONDARY,muted).apply { setPadding(d(10),0,0,0) }); parent.addView(row) }
    }
    fun columns():Int = when { resources.configuration.screenWidthDp>=980 ->4; resources.configuration.screenWidthDp>=680 ->3; else ->2 }
    fun bookGrid(source:List<JSONObject>,into:LinearLayout=page,reorder:Boolean=true) {
        val list=source.toMutableList()
        val width=(resources.configuration.screenWidthDp-40-(columns()-1)*24)/columns()
        // a read book: the round check on its cover wherever it stands in a grid, and no progress bar (it is finished)
        fun read(b:JSONObject)=Library.status(b)=="done"
        // a book just marked read: its bar stays for now and melts away (see below), the check comes in beside it
        val leaving=if(reducedMotion)mutableSetOf() else list.filter{read(it)&&freshRead.contains(it.str("id"))}.map{it.str("id")}.toMutableSet()
        fun bar(b:JSONObject)=(!read(b)||b.str("id") in leaving)&&(b.optJSONObject("progress")?.optDouble("pct") ?: 0.0)>0
        var grid:VirtualGrid?=null;var rowHeight:((Int,Int)->Int)?=null
        fun cell(index:Int):View { val book=list[index];return col().apply {
            clipChildren=false;clipToPadding=false
            addView(CoverView(this@MainActivity,book,cover(book)).apply{readMark=read(book);if(readMark&&freshRead.contains(book.str("id")))markIntro={freshRead.remove(book.str("id"))}},LinearLayout.LayoutParams(-1,-2))
            space(this,16); addView(text(book.str("title"),Type.TEXT).apply { maxLines=2; ellipsize=android.text.TextUtils.TruncateAt.END }); space(this,4); addView(text(authors(book),Type.TEXT,muted).apply { maxLines=1; ellipsize=android.text.TextUtils.TruncateAt.END }); if(bar(book)) { val holder=col().apply{clipChildren=false;clipToPadding=false};space(holder,12);progressRow(holder,book,true);addView(holder)
                val id=book.str("id");if(id in leaving)holder.post{holder.animate().alpha(0f).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.exit).start()
                    // the row folds only by what it really loses: a neighbour that still has its bar keeps the row as tall as it was
                    val g=grid;val row=index/columns();val height=rowHeight
                    val by=if(g==null||height==null)0 else {val with=height(row,g.cellW);leaving.remove(id);val without=height(row,g.cellW);leaving.add(id);with-without}
                    if(by>0)g?.collapse(row,by,120L,Motion.EMPHASIS){leaving.remove(id)} else holder.postDelayed({leaving.remove(id)},120L+Motion.STANDARD)} }
            setOnClickListener { detail(book,this) }; contentDescription="${book.str("title")}, ${authors(book)}"; tag="grid:"+book.str("id")
        } }
        val cols=columns();val gap=d(24);val paint=android.text.TextPaint().apply { textSize=Type.TEXT*resources.displayMetrics.scaledDensity;typeface=PolkaFonts.sans(400) }
        val virtual=VirtualGrid(this,list.size,cols,gap,d(30),{ row,w -> rowHeight!!(row,w) },::cell);rowHeight={ row,w -> val batch=list.subList(row*cols,minOf(list.size,(row+1)*cols)); val lines=batch.maxOfOrNull { if(paint.measureText(it.str("title"))>w)2 else 1 } ?: 1
            (w*1.5f).toInt()+d(16)+(18*resources.displayMetrics.scaledDensity*lines).toInt()+d(4)+(17*resources.displayMetrics.scaledDensity).toInt()+if(batch.any{bar(it)})d(38)else 0
        };grid=virtual;if(leaving.isNotEmpty())virtual.postDelayed({leaving.clear();virtual.regeometry(true)},Motion.LONG+Motion.EMPHASIS);if(reorder)virtual.reorder=ShelfReorder(this,virtual,list) { saveGridOrder(it) };into.addView(col().apply{clipChildren=false;clipToPadding=false;setPadding(d(2),d(6),d(5),0);addView(virtual,LinearLayout.LayoutParams(-1,-2))},LinearLayout.LayoutParams(-1,-2))
    }
    fun navigation() {
        val nav=nativeNavigation ?: PolkaNavigation(this).also { nativeNavigation=it }
        nav.bind(tab) { key -> goTab(key) }
        // 56dp tall, 8dp over the system bar (Telegram's measures); the bar runs along the row up to the «＋»
        val narrow=resources.configuration.screenWidthDp<380;val side=d(if(narrow)12 else 16);val gap=d(if(narrow)8 else 10)
        root.addView(nav,FrameLayout.LayoutParams(-1,d(56),Gravity.BOTTOM or Gravity.START))
        followInsets(nav){i->nav.layoutParams=(nav.layoutParams as FrameLayout.LayoutParams).apply{leftMargin=side+i.left;rightMargin=side+i.right+d(56)+gap;bottomMargin=floatingBottom()}}
        val add=icon("plus","Добавить",true) { if(addMenu!=null) addMenu?.close() else AddMenu(this).open() }; addButton=add;add.background=shape(fg,Radius.R28);add.elevation=0f
        root.addView(add,FrameLayout.LayoutParams(d(56),d(56),Gravity.BOTTOM or Gravity.END))
        followInsets(add){i->add.layoutParams=(add.layoutParams as FrameLayout.LayoutParams).apply{rightMargin=side+i.right;bottomMargin=floatingBottom()}}
        // Inside a shelf there is no navigation, as in the profile: it goes into the shelf with the list it belongs to
        // (in its picture, see enterShelf) and comes back with it.
        val inside=shelf!=null||auto!=null;val was=navAway;navAway=inside
        val reduced=reducedMotion
        listOf<View>(nav,add).forEach{v->v.animate().cancel();v.clipBounds=null
            when{
                inside->{v.visibility=View.INVISIBLE;v.alpha=1f;v.translationY=0f}
                was&&!navRevealed&&!reduced->{v.visibility=View.VISIBLE;v.alpha=0f;v.translationY=d(24).toFloat();v.animate().alpha(1f).translationY(0f).setStartDelay(60).setDuration(MotionSpec.PAGE_IN).setInterpolator(MotionSpec.enter).start()}
                else->{v.visibility=View.VISIBLE;v.alpha=1f;v.translationY=0f}}}
        navRevealed=false
    }
    private var navAway=false
    /** A swipe back has already uncovered the navigation: it does not come in a second time. */
    internal var navRevealed=false
    /** Switches to the tab [key] the way a tap on the navigation does: the pages slide, the pill glides. */
    fun goTab(key:String) {
            if(tab!=key || shelf!=null || auto!=null) { val from=listOf("home","shelves","quotes","words").indexOf(tab);val to=listOf("home","shelves","quotes","words").indexOf(key);tabScroll[tab]=scroll.scrollY;val oldScroll=scroll;screenMotion.stop();librarySearch?.close(false);tab=key;shelf=null;auto=null;query="";render(false,false)
                // Restore the tab's scroll after layout but BEFORE the first frame (a posted scroll showed one frame
                // at the top — with its top buttons — and then jumped).
                val target=tabScroll[key] ?: 0;val sv=scroll;sv.viewTreeObserver.addOnPreDrawListener(object:android.view.ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{sv.viewTreeObserver.removeOnPreDrawListener(this);sv.scrollTo(0,target);return true}})
                screenMotion.pushTab(oldScroll,to>from) } else scroll.smoothScrollTo(0,0)
    }
    fun sortName(key:String=sort):String = when(key) { "recent" -> "По дате открытия"; "added" -> "По дате добавления"; "title" -> "По названию"; "author" -> "По автору"; "done" -> "По дате прочтения"; else -> "Мой порядок" }
    fun search() { librarySearch?.toggle() }
    /** «Новая полка» (the «+» menu, the home shelves): the page glides over to «Полки», the usual name window opens,
     *  and the new shelf then grows in at the end of the shelves while the page follows it down. */
    fun createShelf() {
        val reduced=reducedMotion
        val away=tab!="shelves"||shelf!=null||auto!=null||query.isNotBlank()
        if(away)goTab("shelves")
        root.postDelayed({
            inputDialog("Новая полка",hint="Например, «Отпуск» или «Классика»",helper="Полку потом можно переименовать и переставить") { raw -> val name=raw.trim(); if(name.isBlank())return@inputDialog
                val taken=(prefs.optJSONArray("shelves")?.strings().orEmpty()+books.flatMap{BookShelves.of(it)}).any{it.equals(name,true)}
                if(taken){Notice.short(this,Notice.Kind.SHELF,"Полка «$name» уже есть");return@inputDialog}
                prefs.put("shelves",JSONArray((prefs.optJSONArray("shelves")?.strings().orEmpty()+name).distinct())); savePreferences()
                val grow=addShelfRow
                if(grow==null||tab!="shelves"){render();return@inputDialog}
                // after the window has gone: the shelf grows in, the page rides down with it
                root.postDelayed({grow(name);if(reduced)scroll.post{scroll.fullScroll(View.FOCUS_DOWN)}},if(reduced)0L else 640L)
            }
        },if(away&&!reduced)340L else 0L)
    }
    /** [quiet]: the page has already shown the new name in place — update the data without rebuilding it. */
    fun renameShelf(name:String,next:String,quiet:Boolean=false) { if(next.isBlank() || next==name) return
        prefs.optJSONArray("shelfOrder")?.strings()?.let { order -> prefs.put("shelfOrder",JSONArray(order.map { if(it=="s:$name") "s:$next" else it })) }
        work({ library.db.runInTransaction { books.filter { BookShelves.on(it,name) }.forEach { library.save(BookShelves.put(it.copyJson(),BookShelves.of(it).map { s -> if(s==name) next else s })) }; prefs.put("shelves",JSONArray((prefs.optJSONArray("shelves")?.strings().orEmpty().filterNot { it==name }+next).distinct())); library.savePrefs(prefs) } }) { if(shelf==name) shelf=next; if(quiet) books.filter { BookShelves.on(it,name) }.forEach { BookShelves.put(it,BookShelves.of(it).map { s -> if(s==name) next else s }) } else reload() } }
    /** Remove a shelf the page has already animated away: the books stay in the library, nothing is rebuilt. */
    fun removeShelfQuietly(name:String) { work({ library.db.runInTransaction { books.filter { BookShelves.on(it,name) }.forEach { library.save(BookShelves.put(it.copyJson(),BookShelves.of(it)-name)) }; prefs.put("shelves",JSONArray(prefs.optJSONArray("shelves")?.strings().orEmpty().filterNot { it==name })); library.savePrefs(prefs) } }) { books.filter { BookShelves.on(it,name) }.forEach { BookShelves.put(it,BookShelves.of(it)-name) }; if(shelf==name) shelf=null } }
    fun deleteShelf(name:String) { confirm("Удалить полку?","Книги останутся в библиотеке.") { if(tab=="shelves"&&shelf==null&&auto==null&&removeShelfRow!=null&&shelfEditor!=null){val gone=removeShelfRow;root.postDelayed({if(gone?.invoke(name)!=true)removeShelfQuietly(name).also{render()}},260);return@confirm}; work({ library.db.runInTransaction { books.filter { BookShelves.on(it,name) }.forEach { library.save(BookShelves.put(it.copyJson(),BookShelves.of(it)-name)) }; prefs.put("shelves",JSONArray(prefs.optJSONArray("shelves")?.strings().orEmpty().filterNot { it==name })); library.savePrefs(prefs) } }) { shelf=null; reload() } } }
    fun shelfActions(name:String) { dialog().setTitle(name).setItemIcons("pen","plus","trash").setDestructiveItems(2).setItems(arrayOf("Переименовать","Добавить книги на полку","Удалить полку")) { _,i -> when(i) {
        0 -> inputDialog("Название полки",name,hint="Название полки",action="Сохранить") { next -> renameShelf(name,next) }
        1 -> { val checked=BooleanArray(books.size) { BookShelves.on(books[it],name) }; dialog().setTitle("Книги на полке").setMultiChoiceItems(books.map { it.str("title") }.toTypedArray(),checked) { _,which,on -> checked[which]=on }.setPositiveButton("Сохранить") { _,_ -> work({ library.db.runInTransaction { books.forEachIndexed { j,b -> val on=BookShelves.on(b,name); if(checked[j]&&!on) library.save(BookShelves.put(b.copyJson(),BookShelves.of(b)+name)) else if(!checked[j]&&on) library.save(BookShelves.put(b.copyJson(),BookShelves.of(b)-name)) } } }) { reload() } }.setNegativeButton("Отмена",null).show() }
        2 -> deleteShelf(name)
    } }.show() }
    /** The quick menu of a status shelf («Хочу прочитать», «Читаю»…): open it, or put more books on it (they get that status). */
    fun autoShelfActions(key:String) { val title=autoTitle(key)
        dialog().setTitle(title).setItemIcons("next","plus").setItems(arrayOf("Открыть полку","Добавить книги на полку")) { _,i -> when(i) {
            0 -> enterShelf{auto=key}
            1 -> { val others=books.filter{Library.status(it)!=key}
                if(others.isEmpty())return@setItems
                val checked=BooleanArray(others.size)
                dialog().setTitle(title).setMultiChoiceItems(others.map{it.str("title")}.toTypedArray(),checked){_,which,on->checked[which]=on}
                    .setPositiveButton("Сохранить"){_,_->others.filterIndexed{j,_->checked[j]}.forEach{setBookStatus(it,key)}}.setNegativeButton("Отмена",null).show() }
        } }.show() }
    /** A question before something that cannot be taken back (see [Alert]): the button names the action from the
     *  title's verb («Удалить книгу?» → «Удалить»), red when it removes something. */
    fun confirm(title:String,message:String,action:()->Unit) { val verb=title.substringBefore(' ').trimEnd('?')
        val label=when(verb){"Удалить","Восстановить","Открыть","Снять","Отметить"->verb;"Отменить"->"Отменить правки";else->"Продолжить"}
        Alert(this,title,message,label,destructive=verb in setOf("Удалить","Снять","Отменить"),cancel=if(verb=="Отменить")"Назад" else "Отмена",onAction=action).show() }
    private var loadingReader=false
    /** Book whose card the reader was opened from; closing the book returns to that card. */
    var returnDetailId:String?=null
    /** Parsed text of recently opened/likely-to-open books. Reading the whole book from the database and parsing
     *  it is the slow part of opening, so it is done ahead of time (detail card, «Продолжить чтение») and reused. */
    private val openedContent=object:LinkedHashMap<String,Pair<JSONObject,Map<String,ByteArray>>>(4,.75f,true){override fun removeEldestEntry(e:MutableMap.MutableEntry<String,Pair<JSONObject,Map<String,ByteArray>>>?)=size>2}
    private fun contentKey(book:JSONObject)="${book.str("id")}:${book.optLong("size")}:${book.optInt("edits")}:${book.optInt("chars")}:${book.str("format")}"
    private fun loadContent(book:JSONObject):Pair<JSONObject,Map<String,ByteArray>> {
        val key=contentKey(book);synchronized(openedContent){openedContent[key]}?.let{return it}
        val id=book.getString("id");val current=book.optJSONObject("progress")?.optInt("ch",0)?:0
        // Fast path: small index + only the chapter being read. Images are fetched when a page needs them.
        ChapterStore.read(filesDir,id,key,current)?.let{index->
            return (index to (LazyImages(library,index.optJSONObject("images")) as Map<String,ByteArray>)).also{synchronized(openedContent){openedContent[key]=it}}
        }
        val content=library.dao.content(id) ?: error("Текст книги не найден"); val parsed=JSONObject(content.json)
        val result:Pair<JSONObject,Map<String,ByteArray>> =parsed to LazyImages(library,parsed.optJSONObject("images"))
        synchronized(openedContent){openedContent[key]=result}
        // Next time this book opens from the per-chapter copy.
        io.execute{ChapterStore.write(filesDir,id,key,parsed)}
        return result
    }
    /** Chapter titles/lengths for a book without parsing its whole text when avoidable. */
    fun chapterIndex(book:JSONObject):org.json.JSONArray? {
        val key=contentKey(book);synchronized(openedContent){openedContent[key]}?.let{return it.first.optJSONArray("chapters")}
        ChapterStore.index(filesDir,book.str("id"),key)?.let{return it.optJSONArray("chapters")}
        return library.dao.content(book.str("id"))?.let{JSONObject(it.json).optJSONArray("chapters")}
    }
    private val prefetching=mutableSetOf<String>()
    fun prefetchContent(book:JSONObject){
        if(reader!=null)return;val key=contentKey(book)
        if(synchronized(openedContent){openedContent.containsKey(key)}||!prefetching.add(key))return
        work({runCatching{loadContent(book)}},failed={prefetching.remove(key)}){prefetching.remove(key)}
    }
    fun openBook(book:JSONObject,source:View?=null) {
        if(reader!=null || loadingReader || bookClosing)return
        if(PageDocs.isDoc(book)) { if(!PageDocs.dir(this,book).exists()) { Notice.short(this,Notice.Kind.ERROR,"Файл книги не найден"); return }; try { PageReader(this,book.copyJson()).show() } catch(e:Exception) { Notice.short(this,Notice.Kind.ERROR,e.message ?: "Не удалось открыть") }; return }
        if(bookDetailSheet==null)returnDetailId=null
        loadingReader=true
        val veil=if(reducedMotion) null else fadeVeil().also{root.addView(it,FrameLayout.LayoutParams(-1,-1))}
        var loaded:Pair<JSONObject,Map<String,ByteArray>>?=null;var dark=veil==null;var built=false;var picture:android.graphics.Bitmap?=null
        val pictureKey=PageImages.signature(this,root.width,root.height,book.optJSONObject("progress")?.optInt("ch",0)?:0,book.optJSONObject("progress")?.optInt("nativeOffset",-1)?:-1)
        fun build(){
            val content=loaded?:return;if(!dark||built)return;built=true;loadingReader=false
            if(isFinishing||isDestroyed){veil?.let{root.removeView(it)};return}
            val r=NativeReader(this,book.copyJson(),content.first,content.second);reader=r;ReaderWindow.configure(window,true,bg);root.setPadding(0,0,0,0);root.requestApplyInsets()
            (0 until root.childCount).map{root.getChildAt(it)}.filter{it!==veil}.forEach{root.removeView(it)}
            root.addView(r.view,0,FrameLayout.LayoutParams(-1,-1));r.start()
            if(veil==null){picture?.recycle();return}
            // The page as it was left: visible the moment the fade lifts; the live page replaces it when ready.
            val still=picture?.let{bmp->android.widget.ImageView(this).apply{setImageBitmap(bmp);scaleType=android.widget.ImageView.ScaleType.FIT_XY;isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO}}
            still?.let{root.addView(it,1,FrameLayout.LayoutParams(-1,-1));veil.animate().alpha(0f).setDuration(MotionSpec.DARK_OUT).setInterpolator(MotionSpec.move).withEndAction{root.removeView(veil)}.start()}
            // Lift the dark only when the first page is laid out and stable.
            var stable=0;var signature="";val observer=r.view.viewTreeObserver
            observer.addOnPreDrawListener(object:ViewTreeObserver.OnPreDrawListener{override fun onPreDraw():Boolean{
                if(veil.parent==null&&still==null){if(observer.isAlive)observer.removeOnPreDrawListener(this);return true}
                val next="${r.view.width}:${r.view.height}:${r.body.text.hashCode()}:${r.pageBase()}"
                if(!r.openingReady()||next!=signature){signature=next;stable=0;r.view.postInvalidateOnAnimation();return true}
                if(++stable<2){r.view.postInvalidateOnAnimation();return true}
                if(observer.isAlive)observer.removeOnPreDrawListener(this)
                if(still!=null){root.removeView(still);picture?.recycle()}else veil.animate().alpha(0f).setDuration(MotionSpec.DARK_OUT).setInterpolator(MotionSpec.move).withEndAction{root.removeView(veil)}.start();return true}})
        }
        veil?.animate()?.alpha(1f)?.setDuration(MotionSpec.DARK_IN)?.setInterpolator(MotionSpec.move)?.withEndAction{dark=true;build()}?.start()
        work({ loaded=loadContent(book);if(veil!=null)picture=PageImages.load(this,book.str("id"),pictureKey) }, failed={ loadingReader=false;veil?.let{v->v.animate().cancel();root.removeView(v)};flushDeferredRender() }) { build() }
    }
    fun closeReader() {
        if(bookClosing)return
        val r=reader?:return
        if(!r.requestClose())return
        root.childrenOpening()?.finish()
        if(!reducedMotion)r.pageImage()?.let{(key,image)->PageImages.save(this,r.book.str("id"),key,image)}
        // closed on the last page after reading it: the book is read, and its end is shown once it has closed
        val finished=r.finishOnClose()
        r.dispose() // Save the final position once, before any reverse-motion time is credited.
        val updated=r.book.copyJson();books=books.map{if(it.str("id")==updated.str("id"))updated else it}
        reader=null;readerTint=null
        if(reducedMotion || r.view.width<=0 || isFinishing || isDestroyed){ReaderWindow.configure(window,false,bg);root.requestApplyInsets();render(true,false);if(finished&&!isFinishing&&!isDestroyed)BookFinish(this,updated){}.show();return}
        closeWithFade(r)
        if(finished)root.postDelayed({if(!isFinishing&&!isDestroyed)BookFinish(this,updated){}.show()},520)
    }
    internal fun finishBookReturn(){bookClosing=false;renderDeferred=false;ReaderWindow.configure(window,false,bg);root.requestApplyInsets()}
    fun pickBooks() { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true) },10) }
    private var soundPicked:((org.json.JSONObject)->Unit)?=null
    /** Picks an audio file for the background sounds; [done] gets it once it is checked and stored. */
    fun pickSound(done:(org.json.JSONObject)->Unit) { soundPicked=done; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="audio/*"; addCategory(Intent.CATEGORY_OPENABLE) },19) }
    private var fontPicked:((String)->Unit)?=null
    /** Picks a TTF/OTF file; [done] gets the new font's key once it is checked and stored. */
    fun pickFont(done:(String)->Unit) { fontPicked=done; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="*/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("font/*","application/x-font-ttf","application/x-font-otf","application/font-sfnt","application/vnd.ms-opentype","application/zip","application/x-zip-compressed","application/octet-stream")) },18) }
    private var authorPhotoPicked:((ByteArray)->Unit)?=null
    /** A note waiting for its photos (see [NotePhotos.pick]); [cameraFile] is where the camera writes one. */
    internal var notePhotosPicked:((List<ByteArray>)->Unit)?=null
    internal var cameraFile:File?=null
    /** Picks the reader's own photo for an author; [done] gets the image's bytes (read off the main thread). */
    fun pickAuthorPhoto(done:(ByteArray)->Unit) { authorPhotoPicked=done; startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="image/*"; addCategory(Intent.CATEGORY_OPENABLE) },20) }
    fun pickBackup() { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="*/*"; addCategory(Intent.CATEGORY_OPENABLE) },11) }
    fun exportBackup() { startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { type="application/octet-stream"; putExtra(Intent.EXTRA_TITLE,"polka-${java.time.LocalDate.now()}.polka"); addCategory(Intent.CATEGORY_OPENABLE) },12) }
    fun fileName(uri:Uri):String { if(uri.scheme=="file") uri.lastPathSegment?.let { return it }; contentResolver.query(uri,arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),null,null,null)?.use { if(it.moveToFirst()) return it.getString(0) }; return "book.fb2" }
    fun readLimited(uri:Uri):ByteArray { val input=contentResolver.openInputStream(uri) ?: error("Файл недоступен"); return input.use { val out=ByteArrayOutputStream(); val buf=ByteArray(32768); while(true) { val n=it.read(buf); if(n<0) break; require(out.size()+n<=128*1024*1024) { "Файл больше 128 МБ" }; out.write(buf,0,n) }; out.toByteArray() } }
    /** Adds the books in [uris]; [after] gets the files that were read: added, or found already in the library. */
    internal fun importUris(uris:List<Uri>,after:((List<Uri>)->Unit)?=null) {
        importDialog=Notice.card(this,Notice.State(Notice.Kind.LOADING,if(uris.size==1) "Добавляю книгу…" else "Добавляю книги",if(uris.size==1) fileName(uris[0]) else "1 из ${uris.size}",blank=true,progress=if(uris.size>1) 0f else null))
        work({
            val parsed=mutableListOf<Imported>(); val read=mutableListOf<Uri>(); val failures=mutableListOf<String>(); val known=mutableListOf<JSONObject>(); val existing=library.allBooks()
            uris.forEachIndexed { i,uri -> try {
                val name=fileName(uri)
                runOnUiThread { if(uris.size>1) importDialog?.setProgress("Добавляю книги","${i+1} из ${uris.size}, $name",i/uris.size.toFloat()) }
                val item=if(PageDocs.isPagesName(name)) PageDocs.import(this,uri,null,name) else { val bytes=readLimited(uri); val kind=TextFormats.kind(name,bytes.copyOf(minOf(bytes.size,128)))
                    fun magic(m:String)=bytes.size>=m.length&&m.indices.all{bytes[it]==m[it].code.toByte()}
                    if(magic("%PDF")||magic("Rar!")||magic("7z\u00bc\u00af")||(magic("PK")&&kind==null&&PageDocs.zipIsComic(bytes))) PageDocs.import(this,null,bytes,name) else if(kind!=null) TextFormats.parse(kind,bytes,name) else BookParser.parse(bytes,name) }
                if(shelf!=null) BookShelves.put(item.book,listOf(shelf!!))
                val same=(existing+parsed.map { it.book }).firstOrNull { it.str("title").equals(item.book.str("title"),true) && authors(it).equals(authors(item.book),true) }
                if(same!=null) known.add(same) else parsed.add(item); read.add(uri)
            } catch(e:Exception) { failures.add("${fileName(uri)}: ${ErrorText.of(e).title.lowercase()}") } }
            runOnUiThread {
                val loader=importDialog; importDialog=null
                fun commit(loader:Notice?) { work({ if(parsed.isNotEmpty()) library.importBooks(parsed); loadData() },{ e -> val n=loader ?: Notice.card(this,Notice.State(Notice.Kind.LOADING,"",blank=true)); n.update(Notice.State(Notice.Kind.ERROR,if(uris.size==1) "Книга не добавлена" else "Книги не добавлены","Не удалось сохранить в библиотеку",blank=true)) }) {
                    freshBookIds.addAll(parsed.map { it.book.str("id") })
                    reader=null; readerTint=null; gridMotion=true; refreshBookViews(null) { render(true,false) }; root.postDelayed({ freshBookIds.clear() },1500); checkpointSoon()
                    val ids=parsed.map { it.book.str("id") }; val added=ids.mapNotNull { id -> books.firstOrNull { it.str("id")==id } }
                    val details:()->Unit={ val lines=failures+known.map { "«${it.str("title")}»: уже в библиотеке" }; dialog().setTitle("Не добавлено").setMessage(lines.joinToString("\n\n")).setPositiveButton("Закрыть",null).show() }
                    val reasons=listOfNotNull(failures.size.takeIf { it>0 }?.let { n -> if(n==1) "1 файл не удалось прочитать" else "$n ${fileWord(n)} не удалось прочитать" },known.size.takeIf { it>0 }?.let { n -> if(n==1) "1 уже в библиотеке" else "$n уже в библиотеке" }).joinToString(", ")
                    val state=when {
                        added.isEmpty() && failures.isEmpty() && known.size==1 -> known[0].let { k -> Notice.State(Notice.Kind.KNOWN,"Уже в библиотеке",k.str("title"),listOf(k),action="Открыть",onAction={ books.firstOrNull { it.str("id")==k.str("id") }?.let { detail(it) } }) }
                        added.isEmpty() && failures.isEmpty() -> Notice.State(Notice.Kind.KNOWN,"Уже в библиотеке","Все ${countBooks(known.size)}",known)
                        added.isEmpty() -> Notice.State(Notice.Kind.ERROR,if(uris.size==1) "Книга не добавлена" else "Книги не добавлены",if(uris.size==1) "Не удалось прочитать файл" else reasons,blank=true,action="Подробнее",onAction=details)
                        failures.isEmpty() && known.isEmpty() -> Notice.State(Notice.Kind.OK,if(added.size==1) "Книга добавлена" else "Добавлено ${countBooks(added.size)}",added.joinToString(", ") { it.str("title") },added)
                        else -> Notice.State(Notice.Kind.PARTIAL,"Добавлено ${added.size} из ${uris.size}",reasons,added,action="Подробнее",onAction=details)
                    }
                    if(loader!=null) loader.update(state) else Notice.card(this,state)
                    after?.invoke(read)
                } }
                commit(loader)
            }
        })
    }
    @Deprecated("Android activity result API") override fun onActivityResult(requestCode:Int,resultCode:Int,data:Intent?) {
        super.onActivityResult(requestCode,resultCode,data)
        // the camera gives no data back: the photo is in the file it was given
        if(requestCode==22) { val f=cameraFile; cameraFile=null; if(resultCode==RESULT_OK && f!=null && f.length()>0) NotePhotos.received(this) { listOf(f.readBytes()).also { f.delete() } } else { f?.delete(); notePhotosPicked=null }; return }
        if(requestCode==21 && resultCode!=RESULT_OK) notePhotosPicked=null
        if(resultCode!=RESULT_OK || data==null) return; if(!bootFinished) { pendingActivityResult=Triple(requestCode,resultCode,data); return }
        when(requestCode) {
            WatchedFolder.REQUEST -> data.data?.let { WatchedFolder.set(this,it) }
            21 -> { val uris=data.clipData?.let { c -> (0 until c.itemCount).map { c.getItemAt(it).uri } } ?: listOfNotNull(data.data)
                NotePhotos.received(this) { uris.take(NotePhotos.MAX).mapNotNull { u -> runCatching { readLimited(u) }.getOrNull()?.takeIf { it.size<=40*1024*1024 } } } }
            20 -> data.data?.let { uri -> val done=authorPhotoPicked ?: return; authorPhotoPicked=null; var bytes:ByteArray?=null
                work({ bytes=readLimited(uri).takeIf { it.size<=30*1024*1024 } }) { bytes?.let(done) ?: Notice.short(this,Notice.Kind.ERROR,"Файл слишком большой") } }
            19 -> data.data?.let { uri -> val done=soundPicked ?: return; soundPicked=null; val name=fileName(uri); var added:org.json.JSONObject?=null; var reason=""
                work({ try { val bytes=readLimited(uri); require(bytes.size<=80*1024*1024) { "Файл слишком большой" }; added=Ambience.add(this,bytes,name) } catch(e:Exception) { reason=e.message ?: "Не удалось открыть звук" } }) {
                    val got=added; if(got!=null) { Ambience.register(this,got); savePreferences(); done(got); Notice.short(this,Notice.Kind.OK,"Звук «${got.str("name")}» добавлен") } else Notice.short(this,Notice.Kind.ERROR,reason) } }
            18 -> data.data?.let { uri -> val done=fontPicked ?: return; fontPicked=null; val name=fileName(uri); var added:List<Pair<String,String>> =emptyList(); var reason=""
                work({ try { val bytes=readLimited(uri); require(bytes.size<=60*1024*1024) { "Файл слишком большой" }; added=CustomFonts.add(this,bytes,name) } catch(e:Exception) { reason=e.message ?: "Не удалось открыть шрифт" } }) {
                    if(added.isNotEmpty()) { added.forEach { CustomFonts.register(this,it.first,it.second) }; done(added[0].first)
                        Notice.short(this,Notice.Kind.OK,if(added.size==1) "Шрифт «${added[0].second}» добавлен" else "Добавлено шрифтов: ${added.size}") } else Notice.short(this,Notice.Kind.ERROR,reason) } }
            17 -> data.data?.let { uri -> val file=pendingCalendarImage ?: return;work({contentResolver.openOutputStream(uri,"wt")!!.use{out->file.inputStream().use{it.copyTo(out)}}}) }
            // the picture is decoded once, here: both caches get it at once, so every view of the book shows it on the next frame
            15 -> data.data?.let { uri -> val id=coverTarget ?: return; var saved:JSONObject?=null
                work({ val (asset,full)=pickedCover(uri); val b=JSONObject(library.dao.book(id)!!.json).put("cover",JSONObject().put("__polkaBlob",asset.id)).put("coverChanged",true)
                    library.db.runInTransaction { library.dao.putAsset(asset); library.save(b) }
                    fullCovers.put(asset.id,full); covers.put(asset.id,BookImages.fit(full,900)); saved=b }) { saved?.let { publishBook(it) }; refreshBookViews(id) { render() } } }
            16 -> data.data?.let { uri -> val spec=pendingExport ?: return; work({ val bytes=if(spec.second=="doc") PageDocs.export(this,spec.first).second else BookExport.build(library,spec.first,spec.second); contentResolver.openOutputStream(uri,"wt")!!.use { it.write(bytes) } }) }
            10 -> importUris(if(data.clipData!=null) (0 until data.clipData!!.itemCount).map { data.clipData!!.getItemAt(it).uri } else listOfNotNull(data.data))
            11 -> data.data?.let { uri -> confirm("Восстановить библиотеку?","Текущая библиотека будет заменена. Перед заменой сохранится локальная точка восстановления.") { work({ val temp=File(cacheDir,"restore-input.polka"); try { contentResolver.openInputStream(uri)!!.use { input -> temp.outputStream().use { input.copyTo(it) } }; ArchiveIO.restore(applicationContext,library,temp) { ArchiveIO.checkpoint(library,File(filesDir,"checkpoints"),"safety") }; loadData() } finally { temp.delete() } }) { initialized=true; reader=null; shelf=null; auto=null; render(); checkpointSoon() } } }
            12 -> data.data?.let { uri -> work({
                val temp=File(cacheDir,"export.polka"); try { ArchiveIO.write(library,temp,File(filesDir,"docs")); contentResolver.openOutputStream(uri,"wt")!!.use { out -> FileInputStream(temp).use { it.copyTo(out) } }; getSharedPreferences("health",0).edit().putLong("exportedAt",System.currentTimeMillis()).apply() } finally { temp.delete() }
            }) }
        }
    }
    fun localRecovery() {
        val files=File(filesDir,"checkpoints").listFiles()?.filter { it.extension=="polka" }?.sortedByDescending { it.lastModified() }.orEmpty()
        val labels=files.map { (when(it.nameWithoutExtension) { "latest"->"Последняя"; "previous"->"Предыдущая"; else->"Перед изменением" })+", "+java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it.lastModified())) }
        dialog().setTitle("Локальные копии").setItemIcons(*(files.map{"undo"}+"plus").toTypedArray()).setItems((labels+"Создать точку сейчас").toTypedArray()) { _,i -> if(i==files.size) work({ArchiveIO.checkpoint(library,File(filesDir,"checkpoints"))}); else confirm("Восстановить точку?","Текущая библиотека будет заменена.") { work({ val source=File(cacheDir,"recovery-input.polka"); try { files[i].copyTo(source,true); ArchiveIO.restore(applicationContext,library,source) { ArchiveIO.checkpoint(library,File(filesDir,"checkpoints"),"safety") }; loadData() } finally { source.delete() } }) { initialized=true; reader=null; shelf=null; auto=null; render(); checkpointSoon() } } }.setNegativeButton("Закрыть",null).show()
    }
    @Deprecated("Back dispatcher") override fun onBackPressed() { when { bookClosing -> Unit; metaPage!=null -> closeMetadata(); noteFocus!=null -> noteFocus?.finish(); buttonMenu!=null -> buttonMenu?.close(); goalRoad!=null -> goalRoad?.back(); tierList!=null && bookDetailSheet?.isShowing!=true -> tierList?.back(); addMenu!=null -> addMenu?.close(); shelvesEditing && reader==null -> { shelvesTopBarLabel?.performClick() }; bookCalendar?.isShowing==true -> bookCalendar?.dismiss(); shelfReorder!=null -> { shelfReorder?.cancel();flushDeferredRender() };bookDetailSheet?.isShowing==true -> bookDetailSheet?.dismiss();wordPage!=null -> closeWord(); settingsSub!=null -> closeSettingsSection(); settingsPage!=null -> closeSettings(); profileOverlay!=null -> dismissProfile(); reader?.panelBack()==true -> Unit; reader!=null -> closeReader(); searchOpen || query.isNotBlank() -> librarySearch?.close(); shelf!=null || auto!=null -> leaveShelf(); query.isNotBlank() -> { query=""; render() }; tab!="home" -> { tab="home"; render() }; else -> super.onBackPressed() } }
    override fun onSaveInstanceState(out:Bundle) { reader?.save(); out.putString("calendarImage",pendingCalendarImage?.name); out.putString("coverTarget",coverTarget); pendingExport?.let { out.putString("exportId",it.first.str("id")); out.putString("exportFormat",it.second) }; out.putString("tab",tab); out.putString("shelf",shelf); out.putString("auto",auto); out.putString("query",query); out.putBoolean("searchOpen",searchOpen); reader?.let { out.putString("readerId",it.book.str("id")) }; super.onSaveInstanceState(out) }
    override fun onPause() { WatchedFolder.unwatch(this);shelfReorder?.cancel();screenMotion.stop();root.childrenOpening()?.finish();reader?.pause();pageReading?.pause(); super.onPause() }
    override fun onResume() { super.onResume(); pageReading?.resume(); if(reader!=null)reader?.resume() else if(::root.isInitialized){ReaderWindow.configure(window,false,bg);root.requestApplyInsets()}; if(bootFinished){phoneScanResumed();WatchedFolder.check(this);WatchedFolder.watch(this)} }
    /** The extra keyboard trigger: when the app's window gets the focus back (a sheet or dialog over it has closed) and
     *  a text field of the page still holds the view focus — for one, a search field keeps it invisibly after its
     *  search closed — Android shows the keyboard for that field by itself (adjustResize + a focused text editor), and
     *  the page puts it away again a moment later: the keyboard popped up after the name window had closed. Before
     *  Android looks (this runs before it starts the input), the focus goes to the page itself, which is no text field,
     *  unless the field is really in use (an open search, the reader's own editor). */
    private fun keepKeyboardDown(){if(!::root.isInitialized)return;val f=currentFocus as? android.widget.EditText?:return
        if(searchOpen||reader!=null)return
        root.isFocusable=true;root.isFocusableInTouchMode=true;root.requestFocus();f.clearFocus();if(currentFocus is android.widget.EditText)root.requestFocus()}
    override fun onWindowFocusChanged(hasFocus:Boolean){if(hasFocus)keepKeyboardDown();super.onWindowFocusChanged(hasFocus);if(hasFocus&&::root.isInitialized){ReaderWindow.configure(window,reader!=null,bg);root.requestApplyInsets()}}
    override fun onDestroy() { destroying=true; Notice.current?.takeIf { it.a===this }?.dismissNow();root.childrenOpening()?.finish();bookCalendar?.dismiss();shelfReorder?.cancel();reader?.dispose();bookDetailSheet?.finish();checkpointTask?.cancel(false); io.execute { if(initialized) try { ArchiveIO.checkpoint(library,File(filesDir,"checkpoints")) } catch(_:Exception) {} }; io.shutdown();cpu.shutdownNow();reads.shutdownNow(); super.onDestroy() }
    companion object {
        fun authors(book:JSONObject)=book.optJSONArray("authors")?.strings()?.joinToString(", ").orEmpty()
        fun autoTitle(key:String)=when(key) { "reading"->"Читаю"; "done"->"Прочитано"; "paused"->"Отложено"; else->"Хочу прочитать" }
        fun fileWord(n:Int)=if(n%100 in 11..14) "файлов" else when(n%10) { 1->"файл";2,3,4->"файла";else->"файлов" }
        fun countBooks(n:Int):String { val word=if(n%100 in 11..14) "книг" else when(n%10) { 1->"книга";2,3,4->"книги";else->"книг" }; return "$n $word" }
    }
}
