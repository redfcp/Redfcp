package com.redfcp

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.OpenableColumns
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

val FPS = 24

fun timecode(frame: Int): String {
    val f = frame % FPS
    val totalSec = frame / FPS
    val s = totalSec % 60
    val m = (totalSec / 60) % 60
    val h = totalSec / 3600
    return String.format("%02d:%02d:%02d:%02d", h, m, s, f)
}

data class Clip(val track: Int, var startFrame: Int, var durFrames: Int, val name: String, var srcStart: Int = 0)

class TimelineView(ctx: Context) : View(ctx) {
    val clips = mutableListOf<Clip>()
    var playheadFrame = 0
    var selectedStart = -1
    var snapEnabled = true
    var pxPerFrame = 4f
    var scrollFrame = 0f
    var onFrameChanged: ((Int) -> Unit)? = null
    var onScrub: ((Int) -> Unit)? = null
    var onChanged: (() -> Unit)? = null
    val leftPad = 100f
    val rulerH = 50f
    val trackH = 48f
    val p = Paint(Paint.ANTI_ALIAS_FLAG)
    var mode = 0
    var dragOffset = 0
    var lastX = 0f
    var pinchDist = 0f
    var pinchPx = 4f
    var pinchCenterFrame = 0f

    fun xOf(frame: Float): Float = leftPad + (frame - scrollFrame) * pxPerFrame
    fun frameOf(x: Float): Float = scrollFrame + (x - leftPad) / pxPerFrame

    fun setFrame(f: Int) {
        playheadFrame = f.coerceAtLeast(0)
        onFrameChanged?.invoke(playheadFrame)
        invalidate()
    }

    fun followPlayhead() {
        val rightFrame = frameOf(width.toFloat())
        if (playheadFrame > rightFrame - FPS) {
            scrollFrame = playheadFrame - (width - leftPad) / pxPerFrame * 0.2f
            if (scrollFrame < 0) scrollFrame = 0f
        }
        if (playheadFrame < scrollFrame) scrollFrame = playheadFrame.toFloat()
        invalidate()
    }

    fun clipAt(frame: Int): Clip? {
        return clips.firstOrNull { it.track == 0 && frame >= it.startFrame && frame < it.startFrame + it.durFrames }
    }

    fun endFrame(): Int {
        var end = 0
        for (c in clips) if (c.track == 0 && c.startFrame + c.durFrames > end) end = c.startFrame + c.durFrames
        return end
    }

    fun addClip(name: String, durFrames: Int) {
        addClipAt(name, 0, durFrames, 0)
    }

    fun addClipAt(name: String, start: Int, durFrames: Int, srcStart: Int) {
        clips.add(Clip(0, start, durFrames, name, srcStart))
        clips.add(Clip(1, start, durFrames, name, srcStart))
        invalidate()
    }

    fun splitAt(frame: Int): Boolean {
        val targets = clips.filter { frame > it.startFrame && frame < it.startFrame + it.durFrames }
        if (targets.isEmpty()) return false
        for (c in targets) {
            val leftDur = frame - c.startFrame
            val rightDur = c.durFrames - leftDur
            val right = Clip(c.track, frame, rightDur, c.name, c.srcStart + leftDur)
            c.durFrames = leftDur
            clips.add(right)
        }
        selectedStart = frame
        invalidate()
        onChanged?.invoke()
        return true
    }

    fun deleteSelected(): Boolean {
        if (selectedStart < 0) return false
        val exists = clips.any { it.track == 0 && it.startFrame == selectedStart }
        if (!exists) return false
        clips.removeAll { it.startFrame == selectedStart }
        selectedStart = -1
        invalidate()
        onChanged?.invoke()
        return true
    }

    fun snapPlayhead(f: Int): Int {
        if (!snapEnabled) return f
        val snapFrames = (24f / pxPerFrame).toInt().coerceIn(2, 12)
        var best = f
        var bestDist = snapFrames + 1
        val points = mutableListOf(0)
        for (c in clips) {
            if (c.track == 0) {
                points.add(c.startFrame)
                points.add(c.startFrame + c.durFrames)
            }
        }
        for (pt in points) {
            val d = Math.abs(pt - f)
            if (d < bestDist) {
                bestDist = d
                best = pt
            }
        }
        return if (bestDist <= snapFrames) best else f
    }

