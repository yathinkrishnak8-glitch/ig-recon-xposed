package com.mod.igbrowser

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable

data class BrowserTheme(
    val name: String,
    val bg: Int,
    val surface: Int,
    val card: Int,
    val border: Int,
    val text: Int,
    val subtext: Int,
    val accent: Int,
    val isLight: Boolean
)

object BrowserThemes {
    val ALL = listOf(
        BrowserTheme(
            name = "Obsidian Dark",
            bg = Color.parseColor("#121316"),
            surface = Color.parseColor("#1C1E24"),
            card = Color.parseColor("#181A20"),
            border = Color.parseColor("#2E323C"),
            text = Color.parseColor("#F1F3F5"),
            subtext = Color.parseColor("#9BA1A6"),
            accent = Color.parseColor("#5E8BFF"),
            isLight = false
        ),
        BrowserTheme(
            name = "AMOLED Black",
            bg = Color.parseColor("#000000"),
            surface = Color.parseColor("#101010"),
            card = Color.parseColor("#0C0C0C"),
            border = Color.parseColor("#262626"),
            text = Color.parseColor("#FFFFFF"),
            subtext = Color.parseColor("#8E8E93"),
            accent = Color.parseColor("#4DA3FF"),
            isLight = false
        ),
        BrowserTheme(
            name = "Rosewood Dark",
            bg = Color.parseColor("#171114"),
            surface = Color.parseColor("#24191E"),
            card = Color.parseColor("#1E1519"),
            border = Color.parseColor("#3B2831"),
            text = Color.parseColor("#F5EBEF"),
            subtext = Color.parseColor("#B59BA5"),
            accent = Color.parseColor("#E57399"),
            isLight = false
        ),
        BrowserTheme(
            name = "Paper Light",
            bg = Color.parseColor("#F6F6F4"),
            surface = Color.parseColor("#FFFFFF"),
            card = Color.parseColor("#FFFFFF"),
            border = Color.parseColor("#DFDFDA"),
            text = Color.parseColor("#161616"),
            subtext = Color.parseColor("#6E6E68"),
            accent = Color.parseColor("#2B59FF"),
            isLight = true
        )
    )
}

abstract class BaseStrokeDrawable(
    private val density: Float,
    color: Int
) : Drawable() {

    protected val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.8f * density
        this.color = color
    }

    var strokeColor: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidateSelf()
        }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class ChevronLeftDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        path.reset()
        path.moveTo(b.left + w * 0.62f, b.top + h * 0.24f)
        path.lineTo(b.left + w * 0.34f, b.top + h * 0.50f)
        path.lineTo(b.left + w * 0.62f, b.top + h * 0.76f)
        canvas.drawPath(path, paint)
    }
}

class HomeDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        path.reset()
        path.moveTo(b.left + w * 0.20f, b.top + h * 0.48f)
        path.lineTo(b.left + w * 0.50f, b.top + h * 0.22f)
        path.lineTo(b.left + w * 0.80f, b.top + h * 0.48f)
        path.moveTo(b.left + w * 0.28f, b.top + h * 0.43f)
        path.lineTo(b.left + w * 0.28f, b.top + h * 0.78f)
        path.lineTo(b.left + w * 0.72f, b.top + h * 0.78f)
        path.lineTo(b.left + w * 0.72f, b.top + h * 0.43f)
        canvas.drawPath(path, paint)
    }
}

class ExpandDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val l = b.left + w * 0.22f
        val r = b.left + w * 0.78f
        val t = b.top + h * 0.22f
        val bt = b.top + h * 0.78f
        val arm = w * 0.18f

        path.reset()
        // Top-left
        path.moveTo(l, t + arm); path.lineTo(l, t); path.lineTo(l + arm, t)
        // Top-right
        path.moveTo(r - arm, t); path.lineTo(r, t); path.lineTo(r, t + arm)
        // Bottom-left
        path.moveTo(l, bt - arm); path.lineTo(l, bt); path.lineTo(l + arm, bt)
        // Bottom-right
        path.moveTo(r - arm, bt); path.lineTo(r, bt); path.lineTo(r, bt - arm)
        canvas.drawPath(path, paint)
    }
}

class CollapseDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val l = b.left + w * 0.22f
        val r = b.left + w * 0.78f
        val t = b.top + h * 0.22f
        val bt = b.top + h * 0.78f
        val arm = w * 0.16f

        path.reset()
        // Inner-pointing corners
        path.moveTo(l + arm, t); path.lineTo(l + arm, t + arm); path.lineTo(l, t + arm)
        path.moveTo(r - arm, t); path.lineTo(r - arm, t + arm); path.lineTo(r, t + arm)
        path.moveTo(l, bt - arm); path.lineTo(l + arm, bt - arm); path.lineTo(l + arm, bt)
        path.moveTo(r, bt - arm); path.lineTo(r - arm, bt - arm); path.lineTo(r - arm, bt)
        canvas.drawPath(path, paint)
    }
}

