package app.polka.nativeapp

import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.widget.*
import org.json.JSONObject
import java.time.*
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.*

internal val statBlue=Palette.statBlue
internal val statMint=Palette.statMint
internal val statAmber=Palette.statAmber
internal val statViolet=Palette.statViolet
internal val statCyan=Palette.statCyan
private val weekNames=listOf("Пн","Вт","Ср","Чт","Пт","Сб","Вс")
private val ru=Locale("ru")

/**
 * Only the requested reading metrics. Every card follows one template: an icon tile and a quiet title,
 * a big numeral with a grey caption, a thin scale underneath, and a soft shadow that lets the card float.
 */
internal class StatisticsScreen(private val a:MainActivity,private val data:JSONObject,range:Int,private val animate:Boolean) {
    /** Everything read, together: the streak (a habit of reading at all). */
    private val all=ReadingStatistics(data,a.books)
    /** Approved «Статистика: книги / комиксы»: one switch under the greeting; below it, books' or comics' own figures. */
    private var kind=if(a.prefs.optInt("statsKind",ReadingStatistics.BOOKS)==ReadingStatistics.COMICS)ReadingStatistics.COMICS else ReadingStatistics.BOOKS
    private var model=ReadingStatistics(data,a.books,kind=kind)
    private var more=StatsMore(data,a.books,model)
    private val comics get()=kind==ReadingStatistics.COMICS
    private val today=all.today
    private val content=a.column().apply{clipChildren=false;clipToPadding=false}
    private val scroll=ScrollView(a)
    private var period=range.coerceIn(0,2)
    private var goalYear=(a.statisticsGoalYear ?: today.year).coerceAtMost(today.year+1)
    private val light get()=a.light
    private val captionInk get()=Ui.ink2(light)
    private val quiet get()=Ui.press(light)
    private val strong get()=Ui.ink(light)
    private val blue get()=Palette.blue(light)
    private val mint get()=Palette.mint(light)
    private val violet get()=Palette.violet(light)
    private val rose get()=Palette.rose(light)
    private val orange get()=Palette.orange(light)
    private fun label(s:String,size:Float=Type.TEXT,color:Int=captionInk,bold:Boolean=false)=a.text(s,size,color,bold)
    private fun space(box:LinearLayout,n:Int=12)=a.space(box,n)
    private fun pill(color:Int,radius:Int)=GradientDrawable().apply{setColor(color);cornerRadius=a.d(radius).toFloat()}
    /** White (dark: graphite) card with a hairline edge and a soft, wide shadow underneath so it hovers over the page. */
    private fun surface(glow:Int?=null,fx:Float=.5f,fy:Float=.5f,reach:Float=.8f)=a.column().apply {
        tag="statistics-card"
        val radius=a.d(24).toFloat()
        // flat grey card like everywhere else in the app: the colour lives only in the data, not in the card
        background=WidgetCardDrawable(a,radius,null,fx,fy,reach)
        setPadding(a.d(18),a.d(18),a.d(18),a.d(18));clipChildren=false;clipToPadding=false
        outlineProvider=object:ViewOutlineProvider(){override fun getOutline(v:View,o:Outline){o.setRoundRect(0,0,v.width,v.height,radius)}}
    }
    private fun tile(kind:String,color:Int):View=FrameLayout(a).apply{
        background=pill(Ui.alpha(color,(if(light)0x26 else 0x33)),11);importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO
        addView(IconView(a,kind,color),FrameLayout.LayoutParams(a.d(17),a.d(17),Gravity.CENTER))
    }
    private val motionOn get()=animate&&!a.reducedMotion
    /** Ambient and touch motion (sparks, pulses, chart glides, menus) — alive even when the screen is rebuilt in place
     *  without its entrance (after a theme or goal change in the settings); only the entrance follows [animate]. */
    private val live get()=!a.reducedMotion
    private val entrance=mutableListOf<View>()
    /** Where the cards go: the part under the switch. */
    private var section=a.column().apply{clipChildren=false;clipToPadding=false}
    /** Holds the cards; while the kind is switched it holds the old part and the new one over each other. */
    private val swap=FrameLayout(a).apply{clipChildren=false;clipToPadding=false}
    private var swapToken=0
    private fun add(card:View){entrance.add(card);section.addView(card,LinearLayout.LayoutParams(-1,-2));space(section,16)}
    /** Small caps label at the top of a widget («СЕРИЯ», «СКОРОСТЬ»…). */
    private fun kicker(s:String)=label(s.uppercase(),Type.CAPTION,Ui.ink2(light),true).apply{letterSpacing=.06f}
    /** «Добрый вечер» and today's date, centred between Back and Settings. */
    private fun greeting():View{val h=java.time.LocalTime.now().hour
        val hello=when(h){in 5..11->"Доброе утро";in 12..16->"Добрый день";in 17..22->"Добрый вечер";else->"Доброй ночи"}
        val date=today.format(DateTimeFormatter.ofPattern("d MMMM, EEEE",ru))
        return a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(a.d(8),0,a.d(8),0)
            addView(label(date,Type.SECONDARY).apply{gravity=Gravity.CENTER});addView(a.text(hello,Type.H1,a.fg,true,serif=true).apply{maxLines=1;gravity=Gravity.CENTER})}}
    private fun daysWord(n:Int)=if(n%100 in 11..14)"дней" else when(n%10){1->"день";2,3,4->"дня";else->"дней"}
    fun show() {
        val extra=max(0,(a.resources.configuration.screenWidthDp-640)/2)
        scroll.clipToPadding=false;a.followInsets(content) { i->scroll.setPadding(0,i.top,0,0);content.setPadding(a.d(20+extra)+i.left,a.d(8),a.d(20+extra)+i.right,a.d(40)+i.bottom) }
        scroll.setBackgroundColor(a.bg);scroll.elevation=a.d(20).toFloat();scroll.clipChildren=false;scroll.addView(content);a.root.addView(scroll,FrameLayout.LayoutParams(-1,-1));a.profileOverlay=scroll
        val head=a.line();head.addView(a.backButton("Назад"){a.dismissProfile()},LinearLayout.LayoutParams(a.d(Size.TOUCH),a.d(Size.TOUCH)));head.addView(greeting(),LinearLayout.LayoutParams(0,-2,1f));head.addView(a.icon("settings","Настройки"){a.settings()},LinearLayout.LayoutParams(a.d(Size.TOUCH),a.d(Size.TOUCH)));content.addView(head)
        space(content,16)
        content.addView(kindSwitch(),LinearLayout.LayoutParams(-1,-2))
        space(content,16)
        swap.addView(section,FrameLayout.LayoutParams(-1,-2));content.addView(swap,LinearLayout.LayoutParams(-1,-2))
        cards()
        if(!motionOn)return
        // one level in (see Depth): the page comes in from the right over the one it was opened from; it starts after
        // the page's first (heavier) frame has been drawn off screen, so no part of the move is skipped
        val depth=Depth(a,scroll);depth.pose(1f)
        val ch=android.view.Choreographer.getInstance()
        ch.postFrameCallback{ch.postFrameCallback{if(scroll.isAttachedToWindow)depth.enter()}}
    }
    /** The cards of the chosen kind; the streak is the same on both. */
    private fun cards(){section.removeAllViews();entrance.clear();kindSteps().forEach{it()}}
    /** The cards of the chosen kind (the streak first, the same for both but handed over with the rest), one by one so that they can be built a frame apart. */
    private fun kindSteps():List<()->Unit> = if(comics)listOf({streak()},{speed()},{readingTime()},{series()},{comicTaste()},{comicRecords()},{tiers()}) else listOf({streak()},{speed()},{readingTime()},{books()},{taste()},{records()},{tiers()})
    /** Books ⇄ comics: the same switch as the reader's (Оглавление / Блокнот / Поиск). */
    private fun kindSwitch():View{
        val box=SlidingSegment(a,if(comics)1 else 0,2,Ui.segTrack(light),Ui.segThumb(light),Radius.R24)
        fun tint(i:Int){for(c in 0 until box.childCount)(box.getChildAt(c) as TextView).setTextColor(if(c==i)a.fg else a.muted)}
        listOf("Книги" to ReadingStatistics.BOOKS,"Комиксы" to ReadingStatistics.COMICS).forEachIndexed{i,(name,k)->
            box.addView(a.text(name,Type.TEXT).apply{gravity=Gravity.CENTER;minHeight=a.d(40);a.press(this);setOnClickListener{if(k!=kind){box.haptic(a,Haptic.SELECT);box.choose(i);tint(i);switchTo(k)}}},LinearLayout.LayoutParams(0,-2,1f))}
        tint(if(comics)1 else 0);return box}
    /** Books ⇄ comics, the way the tabs below hand over (see [ScreenMotion.pushTab]): the old cards fade out shifting a
     *  little toward the side they are left for, and while they do the new ones are built a card a frame (nothing heavy
     *  in any one frame); then they come in from the other side the same short way. Nothing is laid out while they move. */
    private fun switchTo(k:Int){if(k==kind)return;kind=k;a.prefs.put("statsKind",k);a.savePreferences()
        model=ReadingStatistics(data,a.books,kind=k);more=StatsMore(data,a.books,model)
        if(!live||swap.width==0){cards();return}
        val token=++swapToken
        // a switch still under way: what shows now stays, as it is
        val shown=swap.getChildAt(swap.childCount-1)
        for(c in swap.childCount-2 downTo 0)swap.removeViewAt(c)
        shown.animate().cancel();shown.alpha=1f;shown.translationX=0f
        val next=a.column().apply{clipChildren=false;clipToPadding=false}
        section=next;entrance.clear()
        val shift=a.d(MotionSpec.TAB_SHIFT)*(if(k==ReadingStatistics.COMICS)1f else -1f)
        shown.animate().translationX(-shift).alpha(0f).setDuration(MotionSpec.TAB_OUT).setInterpolator(MotionSpec.exit).start()
        val steps=kindSteps();var built=0;var gone=false
        fun enter(){if(token!=swapToken||built<steps.size||!gone)return
            next.measure(View.MeasureSpec.makeMeasureSpec(swap.width,View.MeasureSpec.EXACTLY),View.MeasureSpec.makeMeasureSpec(0,View.MeasureSpec.UNSPECIFIED))
            // one height for the whole move (the taller of the two), settled at its end: no layout while the cards move
            swap.layoutParams=swap.layoutParams.apply{height=maxOf(swap.height,next.measuredHeight)}
            swap.removeView(shown);next.alpha=0f;next.translationX=shift;swap.addView(next,FrameLayout.LayoutParams(-1,-2))
            next.animate().translationX(0f).alpha(1f).setStartDelay(MotionSpec.TAB_IN_DELAY).setDuration(MotionSpec.TAB_IN).setInterpolator(MotionSpec.enter).withEndAction{
                if(token==swapToken)swap.layoutParams=swap.layoutParams.apply{height=-2}}.start()}
        val frames=android.view.Choreographer.getInstance()
        fun step(){if(token!=swapToken)return;if(built<steps.size){steps[built]();built++;frames.postFrameCallback{step()}}else enter()}
        frames.postFrameCallback{step()}
        swap.postDelayed({gone=true;enter()},MotionSpec.TAB_OUT)}
    // ───────────────────────── glass cards ─────────────────────────
    /** A big light numeral (counts up once when it appears); trailing words are set smaller and grey. */
    /** A count starts while its own card rises, not before (cards rise one after another). */
    private val countDelay get()=entrance.size*90L
    /** A counting numeral drawn straight onto the canvas: no text layout is rebuilt while it counts, so the count costs
     *  nothing but a redraw. The words after it are set smaller and grey, like [big]. */
    private fun bigCount(n:Int,unit:String,size:Float,unitScale:Float):View=CountNumber(a,n,unit,size,unitScale,captionInk,0,false)
    private fun big(text:String,size:Float,countTo:Int?=null,unitScale:Float=Type.BODY/size,firstOnly:Boolean=false):TextView{
        val tv=a.text("",size,a.fg).apply{typeface=PolkaFonts.display();letterSpacing=-.01f;includeFontPadding=false;fontFeatureSettings="lnum, tnum"}
        fun styled(t:String):CharSequence{val sp=android.text.SpannableString(t);var i=0
            if(firstOnly){val k=t.indexOfFirst{!it.isDigit()};if(k>0){sp.setSpan(SansSpan(),k,t.length,0);sp.setSpan(android.text.style.RelativeSizeSpan(unitScale),k,t.length,0);sp.setSpan(android.text.style.ForegroundColorSpan(captionInk),k,t.length,0)};return sp}
            while(i<t.length){if(!t[i].isDigit()&&t[i]!=' '){var j=i;while(j<t.length&&!t[j].isDigit())j++
                sp.setSpan(SansSpan(),i,j,0);sp.setSpan(android.text.style.RelativeSizeSpan(unitScale),i,j,0);sp.setSpan(android.text.style.ForegroundColorSpan(captionInk),i,j,0);i=j}else i++};return sp}
        tv.text=styled(text)
        val myDelay=countDelay
        if(countTo!=null&&countTo>0&&motionOn){val fmt=text.replaceFirst(countTo.toString(),"%d")
            tv.minWidth=ceil(android.text.Layout.getDesiredWidth(styled(text),tv.paint)).toInt();tv.text=styled(String.format(fmt,0))
            tv.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener{var done=false
                override fun onViewAttachedToWindow(v:View){if(done)return;done=true;android.animation.ValueAnimator.ofInt(0,countTo).apply{duration=Motion.LONG;startDelay=myDelay;interpolator=MotionSpec.move;
                    // fixed width while counting: a changing wrap-content text re-laid out the whole page on every frame
                    addListener(object:android.animation.AnimatorListenerAdapter(){
                        override fun onAnimationStart(x:android.animation.Animator){tv.layoutParams?.let{lp->lp.width=max(tv.width,tv.minWidth+a.d(2));tv.layoutParams=lp}}});addUpdateListener{tv.text=styled(String.format(fmt,it.animatedValue as Int))};start()}}
                override fun onViewDetachedFromWindow(v:View){}})}
        return tv}
    /** Small glass chip (year, period). */
    private fun chip(s:String,click:()->Unit)=label(s,Type.CAPTION,a.fg).apply{
        background=GradientDrawable().apply{setColor(Ui.fill(light));cornerRadius=a.d(Radius.R12).toFloat();setStroke(a.d(1),Ui.press(light))}
        setPadding(a.d(10),a.d(5),a.d(10),a.d(5));isClickable=true;setOnClickListener{click()};a.press(this)}
    private fun bestStreak():Int=max(all.ledger.best,all.streak)

    private fun minutesAcc(n:Int)=if(n%100 in 11..14)"минут" else when(n%10){1->"минуту";2,3,4->"минуты";else->"минут"}

    /** Streak: the flame, the days in a row and the record, the freezes in the corner; the week as one strip of seven
     *  segments (today's fills up); one plain line at the foot, with «Читать» while today still matters. */
    private fun streak(){
        val box=surface(Palette.flame,.14f,.62f,.75f).apply{clipToOutline=true}
        val ledger=all.ledger;val n=ledger.count;val best=bestStreak();val met=all.met(today);val goal=all.dailyGoal
        val top=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
        top.addView(StreakFlameView(a,n>0,live),LinearLayout.LayoutParams(a.d(76),a.d(96)).apply{leftMargin=-a.d(6);topMargin=-a.d(6);bottomMargin=-a.d(6);rightMargin=a.d(10)})
        val col=a.column()
        col.addView(kicker("Серия"));space(col,4)
        col.addView(bigCount(n," ${daysWord(n)} подряд",Type.NUMBER,Type.BODY/Type.NUMBER))
        space(col,4);col.addView(label(when{ledger.lost>0->"было ${ledger.lost}, рекорд $best ${daysWord(best)}";n>0||best>0->"рекорд $best ${daysWord(best)}";else->"серии пока нет"},Type.SECONDARY))
        top.addView(col,LinearLayout.LayoutParams(0,-2,1f))
        // the freezes in the corner (approved: no arrow; the card itself opens the month)
        val ice=a.freezeRow(ledger,24).apply{isClickable=true;contentDescription="Заморозки: ${ledger.freezes} из 2";setOnClickListener{a.freezeSheet(ledger)};a.press(this);setPadding(a.d(4),a.d(4),0,a.d(4))}
        top.addView(ice,LinearLayout.LayoutParams(-2,-2).apply{gravity=Gravity.TOP})
        box.addView(top);space(box,16)
        // approved «неделя полосой»: seven segments, today's fills up with the minutes read
        val dates=(6 downTo 0).map{today.minusDays(it.toLong())}
        val todayFraction=(all.ms(today).toFloat()/(goal*60000L)).coerceIn(0f,1f)
        val marks=IntArray(7){i->val d=dates[i];if(d==today)(if(met)1 else 4) else when(ledger.mark(d)){ReadingStatistics.Mark.MET,ReadingStatistics.Mark.REPAIRED->1;ReadingStatistics.Mark.FROZEN->2;else->if(all.met(d))1 else 3}}
        box.addView(WeekStrip(a,dates.map{weekNames[it.dayOfWeek.value-1].lowercase()},marks,todayFraction,live),LinearLayout.LayoutParams(-1,a.d(34)))
        space(box,14)
        // one line at the foot, plain text, with «Читать» whenever reading today still matters
        val minutes=(all.ms(today)/60000L).toInt();val left=ceil(max(0L,goal*60000L-all.ms(today))/60000.0).toInt()
        val evening=java.time.LocalTime.now().hour>=18
        val (title,sub)=when{
            ledger.lost>0->{val want=goal*2;val got=min(want,(ledger.repairMs/60000L).toInt());"Вернуть серию ${ledger.lost} ${daysWord(ledger.lost).substringAfter(' ')}" to "сегодня двойная норма, $got из $want мин"}
            met->"Цель на сегодня выполнена" to null
            ledger.frozeYesterday->"Вчера серию сохранила заморозка" to "сегодня ещё $left ${minutesAcc(left)}"
            evening&&n>0->"Ещё $left ${minutesAcc(left)} до цели" to (if(ledger.freezes>0)"если не успеете, выручит заморозка" else "иначе серия прервётся")
            else->"Сегодня ${min(minutes,goal)} из $goal мин" to null}
        val foot=a.line().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=a.d(36)}
        val words=a.column();words.addView(a.text(title,Type.TEXT,a.fg,sub!=null||met));sub?.let{words.addView(label(it,Type.SECONDARY).apply{setPadding(0,a.d(2),0,0)})}
        foot.addView(words,LinearLayout.LayoutParams(0,-2,1f))
        val reading=a.books.filter{Library.status(it)=="reading"}.maxByOrNull{it.optLong("openedAt")}
        if(!met&&reading!=null)foot.addView(a.text("Читать",Type.SECONDARY,a.bg,true).apply{gravity=Gravity.CENTER;setPadding(a.d(16),0,a.d(16),0);background=a.shape(a.fg,Radius.R20);isClickable=true;setOnClickListener{a.openBook(reading)};a.press(this)},LinearLayout.LayoutParams(-2,a.d(36)).apply{marginStart=a.d(10)})
        box.addView(foot,LinearLayout.LayoutParams(-1,-2))
        val month=StreakMonth(a,all,today,live)
        box.addView(month,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(18);leftMargin=-a.d(6);rightMargin=-a.d(6);bottomMargin=-a.d(6)})
        box.contentDescription="Серия чтения: $n ${daysWord(n)}, рекорд $best, заморозок ${ledger.freezes}"
        box.isClickable=true;box.setOnClickListener{month.toggle()};a.press(box)
        add(box)
    }

    /** A chart that is the floor of its card: it runs to the card's edges at the sides and the bottom. */
    private fun floorChart(box:LinearLayout,chart:View,top:Int=12){box.clipToOutline=true
        box.addView(chart,LinearLayout.LayoutParams(-1,a.d(124)).apply{topMargin=a.d(top);leftMargin=-a.d(18);rightMargin=-a.d(18);bottomMargin=-a.d(18)})}
    private fun headRow(box:LinearLayout,title:String,right:View?){box.addView(if(right==null)kicker(title) else HeadRow(a,kicker(title),right),LinearLayout.LayoutParams(-1,-2))}
    private fun shortDate(d:LocalDate)=if(d==today)"сегодня" else d.format(DateTimeFormatter.ofPattern("EE, d MMMM",ru)).replace(".","")

    /** Speed (approved «Линия»): the number, a page's time in plain words, and the weeks as the card's floor; the
     *  month's change sits small in the corner; holding the line shows a week. Books: words a minute; comics have no
     *  words, so theirs is pages an hour (and no «average reader» line to hold it against). */
    private fun speed(){
        val box=surface()
        val value=if(comics)model.pace else model.speed;val unit=if(comics)" страниц в час" else " слов в минуту";val short=if(comics)"стр. в час" else "слов в минуту"
        val trend=(if(comics)more.paceTrend() else more.trend())?.takeIf{abs(it)>=1}
        headRow(box,"Скорость",trend?.let{t->label("${if(t>0)"+" else "−"}${abs(t)}% за месяц",Type.CAPTION,if(t>0)mint else rose,true)})
        space(box,14)
        box.addView(if(value>0)bigCount(value,unit,Type.NUMBER,Type.BODY/Type.NUMBER) else big("—",Type.NUMBER))
        space(box,4)
        box.addView(label((if(comics)more.pagePaceSeconds() else more.pageSeconds())?.let{"страница в среднем за ${pageTime(it)}"}?:"появится после пары минут чтения",Type.SECONDARY))
        // always drawn: with under two weeks of reading the line is the last twelve weeks, the empty ones at nothing
        val real=if(comics)more.weeklyPace() else more.weeklySpeed()
        val monday=today.minusDays(today.dayOfWeek.value-1L)
        val weeks=if(real.size>=2)real else (11 downTo 0).map{monday.minusWeeks(it.toLong()).let{w->w to (real.firstOrNull{r->r.first==w}?.second?:0)}}
        val chart=EdgeLine(a,if(comics)orange else blue,live)
        val fmt=DateTimeFormatter.ofPattern("d MMM",ru)
        val pts=weeks.mapIndexed{i,(w,v)->EdgeLine.Point(v.toFloat(),if(v>0)"$v $short" else "нет чтения",if(i==weeks.size-1&&!w.plusDays(6).isBefore(today))"эта неделя" else "${w.format(fmt).replace(".","")} – ${w.plusDays(6).format(fmt).replace(".","")}")}
        // a month's name in the middle of its weeks
        val labels=weeks.mapIndexedNotNull{i,(w,_)->if(i==0||w.monthValue!=weeks[i-1].first.monthValue)i to w.month.getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE,ru).trimEnd('.').take(3) else null}
        chart.set(pts,labels,-1,if(comics)null else ReadingTracker.USUAL_WPM.toFloat(),"средний читатель",real.size<2,spans=true);floorChart(box,chart)
        box.contentDescription=if(value>0)"Скорость чтения: $value${unit}" else "Скорость чтения появится после пары минут чтения"
        add(box)
    }

    /** Reading time: the total, the averages in one line (minutes and pages a day, a usual sitting), and the same floor
     *  line as speed; Week / Month / Year; holding the line shows a day (a month in the year). */
    private fun readingTime(){
        val box=surface()
        val names=listOf("Неделя","Месяц","Год")
        lateinit var bind:(Boolean)->Unit
        headRow(box,"Время чтения",PeriodPills(a,names,period){i->period=i;a.profileRange=i;bind(false)})
        space(box,14)
        val left=a.column();box.addView(left)
        val chart=EdgeLine(a,if(comics)orange else violet,live)
        fun minutes(ms:Long)=(ms/60000.0).toFloat()
        bind={first->
            val pts:List<EdgeLine.Point>;val labels:List<Pair<Int,String>>;val strong:Int;val total:Long;val avg:Float;val perPages:Int;val per:String;val session:Long?
            when(period){
                0->{val days=(6 downTo 0).map{today.minusDays(it.toLong())}
                    pts=days.map{d->val pg=model.pages(d).roundToInt();EdgeLine.Point(minutes(model.ms(d)),duration(model.ms(d))+if(pg>0)", $pg стр." else "",shortDate(d))}
                    labels=days.mapIndexed{i,d->i to weekNames[d.dayOfWeek.value-1].lowercase()};strong=6
                    total=days.sumOf{model.ms(it)};avg=minutes(total)/7;perPages=(days.sumOf{model.pages(it)}/7).roundToInt();per="в день";session=more.averageSession(days.first(),today)}
                1->{val days=(1..today.dayOfMonth).map{today.withDayOfMonth(it)}
                    pts=days.map{d->val pg=model.pages(d).roundToInt();EdgeLine.Point(minutes(model.ms(d)),duration(model.ms(d))+if(pg>0)", $pg стр." else "",shortDate(d))}
                    labels=days.mapIndexedNotNull{i,d->if(d.dayOfMonth%7==1)i to "${d.dayOfMonth}" else null};strong=-1
                    total=model.total(0);avg=minutes(model.average(0));perPages=(days.sumOf{model.pages(it)}/days.size).roundToInt();per="в день";session=more.averageSession(days.first(),today)}
                else->{val months=(1..today.monthValue).map{YearMonth.of(today.year,it)}
                    val ms=months.map{m->(1..m.lengthOfMonth()).sumOf{d->model.ms(m.atDay(d))}};val pgs=months.map{m->(1..m.lengthOfMonth()).sumOf{d->model.pages(m.atDay(d))}}
                    pts=months.indices.map{i->val pg=pgs[i].roundToInt();EdgeLine.Point(minutes(ms[i]),duration(ms[i])+if(pg>0)", $pg стр." else "",months[i].month.getDisplayName(java.time.format.TextStyle.FULL_STANDALONE,ru))}
                    labels=months.mapIndexed{i,m->i to m.month.getDisplayName(java.time.format.TextStyle.SHORT_STANDALONE,ru).trimEnd('.').take(3)};strong=months.size-1
                    // a month on average: the days of the year so far, in months of their usual length (the current one is not whole)
                    val monthsSoFar=today.dayOfYear/(today.lengthOfYear()/12.0)
                    total=model.total(1);avg=(total/monthsSoFar).toFloat()/60000f;perPages=(pgs.sum()/monthsSoFar).roundToInt();per="в месяц";session=more.averageSession(today.withDayOfYear(1),today)}
            }
            fun tile(row:LinearLayout,value:String,what:String){val t=a.column().apply{background=pill(quiet,14);setPadding(a.d(12),a.d(10),a.d(10),a.d(10))}
                t.addView(a.text(value,Type.TITLE,a.fg,true,serif=true).apply{maxLines=1});t.addView(label(what,Type.CAPTION).apply{maxLines=1;setPadding(0,a.d(3),0,0)})
                row.addView(t,LinearLayout.LayoutParams(0,-2,1f).apply{if(row.childCount>0)marginStart=a.d(8)})}
            fun fill(){left.removeAllViews()
                left.addView(big(if(total>0)duration(total) else "0 мин",Type.NUMBER).apply{maxLines=1;isSingleLine=true})
                // approved: the averages as three small tiles
                val tiles=a.line();tile(tiles,duration((avg*60000).toLong()),per);if(perPages>0)tile(tiles,"$perPages стр.",per);session?.let{tile(tiles,duration(it),"за один заход")}
                space(left,14);left.addView(tiles,LinearLayout.LayoutParams(-1,-2))}
            if(first||!live)fill()
            // the figures change within the switch's own time: out in its first third, in for the rest, so they settle
            // together with the pill and the line
            else{left.animate().cancel();left.animate().alpha(0f).translationY(-a.d(6).toFloat()).setDuration(MotionSpec.SWITCH/3).setInterpolator(MotionSpec.exit).withEndAction{fill();left.translationY=a.d(6).toFloat()
                left.animate().alpha(1f).translationY(0f).setDuration(MotionSpec.SWITCH*2/3).setInterpolator(MotionSpec.enter).start()}.start()}
            chart.set(pts,labels,strong,avg,"",true)
        }
        bind(true);floorChart(box,chart);add(box)
    }

    /** «Вкус» (approved): the favourite author's portrait (a real photo when there is one, the initials till then),
     *  the genres and the decades the books were written in as the same small pills; parts apart by air, no rules. */
    private fun taste(){
        val author=more.favouriteAuthor();val genres=more.genres().filter{it.first!="Другое"};val decades=more.decadeCounts()
        if(author==null&&genres.isEmpty()&&decades.isEmpty())return
        val box=surface();box.addView(kicker("Вкус"))
        author?.let{au->space(box,16);val row=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            row.addView(AuthorPortrait(a,au.name,au.books.firstOrNull()?.str("title")),LinearLayout.LayoutParams(a.d(64),a.d(64)).apply{marginEnd=a.d(16)})
            val t=a.column();t.addView(label("Любимый автор",Type.SECONDARY));t.addView(a.text(au.name,Type.H2,a.fg,true,serif=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,a.d(3),0,0)})
            val n=au.books.size;t.addView(label("$n ${booksWord(n)}"+if(au.ms>=3_600_000L)", ${(au.ms/3_600_000L)} ч чтения" else "",Type.SECONDARY).apply{setPadding(0,a.d(3),0,0)})
            row.addView(t,LinearLayout.LayoutParams(0,-2,1f));box.addView(row)}
        // a pill: a coloured dot, the name, the figure quieter at the far end; tinted with its colour; a line of pills fills the width
        fun chip(row:FlowRow,name:String,figure:String,c:Int,warm:Boolean=true){
            val p=a.line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(a.d(12),a.d(7),a.d(12),a.d(7));background=pill(Ui.alpha(c,(if(warm)0x26 else 0x12)),14)}
            p.addView(View(a).apply{background=pill(if(warm)c else captionInk,4)},LinearLayout.LayoutParams(a.d(8),a.d(8)).apply{marginEnd=a.d(8)})
            p.addView(a.text(name,Type.SECONDARY,if(warm)a.fg else (Ui.ink2(light))).apply{maxLines=1},LinearLayout.LayoutParams(-2,-2,1f))
            p.addView(a.text(figure,Type.SECONDARY,a.muted).apply{maxLines=1;setPadding(a.d(12),0,0,0)})
            row.addView(p)}
        if(genres.isNotEmpty()){space(box,if(author!=null)22 else 16);box.addView(label("Жанры",Type.SECONDARY));space(box,10)
            val colors=listOf(violet,blue,mint);val row=FlowRow(a,a.d(8),a.d(8),stretch=true){false}
            genres.take(3).forEachIndexed{i,(name,pct)->chip(row,name,"$pct%",colors[i])}
            box.addView(row,LinearLayout.LayoutParams(-1,-2))}
        if(decades.isNotEmpty()){space(box,if(author!=null||genres.isNotEmpty())22 else 16);box.addView(label("Время написания",Type.SECONDARY));space(box,10)
            val warm=Palette.warm(light);val row=FlowRow(a,a.d(8),a.d(8),stretch=true){false}
            decades.take(4).forEachIndexed{i,(d,n)->chip(row,"$d-е","$n ${booksWord(n)}",if(i==0)warm else Ui.ink(light),i==0)}
            box.addView(row,LinearLayout.LayoutParams(-1,-2))}
        box.contentDescription="Вкус"+(author?.let{": любимый автор ${it.name}"}?:"")
        add(box)
    }

    // ───────────────────────── comics ─────────────────────────
    private fun issuesWord(n:Int)=if(n%100 in 11..14)"выпусков" else when(n%10){1->"выпуск";2,3,4->"выпуска";else->"выпусков"}
    /** A series as a small stack of its issues' covers (up to three), each a little to the right of the one behind. */
    private fun stack(s:StatsMore.Series,w:Int,h:Int,step:Int):View=FrameLayout(a).apply{clipChildren=false
        val shown=s.issues.take(3)
        shown.forEachIndexed{i,b->addView(CoverView(a,b,a.cover(b)),FrameLayout.LayoutParams(a.d(w),a.d(h)).apply{leftMargin=a.d(step*(shown.size-1-i));topMargin=a.d(i*2)})}
        importantForAccessibility=View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS}
    /** «Серии» (approved): every series begun, the latest read first: its stack, its name, how many of the issues in the
     *  library are read, as a line (a finished series in green with «дочитана»). */
    private fun series(){
        val list=more.seriesInProgress().take(5);if(list.isEmpty())return
        val box=surface();box.addView(kicker("Серии"))
        list.forEachIndexed{i,s->space(box,16)
            val row=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            row.addView(stack(s,36,54,9),LinearLayout.LayoutParams(a.d(54),a.d(58)).apply{marginEnd=a.d(14)})
            val col=a.column();val top=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            top.addView(a.text(s.name,Type.TITLE,a.fg,true,serif=true).apply{maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f))
            val full=s.done>=s.issues.size
            top.addView(if(full)a.line().apply{gravity=Gravity.CENTER_VERTICAL;addView(StatusIcon(a,"check",mint),LinearLayout.LayoutParams(a.d(13),a.d(13)).apply{marginEnd=a.d(4)});addView(label("дочитана",Type.SECONDARY,mint))}
                else label("${s.done} из ${s.issues.size}",Type.SECONDARY),LinearLayout.LayoutParams(-2,-2).apply{marginStart=a.d(10)})
            col.addView(top)
            val bar=object:View(a){val p=Paint(Paint.ANTI_ALIAS_FLAG);override fun onDraw(c:Canvas){val r=height/2f;p.color=quiet;c.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),r,r,p)
                p.color=if(full)mint else strong;c.drawRoundRect(0f,0f,width*s.done/max(1f,s.issues.size.toFloat()),height.toFloat(),r,r,p)}}
            col.addView(bar,LinearLayout.LayoutParams(-1,a.d(4)).apply{topMargin=a.d(8)})
            row.addView(col,LinearLayout.LayoutParams(0,-2,1f))
            row.contentDescription="${s.name}: прочитано ${s.done} из ${s.issues.size}"
            box.addView(row)}
        add(box)
    }
    /** «Вкус» of comics (approved): the favourite series, comics or manga, the pace. */
    private fun comicTaste(){
        val fav=more.favouriteSeries();val manga=more.mangaShare();val issue=more.issuePace();val page=more.pagePace()
        if(fav==null&&manga==null&&issue==null&&page==null)return
        val box=surface();box.addView(kicker("Вкус"))
        fav?.let{s->space(box,16);val row=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            row.addView(stack(s,40,60,10),LinearLayout.LayoutParams(a.d(64),a.d(66)).apply{marginEnd=a.d(16)})
            val t=a.column();t.addView(label("Любимая серия",Type.SECONDARY));t.addView(a.text(s.name,Type.H2,a.fg,true,serif=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,a.d(3),0,0)})
            val n=s.issues.count{Library.status(it)=="done"||it.optJSONObject("progress")?.optDouble("pct")?.let{p->p>0}==true}
            t.addView(label("$n ${issuesWord(n)}"+if(s.ms>=3_600_000L)", ${s.ms/3_600_000L} ч чтения" else if(s.ms>=60000L)", ${s.ms/60000L} мин чтения" else "",Type.SECONDARY).apply{setPadding(0,a.d(3),0,0)})
            row.addView(t,LinearLayout.LayoutParams(0,-2,1f));box.addView(row)}
        fun tag(row:FlowRow,name:String,figure:String,c:Int,warm:Boolean){
            val p=a.line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(a.d(12),a.d(7),a.d(12),a.d(7));background=pill(Ui.alpha(c,(if(warm)0x26 else 0x12)),14)}
            p.addView(View(a).apply{background=pill(if(warm)c else captionInk,4)},LinearLayout.LayoutParams(a.d(8),a.d(8)).apply{marginEnd=a.d(8)})
            p.addView(a.text(name,Type.SECONDARY,if(warm)a.fg else (Ui.ink2(light))).apply{maxLines=1},LinearLayout.LayoutParams(-2,-2,1f))
            p.addView(a.text(figure,Type.SECONDARY,a.muted).apply{maxLines=1;setPadding(a.d(12),0,0,0)})
            row.addView(p)}
        manga?.let{(c,m)->space(box,if(box.childCount>1)22 else 16);box.addView(label("Что читаешь",Type.SECONDARY));space(box,10)
            val row=FlowRow(a,a.d(8),a.d(8),stretch=true){false}
            val first=c>=m;tag(row,"Комиксы","$c%",orange,first);tag(row,"Манга","$m%",violet,!first)
            box.addView(row,LinearLayout.LayoutParams(-1,-2))}
        if(issue!=null||page!=null){space(box,if(box.childCount>1)22 else 16);box.addView(label("Темп",Type.SECONDARY));space(box,10)
            val tiles=a.line()
            fun tile(value:String,what:String){val t=a.column().apply{background=pill(quiet,14);setPadding(a.d(12),a.d(10),a.d(10),a.d(10))}
                t.addView(a.text(value,Type.TITLE,a.fg,true,serif=true).apply{maxLines=1});t.addView(label(what,Type.CAPTION).apply{maxLines=1;setPadding(0,a.d(3),0,0)})
                tiles.addView(t,LinearLayout.LayoutParams(0,-2,1f).apply{if(tiles.childCount>0)marginStart=a.d(8)})}
            issue?.let{tile(duration(it),"на выпуск")};page?.let{tile(pageTime(it),"на страницу")}
            box.addView(tiles,LinearLayout.LayoutParams(-1,-2))}
        box.contentDescription="Вкус"+(fav?.let{": любимая серия ${it.name}"}?:"")
        add(box)
    }
    /** «Рекорды» of comics: the series finished the fastest, the longest sitting, the most issues in a day. */
    private fun comicRecords(){
        val fast=more.fastestSeries();val sitting=more.longestSession();val day=more.bestIssueDay()
        if(fast==null&&sitting==null&&day==null)return
        val box=surface();box.addView(kicker("Рекорды"))
        // a long title takes two lines, never cut in the middle of the first; the quiet line under it says how long it took
        fun row(lead:View,title:String,value:String,side:String,sub:String=""){space(box,16)
            val r=a.line().apply{gravity=Gravity.CENTER_VERTICAL};r.addView(lead,LinearLayout.LayoutParams(a.d(44),a.d(44)).apply{marginEnd=a.d(14)})
            val t=a.column();t.addView(label(title,Type.SECONDARY));t.addView(a.text(value,Type.H2,a.fg,true,serif=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,a.d(3),0,0)})
            if(sub.isNotBlank())t.addView(label(sub,Type.SECONDARY).apply{setPadding(0,a.d(2),0,0)});r.addView(t,LinearLayout.LayoutParams(0,-2,1f))
            if(side.isNotBlank())r.addView(label(side,Type.SECONDARY).apply{gravity=Gravity.END},LinearLayout.LayoutParams(-2,-2).apply{marginStart=a.d(10)});box.addView(r)}
        fun tileOf(kind:String,c:Int)=RecordTile(a,kind,c)
        fast?.let{(s,days,ms)->row(tileOf("bolt",orange),"Быстрее всего дочитана серия","«${s.name}» за $days ${daysWordRu(days)}",if(ms>=3_600_000L)"${ms/3_600_000L} ч\nчтения" else "${ms/60000} мин\nчтения")}
        sitting?.let{(ms,at)->row(tileOf("hour",violet),"Самая долгая сессия",duration(ms),at?.let{dayMonth(it)}?:"")}
        day?.let{(n,at)->row(tileOf("pages",mint),"Больше всего за день","$n ${issuesWord(n)}",dayMonth(at))}
        box.contentDescription="Рекорды комиксов"
        add(box)
    }

    /** «Рекорды»: the fastest book, the longest sitting, the most pages in a day; one look for all three rows. */
    private fun records(){
        val fast=more.fastestBook();val sitting=more.longestSession();val day=more.bestDay()
        if(fast==null&&sitting==null&&day==null)return
        val box=surface();box.addView(kicker("Рекорды"))
        // a long title takes two lines, never cut in the middle of the first; the quiet line under it says how long it took
        fun row(lead:View,title:String,value:String,side:String,sub:String=""){space(box,16)
            val r=a.line().apply{gravity=Gravity.CENTER_VERTICAL};r.addView(lead,LinearLayout.LayoutParams(a.d(44),a.d(44)).apply{marginEnd=a.d(14)})
            val t=a.column();t.addView(label(title,Type.SECONDARY));t.addView(a.text(value,Type.H2,a.fg,true,serif=true).apply{maxLines=2;ellipsize=android.text.TextUtils.TruncateAt.END;setPadding(0,a.d(3),0,0)})
            if(sub.isNotBlank())t.addView(label(sub,Type.SECONDARY).apply{setPadding(0,a.d(2),0,0)});r.addView(t,LinearLayout.LayoutParams(0,-2,1f))
            if(side.isNotBlank())r.addView(label(side,Type.SECONDARY).apply{gravity=Gravity.END},LinearLayout.LayoutParams(-2,-2).apply{marginStart=a.d(10)});box.addView(r)}
        fun tileOf(kind:String,c:Int)=RecordTile(a,kind,c)
        fast?.let{(b,days,ms)->row(tileOf("bolt",orange),"Быстрее всего прочитана","«${b.str("title")}»",if(ms>=3_600_000L)"${ms/3_600_000L} ч\nчтения" else if(ms>=60000)"${ms/60000} мин\nчтения" else "","за $days ${daysWordRu(days)}")}
        sitting?.let{(ms,at)->row(tileOf("hour",violet),"Самая долгая сессия",duration(ms),at?.let{dayMonth(it)}?:"")}
        day?.let{(pages,at)->row(tileOf("pages",mint),"Больше всего за день","$pages ${pagesWord(pages)}",dayMonth(at))}
        box.contentDescription="Рекорды"
        add(box)
    }

    /** «Цель на год» (approved): the goal ring with the books done in its middle, beside it the hours read and the
     *  average rating as two tiles; the card (or its button) opens the whole year. */
    private fun books(){
        val box=surface(Palette.reached(light),.86f,.12f,.8f)
        a.goalCard=box
        val years=(model.finished.mapNotNull{it.date?.year}+today.year).distinct().sortedDescending().take(8)
        goalYear=today.year
        fun bind(){box.removeAllViews()
            val list=yearBooks(model,data,today.year);val target=model.target(today.year)
            val top=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            top.addView(kicker("Цель на год"),LinearLayout.LayoutParams(0,-2,1f))
            val expand=FrameLayout(a).apply{isClickable=true;contentDescription="Открыть цель на год";setOnClickListener{openRoad(box,years){bind()}}
                background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(Ui.fill(light))}
                addView(Glyph(a,"expand",a.fg),FrameLayout.LayoutParams(a.d(15),a.d(15),Gravity.CENTER));a.press(this)}
            top.addView(expand,LinearLayout.LayoutParams(a.d(34),a.d(34)).apply{marginStart=a.d(10)})
            box.addView(top)
            if(list.isEmpty()&&target<=0){space(box,16);box.addView(a.emptyGoal(today.year),LinearLayout.LayoutParams(-1,-2));return}
            val done=list.size;val ms=list.sumOf{it.ms};val hours=ms/3_600_000L
            val rated=list.map{Rating.halves(it.book)/2.0}.filter{it>0}
            val ringDp=minOf(144,(a.resources.configuration.screenWidthDp-40-36-18)*47/100);val ring=a.d(ringDp)
            val row=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            val dial=FrameLayout(a)
            dial.addView(GoalRingView(a,if(target>0)done.toFloat()/target else 1f),FrameLayout.LayoutParams(-1,-1))
            val mid=a.column().apply{gravity=Gravity.CENTER}
            mid.addView(a.text("$done",50f,a.fg,true,serif=true).apply{includeFontPadding=false;maxLines=1},LinearLayout.LayoutParams(-2,-2))
            mid.addView(a.text(if(target>0)"из $target" else booksWord(done),Type.BODY,Ui.ink2(light),true,serif=true).apply{includeFontPadding=false;maxLines=1;setPadding(0,a.d(4),0,0)},LinearLayout.LayoutParams(-2,-2))
            dial.addView(mid,FrameLayout.LayoutParams(-1,-1))
            row.addView(dial,LinearLayout.LayoutParams(ring,ring))
            val side=a.column()
            fun stat(icon:View,chip:Int,value:CharSequence){
                val t=a.line().apply{gravity=Gravity.CENTER_VERTICAL;background=pill(Ui.fill(light),18);setPadding(a.d(12),0,a.d(12),0)}
                t.addView(FrameLayout(a).apply{background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(chip)};addView(icon,FrameLayout.LayoutParams(a.d(18),a.d(18),Gravity.CENTER))},LinearLayout.LayoutParams(a.d(34),a.d(34)).apply{marginEnd=a.d(10)})
                t.addView(a.text("",Type.H2,a.fg,true,serif=true).apply{text=value;maxLines=1},LinearLayout.LayoutParams(0,-2,1f))
                side.addView(t,LinearLayout.LayoutParams(-1,a.d((ringDp-10)/2)).apply{if(side.childCount>0)topMargin=a.d(10)})}
            fun unit(main:String,tail:String)=android.text.SpannableStringBuilder(main).apply{val st=length;append(" $tail");setSpan(android.text.style.ForegroundColorSpan(Ui.ink2(light)),st,length,0);setSpan(android.text.style.AbsoluteSizeSpan(Type.SECONDARY.toInt(),true),st,length,0)}
            val gold=StarRow.starYellow(a);val green=Palette.reached(light)
            stat(ChipIcon(a,"hourglass",green,false),Ui.alpha(green,if(light)0x24 else 0x2e),if(hours>0)unit("$hours","ч") else unit("${ms/60_000L}","мин"))
            stat(ChipIcon(a,"star",gold,true),Ui.alpha(gold,0x33),if(rated.isEmpty())"—" else String.format(java.util.Locale("ru"),"%.1f",rated.average()))
            row.addView(side,LinearLayout.LayoutParams(0,-2,1f).apply{marginStart=a.d(18)})
            space(box,16);box.addView(row,LinearLayout.LayoutParams(-1,-2))
            box.isClickable=true;box.setOnClickListener{openRoad(box,years){bind()}}
            box.contentDescription="Цель на год: $done"+(if(target>0)" из $target" else "")+", за чтением ${if(hours>0)"$hours ч" else "${ms/60_000L} мин"}"+if(rated.isNotEmpty())", средняя оценка ${String.format(java.util.Locale("ru"),"%.1f",rated.average())}" else ""}
        bind();add(box)
    }
    /** «Тир-лист»: the year's ratings as five short rows of small covers; the card opens the whole list. */
    private fun tiers(){
        val ys=Tiers.years(model);if(ys.isEmpty())return
        TierBackdrop.prepare(a)
        val box=surface(StarRow.starYellow(a),.86f,.1f,.8f)
        fun bind(){box.removeAllViews()
            val y=if(today.year in ys)today.year else ys.first()
            val top=a.line().apply{gravity=Gravity.CENTER_VERTICAL}
            top.addView(kicker("Тир-лист"),LinearLayout.LayoutParams(0,-2,1f))
            // the same full-screen button as on «Цель на год»
            top.addView(FrameLayout(a).apply{isClickable=true;contentDescription="Открыть тир-лист";setOnClickListener{box.performClick()}
                background=GradientDrawable().apply{shape=GradientDrawable.OVAL;setColor(Ui.fill(light))}
                addView(Glyph(a,"expand",a.fg),FrameLayout.LayoutParams(a.d(15),a.d(15),Gravity.CENTER));a.press(this)},LinearLayout.LayoutParams(a.d(34),a.d(34)))
            box.addView(top);space(box,8)
            val list=Tiers.books(model,y)
            val fit=((a.resources.configuration.screenWidthDp-40-36-24-16)/48).coerceIn(3,8)
            // approved: only the tiers that have books (all five while nothing is rated yet)
            val any=list.any{Tiers.of(it) in 0..4}
            for(k in 0..4){val inTier=Tiers.sorted(list.filter{Tiers.of(it)==k});if(any&&inTier.isEmpty())continue
                val row=a.line().apply{gravity=Gravity.CENTER_VERTICAL;minimumHeight=a.d(72);clipChildren=false;clipToPadding=false}
                row.addView(TierLetter(a,k,24f,false),LinearLayout.LayoutParams(a.d(24),-2))
                // the covers as on the full-screen tier list: sharp and with a soft shadow
                inTier.take(fit).forEach{b->row.addView(CoverView(a,b,a.cover(b)),LinearLayout.LayoutParams(a.d(40),a.d(60)).apply{marginStart=a.d(if(row.childCount==1)16 else 8)})}
                box.addView(row,LinearLayout.LayoutParams(-1,a.d(72)))}
            box.contentDescription="Тир-лист за $y"}
        a.tierCard=box
        box.isClickable=true;box.setOnClickListener{if(a.tierList==null)TierListOverlay(a,model,if(today.year in ys)today.year else ys.first(),{a.tierCard?.takeIf{it.isAttachedToWindow}?:box}){bind()}.show()}
        a.press(box)
        bind();add(box)
    }
    /** The whole road of the year, opened out of the card; switching the year there switches it on the card too. */
    private fun openRoad(box:View,years:List<Int>,rebind:()->Unit){if(a.goalRoad!=null)return
        GoalRoadOverlay(a,model,data,goalYear,years,live,{a.goalCard?.takeIf{it.isAttachedToWindow}?:box}){y->goalYear=y;a.statisticsGoalYear=y;rebind()}.show()}
}

