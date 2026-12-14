package app.polka.nativeapp

import android.content.Context
import android.graphics.*
import android.speech.tts.TextToSpeech
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.view.*
import android.widget.*
import org.json.*
import java.util.Locale
import kotlin.math.*

/** Where a word was met: the sentence around it and the book. */
internal data class WordSource(val sentence:String,val bookId:String,val title:String)

/** Marks a word the reader is learning; [MarkedTextView] draws a dotted line under it. */
internal class LearnMark(val id:String):android.text.style.CharacterStyle(){override fun updateDrawState(tp:android.text.TextPaint){}}

/** Reading text view that draws a thin dotted underline under words being learned. */
internal open class MarkedTextView(c:Context):TextView(c){
    private val dot=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onDraw(canvas:Canvas){
        super.onDraw(canvas)
        val l=layout?:return;val t=text as? Spanned?:return
        val marks=t.getSpans(0,t.length,LearnMark::class.java);if(marks.isEmpty())return
        val dp=resources.displayMetrics.density;dot.color=Ui.alpha(currentTextColor,0x8c)
        val step=3.4f*dp;val r=.9f*dp
        canvas.save();canvas.translate(compoundPaddingLeft.toFloat(),extendedPaddingTop.toFloat())
        for(m in marks){val s=t.getSpanStart(m);val e=t.getSpanEnd(m);if(s<0||e<=s)continue
            var line=l.getLineForOffset(s);val last=l.getLineForOffset(e-1)
            while(line<=last){val ls=maxOf(s,l.getLineStart(line));var le=minOf(e,l.getLineEnd(line))
                while(le>ls&&t[le-1].isWhitespace())le--
                if(le>ls){val x0=JustifiedGeometry.x(this,l,line,ls);val x1=JustifiedGeometry.x(this,l,line,le)
                    val y=l.getLineBaseline(line)+paint.descent()*.62f
                    val n=((x1-x0-2*r)/step).toInt().coerceAtLeast(0);val start=x0+((x1-x0)-n*step)/2f
                    for(i in 0..n)canvas.drawCircle(start+i*step,y,r,dot)}
                line++}}
        canvas.restore()
    }
}

/**
 * Words the reader learns (approved «Слова»). A word is saved with the sentence it was met in and climbs five steps:
 * new, recognised, recalled, written, known. Each step has its own exercise, from easy to hard (pick the meaning, pick
 * the word, write the word into the sentence); the app grades the answer itself (right or wrong, quick or slow) and
 * FSRS spaces the repetitions. Sentences from other books where the word turns up are collected on the way.
 */
internal object Words {
    private const val DAY=86_400_000L
    private const val DECAY=-0.5
    private const val FACTOR=19.0/81.0
    /** The share of words to be remembered when they come back: 95% (the FSRS default is 90%), so the words come back about twice as often. */
    private const val RETENTION=0.95
    private val GAP=(RETENTION.pow(1/DECAY)-1)/FACTOR
    /** Whole days until the next review of a word with stability [s]: never none, never more than half a year. */
    private fun days(s:Double)=(s*GAP).roundToLong().coerceIn(1L,180L)
    /** FSRS-4.5 default weights. */
    private val W=doubleArrayOf(0.4872,1.4003,3.7145,13.8206,5.1618,1.2298,0.8975,0.031,1.6474,0.1367,1.0461,2.1072,0.0793,0.3246,1.587,0.2272,2.8755)
    /** New words a day, so a lesson never drowns in them (from «Слова» in settings, 10 by default). */
    fun newPerDay(a:MainActivity)=a.prefs.optInt("wordsNew",10).coerceIn(1,50)
    /** «Ещё слова» at the end of a lesson: this many more new ones. */
    const val EXTRA=5
    fun waiting(a:MainActivity)=all(a).count{it.optInt("reps")==0}
    const val KNOWN=4

    fun list(a:MainActivity):JSONArray=a.prefs.optJSONArray("words")?:JSONArray().also{a.prefs.put("words",it)}
    fun all(a:MainActivity)=list(a).objects()
    fun find(a:MainActivity,key:String,lang:String)=all(a).firstOrNull{it.str("k")==key&&it.str("lang")==lang}
    fun byId(a:MainActivity,id:String)=all(a).firstOrNull{it.str("id")==id}
    /** 0 new, 1 recognised, 2 recalled, 3 written, 4 known (older words get their step from their history). */
    fun stage(w:JSONObject):Int{if(w.has("st"))return w.optInt("st").coerceIn(0,KNOWN)
        if(w.optInt("reps")==0)return 0;val s=w.optDouble("s",0.0);return when{s>=21->KNOWN;s>=4->2;else->1}}
    fun known(w:JSONObject)=stage(w)>=KNOWN
    /** The meaning learned; a name's opening «Грунгнир — …» loses the name (it would give the answer away). */
    fun meaning(w:JSONObject):String{val m=w.str("t").ifBlank{w.str("d")}
        val head=Regex("^(\\S+(?:[\\s\\u00a0]\\S+)?)[\\s\\u00a0]+[—–][\\s\\u00a0]+").find(m)?:return m
        return if(Dictionary.key(head.groupValues[1]).startsWith(Dictionary.key(w.str("w")).take(4)))m.substring(head.range.last+1) else m}
    /** A name (from the encyclopedia, or saved with a capital letter): it is only asked by its meaning. */
    fun isName(w:JSONObject)=w.str("src")=="wiki"||w.str("w").firstOrNull()?.isUpperCase()==true
    /** Where the word was met: (sentence, book id, book title), the first one first. */
    fun meetings(w:JSONObject):List<Triple<String,String,String>>{
        val m=w.optJSONArray("met")?.objects()?.map{Triple(it.str("s"),it.str("b"),it.str("t"))}?.filter{it.first.isNotBlank()}
        if(!m.isNullOrEmpty())return m
        return if(w.str("ctx").isNotBlank())listOf(Triple(w.str("ctx"),w.str("book"),w.str("title"))) else emptyList()}

