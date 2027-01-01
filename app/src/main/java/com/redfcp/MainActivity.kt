package com.redfcp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.jdtech.mpv.MPVLib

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

class PreviewView(ctx: Context) : SurfaceView(ctx) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val maxW = MeasureSpec.getSize(widthSpec)
        val maxH = MeasureSpec.getSize(heightSpec)
        var w = maxW
        var h = w * 9 / 16
        if (h > maxH) {
            h = maxH
            w = h * 16 / 9
        }
        setMeasuredDimension(w, h)
    }
}

class TimelineView(ctx: Context) : View(ctx) {
    val clips = mutableListOf<Clip>()
    var playheadFrame = 0
    var onFrameChanged: ((Int) -> Unit)? = null
    var onScrub: ((Int) -> Unit)? = null
    val pxPerFrame = 4f
    val leftPad = 100f
    val rulerH = 50f
    val trackH = 48f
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
                canvas.drawLine(x, rulerH - 22f, x, rulerH, p)
                if ((frame / FPS) % 2 == 0) {
                    p.textSize = 22f
                    canvas.drawText(timecode(frame), x + 6f, 26f, p)
                }
            } else if (frame % 6 == 0) {
                p.color = Color.GRAY
                p.strokeWidth = 1f
                canvas.drawLine(x, rulerH - 12f, x, rulerH, p)
            }
            frame++
        }
        val names = arrayOf("V1", "A1", "A2")
        for (t in 0..2) {
            val top = rulerH + 6f + t * (trackH + 6f)
            p.color = Color.rgb(52, 52, 52)
            canvas.drawRect(0f, top, width.toFloat(), top + trackH, p)
            p.color = Color.rgb(75, 75, 75)
            canvas.drawRect(0f, top, leftPad - 6f, top + trackH, p)
            p.color = Color.WHITE
            p.textSize = 30f
            canvas.drawText(names[t], 22f, top + trackH / 2 + 10f, p)
        }
        for (c in clips) {
            val top = rulerH + 6f + c.track * (trackH + 6f)
            val x1 = leftPad + c.startFrame * pxPerFrame
            val x2 = leftPad + (c.startFrame + c.durFrames) * pxPerFrame
            p.color = if (c.track == 0) Color.rgb(140, 190, 230) else Color.rgb(160, 220, 160)
            canvas.drawRect(x1 + 2f, top + 3f, x2 - 2f, top + trackH - 3f, p)
            p.color = Color.BLACK
            p.textSize = 24f
            canvas.drawText(c.name, x1 + 14f, top + 24f, p)
            p.textSize = 21f
            canvas.drawText(timecode(c.durFrames), x1 + 14f, top + 46f, p)
        }
        val px = leftPad + playheadFrame * pxPerFrame
        p.color = Color.RED
        p.strokeWidth = 4f
        canvas.drawLine(px, 0f, px, height.toFloat(), p)
        val tri = Path()
        tri.moveTo(px - 14f, 0f)
        tri.lineTo(px + 14f, 0f)
        tri.lineTo(px, 24f)
        tri.close()
        canvas.drawPath(tri, p)
        p.strokeWidth = 1f
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (e.action == MotionEvent.ACTION_DOWN || e.action == MotionEvent.ACTION_MOVE) {
            setFrame(Math.round((e.x - leftPad) / pxPerFrame))
            onScrub?.invoke(playheadFrame)
            return true
        }
        return super.onTouchEvent(e)
    }
}

class MainActivity : Activity() {

    companion object {
        var mpvStarted = false
    }

    var playing = false
    var loaded = false
    var surfaceReady = false
    var baseInfo = ""
    var savedUri: String? = null
    var savedName = ""
    var savedFrames = 0
    var savedPlayhead = 0
    val handler = Handler(Looper.getMainLooper())
    lateinit var timeline: TimelineView
    lateinit var info: TextView
    lateinit var playBtn: Button

    val tick = object : Runnable {
        override fun run() {
            if (playing) {
                val pos = MPVLib.getPropertyDouble("time-pos") ?: 0.0
                timeline.setFrame((pos * FPS).toInt())
                handler.postDelayed(this, 1000L / FPS)
            }
        }
    }

    fun saveState() {
        val prefs = getSharedPreferences("project", MODE_PRIVATE)
        prefs.edit()
            .putString("uri", savedUri)
            .putString("name", savedName)
            .putInt("frames", savedFrames)
            .putInt("playhead", timeline.playheadFrame)
            .apply()
    }

