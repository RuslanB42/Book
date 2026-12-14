package app.polka.nativeapp

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.Executors

/**
 * Genres found by themselves, for the books that have none (the ones that came with the file are left as they are).
 * A book is looked up by its title and author: Google Books and Open Library for books, AniList (manga) and Google Books
 * for comics; what several sources agree on is taken. When nothing is found, or there is no network, the annotation
 * and the title are read for words that name a genre. What was found is marked (`genresAuto`) until the reader has
 * opened the book's data and saved it, and is looked for again later by the better way if it was only guessed. A miss
 * is tried again after a month; a failed request is not a miss, it is tried at the next start.
 */
internal object GenreFinder {
    private const val UA="GlyphReader/1.0 (Android ebook reader; https://github.com/RuslanB42/Book)"
    private const val MONTH=30L*24*3600*1000
    private val pool=Executors.newSingleThreadExecutor()
    private val queued=HashSet<String>()
    private val waitUntil=HashMap<String,Long>()

    private fun names(b:JSONObject)=b.optJSONArray("genres")?.strings().orEmpty().mapNotNull{Genres.name(it)}.distinct()
    private fun auto(b:JSONObject)=b.optJSONArray("genresAuto")?.strings().orEmpty()
    /** No genres yet (and not tried lately), or only the ones guessed from words while the network was away. */
    private fun wants(b:JSONObject,now:Long):Boolean{
        if(b.optBoolean("noFile"))return false
        val have=names(b);val tried=b.optLong("genreTried")
        return if(have.isEmpty())tried==0L||now-tried>MONTH else tried==0L&&auto(b).isNotEmpty()&&have.toSet()==auto(b).toSet()}

    fun prefetch(a:MainActivity,books:List<JSONObject>){
        val now=System.currentTimeMillis()
        val todo=synchronized(queued){books.filter{wants(it,now)&&(waitUntil[it.str("id")]?:0L)<now&&queued.add(it.str("id"))}}
        todo.map{it.copyJson()}.forEach{b->pool.execute{
            try{one(a,b)}catch(_:Exception){}finally{synchronized(queued){queued.remove(b.str("id"))}}}}}

    private fun one(a:MainActivity,b:JSONObject){
        val id=b.str("id");val comic=isComic(b);val online=a.prefs.optBoolean("genresOnline",true)
        var failed=false;var found=emptyList<String>()
        if(online)try{found=if(comic)comicOnline(b) else bookOnline(b)}catch(e:IOException){failed=true}
        val guessed=found.ifEmpty{Genres.guess(listOf(b.str("title"),b.str("series"),b.str("annotation")).joinToString("\n"),2,comic)}.take(if(comic)4 else 3)
        if(failed)synchronized(queued){waitUntil[id]=System.currentTimeMillis()+10*60_000L}
        store(a,id,guessed,!failed)
        Thread.sleep(350)}

    /** Puts what was found into the book as it is now (the reader may have changed it meanwhile). */
    private fun store(a:MainActivity,id:String,found:List<String>,tried:Boolean){
        a.runOnUiThread{
            val now=System.currentTimeMillis()
            val cur=a.books.firstOrNull{it.str("id")==id}?.copyJson()?:return@runOnUiThread
            if(!wants(cur,now))return@runOnUiThread
            if(found.isEmpty()&&!tried)return@runOnUiThread
            if(found.isNotEmpty()){
                val before=auto(cur)
                val kept=cur.optJSONArray("genres")?.strings().orEmpty().filter{Genres.name(it) !in before}
                cur.put("genres",JSONArray(kept+found)).put("genresAuto",JSONArray(found))}
            if(tried)cur.put("genreTried",now)
            a.work({a.library.save(cur)}){a.publishBook(cur)}}}

    // ───── sources ─────
    private fun enc(s:String)=URLEncoder.encode(s,"UTF-8")
    private fun norm(s:String)=s.lowercase().replace('ё','е').filter{it.isLetterOrDigit()}
    private fun same(x:String,y:String):Boolean{val p=norm(x);val q=norm(y);if(p.isEmpty()||q.isEmpty())return false
        if(p==q)return true
        val (s,l)=if(p.length<=q.length)p to q else q to p
        return s.length>=5&&l.contains(s)&&s.length>=l.length*0.6}
    private fun surname(author:String)=author.substringBefore(',').trim().split(' ').last()
    private fun clean(title:String)=title.replace(Regex("\\s*[\\[(].*?[\\])]"),"").replace(Regex("\\s*#?\\d+(?:\\.\\d+)?\\s*$"),"").trim()

    /** A request: a network that is away or a source that is busy goes up as an IOException (not a miss), a page that is not there is empty. */
    private fun call(url:String,post:String?=null):String{
        val c=URL(url).openConnection() as HttpURLConnection
        try{c.setRequestProperty("User-Agent",UA);c.setRequestProperty("Accept","application/json");c.connectTimeout=12000;c.readTimeout=15000
            if(post!=null){c.requestMethod="POST";c.doOutput=true;c.setRequestProperty("Content-Type","application/json");c.outputStream.use{it.write(post.toByteArray())}}
            val code=c.responseCode
            if(code==200)return c.inputStream.bufferedReader().readText()
            if(code==429||code==403||code>=500)throw IOException("HTTP $code")
            return "{}"}finally{c.disconnect()}}

