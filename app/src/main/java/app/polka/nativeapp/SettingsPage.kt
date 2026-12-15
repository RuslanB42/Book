package app.polka.nativeapp

import android.graphics.*
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.time.LocalDate
import kotlin.math.*

/**
 * «Настройки» as Apple's: a list of sections, each a row with a coloured tile, its name and a chevron, in three
 * cards; a row opens the section as its own page with the same head. A new section is one entry of [SECTIONS] and one
 * branch of [settingsSectionBody].
 */
private class Section(val key:String,val title:String,val icon:String,val tint:Int,val sub:String)

private val SECTIONS=listOf(
    Section("look","Оформление","sunmax",0xff3478f6.toInt(),"Тема приложения"),
    Section("reading","Чтение","book",0xffff9500.toInt(),"Огонёк и цель на год"),
    Section("library","Библиотека","shelves",0xff34c759.toInt(),"Папка с книгами и жанры"),
    Section("words","Слова","words",0xffaf52de.toInt(),"Изучение слов"),
    Section("behaviour","Поведение","sliders",0xff30b0c7.toInt(),"Вибрация и движение"),
    Section("backup","Резервные копии","download",0xff5856d6.toInt(),"Копии и восстановление"),
    Section("about","О приложении","info",0xff8e8e93.toInt(),"Версия и лицензии"))

private val GROUPS=listOf(listOf("look","reading","library","words"),listOf("behaviour","backup"),listOf("about"))

/** A rounded square in the colour of its section with the section's mark in white. */
private class SectionTile(private val a:MainActivity,private val kind:String,private val tint:Int):View(a){
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect=RectF()
    init{importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onDraw(c:Canvas){val d=a.resources.displayMetrics.density
        paint.shader=LinearGradient(0f,0f,0f,height.toFloat(),android.animation.ArgbEvaluator().evaluate(.16f,tint,Color.WHITE) as Int,tint,Shader.TileMode.CLAMP)
        rect.set(0f,0f,width.toFloat(),height.toFloat());c.drawRoundRect(rect,9*d,9*d,paint);paint.shader=null
        val size=20f*d;c.save();c.translate((width-size)/2,(height-size)/2);c.scale(size/24f,size/24f);IosIcons.draw(c,kind,Color.WHITE);c.restore()}
}

fun MainActivity.settings(){settingsPage?.let{return};openSettingsPage(true)}

/** The page's frame: a scrolling column under a head with the back button and the large serif title in the middle. */
private fun MainActivity.settingsFrame(title:String,back:()->Unit):Pair<ScrollView,LinearLayout>{
    val scroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false;isVerticalScrollBarEnabled=false;setBackgroundColor(bg);elevation=d(24).toFloat();isClickable=true}
    val content=column();scroll.addView(content)
    val extra=max(0,(resources.configuration.screenWidthDp-640)/2)
    followInsets(content){i->content.setPadding(d(16+extra)+i.left,i.top+d(8),d(16+extra)+i.right,d(32)+i.bottom)}
    // an empty place the back button's size on the right keeps the title in the middle
    val head=line().apply{gravity=Gravity.CENTER_VERTICAL}
    head.addView(backButton("Назад"){back()},LinearLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH)))
    head.addView(text(title,Type.H1,fg,true,serif=true).apply{gravity=Gravity.CENTER;maxLines=1},LinearLayout.LayoutParams(0,-2,1f))
    head.addView(View(this),LinearLayout.LayoutParams(d(46),d(46)))
    content.addView(head,LinearLayout.LayoutParams(-1,-2))
    return scroll to content}

private fun MainActivity.settingsLit(top:Boolean,bottom:Boolean)=android.graphics.drawable.StateListDrawable().apply{setExitFadeDuration(220)
    val r=d(24).toFloat();val t=if(top)r else 0f;val b=if(bottom)r else 0f
    addState(intArrayOf(android.R.attr.state_pressed),android.graphics.drawable.GradientDrawable().apply{setColor(Ui.fill(light));cornerRadii=floatArrayOf(t,t,t,t,b,b,b,b)})
    addState(intArrayOf(),android.graphics.drawable.ColorDrawable(0))}