    fun loadSaved() {
        val uriStr = savedUri ?: return
        if (loaded || !surfaceReady) return
        try {
            val uri = Uri.parse(uriStr)
            val pfd = contentResolver.openFileDescriptor(uri, "r")
            val fd = pfd!!.detachFd()
            MPVLib.command(arrayOf("loadfile", "fd://" + fd.toString()))
            MPVLib.setPropertyBoolean("pause", true)
            loaded = true
            playing = false
            playBtn.text = "Play"
            handler.postDelayed({
                val codec = MPVLib.getPropertyString("video-codec") ?: "?"
                val w = MPVLib.getPropertyInt("width") ?: 0
                val h = MPVLib.getPropertyInt("height") ?: 0
                info.text = baseInfo + "  |  " + codec + " " + w + "x" + h
                val sec = savedPlayhead.toDouble() / FPS
                MPVLib.command(arrayOf("seek", sec.toString(), "absolute+exact"))
            }, 1500)
        } catch (e: Exception) {
            info.text = "File nahi mili, + dabakar dobara chuno"
            loaded = false
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("project", MODE_PRIVATE)
        savedUri = prefs.getString("uri", null)
        savedName = prefs.getString("name", "") ?: ""
        savedFrames = prefs.getInt("frames", 0)
        savedPlayhead = prefs.getInt("playhead", 0)

        if (!mpvStarted) {
            MPVLib.create(applicationContext)
            MPVLib.setOptionString("vo", "gpu")
            MPVLib.setOptionString("gpu-context", "android")
            MPVLib.setOptionString("gpu-api", "opengl")
            MPVLib.setOptionString("opengl-es", "yes")
            MPVLib.setOptionString("hwdec", "no")
            MPVLib.setOptionString("idle", "yes")
            MPVLib.setOptionString("keep-open", "yes")
            MPVLib.init()
            mpvStarted = true
        }

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.rgb(34, 34, 34))

        val topBar = LinearLayout(this)
        topBar.gravity = Gravity.CENTER_VERTICAL
        val addBtn = Button(this)
        addBtn.text = "+"
        addBtn.textSize = 20f
        addBtn.setOnClickListener {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            intent.type = "*/*"
            intent.addCategory(Intent.CATEGORY_OPENABLE)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            intent.addFlags(Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            startActivityForResult(intent, 1)
        }
        topBar.addView(addBtn, LinearLayout.LayoutParams(140, -2))

        val tc = TextView(this)
        tc.text = timecode(savedPlayhead)
        tc.setTextColor(Color.WHITE)
        tc.textSize = 24f
        tc.gravity = Gravity.CENTER
        topBar.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))

        playBtn = Button(this)
        playBtn.text = "Play"
        playBtn.setOnClickListener {
            playing = !playing
            playBtn.text = if (playing) "Pause" else "Play"
            MPVLib.setPropertyBoolean("pause", !playing)
            if (playing) handler.post(tick) else saveState()
        }
        topBar.addView(playBtn, LinearLayout.LayoutParams(210, -2))
        root.addView(topBar)

        info = TextView(this)
        info.setTextColor(Color.LTGRAY)
        info.textSize = 13f
        info.gravity = Gravity.CENTER
        if (savedUri != null && savedFrames > 0) {
            baseInfo = savedName + "  |  " + timecode(savedFrames)
            info.text = baseInfo + "  |  load ho raha hai..."
        } else {
            info.text = "+ dabakar ProRes proxy chuno"
        }
        root.addView(info)

        val previewBox = FrameLayout(this)
        previewBox.setBackgroundColor(Color.BLACK)
        val preview = PreviewView(this)
        val pParams = FrameLayout.LayoutParams(-2, -2)
        pParams.gravity = Gravity.CENTER
        previewBox.addView(preview, pParams)
        root.addView(previewBox, LinearLayout.LayoutParams(-1, 0, 1f))

        timeline = TimelineView(this)
        timeline.onFrameChanged = { f -> tc.text = timecode(f) }
        timeline.onScrub = { f ->
            if (loaded) MPVLib.command(arrayOf("seek", (f.toDouble() / FPS).toString(), "absolute+exact"))
        }
        if (savedUri != null && savedFrames > 0) {
            timeline.addClip(savedName, savedFrames)
            timeline.setFrame(savedPlayhead)
        }
        val tlHeight = (155 * resources.displayMetrics.density).toInt()
        root.addView(timeline, LinearLayout.LayoutParams(-1, tlHeight))
        setContentView(root)

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                MPVLib.attachSurface(holder.surface)
                MPVLib.setOptionString("vo", "gpu")
                MPVLib.setOptionString("force-window", "yes")
                surfaceReady = true
                if (loaded) {
                    handler.postDelayed({
                        val sec = timeline.playheadFrame.toDouble() / FPS
                        MPVLib.command(arrayOf("seek", sec.toString(), "absolute+exact"))
                    }, 400)
                }
            }
            override fun surfaceChanged(holder: SurfaceHolder, format: Int, w: Int, h: Int) {
                MPVLib.setPropertyString("android-surface-size", w.toString() + "x" + h.toString())
                if (w > 0 && h > 0 && !loaded) {
                    loadSaved()
                }
            }
            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                MPVLib.setOptionString("vo", "null")
                MPVLib.setOptionString("force-window", "no")
                MPVLib.detachSurface()
            }
        })
    }

    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    override fun onPause() {
        super.onPause()
        if (::timeline.isInitialized) saveState()
        if (playing) {
            playing = false
            playBtn.text = "Play"
            MPVLib.setPropertyBoolean("pause", true)
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != 1 || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (e: Exception) {
        }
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
        try {
            val r = MediaMetadataRetriever()
            r.setDataSource(this, uri)
            durMs = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLong() ?: 0L
            r.release()
        } catch (e: Exception) {
        }
        val frames = if (durMs > 0) (durMs * FPS / 1000).toInt() else 5 * FPS
        val mb = String.format("%.1f", size / 1048576.0)
        baseInfo = name + "  |  " + mb + " MB  |  " + timecode(frames)
        info.text = baseInfo
        timeline.clips.clear()
        timeline.addClip(name, frames)
        timeline.setFrame(0)
        savedUri = uri.toString()
        savedName = name
        savedFrames = frames
        savedPlayhead = 0
        loaded = false
        saveState()
        loadSaved()
    }
}