    /** The genres of a volume list of Google Books whose title is this one; each source's votes are added up by the caller. */
    private fun google(title:String,author:String,comic:Boolean,vote:(String,Int)->Unit){
        val q="intitle:%22"+enc(title)+"%22"+(if(author.isNotBlank())"+inauthor:"+enc(surname(author)) else "")
        val arr=try{JSONObject(call("https://www.googleapis.com/books/v1/volumes?q=$q&maxResults=5&fields=items(volumeInfo(title,categories))")).optJSONArray("items")}catch(_:JSONException){null}?:return
        for(i in 0 until arr.length()){val v=arr.optJSONObject(i)?.optJSONObject("volumeInfo")?:continue
            if(!same(v.optString("title"),title))continue
            v.optJSONArray("categories")?.strings().orEmpty().flatMap{Genres.guess(it,1,comic)}.distinct().forEach{vote(it,2)}}}

    private fun top(votes:Map<String,Int>,n:Int)=votes.filter{it.value>=2}.entries.sortedByDescending{it.value}.take(n).map{it.key}

    private fun bookOnline(b:JSONObject):List<String>{
        val title=clean(b.str("title"));if(title.length<2)return emptyList()
        val author=b.optJSONArray("authors")?.optString(0).orEmpty()
        val votes=HashMap<String,Int>();val vote={g:String,w:Int->votes[g]=(votes[g]?:0)+w;Unit}
        google(title,author,false,vote)
        // Open Library: the subjects of the matching books; a genre counts when several subjects speak of it
        val url="https://openlibrary.org/search.json?title=${enc(title)}"+(if(author.isNotBlank())"&author=${enc(surname(author))}" else "")+"&limit=3&fields=title,subject"
        val docs=try{JSONObject(call(url)).optJSONArray("docs")}catch(_:JSONException){null}
        if(docs!=null)for(i in 0 until docs.length()){val d=docs.optJSONObject(i)?:continue
            if(!same(d.optString("title"),title))continue
            val count=HashMap<String,Int>()
            d.optJSONArray("subject")?.strings().orEmpty().forEach{s->Genres.guess(s,1,false).forEach{g->count[g]=(count[g]?:0)+1}}
            count.filter{it.value>=2}.forEach{(g,n)->vote(g,minOf(n,3))}}
        return top(votes,3)}

    private val aniGenres=mapOf("Action" to "Боевик","Adventure" to "Приключения","Comedy" to "Комедия","Drama" to "Драма","Fantasy" to "Фэнтези","Horror" to "Ужасы","Mecha" to "Меха",
        "Mystery" to "Детектив","Psychological" to "Психологическое","Romance" to "Романтика","Sci-Fi" to "Фантастика","Slice of Life" to "Повседневность","Sports" to "Спорт",
        "Supernatural" to "Мистика","Thriller" to "Триллер")
    private val aniTags=mapOf("Shounen" to "Сёнэн","Shoujo" to "Сёдзё","Seinen" to "Сэйнэн","Josei" to "Дзёсэй","Isekai" to "Исекай","School" to "Школа","Superhero" to "Супергерои","Historical" to "Историческое")

    private fun comicOnline(b:JSONObject):List<String>{
        val name=clean(b.str("series").ifBlank{b.str("title")});if(name.length<2)return emptyList()
        val author=b.optJSONArray("authors")?.optString(0).orEmpty()
        val votes=HashMap<String,Int>();val vote={g:String,w:Int->votes[g]=(votes[g]?:0)+w;Unit}
        // AniList: the manga of this name; its genres and the tags that name a reader group or a setting
        val query="query(\$s:String){Page(perPage:5){media(search:\$s,type:MANGA){title{romaji english native} synonyms genres tags{name rank}}}}"
        val body=JSONObject().put("query",query).put("variables",JSONObject().put("s",name)).toString()
        val media=try{JSONObject(call("https://graphql.anilist.co",body)).optJSONObject("data")?.optJSONObject("Page")?.optJSONArray("media")}catch(_:JSONException){null}
        if(media!=null)for(i in 0 until media.length()){val m=media.optJSONObject(i)?:continue
            val t=m.optJSONObject("title");val titles=listOfNotNull(t?.optString("romaji"),t?.optString("english"),t?.optString("native"))+(m.optJSONArray("synonyms")?.strings().orEmpty())
            if(titles.none{same(it,name)})continue
            m.optJSONArray("genres")?.strings().orEmpty().mapNotNull{aniGenres[it]}.forEach{vote(it,3)}
            val tags=m.optJSONArray("tags");if(tags!=null)for(k in 0 until tags.length()){val tg=tags.optJSONObject(k)?:continue
                if(tg.optInt("rank")>=40)aniTags[tg.optString("name")]?.let{vote(it,3)}}
            break}
        google(name,author,true,vote)
        return top(votes,4)}
}
