package app.polka.nativeapp

import android.content.*
import android.view.*
import android.widget.*
import org.json.*
import java.io.File

fun MainActivity.detail(book:JSONObject,source:View?=null) { BookDetailSheet(this,book,source).show() }
fun MainActivity.ratingStars(book:JSONObject,onChange:(Int)->Unit):View {
    return NativeRating(this,Rating.halves(book),true,changed=onChange)

}
/** «Данные книги», a page of its own: a live cover preview on top, grouped borderless fields on floating cards, «Сохранить» pinned at the bottom. */
fun MainActivity.metadataEditor(book:JSONObject) {
    if(metaPage!=null)return
    val box=TapAway(this).apply{clipChildren=false;clipToPadding=false}; val fields=linkedMapOf<String,EditText>()
    // The preview is a copy: typing changes the typeset cover instantly, nothing is stored until «Сохранить».
    val preview=book.copyJson()
    val coverBox=FrameLayout(this).apply{clipChildren=false;clipToPadding=false}
    val c=CoverView(this,preview,cover(book)).apply{hiRes=true}; coverEditorBook=preview; coverEditorView=c
    coverBox.addView(c,FrameLayout.LayoutParams(d(104),d(156),Gravity.CENTER_HORIZONTAL))
    box.addView(coverBox,LinearLayout.LayoutParams(-1,d(168))); space(box,10)
    val coverActions=line().apply{gravity=Gravity.CENTER}
    fun chip(label:String,fn:()->Unit)=text(label,Type.TEXT,fg,true).apply{gravity=Gravity.CENTER;minHeight=d(38);setPadding(d(16),0,d(16),0);background=shape(Ui.pressed(light),Radius.R20);press(this);setOnClickListener{fn()}}
    val pick=chip("Сменить обложку"){ coverTarget=book.str("id"); startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply { type="image/*"; addCategory(Intent.CATEGORY_OPENABLE) },15) }
    lateinit var drop:TextView
    drop=chip("Убрать"){ preview.remove("cover"); preview.remove("coverThumb"); book.remove("cover"); book.remove("coverThumb"); book.put("coverChanged",true); saveBook(book) {}; c.invalidate(); drop.visibility=View.GONE }
    drop.visibility=if(book.optJSONObject("cover")!=null)View.VISIBLE else View.GONE
    // a cover picked while the sheet is open: «Убрать» is there at once
    observeBook(box,book.str("id")){fresh->fresh.optJSONObject("cover")?.let{book.put("cover",it)};drop.visibility=if(fresh.optJSONObject("cover")!=null)View.VISIBLE else View.GONE}
    coverActions.addView(pick); coverActions.addView(drop,LinearLayout.LayoutParams(-2,-2).apply{leftMargin=d(8)}); box.addView(coverActions)
    fun card()=column().apply{floatCard(this,24);setPadding(d(16),d(4),d(16),d(4))}
    fun divider(parent:LinearLayout){parent.addView(View(this).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(-1,1))}
    fun value(key:String)=when(key) { "authors"->MainActivity.authors(book); "seriesNo"->book.optDouble(key,0.0).let{if(it<=0)"" else if(it%1==0.0)it.toInt().toString() else it.toString()}; else->book.str(key) }
    fun field(parent:LinearLayout,key:String,name:String,hint:String,multi:Boolean=false,lp:LinearLayout.LayoutParams=LinearLayout.LayoutParams(-1,-2)):EditText{
        val cell=column().apply{setPadding(0,d(10),0,d(8))}
        cell.addView(text(name,Type.CAPTION,muted))
        val input=EditText(this).apply{typeface=PolkaFonts.sans(400);setText(value(key));setHint(hint);setTextColor(fg);setHintTextColor(Ui.alpha(muted,0x88));textSize=Type.BODY;background=null;setPadding(0,d(4),0,d(2));isSingleLine=!multi;if(multi){minLines=3;maxLines=12;gravity=Gravity.TOP};imeOptions=if(multi)android.view.inputmethod.EditorInfo.IME_ACTION_NONE else android.view.inputmethod.EditorInfo.IME_ACTION_NEXT;if(key=="seriesNo")inputType=android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL}
        if(key=="title"||key=="authors")input.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,d:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,d:Int){};override fun afterTextChanged(s:android.text.Editable?){val v=s?.toString().orEmpty();if(key=="title")preview.put("title",v) else preview.put("authors",JSONArray(v.split(Regex("[,;]")).map{it.trim()}.filter{it.isNotBlank()}));c.invalidate()}})
        cell.addView(input);parent.addView(cell,lp);fields[key]=input;return input
    }
    fun gap()=space(box,16)
    gap()
    val main=card();field(main,"title","Название","Как называется книга");divider(main);field(main,"authors","Авторы","Через запятую");box.addView(main)
    gap()
    val serie=card();val row=line().apply{gravity=Gravity.TOP};field(row,"series","Серия","Название серии",lp=LinearLayout.LayoutParams(0,-2,1f));row.addView(View(this).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(1,-1).apply{setMargins(d(12),d(10),d(12),d(10))});field(row,"seriesNo","Номер","—",lp=LinearLayout.LayoutParams(d(72),-2));serie.addView(row);box.addView(serie)
    // the series as tags under the fields: the one read from the title first (for an issue that has none yet), then the
    // library's series (of comics first for a comic), narrowed down as the name is typed; a tap puts it in, with its
    // number from the title or the next after the series' last
    run{val seriesIn=fields.getValue("series");val noIn=fields.getValue("seriesNo")
        val guess=SeriesGuess.of(book.str("title"))?.let{(n,no)->SeriesGuess.canonical(n,books) to no}
        val known=books.filter{it.str("id")!=book.str("id")&&it.str("series").isNotBlank()}
            .sortedWith(compareByDescending<JSONObject>{isComic(it)==isComic(book)}.thenByDescending{maxOf(it.optLong("openedAt"),it.optLong("addedAt"))})
            .map{it.str("series").trim()}.distinctBy{it.lowercase()}
        val tags=FlowRow(this,d(8),d(8)){false}
        val cell=column().apply{setPadding(0,0,0,d(12))};cell.addView(tags,LinearLayout.LayoutParams(-1,-2));serie.addView(cell)
        fun next(name:String)=books.filter{it.str("series").trim().equals(name,true)&&it.str("id")!=book.str("id")}.maxOfOrNull{it.optDouble("seriesNo",0.0)}?.takeIf{it>0}?.let{it+1}
        fun fill(){tags.removeAllViews()
            val typed=seriesIn.text.toString().trim()
            val names=(listOfNotNull(guess?.first)+known).distinctBy{it.lowercase()}
                .filter{!it.equals(typed,true)&&(typed.isBlank()||it.contains(typed,true))}.take(8)
            names.forEach{n->val isGuess=guess?.first.equals(n,true)
                val no=if(isGuess)guess?.second else next(n)
                val label=n+(if(isGuess&&no!=null)" #"+(if(no%1==0.0)no.toInt().toString() else no.toString()) else "")
                tags.addView(text(label,Type.SECONDARY,fg).apply{gravity=Gravity.CENTER_VERTICAL;minHeight=d(32);setPadding(d(12),0,d(12),0)
                    background=shape(if(isGuess)Ui.alpha(Palette.mint(light),if(light)0x1a else 0x26) else Ui.pressed(light),Radius.R16)
                    contentDescription="Серия $label";press(this)
                    setOnClickListener{seriesIn.setText(n);seriesIn.setSelection(n.length)
                        if(noIn.text.isBlank())no?.let{v->noIn.setText(if(v%1==0.0)v.toInt().toString() else v.toString())}}})}
            cell.visibility=if(tags.childCount>0)View.VISIBLE else View.GONE}
        seriesIn.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){};override fun afterTextChanged(s:android.text.Editable?){fill()}})
        fill()}
    gap()
    val more=card();
    // the genres, all in one flow of tags: the book's own first (the ones the app found carry a spark), then the others, the most
    // used first, a few of them and «Ещё N» for the rest, and «Свой жанр» last; a tap moves a tag to the front, the others glide
    val comic=isComic(book)
    val raw=book.optJSONArray("genres")?.strings().orEmpty()
    val had=raw.mapNotNull{Genres.name(it)}.distinct()
    val found=book.optJSONArray("genresAuto")?.strings().orEmpty().toSet()
    val chosen=had.toMutableList()
    // the genres stand on the page itself, as the chips under the library's search do: the label over them, no card
    run{val act=this;val cell=column().apply{setPadding(d(4),0,d(4),0)};cell.addView(text("Жанры",Type.CAPTION,muted))
        val collator=java.text.Collator.getInstance(java.util.Locale("ru"))
        val inLibrary=books.filter{isComic(it)==comic}.flatMap{b->b.optJSONArray("genres")?.strings().orEmpty().mapNotNull{Genres.name(it)}}
        val usage=inLibrary.groupingBy{it}.eachCount()
        val added=LinkedHashSet<String>();val dropped=HashSet<String>()
        val flow=FlowRow(this,d(8),d(8),glideAll=true,animateHeight=false){!reducedMotion}
        val fold=FoldBox(this,flow)
        val chips=HashMap<String,ReviewChip>()
        var built=false
        var refresh:()->Unit={}
        fun toggled(n:String,chip:ReviewChip){if(chip.selectedNow){if(n !in chosen)chosen.add(n)}else chosen.remove(n)
            cell.postDelayed({refresh()},if(reducedMotion)0L else 220L)}
        // a genre of the reader's own goes from the list and from every book (those that have it are asked about first)
        fun drop(n:String){
            val users=books.filter{b->b.str("id")!=book.str("id")&&b.optJSONArray("genres")?.strings().orEmpty().any{Genres.name(it)==n}}
            fun go(){Genres.removeCustom(act,comic,n);dropped.add(n);added.remove(n);chosen.remove(n);chips.remove(n)
                users.forEach{u->val c=u.copyJson();c.put("genres",JSONArray(c.optJSONArray("genres")?.strings().orEmpty().filter{Genres.name(it)!=n}))
                    c.put("genresAuto",JSONArray(c.optJSONArray("genresAuto")?.strings().orEmpty().filter{it!=n}));work({library.save(c)}){publishBook(c)}}
                refresh()}
            if(users.isEmpty())go() else confirm("Удалить жанр «$n»?","Он пропадёт и у других книг: ${users.size}."){go()}}
        fun chipFor(n:String):ReviewChip=chips.getOrPut(n){ReviewChip(act,n,n in chosen){c->toggled(n,c)}.apply{control=true;mark=n in found
            if(n in Genres.custom(act,comic))onRemove={drop(n)}}}
        var tailN=0;var moreRef:TextView?=null
        val moreChip=GenreMore(this){fold.setOpen(!fold.isOpen,true);moreRef?.text=if(fold.isOpen)"Свернуть" else "Ещё $tailN"}
        moreRef=moreChip;moreChip.visibility=View.GONE
        fold.onFold={n->tailN=n;moreChip.visibility=if(n==0)View.GONE else View.VISIBLE
            if(n==0&&fold.isOpen)fold.setOpen(false,false)
            if(n>0)moreChip.text=if(fold.isOpen)"Свернуть" else "Ещё $n"}
        val own=OwnGenreChip(this){typed->
            val n=Genres.addCustom(act,comic,typed)
            if(n!=null&&n !in chosen){added.add(n)
                val c=chips[n]
                if(c!=null)c.performClick() else{chosen.add(n);flow.haptic(act,Haptic.CONFIRM);refresh()}}}
        // under the box: «Ещё N» and «Свой жанр»; they stand outside of it, so they go down and up with it
        val footer=FlowRow(this,d(8),d(8),glideAll=true){!reducedMotion}
        footer.addView(moreChip);footer.addView(own)
        refresh={
            val others=(Genres.listFor(comic)+Genres.custom(act,comic)+inLibrary+had+added).distinct().filter{it !in chosen&&it !in dropped}
                .sortedWith(compareByDescending<String>{usage[it]?:0}.thenBy(collator){it})
            val list=ArrayList<View>();chosen.forEach{list.add(chipFor(it))};others.forEach{list.add(chipFor(it))}
            flow.arrange(list);fold.refreshed(built&&!reducedMotion);built=true}
        cell.addView(fold,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(10)})
        cell.addView(footer,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(8)})
        refresh();box.addView(cell,LinearLayout.LayoutParams(-1,-2));gap()}
    field(more,"lang","Язык","ru, en…");box.addView(more)
    gap()
    val about=card();field(about,"annotation","Аннотация","О чём эта книга",true);box.addView(about)
    val error=text("",Type.SECONDARY,Ui.danger(light)).apply{visibility=View.GONE;setPadding(d(4),d(10),0,0)}; box.addView(error)
    val save=button("Сохранить",true) {
        if(fields.getValue("title").text.isBlank()) { error.text="Укажите название"; error.visibility=View.VISIBLE; fields.getValue("title").requestFocus(); return@button }
        val updated=book.copyJson(); fields.forEach { (k,f) -> val v=f.text.toString().trim(); when(k) { "authors" -> updated.put(k,JSONArray(v.split(Regex("[,;]")).map { it.trim() }.filter { it.isNotBlank() })); "seriesNo" -> updated.put(k,v.replace(',','.').toDoubleOrNull() ?: 0.0); else->updated.put(k,v) } }
        // the codes the book came with stay while their genre is still chosen; a new genre is kept by its name
        if(chosen.toSet()!=had.toSet())updated.put("genres",JSONArray(raw.filter{Genres.name(it) in chosen}+chosen.filter{n->raw.none{Genres.name(it)==n}}))
        // saved by the reader: what the app found is now his, and is not looked for again
        updated.remove("genresAuto");if(chosen.isEmpty()&&had.isEmpty())updated.put("genreTried",System.currentTimeMillis()) else if(!updated.has("genreTried")||updated.optLong("genreTried")==0L)updated.put("genreTried",System.currentTimeMillis())
        preview.optJSONObject("cover")?.let{ if(it.toString()!=book.optJSONObject("cover")?.toString()) updated.put("cover",it).put("coverChanged",true) }
        updated.put("modifiedAt",System.currentTimeMillis()); saveBook(updated) { closeMetadata() }
    }
    // the editor is a page of its own: a head with «назад» and the title, the fields scrolling, and «Сохранить» pinned under them
    val extra=maxOf(0,(resources.configuration.screenWidthDp-640)/2)
    val scroll=ScrollView(this).apply{isVerticalScrollBarEnabled=false;clipToPadding=false;addView(box)}
    val head=line().apply{gravity=Gravity.CENTER_VERTICAL}
    head.addView(backButton("Назад"){closeMetadata()},LinearLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH)))
    head.addView(text("Данные книги",Type.H1,fg,true,serif=true).apply{gravity=Gravity.CENTER;maxLines=1},LinearLayout.LayoutParams(0,-2,1f))
    head.addView(View(this),LinearLayout.LayoutParams(d(46),d(46)))
    val foot=column().apply{setBackgroundColor(bg)}
    foot.addView(save,LinearLayout.LayoutParams(-1,d(52)).apply{topMargin=d(4);leftMargin=d(16+extra);rightMargin=d(16+extra)})
    // the fields fade into the pinned bar instead of being cut off by an edge
    val body=FrameLayout(this).apply{addView(scroll,FrameLayout.LayoutParams(-1,-1))
        addView(View(context).apply{background=android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,intArrayOf(bg and 0x00ffffff,bg))},FrameLayout.LayoutParams(-1,d(28),Gravity.BOTTOM))}
    // above the book's sheet (its elevation is 40 dp), which stays under the page when the editor is opened from it
    val page=column().apply{setBackgroundColor(bg);elevation=d(64).toFloat();isClickable=true}
    page.addView(head,LinearLayout.LayoutParams(-1,-2));page.addView(body,LinearLayout.LayoutParams(-1,0,1f));page.addView(foot,LinearLayout.LayoutParams(-1,-2))
    // the keyboard lifts the pinned button with it, and the fields scroll into the room that is left
    followInsets(page){i->page.setPadding(i.left,i.top+d(8),i.right,0);box.setPadding(d(16+extra),d(4),d(16+extra),d(20));foot.setPadding(0,0,0,d(10)+i.bottom)}
    root.addView(page,FrameLayout.LayoutParams(-1,-1));metaPage=page
    Depth(this,page).enter()
}
/** Closes the data editor: the keyboard goes first, then the page folds away. */
internal fun MainActivity.closeMetadata(){val p=metaPage?:return;metaPage=null;hideKeyboard(p);Depth(this,p).leave{root.removeView(p)}}
internal fun MainActivity.hideKeyboard(v:View){v.clearFocus();(getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(v.windowToken,0)}
/** What can be done with a book: as a sheet (from the library), or as the «⋯» menu of its card (without «О книге»,
 *  and without the shelf and rating, which are set right on the card). */
private fun MainActivity.bookActionItems(book:JSONObject,fromDetail:Boolean):List<ButtonMenu.Item>{
    val all=mutableListOf(ButtonMenu.Item("information","О книге"){detail(book)},ButtonMenu.Item("pen","Изменить данные"){metadataEditor(book)},
        ButtonMenu.Item("star","Оценить"){dialog().setTitle("Ваша оценка").setView(ratingStars(book) { saveBook(book.copyJson().also{c->Rating.put(c,it)}) {} }).show()},
        ButtonMenu.Item("check","Статус и полки"){statusSheet(book)})
    if(PageDocs.isDoc(book)) all.add(ButtonMenu.Item("download","Скачать файл"){exportBook(book,"doc")})
    else all.addAll(listOf(ButtonMenu.Item("download","Скачать FB2"){exportBook(book,"fb2")},ButtonMenu.Item("download","Скачать EPUB"){exportBook(book,"epub")}))
    all.add(ButtonMenu.Item("trash","Удалить книгу",destructive=true){confirm("Удалить книгу?","Текст, цитаты и заметки этой книги будут удалены из библиотеки.") { deleteBook(book) }})
    if(fromDetail) all.removeAll{it.label in setOf("О книге","Оценить","Статус и полки")}
    return all
}
fun MainActivity.bookActions(book:JSONObject) {
    val all=bookActionItems(book,false)
    dialog().setTitle(book.str("title")).setItemIcons(*all.map{it.icon}.toTypedArray()).setDestructiveItems(*all.indices.filter{all[it].destructive}.toIntArray()).setItems(all.map{it.label}.toTypedArray()) { _,i -> all[i].act() }.show()
}
internal fun MainActivity.bookMenu(book:JSONObject,anchor:View,inset:Int=0)=ButtonMenu(this,anchor,bookActionItems(book,true),inset).open()
/** «Настройки»: grouped rows on floating cards — appearance, reading, behaviour, backups. */
/** Small page mock for the appearance choice; «Системное» is split light/dark. */
internal class ThemePreview(private val a:MainActivity,private val kind:String,private val selected:Boolean):View(a){
    private val p=android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(c:android.graphics.Canvas){
        val pad=a.d(4).toFloat();val r=a.d(14).toFloat();val rect=android.graphics.RectF(pad,pad,width-pad,height-pad)
        val dark=Ui.sheet(false);val lightBg=Ui.sheet(true);val darkInk=Ui.alpha(Ui.ink(false),0x55);val lightInk=Ui.alpha(Ui.ink(true),0x33)
        fun page(bg:Int,ink:Int,clip:android.graphics.RectF?){val save=c.save();clip?.let{c.clipRect(it)};p.style=android.graphics.Paint.Style.FILL;p.color=bg;c.drawRoundRect(rect,r,r,p);p.color=ink
            val x=rect.left+a.d(10);val w=rect.width()-a.d(20);var y=rect.top+a.d(14);val h=a.d(5).toFloat()
            c.drawRoundRect(x,y,x+w*.62f,y+h,h/2,h/2,p);y+=a.d(12)
            for(k in 0 until 4){c.drawRoundRect(x,y,x+w*(if(k==3).55f else 1f),y+a.d(3),a.d(2).toFloat(),a.d(2).toFloat(),p);y+=a.d(8)}
            c.restoreToCount(save)}
        when(kind){"light"->page(lightBg,lightInk,null);"system"->{page(lightBg,lightInk,android.graphics.RectF(0f,0f,width/2f,height.toFloat()));page(dark,darkInk,android.graphics.RectF(width/2f,0f,width.toFloat(),height.toFloat()))};else->page(dark,darkInk,null)}
        p.style=android.graphics.Paint.Style.STROKE
        if(selected){p.strokeWidth=a.d(2).toFloat();p.color=a.accent;c.drawRoundRect(rect.left-a.d(2)+1,rect.top-a.d(2)+1,rect.right+a.d(2)-1,rect.bottom+a.d(2)-1,r+a.d(2),r+a.d(2),p)}
        else{p.strokeWidth=1f;p.color=Ui.outline(a.light);c.drawRoundRect(rect,r,r,p)}
    }
}
/** Commit order without rebuilding the grid or moving the scroll position. */
fun MainActivity.saveGridOrder(ordered:List<JSONObject>) {
    val ids=ordered.map{it.str("id")}
    var saved=emptyList<JSONObject>()
    work({ saved=library.saveOrder(ids) },failed={reload()}) {
            saved.forEach { row -> books.firstOrNull{it.str("id")==row.str("id")}?.put("pos",row.optInt("pos")) }
            sort="manual";prefs.put("sort","manual")
            checkpointSoon()
    }
}
fun MainActivity.openBookAt(book:JSONObject,ch:Int,offset:Int) { val p=book.optJSONObject("progress")?.copyJson() ?: JSONObject(); if(p.has("ch"))p.put("returnTo",p.copyJson()); p.put("ch",ch).put("nativeOffset",offset).remove("nativeFraction"); openBook(book.copyJson().put("progress",p)) }
fun MainActivity.exportBook(book:JSONObject,format:String) { pendingExport=book to format; startActivityForResult(Intent(Intent.ACTION_CREATE_DOCUMENT).apply { val kind=book.optJSONObject("doc")?.str("type"); val ext=if(format=="doc") (when(kind) { "pdf"->"pdf"; "djvu"->"djvu"; else->"cbz" }) else format; type=when(format) { "epub"->"application/epub+zip"; "doc"->when(kind) { "pdf"->"application/pdf"; "djvu"->"image/vnd.djvu"; else->"application/vnd.comicbook+zip" }; else->"application/x-fictionbook+xml" }; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_TITLE,book.str("title").replace(Regex("[/\\\\:*?\"<>|]"),"_")+".$ext") },16) }
fun MainActivity.recoveryScreen(error:Throwable) {
    root.removeAllViews(); val box=column().apply { setPadding(d(24),d(40),d(24),d(40)); setBackgroundColor(bg) }; root.addView(box,FrameLayout.LayoutParams(-1,-1)); box.addView(text("Библиотека не загружена",Type.H1,bold=true,serif=true)); space(box,16); box.addView(text("Запись остановлена. Прежние данные и локальные копии не заменяются пустой библиотекой.",Type.BODY,muted)); space(box,12); box.addView(text(error.message ?: error.javaClass.simpleName,Type.TEXT,muted)); space(box,24); box.addView(button("Повторить",true) { recreate() }); space(box,10); box.addView(button("Локальные точки восстановления") { localRecovery() }); space(box,10); box.addView(button("Восстановить из .polka") { pickBackup() }); space(box,10); box.addView(button("Попробовать создать внешнюю копию") { exportBackup() })
}

