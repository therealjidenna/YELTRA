package com.yeltra.browser

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.core.graphics.PathParser

/** Icon path data on a 24x24 grid. Drawn in code so no extra resource files are needed. */
object Icons {
    const val BACK = "M15,5 L8,12 L15,19"
    const val FWD = "M9,5 L16,12 L9,19"
    const val SHARE = "M12,3 L12,15 M8,7 L12,3 L16,7 M7,10 L5,10 L5,21 L19,21 L19,10 L17,10"
    const val DOTS = "M3.4,12 a1.6,1.6 0 1,0 3.2,0 a1.6,1.6 0 1,0 -3.2,0 M10.4,12 a1.6,1.6 0 1,0 3.2,0 a1.6,1.6 0 1,0 -3.2,0 M17.4,12 a1.6,1.6 0 1,0 3.2,0 a1.6,1.6 0 1,0 -3.2,0"
    const val RELOAD = "M19,12 A7,7 0 1,1 16.9,7.05 M16.9,3 L16.9,7.2 L21,7.2"
    const val CLOSE = "M6,6 L18,18 M18,6 L6,18"
    const val PLUS = "M12,5 L12,19 M5,12 L19,12"
    const val SHIELD = "M12,2.5 L4.5,5.5 L4.5,11.5 C4.5,16.5 7.7,20.3 12,21.5 C16.3,20.3 19.5,16.5 19.5,11.5 L19.5,5.5 Z"
}

class PathIcon(data: String, private val stroke: Boolean, var iconColor: Int) : Drawable() {
    private val path: Path = PathParser.createPathFromPathData(data)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private var alphaValue = 255

    override fun draw(canvas: Canvas) {
        val b = bounds
        if (b.isEmpty) return
        val s = minOf(b.width(), b.height()) / 24f
        canvas.save()
        canvas.translate(b.left + (b.width() - 24 * s) / 2f, b.top + (b.height() - 24 * s) / 2f)
        canvas.scale(s, s)
        paint.color = iconColor
        paint.alpha = alphaValue
        paint.style = if (stroke) Paint.Style.STROKE else Paint.Style.FILL
        paint.strokeWidth = 2f
        canvas.drawPath(path, paint)
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {
        alphaValue = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
