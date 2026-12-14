package app.polka.nativeapp

import org.json.JSONArray

/**
 * The genres. One list for books and another for comics; the codes of FB2 and the subjects of other files are read into
 * their names; words (of an annotation, of a subject line of a shop) are read into genres; and the reader can add
 * genres of his own.
 */
internal object Genres {
    private val exact=mapOf("sf_fantasy" to "Фэнтези","fantasy" to "Фэнтези","sf_horror" to "Ужасы","thriller" to "Триллер","prose_classic" to "Классика","prose_rus_classic" to "Классика",
        "prose_su_classics" to "Классика","literature_19" to "Классика","literature_20" to "Классика","prose_contemporary" to "Современная проза","prose_counter" to "Современная проза",
        "prose_history" to "Историческая проза","prose_military" to "Военная проза","poetry" to "Поэзия","dramaturgy" to "Драматургия","nonf_biography" to "Биографии",
        "nonf_publicism" to "Публицистика","nonfiction" to "Нон-фикшн","religion" to "Религия","reference" to "Справочники","children" to "Детская","humor" to "Юмор",
        "sf_postapocalyptic" to "Антиутопия","sf_social" to "Антиутопия","det_action" to "Боевик","sf_action" to "Боевик","antique_ant" to "Античная литература",
        "sci_philosophy" to "Философия","religion_esoterics" to "Религия","home_cooking" to "Дом и семья","child_tale" to "Детская","sf_history" to "Историческая проза")
    private val prefix=listOf("sf" to "Фантастика","det" to "Детектив","love" to "Любовный роман","adv" to "Приключения","antique" to "Античная литература","sci" to "Научпоп",
        "humor" to "Юмор","child" to "Детская","psy" to "Психология","comp" to "Компьютеры","home" to "Дом и семья","business" to "Бизнес","nonf" to "Нон-фикшн","prose" to "Проза","romance" to "Любовный роман")

    /** Every genre to choose from for a book. */
    val books=listOf("Фантастика","Фэнтези","Антиутопия","Детектив","Триллер","Ужасы","Боевик","Приключения","Любовный роман","Историческая проза","Военная проза","Классика",
        "Современная проза","Проза","Поэзия","Драматургия","Юмор","Детская","Подростковая","Биографии","История","Публицистика","Нон-фикшн","Научпоп","Психология","Философия",
        "Саморазвитие","Бизнес","Компьютеры","Религия","Справочники","Дом и семья","Античная литература")
    /** … and for a comic. The type (a manga is read from right to left) is not a genre. */
    val comics=listOf("Супергерои","Боевик","Приключения","Фэнтези","Фантастика","Комедия","Повседневность","Драма","Романтика","Мистика","Ужасы","Детектив","Триллер",
        "Психологическое","Историческое","Школа","Спорт","Исекай","Меха","Вестерн","Графический роман","Для детей","Сёнэн","Сёдзё","Сэйнэн","Дзёсэй")
    fun listFor(comic:Boolean)=if(comic)comics else books

    private val cache=HashMap<String,String?>()
    /** The name of a genre as the library shows it: FB2 codes and English subjects are read, Russian words stay as they are. */
    fun name(raw:String):String?{val g=raw.trim();if(g.isBlank())return null
        synchronized(cache){if(cache.containsKey(g))return cache[g]}
        val r=read(g);synchronized(cache){cache[g]=r};return r}
    private fun read(g:String):String?{
        if(g.any{it in 'а'..'я'||it in 'А'..'Я'||it=='ё'||it=='Ё'})return g.replaceFirstChar{it.uppercase()}
        val key=g.lowercase();exact[key]?.let{return it}
        prefix.firstOrNull{key==it.first||key.startsWith(it.first+"_")}?.let{return it.second}
        return guess(g,1,null).firstOrNull()}

    /** The genres of a file's own tags (a comic's `Genre`, a shop's subjects) for a book or for a comic. */
    fun fromTags(raw:List<String>,comic:Boolean):List<String> = raw.flatMap{t->val g=t.trim()
        when{g.isBlank()->emptyList()
            g.any{it in 'а'..'я'||it in 'А'..'Я'}->listOf(g.replaceFirstChar{it.uppercase()})
            else->guess(g,1,comic)}}.distinct()