/** The book leaves the screen at once (the card sinks, the grid closes the gap); the database work and the safety copy follow in the background. */
internal fun MainActivity.deleteBook(book:JSONObject) {
    val id=book.str("id")
    books=books.filterNot { it.str("id")==id }
    // One way to leave, wherever the book stood (first in the grid or in the middle, from its sheet or its menu):
    // its card fades and shrinks where it is, and only then the books after it close the gap.
    val sheet=bookDetailSheet?.takeIf { it.isShowing && it.bookId==id }
    val closeGap={ gridMotion=true; render(true,false) }
    val vanish={ val v=gridCell(id)
        if(v==null||!v.isShown||reducedMotion) closeGap()
        else { v.pivotX=v.width/2f; v.pivotY=v.height*.4f; v.animate().cancel(); v.animate().alpha(0f).scaleX(.86f).scaleY(.86f).setDuration(Motion.STANDARD).setInterpolator(MotionSpec.exit).withEndAction{ closeGap() }.start() } }
    if(sheet!=null){ sheet.afterClose={ vanish() }; sheet.discard() } else vanish()
    // the book is only hidden while its notice is up: «Вернуть» brings it back, otherwise it is removed when the notice goes.
    // Several deletions in a row share one notice (it updates in place) instead of notices chasing each other off the screen.
    pendingDeletes.add(id)
    fun commit(b:JSONObject){val bid=b.str("id");if(pendingDeletes.remove(bid)) work({ ArchiveIO.checkpoint(library,File(filesDir,"checkpoints"),"safety"); ChapterStore.drop(filesDir,bid); PageImages.drop(this,bid); PageDocs.drop(this,b); library.db.runInTransaction { library.dao.deleteBook(bid); library.dao.deleteContent(bid); library.pruneAssets(); library.updateMarker() } },{ reload() }) { if(profileOverlay!=null) refreshProfile(); checkpointSoon() } }
    val open=deleteNotice?.takeIf{ Notice.current===it }
    val batch=if(open!=null) deleteBatch else mutableListOf<JSONObject>().also{deleteBatch=it}
    batch.add(book)
    val all=batch.toList()
    val restore={ var any=false; all.forEach{ if(pendingDeletes.remove(it.str("id"))) any=true }; if(any){ gridMotion=true; reload() } }
    val n=all.size
    val title=if(n==1) "Книга удалена" else "${if(n%10==1&&n%100!=11)"Удалена" else "Удалены"} $n ${when{n%10==1&&n%100!=11->"книга";n%10 in 2..4&&n%100 !in 12..14->"книги";else->"книг"}}"
    val state=Notice.State(Notice.Kind.DELETED,title,all.reversed().joinToString(", "){it.str("title")},all.reversed(),faded=true,action="Вернуть",onAction=restore)
    val notice=open?.also{ it.update(state) } ?: Notice.card(this,state).also{ deleteNotice=it }
    notice.onGone={ if(deleteNotice===notice) deleteNotice=null; all.forEach{ commit(it) } }
}