internal fun MainActivity.updateStatistics(change:(JSONObject)->Unit) {
    var fresh=JSONObject();work({library.db.runInTransaction{val meta=library.dao.meta("stats")?.let{JSONObject(it.json)} ?: JSONObject().put("id","stats");fresh=meta.optJSONObject("data") ?: JSONObject();change(fresh);meta.put("data",fresh);library.dao.putMeta(MetaRow("stats",meta.toString()))}}){if(profileOverlay!=null){profileStats=fresh;refreshProfile()};checkpointSoon()}
}
internal fun MainActivity.wheel(min:Int,max:Int,value:Int,description:String)=NumberPicker(if(android.os.Build.VERSION.SDK_INT<29 && light)android.view.ContextThemeWrapper(this,android.R.style.Theme_Material_Light)else this).apply {
    minValue=min;maxValue=max;this.value=value.coerceIn(min,max);wrapSelectorWheel=false
    descendantFocusability=NumberPicker.FOCUS_BLOCK_DESCENDANTS;contentDescription=description
    if(android.os.Build.VERSION.SDK_INT>=29)textColor=fg
    // Wheel-only input: let NumberPicker draw its selected row with the same paint as
    // adjacent rows. Its embedded, non-focusable EditText can clip the baseline in a sheet.
    for(i in 0 until childCount)(getChildAt(i) as? EditText)?.visibility=View.INVISIBLE
}
internal fun MainActivity.monthEditor(initial:YearMonth,today:LocalDate,onSave:(YearMonth)->Unit) {
    val box=column();val captions=line();listOf("Месяц","Год").forEach{captions.addView(text(it,Type.TEXT,muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(0,-2,1f))};box.addView(captions);val row=line();val month=wheel(1,12,initial.monthValue,"Месяц");val year=wheel(1900,today.year,initial.year,"Год");row.addView(month,LinearLayout.LayoutParams(0,d(144),1f));row.addView(year,LinearLayout.LayoutParams(0,d(144),1f));year.setOnValueChangedListener{_,_,y->month.maxValue=if(y==today.year)today.monthValue else 12};if(initial.year==today.year)month.maxValue=today.monthValue
    box.addView(row);dialog().setTitle("Месяц календаря").setView(box).setPositiveButton("Показать"){_,_->onSave(YearMonth.of(year.value,month.value))}.show()
}

/** Units next to the big numbers ("ч", "мин", "дней") are set in the interface sans, not in the numbers' serif. */
internal class SansSpan:android.text.style.MetricAffectingSpan(){
    override fun updateDrawState(tp:android.text.TextPaint){tp.typeface=PolkaFonts.sans(400)}
    override fun updateMeasureState(tp:android.text.TextPaint){tp.typeface=PolkaFonts.sans(400)}
}
