package app.polka.nativeapp

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.DocumentsContract

/**
 * «Папка с книгами»: a folder the person gives access to in the settings. Books that turn up in it (also in its folders
 * inside) are added to the library by themselves: when the app opens, when the person comes back to it, and while it is
 * open as soon as the folder changes. A file is added once: a book taken out of the library is not brought back by the
 * folder, and a file that was added stays added.
 */
internal object WatchedFolder {
    private const val PICK=23
    private class Doc(val uri:Uri,val id:String,val name:String,val size:Long)
    private fun prefs(c:Context)=c.getSharedPreferences("watched-folder",0)
    fun tree(c:Context):Uri?=prefs(c).getString("tree",null)?.let(Uri::parse)
    /** The folder's name as its provider shows it. */
    fun name(c:Context):String?{val t=tree(c)?:return null
        return runCatching{c.contentResolver.query(DocumentsContract.buildDocumentUriUsingTree(t,DocumentsContract.getTreeDocumentId(t)),arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME),null,null,null)?.use{if(it.moveToFirst())it.getString(0) else null}}.getOrNull()}
    /** The settings row's value is refreshed through this. */
    var changed:(()->Unit)?=null
    const val REQUEST=PICK
    fun choose(a:MainActivity){a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION),PICK)}
    /** The picked folder; everything already in it is added at once. */
    fun set(a:MainActivity,uri:Uri){
        release(a)
        runCatching{a.contentResolver.takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION)}
        prefs(a).edit().putString("tree",uri.toString()).remove("seen").apply()
        changed?.invoke();watch(a);check(a,true)}
    fun clear(a:MainActivity){unwatch(a);release(a);prefs(a).edit().clear().apply();changed?.invoke()}
    private fun release(a:Context){tree(a)?.let{t->runCatching{a.contentResolver.releasePersistableUriPermission(t,Intent.FLAG_GRANT_READ_URI_PERMISSION)}}}

    /** Every file under the folder (the folders in it too, a few levels down). */
    private fun scan(c:Context,tree:Uri,stop:()->Boolean):List<Doc>{
        val out=ArrayList<Doc>();val queue=ArrayDeque<Pair<String,Int>>();queue.add(DocumentsContract.getTreeDocumentId(tree) to 0)
        val cols=arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,DocumentsContract.Document.COLUMN_DISPLAY_NAME,DocumentsContract.Document.COLUMN_MIME_TYPE,DocumentsContract.Document.COLUMN_SIZE)
        while(queue.isNotEmpty()&&out.size<20000&&!stop()){val (dir,depth)=queue.removeFirst()
            runCatching{c.contentResolver.query(DocumentsContract.buildChildDocumentsUriUsingTree(tree,dir),cols,null,null,null)?.use{q->
                while(q.moveToNext()){val id=q.getString(0);val name=q.getString(1)?:continue
                    if(name.startsWith("."))continue
                    if(q.getString(2)==DocumentsContract.Document.MIME_TYPE_DIR){if(depth<8)queue.add(id to depth+1)}
                    else out.add(Doc(DocumentsContract.buildDocumentUriUsingTree(tree,id),id,name,if(q.isNull(3))0L else q.getLong(3)))}}}}
        return out}

    private var busy=false;private var last=0L
    /** Looks for books not added yet and adds them (not while a book is read or another import is on). */
    fun check(a:MainActivity,force:Boolean=false){
        val tree=tree(a)?:return;val now=SystemClock.elapsedRealtime()
        if(busy||(!force&&now-last<20_000))return;busy=true;last=now
        Thread{
            val seen=prefs(a).getStringSet("seen",emptySet())!!
            val fresh=try{scan(a,tree){a.isFinishing||a.isDestroyed}.filter{it.id !in seen&&PhoneBooks.kind(it.name,it.size)!=null}}catch(e:Exception){emptyList()}
            a.runOnUiThread{busy=false
                if(fresh.isEmpty()||a.isFinishing||a.isDestroyed||tree(a)!=tree||a.reader!=null||a.pageReading!=null||a.importDialog!=null)return@runOnUiThread
                prefs(a).edit().putStringSet("seen",HashSet(seen).apply{addAll(fresh.map{it.id})}).apply()
                a.importUris(fresh.map{it.uri})}
        }.apply{isDaemon=true;priority=Thread.MIN_PRIORITY}.start()}

    private var observer:ContentObserver?=null
    private var later:Runnable?=null
    /** While the app is open: a change in the folder is looked at a moment later (a copy in progress settles first). */
    fun watch(a:MainActivity){unwatch(a);val t=tree(a)?:return
        val go=Runnable{check(a,true)};later=go
        val obs=object:ContentObserver(Handler(Looper.getMainLooper())){override fun onChange(self:Boolean){a.root.removeCallbacks(go);a.root.postDelayed(go,3000)}}
        observer=obs;runCatching{a.contentResolver.registerContentObserver(DocumentsContract.buildChildDocumentsUriUsingTree(t,DocumentsContract.getTreeDocumentId(t)),true,obs)}}
    fun unwatch(a:MainActivity){observer?.let{o->runCatching{a.contentResolver.unregisterContentObserver(o)}};observer=null;later?.let{a.root.removeCallbacks(it)};later=null}
}