    fun add(a:MainActivity,entry:JSONObject,surface:String,source:WordSource?,forms:List<String>):JSONObject{
        val lemma=entry.optString("w").ifBlank{surface};val lang=entry.optString("lang","ru")
        find(a,Dictionary.key(lemma),lang)?.let{return it}
        val tr=entry.optJSONArray("t");val senses=entry.optJSONArray("s")
        val w=JSONObject().put("id",uid()).put("w",lemma).put("k",Dictionary.key(lemma)).put("lang",lang)
            .put("t",if(tr==null)"" else (0 until tr.length()).joinToString(", "){tr.getString(it)})
            .put("d",senses?.optJSONArray(0)?.optString(0)?:"").put("p",entry.optString("p")).put("i",entry.optString("i"))
            .put("surf",surface).put("ctx",source?.sentence?:"").put("book",source?.bookId?:"").put("title",source?.title?:"")
            .put("met",JSONArray().apply{if(source!=null&&source.sentence.isNotBlank())put(JSONObject().put("s",source.sentence).put("b",source.bookId).put("t",source.title))})
            .put("forms",JSONArray((forms+Dictionary.key(lemma)+Dictionary.key(surface)).filter{it.isNotBlank()}.distinct())).put("src",entry.optString("src"))
            .put("added",System.currentTimeMillis()).put("due",System.currentTimeMillis()).put("reps",0).put("lapses",0).put("st",0)
        list(a).put(w);a.savePreferences();return w
    }
    fun setForms(a:MainActivity,id:String,forms:List<String>){val w=byId(a,id)?:return
        val have=w.optJSONArray("forms")?.let{f->(0 until f.length()).map{f.getString(it)}}?:emptyList()
        w.put("forms",JSONArray((have+forms).filter{it.isNotBlank()}.distinct()));a.savePreferences()}
    fun remove(a:MainActivity,id:String){a.prefs.put("words",JSONArray(all(a).filterNot{it.str("id")==id}));a.savePreferences()}
    /** The forms of a name the dictionary does not know: the usual Russian case endings (or the English plural). */
    fun nameForms(word:String):List<String>{val k=Dictionary.key(word);if(k.length<3)return listOf(k)
        if(k.none{it in 'а'..'я'})return listOf(k,k+"s",k+"'s",k+"’s")
        val out=mutableListOf(k);val last=k.last();val stem=k.dropLast(1)
        when{last=='а'||last=='я'->listOf("а","ы","и","е","у","ю","ой","ей","ою","ею").forEach{out+=stem+it}
            last=='й'||last=='ь'->listOf("я","ю","ем","ём","е","и","ей").forEach{out+=stem+it}
            last=='о'||last=='е'->listOf("а","у","ом","е").forEach{out+=stem+it}
            last in "бвгджзклмнпрстфхцчшщ"->listOf("а","у","ом","ем","е","ы","и","ов","ам","ами","ах").forEach{out+=k+it}}
        return out.distinct()}

    private fun initD(g:Int)=(W[4]-exp(W[5]*(g-1))+1).coerceIn(1.0,10.0)
    private class Step(val s:Double,val d:Double)
    /** The memory after answer [g] (1 wrong, 2 hard, 3 good, 4 easy): FSRS, nothing is stored here. */
    private fun step(w:JSONObject,g:Int,now:Long):Step{
        if(w.optInt("reps")==0||!w.has("s"))return Step(W[g-1],initD(g))
        val s0=w.optDouble("s",W[2]).coerceAtLeast(.1);val d0=w.optDouble("dif",5.0)
        val elapsed=max(0.0,(now-w.optLong("last",now))/DAY.toDouble())
        val r=(1+FACTOR*elapsed/s0).pow(DECAY)
        val d=(W[7]*initD(4)+(1-W[7])*(d0-W[6]*(g-3))).coerceIn(1.0,10.0)
        val s=if(g>1)s0*(exp(W[8])*(11-d0)*s0.pow(-W[9])*(exp(W[10]*(1-r))-1)*(if(g==2)W[15] else 1.0)*(if(g==4)W[16] else 1.0)+1)
              else min(s0,W[11]*d0.pow(-W[12])*((s0+1).pow(W[13])-1)*exp(W[14]*(1-r)))
        return Step(s,d)}
    /** In how many days the word would come back after answer [g] (a wrong one: in ten minutes). */
    fun preview(w:JSONObject,g:Int,now:Long=System.currentTimeMillis()):Double=if(g==1)10.0/1440 else days(step(w,g,now).s).toDouble()
    /** One answer, graded: 1 wrong, 2 right but hard (slow, a hint, a typo), 3 right, 4 right at once. */
    fun grade(a:MainActivity,w:JSONObject,g:Int,now:Long=System.currentTimeMillis()){
        val n=step(w,g,now);val s=n.s;val d=n.d
        if(w.optInt("reps")==0)w.put("first",now)
        w.put("s",s).put("dif",d).put("last",now).put("reps",w.optInt("reps")+1)
        if(g==1){w.put("lapses",w.optInt("lapses")+1);if(w.optInt("lapses")>=6)w.put("leech",true)}
        // a step up for a right answer (the last step only once the word holds for three weeks), a step down for a wrong one
        val st=stage(w);w.put("st",if(g>1)(st+1).coerceAtMost(if(s>=21)KNOWN else KNOWN-1) else (st-1).coerceAtLeast(1))
        w.put("due",if(g>1)now+days(s)*DAY else now+10*60_000L)
        a.savePreferences()
    }

    /** Today's lesson: the words due now and a few new ones, the new ones spread among the others. */
    fun lesson(a:MainActivity,now:Long=System.currentTimeMillis(),extra:Boolean=false):List<JSONObject>{val words=all(a)
        val due=words.filter{it.optInt("reps")>0&&it.optLong("due")<=now}.sortedBy{it.optLong("due")}
        val today=java.time.LocalDate.now().atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
        val left=if(extra)EXTRA else (newPerDay(a)-words.count{it.optLong("first")>=today}).coerceAtLeast(0)
        val fresh=words.filter{it.optInt("reps")==0}.sortedBy{it.optLong("added")}.take(left)
        val out=ArrayList<JSONObject>();val q=ArrayDeque(fresh);due.forEachIndexed{i,w->out+=w;if(i%3==2)q.removeFirstOrNull()?.let{out+=it}};out+=q;return out}

