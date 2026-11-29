package app.surrealar.ui.openinar

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.util.AttributeSet
import android.view.View
import kotlin.math.hypot

/** Screen-space diagnostic overlay, intentionally not depth occluded. Main thread only. */
class RegistrationOverlay @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null): View(context,attrs) {
    internal data class ScreenPoint(val x: Float,val y: Float)
    internal data class Entry(val name: String,val check: Boolean,val source: ScreenPoint?,
        val target: ScreenPoint?,val residualM: Double,val problematic: Boolean)
    internal data class Options(val models: Boolean=true,val targets: Boolean=true,
        val vectors: Boolean=true,val labels: Boolean=true,val problemsOnly: Boolean=false)

    private var entries: List<Entry> = emptyList()
    private var options=Options()
    private val dp=resources.displayMetrics.density
    private val sp=android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP,1f,resources.displayMetrics)
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect=RectF()
    private fun color(id:Int)=androidx.core.content.ContextCompat.getColor(context,id)
    init { isClickable=false;isFocusable=false;importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO }

    internal fun update(next:List<Entry>, settings:Options=options) {
        if(entries==next && options==settings)return
        entries=next;options=settings;invalidate()
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val bg=color(app.surrealar.R.color.ar_overlay_label_bg)
        val white=color(app.surrealar.R.color.ar_overlay_text)
        for(e in entries) {
            if(options.problemsOnly && !e.problematic)continue
            val roleColor=color(if(e.check) app.surrealar.R.color.ar_registration_check else app.surrealar.R.color.ar_registration_fit)
            val warn=color(app.surrealar.R.color.ar_registration_warning)
            val a=e.source;val b=e.target
            paint.strokeWidth=2f*dp;paint.style=Paint.Style.STROKE
            if(options.vectors && a!=null && b!=null) {
                paint.color=if(e.problematic)warn else roleColor
                canvas.drawLine(a.x,a.y,b.x,b.y,paint)
                val dx=b.x-a.x;val dy=b.y-a.y;val length=hypot(dx,dy)
                if(length>12f*dp) {
                    val ux=dx/length;val uy=dy/length;val s=8f*dp
                    canvas.drawLine(b.x,b.y,b.x-s*ux+s*.5f*uy,b.y-s*uy-s*.5f*ux,paint)
                    canvas.drawLine(b.x,b.y,b.x-s*ux-s*.5f*uy,b.y-s*uy+s*.5f*ux,paint)
                }
            }
            if(options.models && a!=null) {
                paint.style=Paint.Style.FILL;paint.color=bg;canvas.drawCircle(a.x,a.y,6f*dp,paint)
                paint.style=Paint.Style.STROKE;paint.color=roleColor;canvas.drawCircle(a.x,a.y,5f*dp,paint)
            }
            if(options.targets && b!=null) {
                val s=7f*dp
                paint.style=Paint.Style.STROKE;paint.color=bg;paint.strokeWidth=4f*dp
                canvas.drawRect(b.x-s,b.y-s,b.x+s,b.y+s,paint)
                paint.color=roleColor;paint.strokeWidth=2f*dp
                canvas.drawRect(b.x-s,b.y-s,b.x+s,b.y+s,paint)
                canvas.drawLine(b.x-s,b.y,b.x+s,b.y,paint);canvas.drawLine(b.x,b.y-s,b.x,b.y+s,paint)
                if(e.problematic){paint.color=warn;canvas.drawCircle(b.x,b.y,11f*dp,paint)}
            }
            val labelAt=b?:a
            if(options.labels && labelAt!=null) {
                val label=String.format(java.util.Locale.US,"%s %s · %.3f m%s",if(e.check)"CHECK" else "FIT",
                    e.name.take(24),e.residualM,if(e.problematic)" !" else "")
                paint.textSize=12f*sp;paint.style=Paint.Style.FILL
                val w=paint.measureText(label);val pad=4f*dp
                val x=(labelAt.x-w/2).coerceIn(0f,maxOf(0f,width-w-2*pad))
                val y=(labelAt.y-15f*dp).coerceIn(paint.textSize+pad,maxOf(paint.textSize+pad,height.toFloat()-pad))
                rect.set(x-pad,y-paint.textSize-pad,x+w+pad,y+pad)
                paint.color=bg;canvas.drawRoundRect(rect,4f*dp,4f*dp,paint)
                paint.color=if(e.problematic)warn else white;canvas.drawText(label,x,y,paint)
            }
        }
    }
}