/** A group is one card, its rows split by thin lines that start at [inset]; a row lights up under the finger. */
private fun MainActivity.settingsCard(content:LinearLayout,rows:List<View>,top:Int=0,inset:Int=18){val box=column().apply{floatCard(this,24)}
    rows.forEachIndexed{i,r->if(r.isClickable)r.background=settingsLit(i==0,i==rows.lastIndex)
        if(i>0)box.addView(View(this).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(-1,1).apply{leftMargin=d(inset)})
        if(r is LayoutToggle)r.minimumHeight=d(Size.ROW);box.addView(r,LinearLayout.LayoutParams(-1,-2))}
    content.addView(box,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(top)})}

private fun MainActivity.settingsRow(title:String,sub:String?=null,value:String?=null,chevron:Boolean=true,click:(()->Unit)?=null):Triple<LinearLayout,TextView?,TextView?>{
    val muted2=Ui.ink2(light)
    val r=line().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=d(if(sub!=null)64 else 56);setPadding(d(18),d(10),d(16),d(10))}
    if(click!=null)r.apply{isClickable=true;isFocusable=true;setOnClickListener{click()}}
    val names=column();names.addView(text(title,Type.BODY,fg))
    val subView=sub?.let{text(it,Type.SECONDARY,muted2).apply{setPadding(0,d(3),0,0)}.also{v->names.addView(v)}}
    r.addView(names,LinearLayout.LayoutParams(0,-2,1f))
    val valueView=value?.let{text(it,Type.TEXT,muted2).also{v->r.addView(v,LinearLayout.LayoutParams(-2,-2).apply{if(chevron)rightMargin=d(10)})}}
    if(chevron)r.addView(Chevron(this),LinearLayout.LayoutParams(d(10),d(16)))
    return Triple(r,subView,valueView)}

internal fun MainActivity.openSettingsPage(animate:Boolean){
    val (scroll,content)=settingsFrame("Настройки"){closeSettings()}
    root.addView(scroll,FrameLayout.LayoutParams(-1,-1));settingsPage=scroll
    val muted2=Ui.ink2(light)
    GROUPS.forEachIndexed{g,keys->
        val rows=keys.map{k->val s=SECTIONS.first{it.key==k}
            line().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=d(64);setPadding(d(16),d(10),d(16),d(10));isClickable=true;isFocusable=true;contentDescription=s.title
                setOnClickListener{openSettingsSection(s.key,true)}
                addView(SectionTile(this@openSettingsPage,s.icon,s.tint),LinearLayout.LayoutParams(d(34),d(34)).apply{rightMargin=d(14)})
                val names=column();names.addView(text(s.title,Type.BODY,fg));names.addView(text(s.sub,Type.SECONDARY,muted2).apply{setPadding(0,d(2),0,0)})
                addView(names,LinearLayout.LayoutParams(0,-2,1f));addView(Chevron(this@openSettingsPage),LinearLayout.LayoutParams(d(10),d(16)))}}
        settingsCard(content,rows,if(g==0)18 else 24,64)}
    if(animate)Depth(this,scroll).enter()
}

/** One section as its own page over the list. */
internal fun MainActivity.openSettingsSection(key:String,animate:Boolean){
    if(settingsSub!=null)return
    val sec=SECTIONS.firstOrNull{it.key==key}?:return
    val (scroll,content)=settingsFrame(sec.title){closeSettingsSection()}
    root.addView(scroll,FrameLayout.LayoutParams(-1,-1));settingsSub=scroll;settingsKey=key
    settingsSectionBody(key,scroll,content)
    if(animate)Depth(this,scroll).enter()
}