    // ───── the reader's own ─────
    private fun customKey(comic:Boolean)=if(comic)"genresCustomComics" else "genresCustomBooks"
    fun custom(a:MainActivity,comic:Boolean):List<String> = a.prefs.optJSONArray(customKey(comic))?.strings().orEmpty()
    private fun clean(raw:String)=raw.trim().replace(Regex("\\s+")," ").take(30).takeIf{it.length>=2}?.replaceFirstChar{it.uppercase()}
    /** A genre typed by the reader: the name it goes by (one of the lists when it is the same word), or null when there is nothing to add. */
    fun addCustom(a:MainActivity,comic:Boolean,raw:String):String?{val n=clean(raw)?:return null
        listFor(comic).firstOrNull{it.equals(n,true)}?.let{return it}
        val have=custom(a,comic);have.firstOrNull{it.equals(n,true)}?.let{return it}
        a.prefs.put(customKey(comic),JSONArray(have+n));a.savePreferences();return n}
    fun removeCustom(a:MainActivity,comic:Boolean,name:String):Boolean{val have=custom(a,comic);if(name !in have)return false
        a.prefs.put(customKey(comic),JSONArray(have-name));a.savePreferences();return true}

    // ───── words into genres ─────
    private class Rule(val name:String,val re:Regex,val weight:Int)
    private fun rule(name:String,stems:String,weight:Int=1)=Rule(name,Regex("(?<!\\p{L})(?:$stems)",setOf(RegexOption.IGNORE_CASE)),weight)
    private val rules=listOf(
        rule("Фэнтези","фэнтези|фентези|фэнтэзи|fantasy|маги(?:я|и|ей|ю|ческ\\p{L}*)(?!\\p{L})|магов(?!\\p{L})|волшебн|колдов|колдун|чародей|заклинани|дракон|эльф|гномы?(?!\\p{L})|орки?(?!\\p{L})|некромант|wizard|sorcer|dragon|witch|magic(?!\\p{L})"),
        rule("Фантастика","фантастик|sci-?fi|science fiction|space opera|космическ|звездол[её]т|галактик|инопланетн|пришельц|киборг|нейросет|искусственн\\p{L}* интеллект|alien|robots?(?!\\p{L})"),
        rule("Антиутопия","антиутоп|dystopi|постапокал|post-?apocalyp|апокалипс|утопи|utopi"),
        rule("Детектив","детектив|расследован|следовател|сыщик|улик|убийств|убийц|преступлен|mystery|detective|crime|whodunit|murder|sleuth"),
        rule("Триллер","триллер|thriller|suspense|маньяк|заложник|серийн\\p{L}* убийц|шпион|спецслужб|заговор|espionage|spy(?!\\p{L})"),
        rule("Ужасы","ужас|хоррор|horror|кошмар|призрак|проклят|вампир|зомби|оборотн|жутк|ghost|haunted"),
        rule("Любовный роман","любовн|влюбл|романтическ|romance|love stor|страст|замуж|жених|невест|поцелу"),
        rule("Приключения","приключен|путешеств|экспедици|сокровищ|пират|adventure|treasure|expedition"),
        rule("Боевик","боевик|спецназ|наёмник|наемник|перестрелк|action(?!\\p{L})"),
        rule("Историческая проза","историческ|средневеков|рыцар|императ|царь|царств|викторианск|historical|medieval|regency|наполеон|napoleon"),
        rule("История","history(?!\\p{L})|всеобщая история|история (?:россии|древн\\p{L}*|рима|европ\\p{L}*|мир\\p{L}*|войн\\p{L}*)|ancient history"),
        rule("Военная проза","войн|фронт|солдат|армия|армии|вермахт|партизан|окоп|военн|war(?!\\p{L})|wwii|world war|military|soldier"),
        rule("Классика","классик|classic"),
        rule("Современная проза","contemporary|literary fiction|современная проза|современный роман|modern fiction"),
        rule("Поэзия","стихотворен|стихи(?!\\p{L})|поэм|поэзи|поэт(?!\\p{L})|poetry|poems?(?!\\p{L})|сонет|лирик"),
        rule("Драматургия","драматург|пьес|playwright|plays(?!\\p{L})|drama(?!\\p{L})|драма(?!\\p{L})|theat"),
        rule("Биографии","биограф|мемуар|воспоминани|autobiograph|biograph|memoir"),
        rule("Публицистика","публицист|эссе|очерк|essays?(?!\\p{L})|journalis|журналистск"),
        rule("Нон-фикшн","non-?fiction|нон-?фикшн|документальн"),
        rule("Научпоп","научно-популярн|научпоп|popular science|физик|биолог|эволюци|космолог|математик|astronom|астроном|neuroscien|нейронаук"),
        rule("Психология","психолог|psycholog|когнитивн|поведенческ|therap|психотерап"),
        rule("Бизнес","бизнес|business|экономик|economic|менеджмент|management|маркетинг|marketing|стартап|инвестиц|финанс|finance|предпринимател|лидерств|leadership|продаж"),
        rule("Саморазвитие","саморазвит|self-?help|мотивац|привычк|habit|продуктивност|productivity|personal development|mindful|осознанн|самосовершенств"),
        rule("Философия","философ|philosoph|этика|ethics|метафизик|экзистенц|стоицизм|stoic"),
        rule("Компьютеры","программир|programming|компьютер|computers?(?!\\p{L})|software|алгоритм|algorithm|python|linux|баз\\p{L}* данных|database|разработк|machine learning|машинн\\p{L}* обучен|javascript|kotlin"),
        rule("Религия","религи|religion|христиан|christian|ислам|islam|буддизм|buddh|библи|bible|спиритуал|духовн|православ|богослов|theolog"),
        rule("Справочники","справочник|reference(?!\\p{L})|энциклопеди|encyclop|словарь|dictionary|учебник|textbook|handbook|руководство"),
        rule("Детская","детск|children|juvenile|для детей|сказк|fairy tale|picture book|малыш|дошкольн"),
        rule("Подростковая","подростк|young adult|teen(?!\\p{L})|юношеск"),
        rule("Юмор","юмор|humou?r|comedy|satire|сатир|комедийн|ироничн|смешн|анекдот|комеди"),
        rule("Дом и семья","кулинар|рецепт|cooking|cookbook|parenting|воспитани|gardening|огород|рукодели|craft"),
        rule("Античная литература","античн|древнегреч|древнеримск|ancient greek|ancient rome"),
        // comics only
        rule("Супергерои","супергер|superhero|super-hero|marvel|dc comics|мстител|avengers|бэтмен|batman|супермен|superman|человек-паук|spider-?man|x-men|люди икс|халк|hulk|железный человек|iron man|лига справедливости|justice league|чудо-женщина|wonder woman|капитан америка|captain america|дэдпул|deadpool|веном|venom|аквамен|aquaman|зел[её]ный фонарь|green lantern|фантастическая чет[вы]\\p{L}*|fantastic four|стражи галактики|guardians of the galaxy|ч[её]рная вдова|black widow|т[её]мный рыцарь|flash(?!\\p{L})|thor(?!\\p{L})",2),
        rule("Сёнэн","shou?nen|сёнэн|сенэн|сёнен|сенен"),
        rule("Сёдзё","shou?jo|сёдзё|седзё|сёдзе|седзе"),
        rule("Сэйнэн","seinen|сэйнэн|сейнен|сэйнен"),
        rule("Дзёсэй","josei|дзёсэй|дзесей|дзёсей"),
        rule("Исекай","isekai|исекай|другой мир|другом мире|реинкарнац|reincarn"),
        rule("Школа","school|школ|гимнази|академи"),
        rule("Спорт","sports?(?!\\p{L})|спорт|футбол|бейсбол|баскетбол|волейбол|теннис|бокс"),
        rule("Меха","mecha|меха|gundam|гандам"),
        rule("Повседневность","slice of life|повседневн"),
        rule("Психологическое","psychological|психологическ"),
        rule("Мистика","supernatural|мистик|сверхъестеств|paranormal|оккульт"),
        rule("Вестерн","western|вестерн|ковбой|cowboy"),
        rule("Графический роман","graphic novel|графическ\\p{L}* роман"),
        rule("Историческое","samurai|самурай"))
    /** What a book's genre is called for a comic (a genre that is in neither list is not offered). */
    private val toComic=mapOf("Любовный роман" to "Романтика","Историческая проза" to "Историческое","История" to "Историческое","Юмор" to "Комедия","Детская" to "Для детей","Драматургия" to "Драма")

    /**
     * The genres a text speaks of, the most likely first: each word (a stem) found counts once however often it comes, and
     * a genre needs [min] of them (a subject of a shop one, an annotation two). [comic] says which list to answer from; null
     * leaves the genres as they come.
     */
    fun guess(text:String,min:Int,comic:Boolean?):List<String>{
        if(text.isBlank())return emptyList()
        val allowed=comic?.let{listFor(it).toSet()}
        val score=LinkedHashMap<String,Int>()
        rules.forEach{r->val n=r.re.findAll(text).map{it.value.lowercase()}.toSet().size*r.weight
            if(n>0){val name=if(comic==true)toComic[r.name]?:r.name else r.name;score[name]=(score[name]?:0)+n}}
        return score.filter{(allowed==null||it.key in allowed)&&it.value>=min}.entries.sortedByDescending{it.value}.map{it.key}}
}
