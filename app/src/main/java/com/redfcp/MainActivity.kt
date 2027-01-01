package com.redfcp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.LinearLayout
import android.widget.MediaController
import android.widget.TextView
import android.widget.VideoView

val FPS = 24

fun timecode(frame: Int): String {
    val f = frame % FPS
    val totalSec = frame / FPS
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return String.format("%02d:%02d:%02d:%02d", h, m, s, f)
}

data class Clip(val track: Int, var startFrame: Int, var durFrames: Int, val name: String)

class TimelineView(ctx: Context) : View(ctx) {
    val clips = mutableListOf<Clip>()
    var playheadFrame = 0
    var onFrameChanged: ((Int) -> Unit)? = null
    var onScrub: ((Int) -> Unit)? = null
    val pxPerFrame = 4f
    val leftPad = 100f
    val rulerH = 64f
    val trackH = 92f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)

    fun setFrame(f: Int) {
        playheadFrame = f.coerceAtLeast(0)
        onFrameChanged?.invoke(playheadFrame)
        invalidate()
    }

    fun addClip(name: String, durFrames: Int) {
        var end = 0
        for (c in clips) if (c.track == 0 && c.startFrame + c.durFrames > end) end = c.startFrame + c.durFrames
        clips.add(Clip(0, end, durFrames, name))
        clips.add(Clip(1, end, durFrames, name))
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(40, 40, 40))
        p.color = Color.rgb(60, 60, 60)
        canvas.drawRect(0f, 0f, width.toFloat(), rulerH, p)
        var frame = 0
        while (leftPad + frame * pxPerFrame < width) {
            val x = leftPad + frame * pxPerFrame
            if (frame % FPS == 0) {
                p.color = Color.LTGRAY
                p.strokeWidth = 2f
                canvas.drawLine(x, rulerH - 26f, x, rulerH, p)
                if ((frame / FPS) % 2 == 0) {
                    p.textSize = 24f
                    canvas.drawText(timecode(frame), x + 6f, 30f, p)
                }
            } else if (frame % 6 == 0) {
                p.color = Color.GRAY
                p.strokeWidth = 1f
                canvas.drawLine(x, rulerH - 14f, x, rulerH, p)
            }
            frame++
        }
        val names = arrayOf("V1", "A1", "A2")
        for (t in 0..2) {
            val top = rulerH + 10f + t * (trackH + 10f)
            p.color = Color.rgb(52, 52, 52)
            canvas.drawRect(0f, top, width.toFloat(), top + trackH, p)
            p.color = Color.rgb(75, 75, 75)
            canvas.drawRect(0f, top, leftPad - 6f, top + trackH, p)
            p.color = Color.WHITE
            p.textSize = 34f
            canvas.drawText(names[t], 22f, top + trackH / 2 + 12f, p)
        }
        for (c in clips) {
            val top = rulerH + 10f + c.track * (trackH + 10f)
            val x1 = leftPad + c.startFrame * pxPerFrame
            val x2 = leftPad + (c.startFrame + c.durFrames) * pxPerFrame
            p.color = if (c.track == 0) Color.rgb(140, 190, 230) else Color.rgb(160, 220, 160)
            canvas.drawRect(x1 + 2f, top + 4f, x2 - 2f, top + trackH - 4f, p)
            p.color = Color.BLACK
            p.textSize = 26f
            canvas.drawText(c.name, x1 + 14f, top + 38f, p)
            p.textSize = 23f
            canvas.drawText(timecode(c.durFrames), x1 + 14f, top + 72f, p)
        }
        val px = leftPad + playheadFrame * pxPerFrame
        p.color = Color.RED
        p.strokeWidth = 4f
        canvas.drawLine(px, 0f, px, height.toFloat(), p)
        p.style = Paint.Style.FILL
        val tri = android.graphics.Path()
        tri.moveTo(px - 16f, 0f)
        tri.lineTo(px + 16f, 0f)
        tri.lineTo(px, 28f)
        tri.close()
        canvas.drawPath(tri, p)
        p.strokeWidth = 1f
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
            val f = Math.round((e.x - leftPad) / pxPerFrame)
            setFrame(f)
            onScrub?.invoke(playheadFrame)
            return true
        }
        return super.onTouchEvent(e)
    }
}