    fun moveSelectedTo(newStart: Int) {
        if (selectedStart < 0) return
        val moving = clips.filter { it.startFrame == selectedStart }
        if (moving.isEmpty()) return
        val dur = moving[0].durFrames
        var target = newStart.coerceAtLeast(0)
        if (snapEnabled) {
            val snapFrames = (24f / pxPerFrame).toInt().coerceIn(2, 12)
            val points = mutableListOf(0, playheadFrame)
            for (c in clips) {
                if (c.track == 0 && c.startFrame != selectedStart) {
                    points.add(c.startFrame)
                    points.add(c.startFrame + c.durFrames)
                }
            }
            var best = target
            var bestDist = snapFrames + 1
            for (pt in points) {
                val d1 = Math.abs(pt - target)
                if (d1 < bestDist) {
                    bestDist = d1
                    best = pt
                }
                val endTarget = pt - dur
                val d2 = Math.abs(endTarget - target)
                if (d2 < bestDist && endTarget >= 0) {
                    bestDist = d2
                    best = endTarget
                }
            }
            if (bestDist <= snapFrames) target = best
        }
        for (c in clips) {
            if (c.track == 0 && c.startFrame != selectedStart) {
                if (target < c.startFrame + c.durFrames && target + dur > c.startFrame) return
            }
        }
        for (c in moving) c.startFrame = target
        selectedStart = target
        invalidate()
    }

    fun clipsToString(): String {
        return clips.filter { it.track == 0 }
            .sortedBy { it.startFrame }
            .joinToString(",") { it.startFrame.toString() + ":" + it.durFrames.toString() + ":" + it.srcStart.toString() }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawColor(Color.rgb(40, 40, 40))
        p.color = Color.rgb(60, 60, 60)
        canvas.drawRect(0f, 0f, width.toFloat(), rulerH, p)
        val startF = Math.max(0, Math.floor(scrollFrame.toDouble()).toInt())
        val endF = Math.ceil(frameOf(width.toFloat()).toDouble()).toInt()
        val labelEvery = when {
            pxPerFrame >= 8f -> 1
            pxPerFrame >= 3f -> 2
            pxPerFrame >= 1.5f -> 5
            else -> 10
        }
        for (frame in startF..endF) {
            val x = xOf(frame.toFloat())
            if (frame % FPS == 0) {
                p.color = Color.LTGRAY
                p.strokeWidth = 2f
                canvas.drawLine(x, rulerH - 22f, x, rulerH, p)
                if ((frame / FPS) % labelEvery == 0) {
                    p.textSize = 22f
                    canvas.drawText(timecode(frame), x + 6f, 26f, p)
                }
            } else if (frame % 6 == 0 && pxPerFrame >= 2f) {
                p.color = Color.GRAY
                p.strokeWidth = 1f
                canvas.drawLine(x, rulerH - 12f, x, rulerH, p)
            }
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
            val x1 = xOf(c.startFrame.toFloat())
            val x2 = xOf((c.startFrame + c.durFrames).toFloat())
            if (x2 < leftPad || x1 > width) continue
            p.style = Paint.Style.FILL
            p.color = if (c.track == 0) Color.rgb(140, 190, 230) else Color.rgb(160, 220, 160)
            canvas.drawRect(x1 + 2f, top + 3f, x2 - 2f, top + trackH - 3f, p)
            if (c.startFrame == selectedStart) {
                p.style = Paint.Style.STROKE
                p.color = Color.YELLOW
                p.strokeWidth = 5f
                canvas.drawRect(x1 + 3f, top + 4f, x2 - 3f, top + trackH - 4f, p)
                p.style = Paint.Style.FILL
                p.strokeWidth = 1f
            }
            if (x2 - x1 > 50f) {
                canvas.save()
                canvas.clipRect(x1 + 4f, top + 3f, x2 - 4f, top + trackH - 3f)
                p.color = Color.BLACK
                p.textSize = 24f
                canvas.drawText(c.name, x1 + 14f, top + 24f, p)
                p.textSize = 21f
                canvas.drawText(timecode(c.durFrames), x1 + 14f, top + 46f, p)
                canvas.restore()
            }
        }
        val px = xOf(playheadFrame.toFloat())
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
        if (e.pointerCount >= 2) {
            val dx = e.getX(0) - e.getX(1)
            val dy = e.getY(0) - e.getY(1)
            val dist = Math.sqrt((dx * dx + dy * dy).toDouble()).toFloat()
            val centerX = (e.getX(0) + e.getX(1)) / 2f
            if (e.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                mode = 4
                pinchDist = dist
                pinchPx = pxPerFrame
                pinchCenterFrame = frameOf(centerX)
            } else if (e.actionMasked == MotionEvent.ACTION_MOVE && mode == 4 && pinchDist > 0) {
                pxPerFrame = (pinchPx * dist / pinchDist).coerceIn(0.5f, 24f)
                scrollFrame = pinchCenterFrame - (centerX - leftPad) / pxPerFrame
                if (scrollFrame < 0) scrollFrame = 0f
                invalidate()
            }
            return true
        }
        val f = Math.round(frameOf(e.x))
        if (e.action == MotionEvent.ACTION_DOWN) {
            lastX = e.x
            val a2Top = rulerH + 6f + 2 * (trackH + 6f)
            if (e.y >= a2Top) {
                mode = 3
                return true
            }
            if (e.y > rulerH) {
                val hit = clips.firstOrNull { f >= it.startFrame && f < it.startFrame + it.durFrames }
                if (hit != null) {
                    selectedStart = hit.startFrame
                    dragOffset = f - hit.startFrame
                    mode = 2
                    invalidate()
                    return true
                } else {
                    selectedStart = -1
                    invalidate()
                }
            }
            mode = 1
            setFrame(snapPlayhead(f))
            onScrub?.invoke(playheadFrame)
            return true
        }
        if (e.action == MotionEvent.ACTION_MOVE) {
            if (mode == 2) {
                moveSelectedTo(f - dragOffset)
                return true
            }
            if (mode == 1) {
                setFrame(snapPlayhead(f))
                onScrub?.invoke(playheadFrame)
                return true
            }
            if (mode == 3) {
                scrollFrame -= (e.x - lastX) / pxPerFrame
                if (scrollFrame < 0) scrollFrame = 0f
                lastX = e.x
                invalidate()
                return true
            }
        }
        if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) {
            if (mode == 2) onChanged?.invoke()
            mode = 0
            return true
        }
        return super.onTouchEvent(e)
    }
}

