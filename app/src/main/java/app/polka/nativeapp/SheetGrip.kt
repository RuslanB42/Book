package app.polka.nativeapp

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.ViewTreeObserver

/**
 * A sheet's grabber, taken out of the sheet: a short pill that floats over the dimmed page just above the sheet's top
 * edge and rides with it (the sheet's own translation, and the scrim's fade, are read before every frame).
 * Put it into the sheet's parent after the sheet; it lays itself out at the top and moves down to the sheet.
 */
internal class SheetGrip(private val a:MainActivity,private val panel:View,private val fade:()->Float,over:Int?=null):View(a),ViewTreeObserver.OnPreDrawListener {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=if(over==null)Ui.grip(a.light) else if(androidx.core.graphics.ColorUtils.calculateLuminance(over)<.5)0x99ffffff.toInt() else 0x66000000}
    private val bar=RectF()
    init{isClickable=false;isFocusable=false;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onAttachedToWindow(){super.onAttachedToWindow();viewTreeObserver.addOnPreDrawListener(this)}
    override fun onDetachedFromWindow(){viewTreeObserver.removeOnPreDrawListener(this);super.onDetachedFromWindow()}
    override fun onPreDraw():Boolean{
        val shown=panel.isShown&&panel.height>0
        visibility=if(shown)VISIBLE else INVISIBLE
        translationY=panel.top+panel.translationY-height
        alpha=fade().coerceIn(0f,1f)
        return true}
    override fun onDraw(c:Canvas){
        val w=a.d(36).toFloat();val h=a.d(4).toFloat();val x=(width-w)/2f;val y=height-a.d(10)-h
        bar.set(x,y,x+w,y+h);c.drawRoundRect(bar,h/2f,h/2f,paint)}
    companion object{
        /** The view's size: the pill plus the gap under it (10 dp) and a little room above. */
        fun params(a:MainActivity)=android.widget.FrameLayout.LayoutParams(a.d(56),a.d(18),android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL)
    }
}