    /** Form key → word id, for underlining in the book text. */
    fun index(a:MainActivity):Map<String,String>{val m=HashMap<String,String>()
        all(a).forEach{w->val id=w.str("id");w.optJSONArray("forms")?.let{f->for(i in 0 until f.length())m[f.getString(i)]=id};m[w.str("k")]=id};return m}
    private val token=Regex("[\\p{L}\\u0301\\u0300'’-]+")
    /** Underlines the words being learned; returns, for each of them, the sentence it first turns up in. */
    fun mark(text:SpannableStringBuilder,index:Map<String,String>):Map<String,String>{
        if(index.isEmpty())return emptyMap();val met=HashMap<String,String>()
        for(m in token.findAll(text)){var s=m.range.first;var e=m.range.last+1
            while(e>s&&(text[e-1]=='-'||text[e-1]=='\''||text[e-1]=='’'))e--;while(s<e&&(text[s]=='-'||text[s]=='\''||text[s]=='’'))s++
            if(e<=s)continue
            val id=index[Dictionary.key(text.substring(s,e))]?:continue
            text.setSpan(LearnMark(id),s,e,Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            if(id !in met)met[id]=sentence(text,s,e)}
        return met
    }
    /** A word met again in a book: its sentence joins the ones the exercises take turns with (two a book, six in all). */
    fun meet(a:MainActivity,met:Map<String,String>,bookId:String,title:String){var changed=false
        for((id,sentence) in met){val w=byId(a,id)?:continue;if(sentence.length<20)continue
            val have=meetings(w);val norm=sentence.replace(Regex("\\s+")," ").trim()
            if(have.size>=6||have.any{it.first.replace(Regex("\\s+")," ").trim()==norm}||have.count{it.second==bookId}>=2)continue
            val arr=w.optJSONArray("met")?:JSONArray().also{arr->have.forEach{arr.put(JSONObject().put("s",it.first).put("b",it.second).put("t",it.third))};w.put("met",arr)}
            arr.put(JSONObject().put("s",norm).put("b",bookId).put("t",title));changed=true}
        if(changed)a.savePreferences()}
    /** The sentence around a selection, short enough for a card. */
    fun sentence(full:CharSequence,start:Int,end:Int):String{
        if(full.isEmpty())return ""
        val stops=".!?…\n"
        var s=start.coerceIn(0,full.length);var e=end.coerceIn(s,full.length)
        var n=0;while(s>0&&n<220&&full[s-1] !in stops){s--;n++}
        n=0;while(e<full.length&&n<220&&full[e] !in stops){e++;n++};if(e<full.length&&full[e]!='\n')e++
        var out=full.subSequence(s,e).toString().replace(' ',' ').replace(Regex("\\s+")," ").trim().trimStart('—','–','-',' ')
        if(out.length>240){val mid=(start-s).coerceIn(0,out.length);val from=(mid-110).coerceAtLeast(0);out=(if(from>0)"…" else "")+out.substring(from,(from+220).coerceAtMost(out.length)).trim()+"…"}
        return out
    }
    private var tts:TextToSpeech?=null;private var ttsReady=false
    fun speak(c:Context,text:String,lang:String){
        val go={tts?.language=Locale(lang);tts?.speak(text.replace("́",""),TextToSpeech.QUEUE_FLUSH,null,"w")}
        if(tts==null)tts=TextToSpeech(c.applicationContext){if(it==TextToSpeech.SUCCESS){ttsReady=true;go()}} else if(ttsReady)go()
    }
    /** Where in [sentence] the word stands (any of its forms). */
    fun spot(w:JSONObject,sentence:String):IntRange?{
        val forms=(w.optJSONArray("forms")?.let{f->(0 until f.length()).map{f.getString(it)}}?:emptyList()).toSet()+w.str("k")
        return token.findAll(sentence).firstOrNull{Dictionary.key(it.value.trim('-','\'','’')) in forms}?.range}
    /** The sentence with the word in bold. */
    fun context(a:MainActivity,w:JSONObject,sentence:String,size:Float,color:Int,strong:Int):TextView{
        val sb=SpannableStringBuilder(sentence)
        spot(w,sentence)?.let{r->sb.setSpan(android.text.style.ForegroundColorSpan(strong),r.first,r.last+1,0);sb.setSpan(TypefaceSpanCompat(PolkaFonts.literata(a,true)),r.first,r.last+1,0)}
        return TextView(a).apply{text=sb;textSize=size;setTextColor(color);typeface=PolkaFonts.literata(a);cssLeading(1.5f)}
    }
    /** A meaning as a choice shows it: without the labels in front («спец.», «перен., книжн.»), which give a choice away. */
    fun plain(m:String)=m.replace(Regex("^(?:\\(?[а-яёa-z]{2,10}\\.\\)?,?\\s+)+"),"").trim().replaceFirstChar{it.lowercaseChar()}
    /** A meaning that only points elsewhere says nothing as a wrong choice. */
    fun vague(m:String)=Regex("^(?:действие|свойство|состояние|качество|результат|процесс) (?:по (?:значению|знач\\.)|по гл|по прил)|^то же,? что|^форма |^(?:мн|ед)\\. ч|^(?:прич|деепр|уменьш|ласк|увелич)\\.|^plural of|^past (?:tense|participle) of|^alternative (?:form|spelling) of|^see ").containsMatchIn(m.lowercase())
    private fun pos(p:String)=p.lowercase().split(Regex("[\\s,.;()]+")).firstOrNull{it.isNotBlank()}.orEmpty()
    private val stems=Regex("[\\p{L}]{5,}")
    /**
     * The wrong choices for [w]: as alike to the right one as can be found, so knowing the word is what answers it.
     * Only from the dictionary, never another word being learned (one's own words must not stand for each other's
     * wrong answers): the same part of speech, a meaning (or a word) of about the same length, meanings sharing words
     * with the right one. A name is picked by its meaning only: among plain words its capital letter would show.
     * [pool] is a sample of the dictionary taken for the lesson.
     */
    fun choices(a:MainActivity,w:JSONObject,words:Boolean,pool:List<Triple<String,String,String>>,n:Int=3):List<String>{
        val name=isName(w);val myPos=pos(w.str("p"))
        val right=if(words)w.str("w") else plain(meaning(w));if(right.isBlank())return emptyList()
        val rightStems=stems.findAll(right.lowercase()).map{it.value.take(5)}.toSet()
        if(name&&words)return emptyList()
        val learned=all(a).map{it.str("k")}.toSet()
        data class C(val word:String,val meaning:String,val pos:String)
        val cands=pool.map{C(it.first,it.second,pos(it.third))}.filter{c->Dictionary.key(c.word) !in learned}.filter{c->val v=if(words)c.word else c.meaning
            v.isNotBlank()&&v!=right&&v.length<=120&&!v.contains(w.str("w"),true)&&!(!words&&vague(v))}
        val rnd=java.util.Random()
        fun close(x:Int,y:Int)=1.0-kotlin.math.abs(x-y).toDouble()/maxOf(x,y,1)
        val scored=cands.map{c->var sc=rnd.nextDouble()
            sc+=when{myPos.isBlank()||c.pos.isBlank()->0.0;c.pos==myPos->3.0;else->-4.0}
            if(words){sc+=close(c.word.length,right.length)*3;if(c.word.firstOrNull()==right.firstOrNull())sc+=1.5;if(c.word.takeLast(2)==right.takeLast(2))sc+=1.5}
            else{sc+=close(c.meaning.length,right.length)*3;sc+=stems.findAll(c.meaning.lowercase()).map{it.value.take(5)}.toSet().count{it in rightStems}*2.5
                if(c.meaning.contains(',')==right.contains(','))sc+=.5}
            (if(words)c.word else c.meaning) to sc}
        return scored.sortedByDescending{it.second}.map{it.first}.distinct().take(n)}
}

internal class TypefaceSpanCompat(private val face:Typeface):android.text.style.MetricAffectingSpan(){
    override fun updateDrawState(tp:android.text.TextPaint){tp.typeface=face}
    override fun updateMeasureState(tp:android.text.TextPaint){tp.typeface=face}
}

private fun MainActivity.plainButton(kind:String,desc:String,fn:()->Unit)=FrameLayout(this).apply{
    isClickable=true;contentDescription=desc;press(this);setOnClickListener{fn()}
    addView(LineIcon(this@plainButton,kind,fg).apply{this.size=20f},FrameLayout.LayoutParams(-1,-1))}
private val MainActivity.mint get()=Palette.right(light)
private val MainActivity.rose get()=Palette.wrong(light)

/** Five dots: the word's step. */
internal class StageDots(private val a:MainActivity,var stage:Int):View(a){
    private val p=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun onMeasure(w:Int,h:Int)=setMeasuredDimension(a.d(46),a.d(8))
    override fun onDraw(c:Canvas){val d=a.d(6).toFloat();val gap=a.d(4).toFloat();val y=height/2f
        for(i in 0 until 5){p.color=if(i<stage)a.fg else Ui.alpha(a.fg,0x29);c.drawCircle(d/2+i*(d+gap),y,d/2,p)}}
}

/** The «Слова» tab (approved): today's lesson in one plaque, then every word as a plain row; the known ones quieter. */
fun MainActivity.wordsPage(){
    val words=Words.all(this)
    if(words.isEmpty()){space(page,96);page.addView(emptyView("words","Нет слов","Выделите слово в книге, откройте «Словарь» и нажмите «Учить слово»."),LinearLayout.LayoutParams(-1,-2));return}
    val today=Words.lesson(this).size
    val card=line().apply{floatCard(this,24);gravity=Gravity.CENTER_VERTICAL;setPadding(d(18),d(14),d(14),d(14))}
    card.addView(TextView(this).apply{val sb=SpannableStringBuilder(if(today>0)"$today" else "Всё повторено")
        if(today>0){val st=sb.length;sb.append(" на сегодня");sb.setSpan(android.text.style.AbsoluteSizeSpan(Type.TEXT.toInt(),true),st,sb.length,0);sb.setSpan(android.text.style.ForegroundColorSpan(muted),st,sb.length,0);sb.setSpan(TypefaceSpanCompat(PolkaFonts.sans(400)),st,sb.length,0)}
        text=sb;textSize=if(today>0)Type.LARGE else Type.TITLE;setTextColor(fg);typeface=PolkaFonts.serif(this@wordsPage,true);includeFontPadding=false},LinearLayout.LayoutParams(0,-2,1f))
    val more=today==0&&Words.waiting(this)>0
    if(today>0||more)card.addView(text(if(more)"Ещё слова" else "Начать",Type.TEXT,bg,true).apply{gravity=Gravity.CENTER;setPadding(d(24),0,d(24),0);background=shape(fg,Radius.R24);isClickable=true;press(this);setOnClickListener{WordLesson(this@wordsPage,more).start()}},LinearLayout.LayoutParams(-2,d(48)))
    card.minimumHeight=d(76);page.addView(card,LinearLayout.LayoutParams(-1,-2));space(page,10)
    val learning=words.filterNot{Words.known(it)}.sortedByDescending{it.optLong("added")};val known=words.filter{Words.known(it)}.sortedByDescending{it.optLong("added")}
    val all=learning+known
    all.forEachIndexed{i,w->page.addView(wordRow(w,i<all.size-1))}
}

private fun MainActivity.wordRow(w:JSONObject,rule:Boolean):View{
    val row=column().apply{setPadding(d(4),d(13),d(4),d(13));isClickable=true;press(this);if(Words.known(w))alpha=.5f
        contentDescription=w.str("w")+", "+Words.meaning(w);setOnClickListener{openWord(w)}}
    row.addView(TextView(this).apply{text=if(w.optBoolean("leech")&&!Words.known(w))SpannableStringBuilder(w.str("w")).apply{val st=length;append("  трудное");setSpan(android.text.style.AbsoluteSizeSpan(Type.SECONDARY.toInt(),true),st,length,0);setSpan(android.text.style.ForegroundColorSpan(muted),st,length,0)} else w.str("w");textSize=Type.H2;setTextColor(fg);typeface=PolkaFonts.literata(this@wordRow,true)})
    Words.meaning(w).takeIf{it.isNotBlank()}?.let{row.addView(TextView(this).apply{text=it;textSize=Type.TEXT;setTextColor(muted);typeface=PolkaFonts.literata(this@wordRow);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(2)})}
    // removing is a long press and asks first: one tap must never lose a word
    row.isLongClickable=true;row.setOnLongClickListener{row.haptic(this,Haptic.LONG)
        confirm("Удалить «${w.str("w")}»?","Слово пропадёт из изучения вместе с историей повторений."){Words.remove(this,w.str("id"));renderLibraryResults()};true}
    val box=column();box.addView(row)
    if(rule)box.addView(View(this).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(-1,1))
    return box
}

/** A word's own page, one level in (see Depth): the word, its meaning, its step and when it comes back, and the
 *  sentences from the books it was met in. */
internal fun MainActivity.openWord(w:JSONObject){wordPage?.let{return}
    val scroll=ScrollView(this).apply{isFillViewport=true;clipToPadding=false;isVerticalScrollBarEnabled=false;setBackgroundColor(bg);elevation=d(24).toFloat();isClickable=true}
    val content=column();scroll.addView(content)
    followInsets(content){i->content.setPadding(d(20)+i.left,i.top+d(8),d(20)+i.right,d(32)+i.bottom)}
    root.addView(scroll,FrameLayout.LayoutParams(-1,-1));wordPage=scroll
    val head=line()
    head.addView(backButton("Назад"){closeWord()},LinearLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH)))
    head.addView(View(this),LinearLayout.LayoutParams(0,1,1f))
    head.addView(plainButton("speaker","Произнести"){Words.speak(this,w.str("w"),w.str("lang"))},LinearLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH)))
    content.addView(head,LinearLayout.LayoutParams(-1,d(52)))
    content.addView(TextView(this).apply{text=w.str("w");textSize=Type.LARGE;setTextColor(fg);typeface=PolkaFonts.literata(this@openWord,true)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(18)})
    Words.meaning(w).takeIf{it.isNotBlank()}?.let{content.addView(TextView(this).apply{text=it;textSize=Type.TITLE;setTextColor(fg);typeface=PolkaFonts.literata(this@openWord);cssLeading(1.5f)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(8)})}
    val st=line();st.addView(StageDots(this,Words.stage(w)))
    val due=w.optLong("due");val days=((due-System.currentTimeMillis())/86_400_000L).toInt()
    val when_=when{w.optInt("reps")==0->"новое";days<=0->"повторение сегодня";days==1->"повторение завтра";else->"повторение через $days ${daysWordRu(days)}"}
    st.addView(text(when_,Type.SECONDARY,muted).apply{setPadding(d(10),0,0,0)})
    content.addView(st,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(16)})
    val list=column();Words.meetings(w).forEach{(s,_,title)->
        list.addView(View(this).apply{setBackgroundColor(Ui.line(light))},LinearLayout.LayoutParams(-1,1))
        val c=column().apply{setPadding(0,d(14),0,d(14))}
        c.addView(Words.context(this,w,s,Type.BODY,muted,fg))
        if(title.isNotBlank())c.addView(text(title,Type.SECONDARY,muted),LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(6)})
        list.addView(c)}
    content.addView(list,LinearLayout.LayoutParams(-1,-2).apply{topMargin=d(30)})
    Depth(this,scroll).enter()
}
internal fun MainActivity.closeWord(){val page=wordPage?:return;wordPage=null;Depth(this,page).leave{root.removeView(page)}}