internal fun MainActivity.closeSettingsSection(){val page=settingsSub?:return;settingsSub=null;settingsKey=null;WatchedFolder.changed=null
    Depth(this,page).leave{root.removeView(page)}}

private fun MainActivity.settingsSectionBody(key:String,scroll:ScrollView,content:LinearLayout){
    val muted2=Ui.ink2(light)
    fun sw(title:String,on:Boolean,change:(Boolean)->Unit)=LayoutToggle(this,title,on,plain=true,change=change)
    when(key){
        "look"->{
            val themes=listOf("dark" to "Тёмное","light" to "Светлое","system" to "Как в системе")
            val current=prefs.str("ui",prefs.str("theme","dark")).let{if(it in themes.map{t->t.first})it else "dark"}
            val tiles=line()
            themes.forEachIndexed{i,(k,name)->
                val col=column().apply{gravity=Gravity.CENTER_HORIZONTAL;isClickable=true;isFocusable=true;contentDescription="Оформление: $name"}
                col.addView(ThemePreview(this,k,k==current),LinearLayout.LayoutParams(-1,d(84)))
                col.addView(text(name,Type.SECONDARY,if(k==current)fg else muted2,k==current).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(8)})
                col.setOnClickListener{if(k!=current){prefs.put("ui",k);savePreferences()
                    // both pages are rebuilt in the new colours right where they were, without an entrance
                    themeCrossfade{val open=settingsKey;settingsPage?.let{p->root.removeView(p)};settingsSub?.let{p->root.removeView(p)};settingsPage=null;settingsSub=null;settingsKey=null
                        render(true,false);if(profileOverlay!=null)refreshProfile();openSettingsPage(false);open?.let{openSettingsSection(it,false)}}}}
                press(col);tiles.addView(col,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)leftMargin=d(10)})}
            content.addView(tiles,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(18)})}
        "reading"->{
            val year=LocalDate.now().year
            var stats=JSONObject()
            lateinit var flame:LinearLayout;lateinit var goal:LinearLayout;lateinit var flameValue:TextView;lateinit var goalValue:TextView
            fun refreshPlaques(){val model=ReadingStatistics(stats,books);val m=stats.optInt("goal",10);val t=model.target(year)
                flameValue.text="$m мин в день";flame.contentDescription="Огонёк: $m минут в день"
                goalValue.text=if(t>0)MainActivity.countBooks(t) else "не задана";goal.contentDescription="Цель на $year: "+goalValue.text}
            settingsRow("Огонёк",value="…"){numberSheet("Огонёк",stats.optInt("goal",10),1..240,listOf(10,15,20,30,45,60),{_->"минут в день, чтобы огонёк горел"}){v->stats.put("goal",v);updateStatistics{it.put("goal",v)};refreshPlaques()}}
                .let{flame=it.first;flameValue=it.third!!}
            settingsRow("Цель на $year",value="…"){val model=ReadingStatistics(stats,books);val cur=model.target(year)
                fun store(n:Int?){(stats.optJSONObject("annualGoals")?:JSONObject().also{stats.put("annualGoals",it)}).apply{if(n==null)remove("$year") else put("$year",n)};updateStatistics{changeAnnualGoal(it,year,n)};refreshPlaques()}
                numberSheet("Цель на $year",cur,1..9999,listOf(12,24,36,52),{n->if(n<=0)"книг за год" else MainActivity.countBooks(n).substringAfter(' ')+" за год, примерно ${max(1,(n/12f).roundToInt())} в месяц"},if(cur>0)("Убрать цель" to {store(null)}) else null){n->store(n)}}
                .let{goal=it.first;goalValue=it.third!!}
            settingsCard(content,listOf(flame,goal),18)
            work({stats=library.dao.meta("stats")?.json?.let{JSONObject(it).optJSONObject("data")}?:JSONObject()}){refreshPlaques()}}
        "library"->{
            val folder=settingsRow("Папка с книгами",value="…"){
                if(WatchedFolder.tree(this)==null)WatchedFolder.choose(this)
                else dialog().setTitle("Папка с книгами").setItems(arrayOf("Выбрать другую","Не следить за папкой")){_,i->if(i==0)WatchedFolder.choose(this) else WatchedFolder.clear(this)}.show()}
            folder.third?.apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;maxWidth=d(180)}
            fun showFolder(){var n:String?=null;work({n=WatchedFolder.name(this)}){folder.third?.text=if(WatchedFolder.tree(this)==null)"Не выбрана" else n?:"Выбрана"}}
            showFolder();WatchedFolder.changed={showFolder()}
            settingsCard(content,listOf(folder.first,sw("Искать жанры в интернете",prefs.optBoolean("genresOnline",true)){on->prefs.put("genresOnline",on);savePreferences()}),18)}
        "words"->{
            var perDay:TextView?=null
            val newWords=settingsRow("Новых слов в день",value="${Words.newPerDay(this)}",chevron=false){val n=when(Words.newPerDay(this)){5->10;10->15;15->20;else->5};prefs.put("wordsNew",n);savePreferences();perDay?.text="$n"}
            perDay=newWords.third;settingsCard(content,listOf(newWords.first),18)}
        "behaviour"->settingsCard(content,listOf(sw("Вибрация",prefs.optBoolean("haptics",true)){on->prefs.put("haptics",on);savePreferences()},
            sw("Меньше движения",prefs.str("motion")=="reduced"){on->prefs.put("motion",if(on)"reduced" else "full");savePreferences()}),18)
        "backup"->{
            val time=getSharedPreferences("health",0).getLong("exportedAt",0)
            val last=if(time==0L)"копий ещё не было" else "последняя копия "+java.text.SimpleDateFormat("d MMMM, HH:mm",java.util.Locale("ru")).format(java.util.Date(time))
            settingsCard(content,listOf(settingsRow("Создать копию"){exportBackup()}.first,settingsRow("Восстановить из файла"){pickBackup()}.first,
                settingsRow("Точки восстановления",sub=last){localRecovery()}.first),18)}
        "about"->{
            settingsCard(content,listOf(settingsRow("Версия",value=packageManager.getPackageInfo(packageName,0).versionName,chevron=false).first),18)
            content.addView(text("Перевод: Google Переводчик (на устройстве). Словарь: Викисловарь, CC BY-SA 4.0. Фоновые звуки: свободная лицензия CC0. Иконки: Lucide, ISC.",Type.SECONDARY,muted).apply{setPadding(d(6),d(10),d(6),0);cssLeading(1.4f)})}
    }
}
/** The whole window changes colours under a soft crossfade from a picture of how it looked a moment ago. */
internal fun MainActivity.themeCrossfade(change:()->Unit){
    val decor=window.decorView as? FrameLayout
    if(decor==null||reducedMotion||decor.width<=0||decor.height<=0){change();return}
    val pic=runCatching{android.graphics.Bitmap.createBitmap(decor.width,decor.height,android.graphics.Bitmap.Config.ARGB_8888).also{decor.draw(android.graphics.Canvas(it))}}.getOrNull()
    if(pic==null){change();return}
    val cover=ImageView(this).apply{setImageBitmap(pic);scaleType=ImageView.ScaleType.FIT_XY;isClickable=true;importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO;elevation=d(60).toFloat()}
    decor.addView(cover,FrameLayout.LayoutParams(-1,-1))
    change()
    cover.animate().alpha(0f).setStartDelay(60).setDuration(MotionSpec.PAGE_IN).setInterpolator(MotionSpec.move).withEndAction{decor.removeView(cover);cover.setImageDrawable(null);pic.recycle()}.start()
}