class MoreDotsDrawable(private val density: Float, color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }

    var dotColor: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = 1.6f * density
        val gap = 5.5f * density
        canvas.drawCircle(cx, cy - gap, r, paint)
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawCircle(cx, cy + gap, r, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class PlusDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val half = b.width().coerceAtMost(b.height()) * 0.24f
        canvas.drawLine(cx - half, cy, cx + half, cy, paint)
        canvas.drawLine(cx, cy - half, cx, cy + half, paint)
    }
}

class ChevronRightDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        path.reset()
        path.moveTo(b.left + w * 0.38f, b.top + h * 0.24f)
        path.lineTo(b.left + w * 0.66f, b.top + h * 0.50f)
        path.lineTo(b.left + w * 0.38f, b.top + h * 0.76f)
        canvas.drawPath(path, paint)
    }
}

class SearchDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val cx = b.left + w * 0.44f
        val cy = b.top + h * 0.44f
        val r = w.coerceAtMost(h) * 0.22f
        canvas.drawCircle(cx, cy, r, paint)
        canvas.drawLine(cx + r * 0.72f, cy + r * 0.72f, b.left + w * 0.78f, b.top + h * 0.78f, paint)
    }
}

class AiSparkleDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val cx = b.exactCenterX()
        val cy = b.exactCenterY()
        val r = b.width().coerceAtMost(b.height()) * 0.32f
        val ir = r * 0.28f
        path.reset()
        path.moveTo(cx, cy - r)
        path.quadTo(cx + ir * 0.4f, cy - ir * 0.4f, cx + r, cy)
        path.quadTo(cx + ir * 0.4f, cy + ir * 0.4f, cx, cy + r)
        path.quadTo(cx - ir * 0.4f, cy + ir * 0.4f, cx - r, cy)
        path.quadTo(cx - ir * 0.4f, cy - ir * 0.4f, cx, cy - r)
        path.close()
        canvas.drawPath(path, paint)
    }
}

class IncognitoDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    private val path = Path()
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        // Hat brim
        canvas.drawLine(b.left + w * 0.16f, b.top + h * 0.46f, b.left + w * 0.84f, b.top + h * 0.46f, paint)
        // Hat crown
        path.reset()
        path.moveTo(b.left + w * 0.28f, b.top + h * 0.46f)
        path.lineTo(b.left + w * 0.36f, b.top + h * 0.22f)
        path.lineTo(b.left + w * 0.64f, b.top + h * 0.22f)
        path.lineTo(b.left + w * 0.72f, b.top + h * 0.46f)
        canvas.drawPath(path, paint)
        // Glasses
        val r = w * 0.11f
        val gy = b.top + h * 0.66f
        canvas.drawCircle(b.left + w * 0.34f, gy, r, paint)
        canvas.drawCircle(b.left + w * 0.66f, gy, r, paint)
        canvas.drawLine(b.left + w * 0.45f, gy, b.left + w * 0.55f, gy, paint)
    }
}

class CloseDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val l = b.left + w * 0.28f
        val r = b.left + w * 0.72f
        val t = b.top + h * 0.28f
        val bt = b.top + h * 0.72f
        canvas.drawLine(l, t, r, bt, paint)
        canvas.drawLine(r, t, l, bt, paint)
    }
}

class ResizeGripDrawable(density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        canvas.drawLine(b.left + w * 0.35f, b.top + h * 0.82f, b.left + w * 0.82f, b.top + h * 0.35f, paint)
        canvas.drawLine(b.left + w * 0.58f, b.top + h * 0.82f, b.left + w * 0.82f, b.top + h * 0.58f, paint)
    }
}

class PlayDrawable(color: Int) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        this.color = color
    }
    private val path = Path()

    var fillColor: Int
        get() = paint.color
        set(value) {
            paint.color = value
            invalidateSelf()
        }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        path.reset()
        path.moveTo(b.left + w * 0.30f, b.top + h * 0.22f)
        path.lineTo(b.left + w * 0.78f, b.top + h * 0.50f)
        path.lineTo(b.left + w * 0.30f, b.top + h * 0.78f)
        path.close()
        canvas.drawPath(path, paint)
    }

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

class PauseDrawable(private val density: Float, color: Int) : BaseStrokeDrawable(density, color) {
    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        val oldWidth = paint.strokeWidth
        paint.strokeWidth = 2.4f * density
        canvas.drawLine(b.left + w * 0.36f, b.top + h * 0.26f, b.left + w * 0.36f, b.top + h * 0.74f, paint)
        canvas.drawLine(b.left + w * 0.64f, b.top + h * 0.26f, b.left + w * 0.64f, b.top + h * 0.74f, paint)
        paint.strokeWidth = oldWidth
    }
}
