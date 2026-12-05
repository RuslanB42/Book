package app.polka.nativeapp

import android.graphics.Canvas
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import org.json.JSONArray
import org.json.JSONObject

/** «Хочу прочитать», «Читаю», «Прочитано», «Отложено»: one status per book, set by hand or moved forward by reading. */
internal object BookStatus {
    fun name(s:String)=when(s){"reading"->"Читаю";"done"->"Прочитано";"paused"->"Отложено";else->"Хочу прочитать"}
    fun icon(s:String)=when(s){"reading"->"book";"done"->"done";"paused"->"paused";else->"bookmark"}
}

/** An icon whose kind can change (the status tag swaps it when the status does). */
internal class StatusIcon(private val a:MainActivity,kind:String,private val ink:Int):View(a){
    var kind=kind;set(v){field=v;invalidate()}
    init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onDraw(c:Canvas){val s=minOf(width,height)/24f;c.save();c.translate((width-24f*s)/2f,(height-24f*s)/2f);c.scale(s,s);IosIcons.draw(c,kind,ink);c.restore()}
}

/** Sets the status by hand. Marking a book read keeps the place in it; the dates that go with the status are set once. */
internal fun MainActivity.setBookStatus(book:JSONObject,state:String){statusChange(book,state)?.let{saveBook(it)}}

/** The book with its status changed, or null when it already has it; the dates that go with a status are set here. */
internal fun MainActivity.statusChange(book:JSONObject,state:String):JSONObject?{
    val latest=books.firstOrNull{it.str("id")==book.str("id")}?:book
    val was=Library.status(latest);if(was==state)return null
    val now=System.currentTimeMillis();val c=latest.copyJson().put("state",state)
    if(state=="done"){c.put("completedAt",now);freshRead.add(latest.str("id"))}
    if(state=="reading"&&was=="want"&&c.optLong("startedAt")==0L)c.put("startedAt",now)
    return c
}

/** The book's own shelves (several at once). Older books kept one shelf in «shelf»; it counts as the first. */
internal object BookShelves {
    fun of(book:JSONObject):List<String> = book.optJSONArray("shelves")?.strings()?.filter{it.isNotBlank()}
        ?: book.optString("shelf").takeIf{it.isNotBlank()}?.let{listOf(it)} ?: emptyList()
    fun on(book:JSONObject,name:String)=of(book).contains(name)
    /** [book] with exactly these shelves (the old single field goes). */
    fun put(book:JSONObject,list:List<String>):JSONObject{book.put("shelves",JSONArray(list.filter{it.isNotBlank()}.distinct()));book.remove("shelf");return book}
}

/** Approved «Статус и полки»: one sheet for both — the four statuses (the current one ticked) and every shelf with a
 *  box to tick (a book can stand on several), then a new shelf. Each tap is saved at once; the sheet stays open. */
internal fun MainActivity.statusSheet(book:JSONObject){
    val box=column()
    fun header(s:String,top:Int)=box.addView(text(s,Type.H2,fg,true).apply{setPadding(d(6),0,d(6),0)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(top);bottomMargin=d(6)})
    header("Статус",0)
    statusRows(book,box)
    header("Полки",20)
    shelfRows(book,box)
    dialog().setView(box).show()
}

/** The four reading statuses as rows of [box]; [picked] runs once a new one is chosen. */
/** [apply] takes the changed book (it is already shown everywhere; by default it is saved at once). */
internal fun MainActivity.statusRows(book:JSONObject,box:LinearLayout,apply:(JSONObject)->Unit={saveBook(it)},picked:()->Unit={}){
    val id=book.str("id")
    fun latest()=books.firstOrNull{it.str("id")==id}?:book
    var current=Library.status(latest())
    val ticks=HashMap<String,RadioMark>()
    listOf("reading","want","done","paused").forEach{s->
        val row=line().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=d(52);setPadding(d(6),0,d(6),0);isClickable=true;isFocusable=true
            contentDescription=BookStatus.name(s)+if(s==current)", выбрано" else ""}
        row.addView(StatusIcon(this,BookStatus.icon(s),fg),LinearLayout.LayoutParams(d(22),d(22)))
        row.addView(text(BookStatus.name(s),Type.BODY).apply{setPadding(d(14),0,d(8),0)},LinearLayout.LayoutParams(0,-2,1f))
        val tick=RadioMark(this,s==current)
        row.addView(tick,LinearLayout.LayoutParams(d(22),d(22)));ticks[s]=tick
        row.setOnClickListener{if(s==current){picked();return@setOnClickListener};current=s;ticks.forEach{(k,v)->v.on=k==s}
            statusChange(latest(),s)?.let{c->publishBook(c);apply(c)};picked()}
        press(row);box.addView(row.apply{minimumHeight=d(Size.ROW)},LinearLayout.LayoutParams(-1,-2))
    }
}

/** The shelves as ticked rows of [box], the book's own ticked, and «Новая полка» last. */
internal fun MainActivity.shelfRows(book:JSONObject,box:LinearLayout,apply:(JSONObject)->Unit={saveBook(it)}){
    val id=book.str("id")
    fun latest()=books.firstOrNull{it.str("id")==id}?:book
    val list=column();box.addView(list)
    fun names()=(prefs.optJSONArray("shelves")?.strings().orEmpty()+books.flatMap{BookShelves.of(it)}).filter{it.isNotBlank()}.distinct()
    fun fill(){list.removeAllViews()
        names().forEach{n->
            val row=line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(d(6),0,d(6),0);isClickable=true;isFocusable=true}
            row.addView(text(n,Type.BODY).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
            val tick=TickBox(this,BookShelves.on(latest(),n));row.addView(tick,LinearLayout.LayoutParams(d(24),d(24)))
            fun describe(){row.contentDescription=n+if(tick.on)", на полке" else ""};describe()
            row.setOnClickListener{tick.on=!tick.on;describe()
                val b=latest().copyJson();val now=BookShelves.of(b);val c=BookShelves.put(b,if(tick.on)now+n else now-n);publishBook(c);apply(c)}
            press(row);list.addView(row.apply{minimumHeight=d(Size.ROW)},LinearLayout.LayoutParams(-1,-2))}
        val add=line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(d(6),0,d(6),0);isClickable=true;isFocusable=true;contentDescription="Новая полка"}
        add.addView(IconView(this,"plus",muted),LinearLayout.LayoutParams(d(22),d(22)))
        add.addView(text("Новая полка",Type.BODY,muted).apply{setPadding(d(14),0,0,0)})
        add.setOnClickListener{inputDialog("Новая полка",hint="Название полки",action="Создать"){raw->val n=raw.trim();if(n.isBlank())return@inputDialog
            if(!names().any{it.equals(n,true)}){prefs.put("shelves",JSONArray((prefs.optJSONArray("shelves")?.strings().orEmpty()+n).distinct()));savePreferences()}
            val real=names().firstOrNull{it.equals(n,true)}?:n
            val b=latest().copyJson();val c=BookShelves.put(b,BookShelves.of(b)+real);publishBook(c);apply(c);fill()}}
        press(add);list.addView(add.apply{minimumHeight=d(Size.ROW)},LinearLayout.LayoutParams(-1,-2))}
    fill()
}