class MainActivity : Activity() {

    companion object {
        init {
            System.loadLibrary("engine")
        }
    }

    var playing = false
    var loaded = false
    var baseInfo = ""
    var savedUri: String? = null
    var savedName = ""
    var savedFrames = 0
    var savedPlayhead = 0
    var savedClips = ""
    var playStartClock = 0L
    var playStartFrame = 0
    var lastShownFrame = -999
    var frameBusy = false
    var pendingFrame = -1
    var audioTrack: AudioTrack? = null
    var audioGen = 0
    val handler = Handler(Looper.getMainLooper())
    val bg = Executors.newSingleThreadExecutor()
    lateinit var timeline: TimelineView
    lateinit var info: TextView
    lateinit var playBtn: Button
    lateinit var frameView: ImageView
    external fun engineVersion(): String
    external fun engineOpen(fd: Int): String
    external fun engineFrame(seconds: Double): IntArray?
    external fun engineAudioOpen(fd: Int): String
    external fun engineAudioChunk(seconds: Double, duration: Double): ShortArray?

    fun showFrame(frame: Int) {
        if (!loaded || !::frameView.isInitialized) return
        val clip = timeline.clipAt(frame)
        if (clip == null) {
            frameView.visibility = View.GONE
            lastShownFrame = frame
            return
        }
        val srcFrame = clip.srcStart + (frame - clip.startFrame)
        if (srcFrame == lastShownFrame) return
        if (frameBusy) {
            pendingFrame = frame
            return
        }
        frameBusy = true
        bg.execute {
            val data = try {
                engineFrame(srcFrame.toDouble() / FPS)
            } catch (e: Exception) {
                null
            }
            handler.post {
                frameBusy = false
                if (data != null) {
                    val w = data[0]
                    val h = data[1]
                    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                    bmp.setPixels(data, 2, w, 0, 0, w, h)
                    frameView.setImageBitmap(bmp)
                    frameView.visibility = View.VISIBLE
                    lastShownFrame = srcFrame
                }
                val pf = pendingFrame
                pendingFrame = -1
                if (pf >= 0) showFrame(pf)
            }
        }
    }

    val tick = object : Runnable {
        override fun run() {
            if (!playing) return
            val elapsed = SystemClock.elapsedRealtime() - playStartClock
            val frame = playStartFrame + (elapsed * FPS / 1000).toInt()
            if (frame >= timeline.endFrame()) {
                stopPlaying(true)
                timeline.setFrame(timeline.endFrame())
                showFrame(timeline.playheadFrame)
                return
            }
            timeline.setFrame(frame)
            timeline.followPlayhead()
            showFrame(frame)
            handler.postDelayed(this, 20)
        }
    }