class MainActivity : Activity() {
    var playing = false
    var hasVideo = false
    val handler = Handler(Looper.getMainLooper())
    lateinit var timeline: TimelineView
    lateinit var info: TextView
    lateinit var video: VideoView
    lateinit var playBtn: Button

    val tick = object : Runnable {
        override fun run() {
            if (playing) {
                if (hasVideo) {
                    timeline.setFrame(video.currentPosition * FPS / 1000)
                } else {
                    timeline.setFrame(timeline.playheadFrame + 1)
                }
                handler.postDelayed(this, 1000L / FPS)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(34, 34, 34))

        val topBar = LinearLayout(this)
        topBar.gravity = Gravity.CENTER_VERTICAL
        val addBtn = Button(this)
        addBtn.text = "+"
        addBtn.textSize = 22f
        addBtn.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            intent.type = "*/*"
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            startActivityForResult(intent, 1)
        }
        topBar.addView(addBtn, LinearLayout.LayoutParams(150, -2))
        val tc = TextView(this)
        tc.text = timecode(0)
        tc.setTextColor(Color.WHITE)
        tc.textSize = 26f
        tc.gravity = Gravity.CENTER
        topBar.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))
        playBtn = Button(this)
        playBtn.text = "Play"
        playBtn.setOnClickListener {
            playing = !playing
            playBtn.text = if (playing) "Pause" else "Play"
            if (playing) {
                if (hasVideo) video.start()
                handler.post(tick)
            } else {
                if (hasVideo) video.pause()
            }
        }
        topBar.addView(playBtn, LinearLayout.LayoutParams(220, -2))
        root.addView(topBar)

        info = TextView(this)
        info.text = "+ dabakar clip chuno"
        info.setTextColor(Color.LTGRAY)
        info.textSize = 14f
        info.gravity = Gravity.CENTER
        root.addView(info)

        video = VideoView(this)
        video.setBackgroundColor(Color.BLACK)
        root.addView(video, LinearLayout.LayoutParams(-1, 0, 1f))

        timeline = TimelineView(this)
        timeline.onFrameChanged = { f -> tc.text = timecode(f) }
        timeline.onScrub = { f ->
            if (hasVideo && !playing) video.seekTo(f * 1000 / FPS)
        }
        val tlHeight = (300 * resources.displayMetrics.density).toInt()
        root.addView(timeline, LinearLayout.LayoutParams(-1, tlHeight))
        setContentView(root)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        var name = "clip"
        var size = 0L
        val cursor = contentResolver.query(uri, null, null, null, null)
        cursor?.use {
            if (it.moveToFirst()) {
                val ni = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                val si = it.getColumnIndex(OpenableColumns.SIZE)
                if (ni >= 0) name = it.getString(ni) ?: name
                if (si >= 0) size = it.getLong(si)
            }
        }
        var durMs = 0L
        var w = "?"
        var h = "?"
        try {
            val r = MediaMetadataRetriever()
            r.setDataSource(this, uri)
            durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            w = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH) ?: "?"
            h = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT) ?: "?"
            r.release()
        } catch (e: Exception) {
        }
        val frames = if (durMs > 0) (durMs * FPS / 1000).toInt() else 5 * FPS
        val mb = String.format("%.1f", size / 1048576.0)
        info.text = name + "  |  " + mb + " MB  |  " + w + "x" + h + "  |  " + timecode(frames)
        timeline.addClip(name, frames)
        try {
            video.setVideoURI(uri)
            hasVideo = true
            video.setOnPreparedListener { it.seekTo(1) }
            video.setOnErrorListener { _, what, extra ->
                info.text = name + "  |  PLAY NAHI HUA, error " + what + "/" + extra
                true
            }
        } catch (e: Exception) {
            info.text = name + "  |  PLAY NAHI HUA"
        }
    }
}
