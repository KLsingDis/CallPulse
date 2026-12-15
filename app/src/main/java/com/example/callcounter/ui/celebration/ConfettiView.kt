package com.example.callcounter.ui.celebration

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/**
 * 目标达成礼花：三组彩屑在原型的左上、右上、顶部中央迸发，带重力/旋转/渐隐，3 秒内收尾。
 */
class ConfettiView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private data class Particle(
        var x: Float,
        var y: Float,
        var vx: Float,
        var vy: Float,
        val size: Float,
        val color: Int,
        var angle: Float,
        val spin: Float,
        var life: Float,
        val decayPerSecond: Float,
        val shape: Int
    )

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val starPath = Path()
    private val particles = ArrayList<Particle>(96)
    private val colors = intArrayOf(
        Color.parseColor("#FF5A3C"),
        Color.parseColor("#FFB020"),
        Color.parseColor("#16A34A"),
        Color.parseColor("#2563EB"),
        Color.parseColor("#7C5CFF"),
        Color.parseColor("#FF7EB6")
    )
    private val random = Random(System.nanoTime())
    private val density = resources.displayMetrics.density
    private var running = false
    private var pendingStart = false
    private var startedAtMs = 0L
    private var lastFrameNanos = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            val elapsedMs = SystemClock.uptimeMillis() - startedAtMs
            if (elapsedMs >= MAX_DURATION_MS) {
                stop()
                return
            }
            val dt = if (lastFrameNanos == 0L) {
                0f
            } else {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000f).coerceAtMost(0.05f)
            }
            lastFrameNanos = frameTimeNanos
            if (dt > 0f) advance(dt)
            invalidate()
            if (particles.isNotEmpty()) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                stop()
            }
        }
    }

    fun startFireworks() {
        if (width == 0 || height == 0 || !isLaidOut) {
            pendingStart = true
            return
        }
        launch()
    }

    fun stop() {
        running = false
        pendingStart = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        if (particles.isNotEmpty()) {
            particles.clear()
            invalidate()
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (pendingStart && w > 0 && h > 0) {
            pendingStart = false
            launch()
        }
    }

    override fun onDetachedFromWindow() {
        stop()
        super.onDetachedFromWindow()
    }

    private fun launch() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        particles.clear()
        val w = width.toFloat()
        val h = height.toFloat()
        val origins = arrayOf(
            floatArrayOf(w * 0.25f, h * 0.22f),
            floatArrayOf(w * 0.75f, h * 0.22f),
            floatArrayOf(w * 0.5f, h * 0.16f)
        )
        origins.forEachIndexed { burstIndex, origin ->
            repeat(PARTICLES_PER_BURST) { i ->
                val angle = random.nextFloat() * (2f * PI.toFloat())
                val speed = (120f + random.nextFloat() * 220f) * density
                particles.add(
                    Particle(
                        x = origin[0],
                        y = origin[1],
                        vx = cos(angle) * speed,
                        vy = sin(angle) * speed - 140f * density,
                        size = (3f + random.nextFloat() * 4f) * density,
                        color = colors[(burstIndex + i) % colors.size],
                        angle = random.nextFloat() * PI.toFloat(),
                        spin = (random.nextFloat() - 0.5f) * 9f,
                        life = 1f,
                        decayPerSecond = 0.55f + random.nextFloat() * 0.45f,
                        shape = i % 3
                    )
                )
            }
        }
        startedAtMs = SystemClock.uptimeMillis()
        lastFrameNanos = 0L
        running = true
        Choreographer.getInstance().postFrameCallback(frameCallback)
        invalidate()
    }

    private fun advance(dt: Float) {
        val gravity = 420f * density * dt
        val drag = exp(-0.8f * dt)
        val bottom = height + 24f * density
        particles.forEach { p ->
            p.vy += gravity
            p.vx *= drag
            p.vy *= drag
            p.x += p.vx * dt
            p.y += p.vy * dt
            p.angle += p.spin * dt
            p.life -= p.decayPerSecond * dt
        }
        particles.removeAll { it.life <= 0f || it.y > bottom }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        for (p in particles) {
            if (p.life <= 0f) continue
            paint.color = p.color
            paint.alpha = (255f * p.life.coerceIn(0f, 1f)).toInt()
            canvas.save()
            canvas.translate(p.x, p.y)
            canvas.rotate(p.angle * 180f / PI.toFloat())
            when (p.shape) {
                0 -> canvas.drawCircle(0f, 0f, p.size * 0.5f, paint)
                1 -> canvas.drawRect(
                    -p.size * 0.5f,
                    -p.size * 0.35f,
                    p.size * 0.5f,
                    p.size * 0.35f,
                    paint
                )
                else -> {
                    starPath.reset()
                    for (s in 0 until 5) {
                        val a = s * 2f * PI.toFloat() / 5f - PI.toFloat() / 2f
                        val a2 = a + PI.toFloat() / 5f
                        val ox = cos(a) * p.size
                        val oy = sin(a) * p.size
                        val ix = cos(a2) * p.size * 0.45f
                        val iy = sin(a2) * p.size * 0.45f
                        if (s == 0) starPath.moveTo(ox, oy) else starPath.lineTo(ox, oy)
                        starPath.lineTo(ix, iy)
                    }
                    starPath.close()
                    canvas.drawPath(starPath, paint)
                }
            }
            canvas.restore()
        }
    }

    private companion object {
        const val PARTICLES_PER_BURST = 26
        const val MAX_DURATION_MS = 3000L
    }
}
