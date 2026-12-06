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
internal class SheetGrip(private val a:MainActivity,private val panel:View,private val over:(()->Int)?,private val fade:()->Float):View(a),ViewTreeObserver.OnPreDrawListener {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG).apply{color=Ui.grip(a.light)}
    private val bar=RectF()
    init{isClickable=false;isFocusable=false;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO}
    override fun onAttachedToWindow(){super.onAttachedToWindow();viewTreeObserver.addOnPreDrawListener(this)}
    override fun onDetachedFromWindow(){viewTreeObserver.removeOnPreDrawListener(this);super.onDetachedFromWindow()}
    override fun onPreDraw():Boolean{
        val shown=panel.isShown&&panel.height>0
        over?.let{paint.color=if(androidx.core.graphics.ColorUtils.calculateLuminance(it())<.5)0x99ffffff.toInt() else 0x66000000;invalidate()}
        translationY=panel.top+panel.translationY-height-top
        alpha=fade().coerceIn(0f,1f)
        visibility=if(shown&&alpha>0f)VISIBLE else INVISIBLE
        return true}
    override fun onDraw(c:Canvas){
        val w=a.d(36).toFloat();val h=a.d(4).toFloat();val x=(width-w)/2f;val y=height-a.d(6)-h
        bar.set(x,y,x+w,y+h);c.drawRoundRect(bar,h/2f,h/2f,paint)}
    companion object{
        /** The view's size: the pill plus the gap under it (6 dp) and room above that is also the grip's touch area. */
        fun params(a:MainActivity,height:Int=28)=android.widget.FrameLayout.LayoutParams(a.d(56),a.d(height),android.view.Gravity.TOP or android.view.Gravity.CENTER_HORIZONTAL)
    }
}