/**
 * A lesson: one exercise at a time under a thin progress line.
 *  - A new word is shown whole first (the word, how it sounds, its meaning, a sentence), then asked twice in the same
 *    lesson: pick its meaning, then write it. Only when it has been recalled does it go to the schedule.
 *  - A word that comes back is recalled: «Показать ответ» and an honest grade (Снова, Трудно, Хорошо, Легко) with the
 *    day it would return, or, from the third step, written into the sentence.
 *  Every exercise has «Не помню» (a guess spoils the schedule); writing has a hint and forgives one wrong letter.
 *  A word got wrong comes back a few cards later, not at the end.
 */
internal class WordLesson(private val a:MainActivity,private val extra:Boolean=false){
    private enum class Kind{TEACH,STEP1,STEP2,REVIEW}
    private class Card(val w:JSONObject,val kind:Kind)
    private val errors=HashMap<String,Int>();private var hinted=false
    /** A sample of the dictionary per language, taken once for the lesson: the wrong choices come from it. */
    private val pools=HashMap<String,List<Triple<String,String,String>>>()
    private val queue=ArrayDeque<Card>();private val tried=HashSet<String>();private val misses=HashMap<String,Int>()
    private val learned=HashSet<String>();private var total=0;private var done=0
    private var dialog:android.app.Dialog?=null
    private lateinit var root:FrameLayout;private lateinit var col:LinearLayout;private lateinit var stage:FrameLayout;private lateinit var bar:Progress;private lateinit var next:TextView;private lateinit var grades:LinearLayout
    private var shownAt=0L;private var answered=false
    private val reduced get()=a.reducedMotion
    private val handler=android.os.Handler(android.os.Looper.getMainLooper())

