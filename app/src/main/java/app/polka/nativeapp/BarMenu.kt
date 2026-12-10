package app.polka.nativeapp

import android.animation.ValueAnimator
import android.graphics.*
import android.view.*
import android.view.animation.LinearInterpolator
import android.widget.*
import androidx.core.graphics.ColorUtils
import kotlin.math.*

/** A menu that can be closed from outside (the Back button, another menu opening). */
internal interface MenuClosable{fun close(then:(()->Unit)?=null)}

/**
 * The reader's «⋯» menu, built like the «＋» menu (see [AddMenu]; approved «А: панель становится меню»): the top bar
 * itself grows downward into the menu. The bar keeps its title and its buttons, its «⋯» turns into a cross, the bar
 * stretches with a little spring and the rows come out of a blur one after another; the page dims. Closing runs it all
 * back into the bar. No second window opens: the bar is the menu. In the reader's own colours ([MainActivity.readerTint]).
 */
internal class BarMenu(private val a:MainActivity,private val bar:View,private val button:View,private val items:List<ButtonMenu.Item>):MenuClosable{
    private var view:MenuView?=null
    private var clock:ValueAnimator?=null
    private var closing=false
    private val reduced get()=a.reducedMotion

    fun open(){
        val host=bar.parent as? FrameLayout ?: return
        if(bar.width==0||!bar.isShown||bar.alpha<.5f||items.isEmpty())return
        a.buttonMenu?.close();a.buttonMenu=this
        val v=MenuView();view=v
        // over the whole host, its padding too, so that the bar's own coordinates are the menu's
        host.addView(v,FrameLayout.LayoutParams(-1,-1).apply{leftMargin=-host.paddingLeft;topMargin=-host.paddingTop;rightMargin=-host.paddingRight;bottomMargin=-host.paddingBottom})
        bar.visibility=View.INVISIBLE
        if(reduced){v.pose(1f,1f,FloatArray(v.rows.size){1f},1f);return}
        val spring=Motion.expand;val total=max(spring.duration,620L)
        clock=ValueAnimator.ofFloat(0f,total.toFloat()).apply{duration=total;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                val t=spring.interpolator.getInterpolation((ms/spring.duration).coerceIn(0f,1f))
                val rows=FloatArray(v.rows.size){i->MotionSpec.enter.getInterpolation(((ms-Motion.FAST-Motion.STEP*i)/Motion.STANDARD.toFloat()).coerceIn(0f,1f))}
                v.pose(t,MotionSpec.enter.getInterpolation((ms/Motion.STANDARD.toFloat()).coerceIn(0f,1f)),rows,MotionSpec.enter.getInterpolation((ms/Motion.STANDARD.toFloat()).coerceIn(0f,1f)))}
            start()}
    }

    /** [then]: what was chosen, run once the menu has gone back into the bar. */
    override fun close(then:(()->Unit)?){if(closing)return;closing=true
        if(a.buttonMenu===this)a.buttonMenu=null
        val v=view?:run{then?.invoke();return}
        clock?.cancel()
        fun done(){(v.parent as? ViewGroup)?.removeView(v);bar.visibility=View.VISIBLE}
        if(reduced){done();then?.invoke();return}
        // what was chosen starts while the menu is still going back (a sheet or a picker comes over it)
        then?.let{go->bar.postDelayed({go()},(Motion.STANDARD*.42f).toLong())}
        // from wherever the opening had got to
        val t0=v.t;val dim0=v.dim;val rows0=v.rowsShown.copyOf();val cross0=v.crossShown
        clock=ValueAnimator.ofFloat(0f,Motion.STANDARD.toFloat()).apply{duration=Motion.STANDARD;interpolator=LinearInterpolator()
            addUpdateListener{val ms=it.animatedValue as Float
                val out=MotionSpec.exit.getInterpolation((ms/(.35f*Motion.STANDARD.toFloat())).coerceIn(0f,1f))
                val back=MotionSpec.move.getInterpolation(((ms-.1f*Motion.STANDARD.toFloat())/(.85f*Motion.STANDARD.toFloat())).coerceIn(0f,1f))
                v.pose(t0*(1f-back),dim0*(1f-back),FloatArray(rows0.size){i->rows0[i]*(1f-out)},cross0*(1f-MotionSpec.move.getInterpolation((ms/(.75f*Motion.STANDARD.toFloat())).coerceIn(0f,1f))))}
            addListener(object:android.animation.AnimatorListenerAdapter(){override fun onAnimationEnd(x:android.animation.Animator){done()}})
            start()}
    }

    private inner class MenuView:FrameLayout(a){
        private val tint=a.readerTint
        private val light=tint?.light?:a.light
        private val ink=tint?.ink?:a.fg
        private val panel=tint?.panel?:Ui.menu(light)
        // the bar (where it starts) and its length with the rows (where it ends), in the host's coordinates
        private val from=RectF(bar.left+bar.translationX,bar.top+bar.translationY,bar.right+bar.translationX,bar.bottom+bar.translationY)
        private val to:RectF
        private val radius=a.d(22).toFloat()
        private val fill=Paint(Paint.ANTI_ALIAS_FLAG);private val path=Path();private val now=RectF()
        private val corners=floatArrayOf(0f,0f,0f,0f,radius,radius,radius,radius)
        val rows=ArrayList<View>()
        private val snapshot=ImageView(a)
        private val dotsIcon=IconView(a,"more",ink);private val crossIcon=IconView(a,"x",ink)
        private val column=LinearLayout(a).apply{orientation=LinearLayout.VERTICAL;setPadding(a.d(8),a.d(2),a.d(8),a.d(12))}
        var t=0f;var dim=0f;var rowsShown=FloatArray(0);var crossShown=0f

        init{
            setWillNotDraw(false);clipChildren=false;isClickable=true
            // above everything on the page, sheets that stand raised included
            outlineProvider=null;elevation=a.d(48).toFloat()
            items.forEachIndexed{i,it->if(it.destructive&&i>0&&!items[i-1].destructive)divider();row(it)}
            val h=a.d(2)+a.d(12)+Size.row(a,52)*rows.size+(column.childCount-rows.size)*a.d(13)
            to=RectF(from.left,from.top,from.right,from.bottom+h)
            // the bar as it is now, without its «⋯» (that turns into the cross) and its ground (the menu draws that)
            runCatching{Bitmap.createBitmap(bar.width,bar.height,Bitmap.Config.ARGB_8888)}.getOrNull()?.let{bmp->
                val bg=bar.background;val shown=button.visibility
                bar.background=null;button.visibility=View.INVISIBLE
                bar.draw(Canvas(bmp))
                button.visibility=shown;bar.background=bg
                snapshot.setImageBitmap(bmp)}
            snapshot.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
            addView(snapshot,LayoutParams(bar.width,bar.height).apply{leftMargin=from.left.toInt();topMargin=from.top.toInt()})
            for(v in listOf(dotsIcon,crossIcon)){v.importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO
                addView(v,LayoutParams(button.width,button.height).apply{leftMargin=(bar.left+bar.translationX+button.left).toInt();topMargin=(bar.top+bar.translationY+button.top).toInt()})}
            addView(column,LayoutParams(from.width().toInt(),h).apply{leftMargin=from.left.toInt();topMargin=from.bottom.toInt()})
            rowsShown=FloatArray(rows.size)
        }

        private fun divider(){val v=View(a).apply{setBackgroundColor(ColorUtils.setAlphaComponent(ink,if(light)28 else 32))}
            column.addView(v,LinearLayout.LayoutParams(-1,a.d(1)).apply{setMargins(a.d(16),a.d(6),a.d(16),a.d(6))})}

        private fun row(item:ButtonMenu.Item){
            val color=if(item.destructive)Ui.danger(light) else ink
            val bg=android.graphics.drawable.GradientDrawable().apply{cornerRadius=a.d(Radius.R20).toFloat();setColor(Color.TRANSPARENT)}
            val r=a.line().apply{gravity=Gravity.CENTER_VERTICAL;setPadding(a.d(16),0,a.d(16),0);isClickable=true;isFocusable=true;contentDescription=item.label;background=bg}
            r.addView(IconView(a,item.icon,color),LinearLayout.LayoutParams(a.d(24),a.d(24)))
            r.addView(a.text(item.label,Type.BODY,color).apply{typeface=PolkaFonts.sans(500);maxLines=1;ellipsize=android.text.TextUtils.TruncateAt.END},LinearLayout.LayoutParams(0,-2,1f).apply{leftMargin=a.d(14)})
            // under the finger the row lights up and swells a little, as in the «＋» menu
            var lit=0f;var anim:ValueAnimator?=null
            fun glow(on:Boolean){anim?.cancel();anim=ValueAnimator.ofFloat(lit,if(on)1f else 0f).apply{duration=if(on)Motion.FAST else Motion.STANDARD;interpolator=MotionSpec.enter
                addUpdateListener{lit=it.animatedValue as Float;bg.setColor(ColorUtils.setAlphaComponent(color,((if(light)20 else 38)*lit).roundToInt()));val s=1f+.025f*lit;r.scaleX=s;r.scaleY=s};start()}}
            r.setOnTouchListener{_,e->when(e.actionMasked){MotionEvent.ACTION_DOWN->glow(true);MotionEvent.ACTION_UP,MotionEvent.ACTION_CANCEL->glow(false)};false}
            r.setOnClickListener{if(!closing)close(item.act)}
            rows.add(r);column.addView(r,LinearLayout.LayoutParams(-1,Size.row(a,52)))
        }

        /** [morph]: bar 0 → menu 1 (a spring passes 1 a little); [shade]: the page dims; [shown]: each row out of its blur;
         *  [x]: the «⋯» turned into the cross. */
        fun pose(morph:Float,shade:Float,shown:FloatArray,x:Float){
            t=morph;dim=shade;rowsShown=shown;crossShown=x
            shown.forEachIndexed{i,k->val r=rows[i];r.alpha=k;r.translationY=a.d(8)*(1f-k);blur(r,a.d(8)*(1f-k))}
            // a divider comes with the row after it
            for(i in 0 until column.childCount-1){val c=column.getChildAt(i);if(c !in rows)c.alpha=shown.getOrElse(rows.indexOf(column.getChildAt(i+1))){0f}}
            dotsIcon.alpha=1f-x;crossIcon.alpha=x;crossIcon.rotation=-90f*(1f-x)
            invalidate()}

        private fun blur(v:View,r:Float){if(android.os.Build.VERSION.SDK_INT<31)return
            v.setRenderEffect(if(r<.5f)null else RenderEffect.createBlurEffect(r,r,Shader.TileMode.DECAL))}

        private fun current():RectF{now.set(from.left,from.top,from.right,from.bottom+(to.bottom-from.bottom)*t);return now}
        private fun shape(r:RectF){path.rewind();path.addRoundRect(r,corners,Path.Direction.CW)}

        override fun onDraw(c:Canvas){
            if(dim>0f)c.drawColor(Ui.scrim(light,dim))
            val r=current();val k=t.coerceIn(0f,1f)
            // the bar has no shade; the menu under it takes its own as it grows
            if(k>0f)FloatShade.draw(c,a,r,radius,light,(255*k).roundToInt(),lift=Lift.OVER,bakeAs=to)
            shape(r);fill.color=panel;c.drawPath(path,fill)}

        override fun dispatchDraw(c:Canvas){shape(current());c.save();c.clipPath(path);super.dispatchDraw(c);c.restore()}

        // a tap anywhere off the rows closes it, the cross and the bar included
        override fun onTouchEvent(e:MotionEvent):Boolean{if(e.actionMasked==MotionEvent.ACTION_UP&&(e.y<from.bottom||e.y>to.bottom))close();return true}
        override fun onDetachedFromWindow(){if(view===this){clock?.cancel();bar.visibility=View.VISIBLE;if(a.buttonMenu===this@BarMenu)a.buttonMenu=null};super.onDetachedFromWindow()}
    }
}
