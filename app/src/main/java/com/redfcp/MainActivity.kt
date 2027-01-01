package com.redfcp

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

val FPS = 24

fun timecode(frame: Int): String {
    val f = frame % FPS
    val totalSec = frame / FPS
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return String.format("%02d:%02d:%02d:%02d", h, m, s, f)
}

data class Clip(val track: Int, var startFrame: Int, var durFrames: Int, val name: String, val color: Int)

class TimelineView(ctx: Context) : View(ctx) {
    val clips = mutableListOf(
        Clip(0, 0, 4 * FPS, "Video 1", Color.rgb(46, 110, 180)),
        Clip(0, 4 * FPS, 3 * FPS, "Video 2", Color.rgb(60, 140, 90)),
        Clip(1, 0, 7 * FPS, "Music", Color.rgb(150, 90, 170))
    )
    var playheadFrame = 0
    var onFrameChanged: ((Int) -> Unit)? = null
    val pxPerFrame = 4f
    val leftPad = 110f
    val rulerH = 80f
    val trackH = 150f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setFrame(f: Int) {
        playheadFrame = f.coerceAtLeast(0)
        onFrameChanged?.invoke(playheadFrame)
        invalidate()
    }

    fun addClip() {
        var end = 0
        for (c in clips) if (c.track == 0 && c.startFrame + c.durFrames > end) end = c.startFrame + c.durFrames
        clips.add(Clip(0, end, 3 * FPS, "Video " + (clips.size + 1), Color.rgb(190, 120, 40)))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(34, 34, 34))
        p.color = Color.rgb(50, 50, 50)
        canvas.drawRect(0f, 0f, width.toFloat(), rulerH, p)
        var frame = 0
        while (leftPad + frame * pxPerFrame < width) {
            val x = leftPad + frame * pxPerFrame
            if (frame % FPS == 0) {
                p.color = Color.LTGRAY
                p.strokeWidth = 2f
                canvas.drawLine(x, rulerH - 30f, x, rulerH, p)
                p.textSize = 26f
                canvas.drawText(timecode(frame), x + 6f, 34f, p)
            } else if (frame % 6 == 0) {
                p.color = Color.GRAY
                p.strokeWidth = 1f
                canvas.drawLine(x, rulerH - 15f, x, rulerH, p)
            }
            frame++
        }
        val names = arrayOf("V1", "A1")
        for (t in 0..1) {
            val top = rulerH + 20f + t * (trackH + 20f)
            p.color = Color.rgb(45, 45, 45)
            canvas.drawRect(0f, top, width.toFloat(), top + trackH, p)
            p.color = Color.WHITE
            p.textSize = 36f
            canvas.drawText(names[t], 25f, top + trackH / 2 + 12f, p)
        }
        for (c in clips) {
            val top = rulerH + 20f + c.track * (trackH + 20f)
            val x1 = leftPad + c.startFrame * pxPerFrame
            val x2 = leftPad + (c.startFrame + c.durFrames) * pxPerFrame
            p.color = c.color
            canvas.drawRoundRect(x1 + 3f, top + 8f, x2 - 3f, top + trackH - 8f, 18f, 18f, p)
            p.color = Color.WHITE
            p.textSize = 32f
            canvas.drawText(c.name, x1 + 18f, top + 55f, p)
            p.textSize = 26f
            canvas.drawText(timecode(c.durFrames), x1 + 18f, top + 95f, p)
        }
        val px = leftPad + playheadFrame * pxPerFrame
        p.color = Color.RED
        p.strokeWidth = 5f
        canvas.drawLine(px, 0f, px, height.toFloat(), p)
        canvas.drawCircle(px, rulerH / 2, 20f, p)
        p.strokeWidth = 1f
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
            setFrame(Math.round((e.x - leftPad) / pxPerFrame))
            return true
        }
        return super.onTouchEvent(e)
    }
}

class MainActivity : Activity() {
    var playing = false
    val handler = Handler(Looper.getMainLooper())
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(34, 34, 34))
        val tc = TextView(this)
        tc.text = timecode(0)
        tc.setTextColor(Color.WHITE)
        tc.textSize = 32f
        tc.gravity = Gravity.CENTER
        tc.setPadding(0, 24, 0, 24)
        root.addView(tc)
        val timeline = TimelineView(this)
        timeline.onFrameChanged = { f -> tc.text = timecode(f) }
        root.addView(timeline, LinearLayout.LayoutParams(-1, 0, 1f))
        val bar = LinearLayout(this)
        val addBtn = Button(this)
        addBtn.text = "Clip jodo"
        addBtn.setOnClickListener { timeline.addClip() }
        val playBtn = Button(this)
        playBtn.text = "Play"
        val tick = object : Runnable {
            override fun run() {
                if (playing) {
                    timeline.setFrame(timeline.playheadFrame + 1)
                    handler.postDelayed(this, 1000L / FPS)
                }
            }
        }
        playBtn.setOnClickListener {
            playing = !playing
            playBtn.text = if (playing) "Pause" else "Play"
            if (playing) handler.post(tick)
        }
        bar.addView(addBtn, LinearLayout.LayoutParams(0, -2, 1f))
        bar.addView(playBtn, LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(bar)
        setContentView(root)
    }
}