    private inner class Progress:View(a){
        private var v=0f;private var anim:android.animation.ValueAnimator?=null
        fun set(x:Float){anim?.cancel();if(reduced||width==0){v=x;invalidate();return}
            anim=android.animation.ValueAnimator.ofFloat(v,x).apply{duration=MotionSpec.SWITCH;interpolator=MotionSpec.move;addUpdateListener{v=it.animatedValue as Float;invalidate()};start()}}
        private val p=Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c:Canvas){val r=height/2f;p.color=Ui.alpha(a.fg,0x1a);c.drawRoundRect(0f,0f,width.toFloat(),height.toFloat(),r,r,p);p.color=a.fg;if(v>0f)c.drawRoundRect(0f,0f,max(height.toFloat(),width*v),height.toFloat(),r,r,p)}}

    fun start(){
        queue.clear();Words.lesson(a,extra=extra).forEach{queue.add(Card(it,if(it.optInt("reps")==0)Kind.TEACH else Kind.REVIEW))};total=queue.size;done=0;if(total==0)return
        val dlg=android.app.Dialog(a,R.style.PolkaSheetTheme);dialog=dlg
        root=FrameLayout(a).apply{setBackgroundColor(a.bg)}
        col=a.column()
        val top=a.line()
        top.addView(a.leadButton(true,a.fg){close()},LinearLayout.LayoutParams(a.d(Size.TOUCH),a.d(Size.TOUCH)))
        bar=Progress();top.addView(bar,LinearLayout.LayoutParams(0,a.d(4),1f).apply{marginStart=a.d(6);marginEnd=a.d(6)})
        col.addView(top,LinearLayout.LayoutParams(-1,a.d(Size.HEADER)))
        stage=FrameLayout(a);col.addView(stage,LinearLayout.LayoutParams(-1,0,1f))
        next=a.text("Дальше",Type.BODY,a.bg,true).apply{gravity=Gravity.CENTER;background=a.shape(a.fg,Radius.R28);isClickable=true;a.press(this);visibility=View.GONE;setOnClickListener{advance()}}
        col.addView(next,LinearLayout.LayoutParams(-1,a.d(52)).apply{topMargin=a.d(12)})
        grades=a.line();grades.visibility=View.GONE;col.addView(grades,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(12)})
        root.addView(col,FrameLayout.LayoutParams(-1,-1));dlg.setContentView(root)
        dlg.window?.let{w->w.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0));w.setLayout(-1,-1);w.setWindowAnimations(0);ReaderWindow.configure(w,false,a.bg)
            w.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)
            if(android.os.Build.VERSION.SDK_INT>=30)w.attributes=w.attributes.apply{setFitInsetsTypes(0);setFitInsetsSides(0)}}
        SafeArea.bind(root){i->val s=SafeArea.content(i,true);col.setPadding(a.d(18)+s.left,a.d(8)+s.top,a.d(18)+s.right,a.d(20)+s.bottom)}
        dlg.setOnKeyListener{_,c,e->if(c==KeyEvent.KEYCODE_BACK&&e.action==KeyEvent.ACTION_UP){close();true}else false}
        dlg.show()
        // the lesson rises over the app like a sheet (see MotionSpec)
        if(!reduced){root.translationY=a.resources.displayMetrics.heightPixels.toFloat();root.animate().translationY(0f).setDuration(MotionSpec.SHEET_IN).setInterpolator(MotionSpec.enter).start()}
        val langs=queue.map{it.w.str("lang")}.toSet()
        // the first exercise always comes, even when the sample fails
        Thread{langs.forEach{l->pools[l]=try{Dictionary.sample(a,l,900)}catch(_:Throwable){emptyList()}};root.post{if(dialog!=null)ask(true)}}.start()
    }
    private fun close(){val d=dialog?:return;dialog=null;handler.removeCallbacksAndMessages(null);hideKeyboard()
        val end={d.dismiss();if(a.tab=="words")a.renderLibraryResults()}
        if(reduced)end() else root.animate().translationY(root.height.toFloat()).setDuration(MotionSpec.SHEET_OUT).setInterpolator(MotionSpec.exit).withEndAction{end()}.start()}
    private fun hideKeyboard(){(a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).hideSoftInputFromWindow(root.windowToken,0)}

    private fun put(card:Card,at:Int){queue.add(at.coerceAtMost(queue.size),card)}

    /** The exercise for the card on top. */
    private fun ask(first:Boolean){
        val card=queue.firstOrNull();if(card==null){finish();return}
        val w=card.w
        bar.set(done.toFloat()/total);answered=false;hinted=false;next.visibility=View.GONE;grades.visibility=View.GONE
        val view=when(card.kind){
            Kind.TEACH->teach(card)
            Kind.STEP1->{val c=Words.choices(a,w,false,pools[w.str("lang")]?:emptyList());if(c.size>=2)choose(card,c) else recall(card)}
            Kind.STEP2->if(Words.isName(w))recall(card) else write(card)
            Kind.REVIEW->if(Words.stage(w)>=3&&!Words.isName(w))write(card) else recall(card)}
        val old=if(stage.childCount>0)stage.getChildAt(0) else null
        stage.addView(view,FrameLayout.LayoutParams(-1,-1))
        if(old!=null){if(reduced)stage.removeView(old) else old.animate().alpha(0f).translationX(-a.d(MotionSpec.TAB_SHIFT).toFloat()).setDuration(MotionSpec.TAB_OUT).setInterpolator(MotionSpec.exit).withEndAction{stage.removeView(old)}.start()}
        if(!reduced&&!first){view.alpha=0f;view.translationX=a.d(MotionSpec.TAB_SHIFT).toFloat();view.animate().alpha(1f).translationX(0f).setStartDelay(MotionSpec.TAB_IN_DELAY).setDuration(MotionSpec.TAB_IN).setInterpolator(MotionSpec.enter).start()}
        shownAt=android.os.SystemClock.uptimeMillis()
    }
    /** The sentences the word was met in take turns: another one for each exercise. */
    private fun sentenceOf(card:Card):String?{val m=Words.meetings(card.w);return if(m.isEmpty())null else m[(card.w.optInt("reps")+done+card.kind.ordinal+(errors[card.w.str("id")]?:0))%m.size].first}
    private fun center(c:LinearLayout,v:View,top:Int,side:Int=6)=c.addView(v,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(top);leftMargin=a.d(side);rightMargin=a.d(side)})
    private fun wordTitle(w:JSONObject)=TextView(a).apply{text=w.str("w");textSize=Type.NUMBER;setTextColor(a.fg);typeface=PolkaFonts.literata(a,true);gravity=Gravity.CENTER}
    private fun speaker(w:JSONObject)=FrameLayout(a).apply{isClickable=true;contentDescription="Произнести";a.press(this);setOnClickListener{Words.speak(a,w.str("w"),w.str("lang"))}
        background=GradientDrawableCompat.box(a,Ui.alpha(a.fg,0x12),Ui.alpha(a.fg,0x00),24);addView(LineIcon(a,"speaker",a.fg).apply{size=20f},FrameLayout.LayoutParams(a.d(22),a.d(22),Gravity.CENTER))}
    private fun scroll(c:View)=ScrollView(a).apply{isVerticalScrollBarEnabled=false;addView(c)}
    private fun interval(d:Double)=when{d<1.0->"10 мин";d<30->"${d.roundToInt()} ${daysWordRu(d.roundToInt())}";d<365->"${(d/30).roundToInt()} мес.";else->"${(d/365).roundToInt()} г."}

    /** A new word, shown whole before it is asked. */
    private fun teach(card:Card):View{val w=card.w
        val c=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(0,a.d(22),0,0)}
        center(c,a.text("Новое слово",Type.SECONDARY,a.mint,true).apply{gravity=Gravity.CENTER},0)
        center(c,wordTitle(w),12)
        listOf(w.str("p"),w.str("i")).filter{it.isNotBlank()}.joinToString("  ").takeIf{it.isNotBlank()}?.let{center(c,a.text(it,Type.TEXT,a.muted).apply{gravity=Gravity.CENTER},8)}
        c.addView(speaker(w),LinearLayout.LayoutParams(a.d(48),a.d(48)).apply{topMargin=a.d(14);gravity=Gravity.CENTER_HORIZONTAL})
        center(c,TextView(a).apply{text=Words.meaning(w);textSize=Type.TITLE;setTextColor(a.fg);typeface=PolkaFonts.literata(a);gravity=Gravity.CENTER;cssLeading(1.4f)},24)
        sentenceOf(card)?.let{s->val box=a.column().apply{background=a.shape(Ui.card(a.light),Radius.R20);setPadding(a.d(16),a.d(14),a.d(16),a.d(14))}
            box.addView(Words.context(a,w,s,Type.BODY,a.muted,a.fg))
            center(c,box,26,0)}
        if(w.str("lang")!="ru")Words.speak(a,w.str("w"),w.str("lang"))
        showNext("Запомнил"){queue.removeFirst();put(Card(w,Kind.STEP1),2);ask(false)}
        return scroll(c)}

    /** Recall: the word and its sentence, then the answer, then an honest grade. */
    private fun recall(card:Card):View{val w=card.w
        val c=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(0,a.d(30),0,0)}
        center(c,wordTitle(w),0)
        w.str("p").takeIf{it.isNotBlank()}?.let{center(c,a.text(it,Type.TEXT,a.muted).apply{gravity=Gravity.CENTER},8)}
        c.addView(speaker(w),LinearLayout.LayoutParams(a.d(48),a.d(48)).apply{topMargin=a.d(12);gravity=Gravity.CENTER_HORIZONTAL})
        sentenceOf(card)?.let{s->center(c,Words.context(a,w,s,Type.BODY,a.muted,a.fg).apply{gravity=Gravity.CENTER},18)}
        val ans=TextView(a).apply{text=Words.meaning(w);textSize=Type.TITLE;setTextColor(a.fg);typeface=PolkaFonts.literata(a,true);gravity=Gravity.CENTER;cssLeading(1.4f);visibility=View.GONE}
        center(c,ans,30)
        showNext("Показать ответ"){ans.visibility=View.VISIBLE;if(!reduced){ans.alpha=0f;ans.animate().alpha(1f).setDuration(MotionSpec.ASK_IN).start()};next.visibility=View.GONE;showGrades(card)}
        return scroll(c)}
    /** Снова, Трудно, Хорошо, Легко, each with the day the word would come back (not for a word still being learned). */
    private fun showGrades(card:Card){grades.removeAllViews()
        listOf(1 to "Снова",2 to "Трудно",3 to "Хорошо",4 to "Легко").forEachIndexed{i,(g,label)->
            val ink=when(g){1->a.rose;2->a.muted;3->a.mint;else->a.fg}
            val b=a.column().apply{gravity=Gravity.CENTER;background=a.shape(Ui.alpha(ink,0x24),Radius.R20);setPadding(0,a.d(10),0,a.d(10));isClickable=true;a.press(this)
                setOnClickListener{if(!answered){answered=true;result(card,g);handler.postDelayed({advance()},250)}}}
            b.addView(a.text(label,Type.TEXT,ink,true))
            if(card.kind==Kind.REVIEW)b.addView(a.text(interval(Words.preview(card.w,g)),Type.CAPTION,a.muted))
            grades.addView(b,LinearLayout.LayoutParams(0,-2,1f).apply{if(i>0)marginStart=a.d(8)})}
        grades.visibility=View.VISIBLE;if(!reduced){grades.alpha=0f;grades.animate().alpha(1f).setDuration(MotionSpec.ASK_IN).setInterpolator(MotionSpec.enter).start()}}

    /** Pick the meaning of the word; «Не помню» is an honest way out. */
    private fun choose(card:Card,others:List<String>):View{val w=card.w
        val c=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(0,a.d(30),0,0)}
        center(c,wordTitle(w),0)
        sentenceOf(card)?.let{s->center(c,Words.context(a,w,s,Type.BODY,a.muted,a.fg).apply{gravity=Gravity.CENTER},14)}
        val right=Words.plain(Words.meaning(w))
        val options=(others+right).shuffled()
        val list=a.column();val rows=ArrayList<TextView>()
        options.forEach{o->val t=TextView(a).apply{text=o;tag=o;textSize=Type.BODY;setTextColor(a.fg);typeface=PolkaFonts.literata(a);maxLines=3;ellipsize=android.text.TextUtils.TruncateAt.END
            setPadding(a.d(16),a.d(15),a.d(16),a.d(15));background=a.shape(Ui.card(a.light),Radius.R20);isClickable=true;a.press(this)
            setOnClickListener{pick(card,o==right,this,rows.first{r->r.tag==right})}}
            rows+=t;list.addView(t,LinearLayout.LayoutParams(-1,-2).apply{if(list.childCount>0)topMargin=a.d(10)})}
        c.addView(list,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(30)})
        c.addView(a.text("Не помню",Type.TEXT,a.muted,true).apply{gravity=Gravity.CENTER;setPadding(a.d(20),a.d(14),a.d(20),a.d(14));isClickable=true;a.press(this)
            setOnClickListener{if(answered)return@setOnClickListener;answered=true;val r=rows.first{x->x.tag==right};paint(r,a.mint);dim(r);result(card,1);showNext()}},LinearLayout.LayoutParams(-2,-2).apply{topMargin=a.d(8);gravity=Gravity.CENTER_HORIZONTAL})
        return scroll(c)}
    private fun paint(v:TextView,ink:Int){v.background=GradientDrawableCompat.box(a,Ui.alpha(ink,0x29),ink,18)}
    private fun dim(except:View){(except.parent as ViewGroup).let{p->for(i in 0 until p.childCount){val r=p.getChildAt(i);if(r!==except)r.alpha=.4f}}}
    private fun pick(card:Card,ok:Boolean,chosen:TextView,right:TextView){if(answered)return;answered=true
        val secs=(android.os.SystemClock.uptimeMillis()-shownAt)/1000.0
        if(ok){paint(chosen,a.mint);result(card,if(secs<6)3 else 2);handler.postDelayed({advance()},650)}
        else{paint(chosen,a.rose);paint(right,a.mint);(right.parent as ViewGroup).let{p->for(i in 0 until p.childCount){val r=p.getChildAt(i);if(r!==chosen&&r!==right)r.alpha=.4f}};result(card,1);showNext()}}

    /** Write the word into the sentence it was met in (its meaning under it): a hint on request, one wrong letter forgiven. */
    private fun write(card:Card):View{val w=card.w
        val c=a.column().apply{gravity=Gravity.CENTER_HORIZONTAL;setPadding(0,a.d(30),0,0)}
        val s=sentenceOf(card);val r=s?.let{Words.spot(w,it)}
        val inSentence=if(s!=null&&r!=null)s.substring(r.first,r.last+1) else w.str("w")
        if(s!=null&&r!=null){val sb=SpannableStringBuilder(s.substring(0,r.first)).append(" ".repeat((r.last-r.first+1).coerceIn(5,12))).append(s.substring(r.last+1))
            val st=r.first;val en=st+(r.last-r.first+1).coerceIn(5,12);sb.setSpan(android.text.style.UnderlineSpan(),st,en,0)
            c.addView(TextView(a).apply{text=sb;textSize=Type.H2;setTextColor(a.fg);typeface=PolkaFonts.literata(a);gravity=Gravity.CENTER;cssLeading(1.6f)},LinearLayout.LayoutParams(-1,-2))}
        val inline=s!=null&&r!=null
        c.addView(TextView(a).apply{text=Words.meaning(w);textSize=if(inline)Type.TEXT else Type.H2;setTextColor(if(inline)a.muted else a.fg);typeface=PolkaFonts.literata(a,false,inline);gravity=Gravity.CENTER;cssLeading(1.4f)},LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(if(inline)14 else 0)})
        val field=EditText(a).apply{textSize=Type.H2;setTextColor(a.fg);typeface=PolkaFonts.literata(a);gravity=Gravity.CENTER;background=a.shape(Ui.card(a.light),Radius.R20)
            setPadding(a.d(16),0,a.d(16),0);isSingleLine=true;imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_DONE or android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
            inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or android.text.InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setOnEditorActionListener{v,_,_->check(card,v as EditText,inSentence);true}}
        c.addView(field,LinearLayout.LayoutParams(-1,a.d(56)).apply{topMargin=a.d(28)})
        val answer=TextView(a).apply{textSize=Type.TITLE;setTextColor(a.muted);typeface=PolkaFonts.literata(a,true);gravity=Gravity.CENTER;visibility=View.GONE;tag="answer"}
        c.addView(answer,LinearLayout.LayoutParams(-1,-2).apply{topMargin=a.d(14)})
        var shown=0
        val tools=a.line().apply{gravity=Gravity.CENTER}
        tools.addView(a.text("Подсказка",Type.TEXT,a.muted,true).apply{setPadding(a.d(20),a.d(14),a.d(20),a.d(14));isClickable=true;a.press(this)
            setOnClickListener{if(answered)return@setOnClickListener;hinted=true;shown=(shown+1).coerceAtMost(inSentence.length-1)
                answer.setTextColor(a.muted);answer.text=inSentence.mapIndexed{i,ch->if(i<shown||!ch.isLetter())ch else '_'}.joinToString(" ");answer.visibility=View.VISIBLE}})
        tools.addView(a.text("Не помню",Type.TEXT,a.muted,true).apply{setPadding(a.d(20),a.d(14),a.d(20),a.d(14));isClickable=true;a.press(this)
            setOnClickListener{if(answered)return@setOnClickListener;answered=true;field.isEnabled=false;field.background=GradientDrawableCompat.box(a,Ui.alpha(a.rose,0x29),a.rose,18)
                answer.setTextColor(a.mint);answer.text=inSentence;answer.visibility=View.VISIBLE;result(card,1);hideKeyboard();showNext()}})
        c.addView(tools,LinearLayout.LayoutParams(-2,-2).apply{gravity=Gravity.CENTER_HORIZONTAL})
        field.post{field.requestFocus();(a.getSystemService(Context.INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager).showSoftInput(field,0)}
        showNext("Проверить"){check(card,field,inSentence)}
        return scroll(c)}
    private fun distance(x:String,y:String):Int{if(x==y)return 0;var prev=IntArray(y.length+1){it}
        for(i in 1..x.length){val cur=IntArray(y.length+1);cur[0]=i
            for(j in 1..y.length)cur[j]=minOf(prev[j]+1,cur[j-1]+1,prev[j-1]+if(x[i-1]==y[j-1])0 else 1)
            prev=cur}
        return prev[y.length]}
    private fun check(card:Card,field:EditText,inSentence:String){if(answered)return;val w=card.w
        val typed=Dictionary.key(field.text.toString());if(typed.isBlank())return
        val forms=(w.optJSONArray("forms")?.let{f->(0 until f.length()).map{f.getString(it)}}?:emptyList()).toSet()+w.str("k")+Dictionary.key(inSentence)
        val secs=(android.os.SystemClock.uptimeMillis()-shownAt)/1000.0
        val answer=(field.parent as ViewGroup).findViewWithTag<TextView>("answer")
        answered=true;field.isEnabled=false
        when{
            typed in forms->{field.background=GradientDrawableCompat.box(a,Ui.alpha(a.mint,0x29),a.mint,18)
                result(card,if(hinted)2 else if(secs<8)4 else if(secs<20)3 else 2);handler.postDelayed({hideKeyboard();advance()},700)}
            inSentence.length>=5&&forms.any{distance(typed,it)==1}->{field.background=GradientDrawableCompat.box(a,Ui.alpha(a.mint,0x29),a.mint,18)
                answer?.let{it.setTextColor(a.mint);it.text=inSentence;it.visibility=View.VISIBLE}
                result(card,2);hideKeyboard();showNext()}
            else->{field.background=GradientDrawableCompat.box(a,Ui.alpha(a.rose,0x29),a.rose,18)
                answer?.let{it.setTextColor(a.mint);it.text=inSentence;it.visibility=View.VISIBLE}
                result(card,1);hideKeyboard();showNext()}}}

    /**
     * What an answer does. A word being learned goes through two exercises in the lesson (the meaning, then writing)
     * and only then to the schedule, graded by how it went; a word that came back is graded by its first answer.
     * A wrong answer brings the card back a few cards later (a word being learned: until it is recalled, three times at most).
     */
    private fun result(card:Card,g:Int){val w=card.w;val id=w.str("id");queue.removeFirst()
        when(card.kind){
            Kind.TEACH->{}
            Kind.STEP1->if(g>1)put(Card(w,Kind.STEP2),4) else{errors[id]=(errors[id]?:0)+1;put(Card(w,Kind.STEP1),3)}
            Kind.STEP2->{val e=errors[id]?:0
                if(g>1||e>=2){Words.grade(a,w,if(g==1)1 else if(e==0&&g>=3)3 else if(e<=1)2 else 1);done++}
                else{errors[id]=e+1;put(Card(w,Kind.STEP2),3)}}
            Kind.REVIEW->{if(tried.add(id)){Words.grade(a,w,g);if(Words.known(w))learned+=id}
                if(g==1){val n=(misses[id]?:0)+1;misses[id]=n;if(n<=2)put(Card(w,Kind.REVIEW),3) else done++} else done++}}}
    private fun showNext(label:String="Дальше",action:()->Unit={advance()}){next.text=label;next.setOnClickListener{action()};next.visibility=View.VISIBLE
        if(!reduced){next.alpha=0f;next.animate().alpha(1f).setDuration(MotionSpec.ASK_IN).setInterpolator(MotionSpec.enter).start()}}
    private fun advance(){if(dialog==null)return;ask(false)}
    private fun finish(){
        bar.set(1f);next.visibility=View.GONE;grades.visibility=View.GONE;hideKeyboard()
        val box=a.column().apply{gravity=Gravity.CENTER}
        box.addView(a.text("Готово",Type.LARGE,a.fg,true,serif=true).apply{gravity=Gravity.CENTER})
        val n=total;val unit=if(n%100 in 11..14)"слов" else when(n%10){1->"слово";2,3,4->"слова";else->"слов"}
        val k=learned.size
        box.addView(a.text("$n $unit"+if(k>0)", $k из них теперь знаешь" else "",Type.BODY,a.muted).apply{gravity=Gravity.CENTER},LinearLayout.LayoutParams(-2,-2).apply{topMargin=a.d(10);gravity=Gravity.CENTER_HORIZONTAL})
        stage.removeAllViews();stage.addView(box,FrameLayout.LayoutParams(-1,-1))
        grades.removeAllViews()
        if(Words.waiting(a)>0){grades.addView(a.text("Ещё слова",Type.BODY,a.fg,true).apply{gravity=Gravity.CENTER;background=a.shape(Ui.alpha(a.fg,0x14),Radius.R28);isClickable=true;a.press(this)
            setOnClickListener{close();a.window.decorView.postDelayed({WordLesson(a,true).start()},MotionSpec.SHEET_OUT+60)}},LinearLayout.LayoutParams(-1,a.d(52)));grades.visibility=View.VISIBLE}
        next.text="Закрыть";next.setOnClickListener{close()};next.visibility=View.VISIBLE
    }
}

/** A rounded box with a fill and a 1.5 dp edge (the colours of a right or wrong answer). */
internal object GradientDrawableCompat{
    fun box(a:MainActivity,fill:Int,edge:Int,radius:Int)=android.graphics.drawable.GradientDrawable().apply{setColor(fill);cornerRadius=a.d(radius).toFloat();setStroke((a.resources.displayMetrics.density*1.5f).toInt().coerceAtLeast(1),edge)}
}

/** Chapter titles that are only a number («11», «XIV») read as «Глава 11» (or «Chapter 11» in an English book). */
internal object ChapterTitles{
    private val number=Regex("^(\\d{1,4}|[IVXLCDM]{1,8})\\.?$")
    fun pretty(title:String,english:Boolean=false):String{val t=title.trim();val m=number.find(t)?:return title
        return (if(english)"Chapter " else "Глава ")+m.groupValues[1]}
}