    fun startPlaying() {
        if (!loaded) return
        if (timeline.playheadFrame >= timeline.endFrame()) timeline.setFrame(0)
        playing = true
        playBtn.text = "Pause"
        playStartClock = SystemClock.elapsedRealtime()
        playStartFrame = timeline.playheadFrame
        lastShownFrame = -999
        startAudio()
        handler.post(tick)
    }

    fun stopPlaying(drain: Boolean = false) {
        playing = false
        if (::playBtn.isInitialized) playBtn.text = "Play"
        if (drain) {
            val g = audioGen
            handler.postDelayed({
                if (g == audioGen && !playing) stopAudio()
            }, 800)
        } else {
            stopAudio()
        }
        saveState()
    }

    fun startAudio() {
        stopAudio()
        val gen = ++audioGen
        val minBuf = AudioTrack.getMinBufferSize(48000,
            AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setSampleRate(48000)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build())
            .setBufferSizeInBytes(Math.max(minBuf, 192000))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        audioTrack = track
        track.play()
        Thread {
            var next = playStartFrame
            while (playing && gen == audioGen && next < timeline.endFrame()) {
                val clip = timeline.clipAt(next)
                var chunk = 24
                if (clip != null) {
                    chunk = Math.min(24, clip.startFrame + clip.durFrames - next)
                } else {
                    val nextStart = timeline.clips
                        .filter { it.track == 0 && it.startFrame > next }
                        .minOfOrNull { it.startFrame }
                    if (nextStart != null) chunk = Math.min(24, nextStart - next)
                }
                if (chunk <= 0) chunk = 1
                val samples = ShortArray(chunk * 4000)
                if (clip != null) {
                    val src = clip.srcStart + (next - clip.startFrame)
                    val data = try {
                        engineAudioChunk(src.toDouble() / FPS, chunk.toDouble() / FPS)
                    } catch (e: Exception) {
                        null
                    }
                    if (data != null) {
                        System.arraycopy(data, 0, samples, 0,
                            Math.min(data.size, samples.size))
                    }
                }
                track.write(samples, 0, samples.size)
                next += chunk
            }
        }.start()
    }

    fun stopAudio() {
        audioGen++
        try {
            audioTrack?.pause()
            audioTrack?.flush()
            audioTrack?.release()
        } catch (e: Exception) {
        }
        audioTrack = null
    }

    fun saveState() {
        if (!::timeline.isInitialized) return
        val prefs = getSharedPreferences("project", MODE_PRIVATE)
        prefs.edit()
            .putString("uri", savedUri)
            .putString("name", savedName)
            .putInt("frames", savedFrames)
            .putInt("playhead", timeline.playheadFrame)
            .putString("clips", timeline.clipsToString())
            .apply()
    }

    fun loadSaved() {
        val uriStr = savedUri ?: return
        if (loaded) return
        bg.execute {
            val result = try {
                val pfd = contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")
                val fd = pfd!!.detachFd()
                val v = engineOpen(fd)
                val pfd2 = contentResolver.openFileDescriptor(Uri.parse(uriStr), "r")
                val fd2 = pfd2!!.detachFd()
                val a = engineAudioOpen(fd2)
                v + "  |  " + a
            } catch (e: Exception) {
                "File nahi mili"
            }
            handler.post {
                if (result.contains("nahi")) {
                    info.text = result + ", + dabakar dobara chuno"
                    loaded = false
                } else {
                    loaded = true
                    info.text = baseInfo + "  |  " + result
                    lastShownFrame = -999
                    showFrame(timeline.playheadFrame)
                }
            }
        }
    }

