package app.polka.nativeapp

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.TextView

/** The pill of a tag in its resting look (the same as an unchosen genre): the fill and the thin edge of [ReviewChip]. */
private fun pill(a:MainActivity,filled:Boolean)=GradientDrawable().apply{
    if(filled)setColor(Ui.fill(a.light)) else setColor(android.graphics.Color.TRANSPARENT)
    cornerRadius=a.d(17).toFloat();setStroke(a.d(1).coerceAtLeast(1),Ui.press(a.light))}

/** «Ещё 12» / «Свернуть» at the end of the genres: an outlined pill, not a genre. */
internal class GenreMore(private val a:MainActivity,private val tap:()->Unit):TextView(a){
    init{gravity=Gravity.CENTER;textSize=Type.TEXT;typeface=PolkaFonts.sans(500);setTextColor(a.muted);minHeight=a.d(34);setPadding(a.d(14),0,a.d(14),0)
        background=pill(a,false);isClickable=true;isFocusable=true;a.press(this);setOnClickListener{haptic(a,Haptic.SELECT);tap()}}
}

/**
 * «Свой жанр»: a pill like the genres around it. A tap turns it into a field in the same place; the keyboard's «Готово»
 * puts the typed name in (the pill goes back to its label), and leaving it empty puts it back as it was.
 */
internal class OwnGenreChip(private val a:MainActivity,private val add:(String)->Unit):FrameLayout(a){
    private val label=TextView(a).apply{text="+ Свой жанр";gravity=Gravity.CENTER;textSize=Type.TEXT;typeface=PolkaFonts.sans(500);setTextColor(a.muted);setPadding(a.d(14),0,a.d(14),0)}
    private val field=EditText(a).apply{typeface=PolkaFonts.sans(500);textSize=Type.TEXT;setTextColor(a.fg);setHint("Название");setHintTextColor(Ui.alpha(a.muted,0x88));background=null
        setPadding(a.d(14),0,a.d(14),0);isSingleLine=true;gravity=Gravity.CENTER_VERTICAL;visibility=GONE
        imeOptions=EditorInfo.IME_ACTION_DONE or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        inputType=android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES}
    private var editing=false
    init{minimumHeight=a.d(34);background=pill(a,true);isClickable=true;isFocusable=true;a.press(this)
        addView(label,LayoutParams(-2,a.d(34),Gravity.CENTER));addView(field,LayoutParams(-1,a.d(34),Gravity.CENTER))
        setOnClickListener{if(!editing)open()}
        field.setOnEditorActionListener{_,_,_->finish();true}
        field.setOnFocusChangeListener{_,has->if(!has&&editing)finish()}}
    private fun width(w:Int){layoutParams=layoutParams?.apply{width=w};requestLayout()}
    private fun open(){editing=true;label.visibility=GONE;field.visibility=VISIBLE;field.setText("");width(a.d(190))
        field.post{field.requestFocus();(a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).showSoftInput(field,0)}}
    private fun finish(){if(!editing)return;editing=false
        val typed=field.text.toString();field.visibility=GONE;label.visibility=VISIBLE;width(ViewGroup.LayoutParams.WRAP_CONTENT)
        (a.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(field.windowToken,0)
        if(typed.isNotBlank())add(typed)}
}
