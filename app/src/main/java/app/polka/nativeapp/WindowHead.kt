package app.polka.nativeapp

import android.view.Gravity
import android.view.View
import android.widget.FrameLayout

/**
 * The one head of every window (approved «Одна шапка на все окна»): 56 dp high; on the left one plain button (no plate), 48 dp to tap, always in the same place — «‹» goes a level back, «×» closes; the title is centred on the whole
 * width, whatever stands at its sides; on the right at most one action, in words.
 */
internal fun MainActivity.windowHead(title:String,close:Boolean,ink:Int,lead:(()->Unit)?,action:View?=null,down:Boolean=false):FrameLayout{
    val head=FrameLayout(this)
    head.addView(text(title,Type.TITLE,ink,true).apply{gravity=Gravity.CENTER;maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END;tag="sheet-title";setPadding(d(64),0,d(64),0)},
        FrameLayout.LayoutParams(-1,-1))
    if(lead!=null)head.addView(leadButton(close,ink,down,lead),FrameLayout.LayoutParams(d(Size.TOUCH),d(Size.TOUCH),Gravity.START or Gravity.CENTER_VERTICAL))
    action?.let{head.addView(it,FrameLayout.LayoutParams(-2,d(Size.TOUCH),Gravity.END or Gravity.CENTER_VERTICAL))}
    return head}

/** The head's left button: «×» ([close]), a chevron down for a sheet that closes downwards ([down]) or «‹» for a level
 *  back. No plate: the mark alone, 48 dp to tap, the same «‹» as everywhere else ([backButton]). */
internal fun MainActivity.leadButton(close:Boolean,ink:Int,down:Boolean=false,lead:()->Unit):View{
    if(!close&&!down)return backButton("Назад",ink,lead)
    return FrameLayout(this).apply{isClickable=true;isFocusable=true;contentDescription="Закрыть";setOnClickListener{lead()}
        addView(IconView(this@leadButton,if(close)"x" else "dismiss",ink),FrameLayout.LayoutParams(d(if(close)20 else 24),d(if(close)20 else 24),Gravity.CENTER));press(this)}}

/** The one chevron button of the app («‹» back, «›» forward when [back] is false): a 12 × 18 dp mark in the middle of
 *  the 48 dp a finger needs, with no plate behind it. The size of the button itself is its parent's to give (48 dp). */
internal fun MainActivity.chevronButton(desc:String,ink:Int,back:Boolean,fn:()->Unit):View=FrameLayout(this).apply{
    isClickable=true;isFocusable=true;contentDescription=desc;setOnClickListener{fn()}
    addView(Chevron(this@chevronButton,back).also{it.ink=ink},FrameLayout.LayoutParams(d(12),d(18),Gravity.CENTER));press(this)}
internal fun MainActivity.backButton(desc:String="Назад",ink:Int=fg,fn:()->Unit):View=chevronButton(desc,ink,true,fn)

/** A head's action on the right: words in the secondary grey, the full 48 dp to tap. */
internal fun MainActivity.headAction(label:String,ink:Int,fn:()->Unit)=text(label,Type.TEXT,ink).apply{typeface=PolkaFonts.sans(500);gravity=Gravity.CENTER_VERTICAL
    minHeight=d(Size.TOUCH);setPadding(d(12),0,d(8),0);isClickable=true;isFocusable=true;setOnClickListener{fn()}}