    fun hideSystemBars() {
        try {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_FULLSCREEN
                or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
                or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                or View.SYSTEM_UI_FLAG_LAYOUT_STABLE)
        } catch (e: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideSystemBars()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val prefs = getSharedPreferences("project", MODE_PRIVATE)
        savedUri = prefs.getString("uri", null)
        savedName = prefs.getString("name", "") ?: ""
        savedFrames = prefs.getInt("frames", 0)
        savedPlayhead = prefs.getInt("playhead", 0)
        savedClips = prefs.getString("clips", "") ?: ""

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
        topBar.addView(addBtn, LinearLayout.LayoutParams(140, 100))

        val tc = TextView(this)
        tc.text = timecode(savedPlayhead)
        tc.setTextColor(Color.WHITE)
        tc.textSize = 24f
        tc.gravity = Gravity.CENTER
        topBar.addView(tc, LinearLayout.LayoutParams(0, -2, 1f))

        playBtn = Button(this)
        playBtn.text = "Play"
        playBtn.setOnClickListener {
            if (playing) stopPlaying() else startPlaying()
        }
        topBar.addView(playBtn, LinearLayout.LayoutParams(210, 100))
        root.addView(topBar)

        timeline = TimelineView(this)

        val toolBar = LinearLayout(this)
        val splitBtn = Button(this)
        splitBtn.text = "Split"
        splitBtn.setOnClickListener {
            if (timeline.splitAt(timeline.playheadFrame)) {
                info.text = "Split ho gaya " + timecode(timeline.playheadFrame) + " par"
            } else {
                info.text = "Playhead clip ke beech me rakho, phir Split dabao"
            }
        }
        toolBar.addView(splitBtn, LinearLayout.LayoutParams(0, 100, 1f))
        val deleteBtn = Button(this)
        deleteBtn.text = "Delete"
        deleteBtn.setOnClickListener {
            if (timeline.deleteSelected()) {
                info.text = "Clip delete ho gaya, gap reh gaya"
                lastShownFrame = -999
                showFrame(timeline.playheadFrame)
            } else {
                info.text = "Pehle clip par tap karke select karo"
            }
        }
        toolBar.addView(deleteBtn, LinearLayout.LayoutParams(0, 100, 1f))
        val snapBtn = Button(this)
        snapBtn.text = "Snap: ON"
        snapBtn.setOnClickListener {
            timeline.snapEnabled = !timeline.snapEnabled
            snapBtn.text = if (timeline.snapEnabled) "Snap: ON" else "Snap: OFF"
        }
        toolBar.addView(snapBtn, LinearLayout.LayoutParams(0, 100, 1f))
        root.addView(toolBar)

        info = TextView(this)
        info.setTextColor(Color.LTGRAY)
        info.textSize = 11f
        info.gravity = Gravity.CENTER
        if (savedUri != null && savedFrames > 0) {
            baseInfo = savedName + "  |  " + timecode(savedFrames)
            info.text = baseInfo + "  |  load ho raha hai..."
        } else {
            info.text = "+ dabakar ProRes proxy chuno"
        }
        root.addView(info)
        info.text = info.text.toString() + "  |  " + engineVersion()

        val previewBox = FrameLayout(this)
        previewBox.setBackgroundColor(Color.BLACK)
        frameView = ImageView(this)
        frameView.scaleType = ImageView.ScaleType.FIT_CENTER
        previewBox.addView(frameView, FrameLayout.LayoutParams(-1, -1))
        root.addView(previewBox, LinearLayout.LayoutParams(-1, 0, 1f))

        timeline.onFrameChanged = { f -> tc.text = timecode(f) }
        timeline.onScrub = { f ->
            if (playing) stopPlaying()
            showFrame(f)
        }
        timeline.onChanged = {
            saveState()
            if (!playing) {
                lastShownFrame = -999
                showFrame(timeline.playheadFrame)
            }
        }
        if (savedUri != null && savedFrames > 0) {
            if (savedClips.isNotEmpty()) {
                for (part in savedClips.split(",")) {
                    val nums = part.split(":")
                    if (nums.size == 3) {
                        timeline.addClipAt(savedName, nums[0].toInt(), nums[1].toInt(), nums[2].toInt())
                    }
                }
            }
            if (timeline.clips.isEmpty()) timeline.addClip(savedName, savedFrames)
            timeline.setFrame(savedPlayhead)
        }
        val tlHeight = (100 * resources.displayMetrics.density).toInt()
        root.addView(timeline, LinearLayout.LayoutParams(-1, tlHeight))
        setContentView(root)
        hideSystemBars()
        loadSaved()
    }

    override fun onBackPressed() {
        moveTaskToBack(true)
    }

    override fun onPause() {
        super.onPause()
        saveState()
        if (playing) stopPlaying()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        hideSystemBars()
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
        timeline.selectedStart = -1
        timeline.scrollFrame = 0f
        timeline.addClip(name, frames)
        timeline.setFrame(0)
        savedUri = uri.toString()
        savedName = name
        savedFrames = frames
        savedPlayhead = 0
        loaded = false
        lastShownFrame = -999
        saveState()
        loadSaved()
    }
}