internal fun MainActivity.closeSettings(){val page=settingsPage?:return;settingsPage=null;WatchedFolder.changed=null
    Depth(this,page).leave{root.removeView(page)}}

/** A number typed in, with quick choices: a big serif field in the middle, the unit under it, presets as capsules, «Готово».
 *  [extra] adds a quiet action under the button (e.g. removing the goal). */
internal fun MainActivity.numberSheet(title:String,initial:Int,range:IntRange,presets:List<Int>,unit:(Int)->String,extra:Pair<String,()->Unit>?=null,saved:(Int)->Unit){
    val box=column().apply{gravity=Gravity.CENTER_HORIZONTAL}
    val pill=Ui.fill(light)
    val field=edit(if(initial>0)"$initial" else "","0").apply{inputType=android.text.InputType.TYPE_CLASS_NUMBER;filters=arrayOf(android.text.InputFilter.LengthFilter(range.last.toString().length))
        textSize=Type.NUMBER;typeface=PolkaFonts.serif(this@numberSheet,true);gravity=Gravity.CENTER;background=null;setTextColor(fg);setHintTextColor(Ui.icon(light));setPadding(0,0,0,0);imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE;setSelection(text.length);contentDescription=title}
    box.addView(field,LinearLayout.LayoutParams(-1,-2))
    val caption=text(unit(initial),Type.TEXT,muted).apply{gravity=Gravity.CENTER}
    box.addView(caption,LinearLayout.LayoutParams(-1,-2))
    val chips=line()
    val views=presets.map{n->text("$n",Type.TEXT,fg,true).apply{gravity=Gravity.CENTER;isClickable=true;isFocusable=true;contentDescription="$n";press(this)}}
    fun paint(){val cur=field.text.toString().toIntOrNull();views.forEachIndexed{i,v->val on=presets[i]==cur;v.background=shape(if(on)fg else pill,Radius.R20);v.setTextColor(if(on)bg else fg)}}
    views.forEachIndexed{i,v->v.setOnClickListener{field.setText("${presets[i]}");field.setSelection(field.length())};chips.addView(v,LinearLayout.LayoutParams(0,d(38),1f).apply{if(i>0)leftMargin=d(8)})}
    box.addView(chips,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(20)})
    field.addTextChangedListener(object:android.text.TextWatcher{override fun beforeTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){};override fun onTextChanged(s:CharSequence?,a:Int,b:Int,c:Int){}
        override fun afterTextChanged(s:android.text.Editable?){caption.text=unit(s.toString().toIntOrNull()?:0);paint()}})
    paint()
    lateinit var sheet:android.app.AlertDialog
    fun done(){val n=field.text.toString().toIntOrNull();if(n==null||n !in range){field.animate().translationX(d(8).toFloat()).setDuration(Motion.FAST/2).withEndAction{field.animate().translationX(0f).setDuration(Motion.FAST).setInterpolator(Motion.expand.interpolator).start()}.start();return}
        saved(n);sheet.dismiss()}
    field.setOnEditorActionListener{_,act,_->if(act==android.view.inputmethod.EditorInfo.IME_ACTION_DONE){done();true}else false}
    box.addView(text("Готово",Type.BODY,bg,true).apply{gravity=Gravity.CENTER;background=shape(fg,Radius.R28);isClickable=true;isFocusable=true;press(this);setOnClickListener{done()}},LinearLayout.LayoutParams(-1,d(52)).apply{topMargin=d(18)})
    extra?.let{(label,fn)->box.addView(text(label,Type.TEXT,muted).apply{gravity=Gravity.CENTER;setPadding(0,d(14),0,d(2));isClickable=true;setOnClickListener{fn();sheet.dismiss()}},LinearLayout.LayoutParams(-1,-2))}
    // the one window head, as on every sheet: the title there, «×» to leave without saving
    sheet=dialog().setTitle(title).setView(box).show()
    field.post{field.requestFocus();(getSystemService(android.content.Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(field,0)}
}
