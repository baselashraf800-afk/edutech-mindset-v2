package com.edutechmindset.app

import android.Manifest
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.media.MediaRecorder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

class SmartWhiteboardActivity : AppCompatActivity() {

    enum class Tool { PEN, HIGHLIGHTER, ERASER, LASER, LINE, ARROW, RECT, CIRCLE, TEXT }
    enum class BgMode { WHITE, CHALKBOARD, LINED, GRID_AXES, IMAGE }

    data class Stroke(
        val tool: Tool,
        val color: Int,
        val width: Float,
        val path: Path,
        val startX: Float = 0f,
        val startY: Float = 0f,
        var endX: Float = 0f,
        var endY: Float = 0f,
        val textContent: String = ""
    )

    private lateinit var canvasView: WhiteboardView
    private lateinit var pageLabel: TextView
    private lateinit var toolbarLayout: LinearLayout
    private lateinit var recBtn: Button
    private val pages = mutableListOf(mutableListOf<Stroke>())
    private val redoStacks = mutableListOf(mutableListOf<Stroke>())
    private val pageBgBitmaps = mutableMapOf<Int, Bitmap>()
    private var currentPageIndex = 0
    private var toolbarVisible = true
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private var mediaRecorder: MediaRecorder? = null
    private var isRecordingAudio = false
    private var recordingTempFile: File? = null
    private var recStartTimeMs = 0L
    private val recHandler = Handler(Looper.getMainLooper())
    private val recTicker = object : Runnable {
        override fun run() {
            if (!isRecordingAudio) return
            val sec = ((System.currentTimeMillis() - recStartTimeMs) / 1000L).coerceAtLeast(0L)
            recBtn.text = String.format("⏹ %02d:%02d", sec / 60, sec % 60)
            recHandler.postDelayed(this, 500L)
        }
    }

    private val pickBgImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadBgImageFromUri(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = FrameLayout(this).apply {
            setBackgroundColor(Color.parseColor("#0F172A"))
        }

        canvasView = WhiteboardView(this).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            bindStrokes(pages[0], redoStacks[0], pageBgBitmaps[0])
        }
        root.addView(canvasView)

        // Optional background image passed from MoonBookReader ("اشرح الصفحة على السبورة")
        val initialBgPath = intent.getStringExtra("BG_IMAGE_PATH")
        if (!initialBgPath.isNullOrBlank() && File(initialBgPath).exists()) {
            ioExecutor.execute {
                try {
                    val bmp = BitmapFactory.decodeFile(initialBgPath)
                    if (bmp != null) {
                        pageBgBitmaps[0] = bmp
                        runOnUiThread {
                            canvasView.setBgImage(bmp)
                            Toast.makeText(this, "📖 تم فتح صفحة الكتاب على السبورة للشرح", Toast.LENGTH_SHORT).show()
                        }
                    }
                } catch (_: Exception) {}
            }
        }

        // Top compact bar
        val topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(Color.parseColor("#DD0F172A"))
            setPadding(12, 10, 12, 10)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP
            )
        }

        val closeBtn = makePill("✕", "#334155") { finish() }
        val undoBtn = makePill("↩", "#1E293B") { canvasView.undo() }
        val redoBtn = makePill("↪", "#1E293B") { canvasView.redo() }
        val clearBtn = makePill("🧹", "#7F1D1D") { canvasView.clearAll() }
        val prevPageBtn = makePill("◀", "#1E293B") { switchPage(currentPageIndex - 1) }
        pageLabel = TextView(this).apply {
            text = "1/1"
            setTextColor(Color.WHITE)
            textSize = 12f
            setPadding(8, 0, 8, 0)
        }
        val nextPageBtn = makePill("▶+", "#1E293B") {
            if (currentPageIndex == pages.lastIndex) {
                pages.add(mutableListOf())
                redoStacks.add(mutableListOf())
            }
            switchPage(currentPageIndex + 1)
        }
        recBtn = makePill("🎙️ شرح صوتي", "#BE123C") { toggleVoiceRecording() }
        val bgImgBtn = makePill("🖼 إدراج صورة", "#0F766E") { pickBgImageLauncher.launch("image/*") }
        val savePngBtn = makePill("📸 PNG", "#0369A1") { exportCurrentPagePng() }
        val savePdfBtn = makePill("📄 PDF", "#0284C7") { exportAllPagesPdf() }
        val toggleToolsBtn = makePill("👁", "#4F46E5") {
            toolbarVisible = !toolbarVisible
            toolbarLayout.visibility = if (toolbarVisible) View.VISIBLE else View.GONE
        }

        val topScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val topInner = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(closeBtn)
            addView(undoBtn)
            addView(redoBtn)
            addView(clearBtn)
            addView(prevPageBtn)
            addView(pageLabel)
            addView(nextPageBtn)
            addView(recBtn)
            addView(bgImgBtn)
            addView(savePngBtn)
            addView(savePdfBtn)
        }
        topScroll.addView(topInner)
        topBar.addView(topScroll)
        topBar.addView(toggleToolsBtn)
        root.addView(topBar)

        // Bottom tools & backgrounds bar
        toolbarLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#E60F172A"))
            setPadding(12, 10, 12, 14)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
            )
        }

        val toolsScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val toolsRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            addView(makePill("✏️ قلم", "#0284C7") { canvasView.currentTool = Tool.PEN })
            addView(makePill("🖍 تحديد", "#D97706") { canvasView.currentTool = Tool.HIGHLIGHTER })
            addView(makePill("🔴 ليزر", "#E11D48") { canvasView.currentTool = Tool.LASER })
            addView(makePill("🔤 نص", "#7C3AED") {
                canvasView.currentTool = Tool.TEXT
                Toast.makeText(this@SmartWhiteboardActivity, "اضغط في أي مكان على السبورة لكتابة النص", Toast.LENGTH_SHORT).show()
            })
            addView(makePill("🧽 ممحاة", "#475569") { canvasView.currentTool = Tool.ERASER })
            addView(makePill("📏 خط", "#334155") { canvasView.currentTool = Tool.LINE })
            addView(makePill("➡ سهم", "#334155") { canvasView.currentTool = Tool.ARROW })
            addView(makePill("▭ مستطيل", "#334155") { canvasView.currentTool = Tool.RECT })
            addView(makePill("◯ دائرة", "#334155") { canvasView.currentTool = Tool.CIRCLE })
        }
        toolsScroll.addView(toolsRow)

        val styleScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val styleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 8, 0, 0)
            val colors = listOf("#0F172A", "#FFFFFF", "#0284C7", "#EF4444", "#10B981", "#F59E0B", "#A855F7")
            colors.forEach { hex ->
                val dot = View(this@SmartWhiteboardActivity).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.parseColor(hex))
                        setStroke(3, Color.parseColor("#94A3B8"))
                    }
                    layoutParams = LinearLayout.LayoutParams(48, 48).apply { setMargins(5, 4, 5, 4) }
                    setOnClickListener { canvasView.currentColor = Color.parseColor(hex) }
                }
                addView(dot)
            }
            addView(makePill("S", "#1E293B") { canvasView.penThickness = 5f })
            addView(makePill("M", "#1E293B") { canvasView.penThickness = 9f })
            addView(makePill("L", "#1E293B") { canvasView.penThickness = 15f })
            addView(makePill("⬜ بيضاء", "#1E293B") { canvasView.setBg(BgMode.WHITE) })
            addView(makePill("🟩 طباشير", "#064E3B") { canvasView.setBg(BgMode.CHALKBOARD) })
            addView(makePill("📄 مسطّرة", "#1E3A8A") { canvasView.setBg(BgMode.LINED) })
            addView(makePill("📐 مربعات", "#312E81") { canvasView.setBg(BgMode.GRID_AXES) })
        }
        styleScroll.addView(styleRow)

        toolbarLayout.addView(toolsScroll)
        toolbarLayout.addView(styleScroll)
        root.addView(toolbarLayout)

        setContentView(root)
    }

    private fun loadBgImageFromUri(uri: Uri) {
        ioExecutor.execute {
            try {
                val bmp = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                if (bmp != null) {
                    pageBgBitmaps[currentPageIndex] = bmp
                    runOnUiThread {
                        canvasView.setBgImage(bmp)
                        Toast.makeText(this, "✅ تم إدراج الصورة كخلفية للشرح", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "❌ تعذر فتح الصورة: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun toggleVoiceRecording() {
        if (isRecordingAudio) {
            stopVoiceRecording()
            return
        }
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "⚠️ يرجى منح إذن الميكروفون لتسجيل صوت الشرح", Toast.LENGTH_LONG).show()
            return
        }
        try {
            val outFile = File(cacheDir, "wb_voice_${System.currentTimeMillis()}.m4a")
            val mr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
            mr.setAudioSource(MediaRecorder.AudioSource.MIC)
            mr.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
            mr.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            mr.setAudioSamplingRate(44100)
            mr.setAudioEncodingBitRate(128000)
            mr.setOutputFile(outFile.absolutePath)
            mr.prepare()
            mr.start()
            mediaRecorder = mr
            recordingTempFile = outFile
            isRecordingAudio = true
            recStartTimeMs = System.currentTimeMillis()
            recBtn.background = GradientDrawable().apply { setColor(Color.parseColor("#DC2626")); cornerRadius = 24f }
            recHandler.post(recTicker)
            Toast.makeText(this, "🎙️ بدأ تسجيل شرح السبورة الصوتي...", Toast.LENGTH_SHORT).show()
        } catch (e: Exception) {
            Toast.makeText(this, "❌ تعذر بدء التسجيل: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopVoiceRecording() {
        isRecordingAudio = false
        recHandler.removeCallbacks(recTicker)
        recBtn.text = "🎙️ شرح صوتي"
        recBtn.background = GradientDrawable().apply { setColor(Color.parseColor("#BE123C")); cornerRadius = 24f }
        try {
            mediaRecorder?.stop()
            mediaRecorder?.release()
        } catch (_: Exception) {}
        mediaRecorder = null

        val temp = recordingTempFile ?: return
        if (!temp.exists() || temp.length() < 100) return
        ioExecutor.execute {
            val bytes = temp.readBytes()
            val name = "EduTech_LessonVoice_${System.currentTimeMillis()}.m4a"
            val res = EduFileSaver.saveBytes(this, bytes, name, "audio/mp4")
            temp.delete()
            runOnUiThread {
                if (res.ok) {
                    Toast.makeText(this, "✅ حُفظ الشرح الصوتي في مجلدي (Audio)", Toast.LENGTH_LONG).show()
                    EduFileSaver.shareFile(this, res.filePath, "audio/mp4")
                }
            }
        }
    }

    private fun switchPage(idx: Int) {
        if (idx < 0 || idx >= pages.size) return
        currentPageIndex = idx
        canvasView.bindStrokes(pages[currentPageIndex], redoStacks[currentPageIndex], pageBgBitmaps[currentPageIndex])
        pageLabel.text = "${currentPageIndex + 1}/${pages.size}"
    }

    private fun promptAddTextAt(x: Float, y: Float) {
        val input = EditText(this).apply {
            hint = "اكتب النص أو القانون هنا..."
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("🔤 إضافة نص على السبورة")
            .setView(input)
            .setPositiveButton("إضافة") { _, _ ->
                val txt = input.text.toString().trim()
                if (txt.isNotEmpty()) {
                    canvasView.addTextStroke(x, y, txt)
                }
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun exportCurrentPagePng() {
        val w = canvasView.width.coerceAtLeast(1080)
        val h = canvasView.height.coerceAtLeast(1520)
        val strokesCopy = pages[currentPageIndex].toList()
        val bgBmp = pageBgBitmaps[currentPageIndex]
        val mode = canvasView.bgMode
        Toast.makeText(this, "⏳ جارٍ حفظ الصورة PNG...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            try {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                val c = Canvas(bmp)
                canvasView.drawSnapshot(c, strokesCopy, w, h, mode, bgBmp)
                val bos = ByteArrayOutputStream()
                bmp.compress(Bitmap.CompressFormat.PNG, 95, bos)
                bmp.recycle()
                val fileName = "EduTech_Board_P${currentPageIndex + 1}_${System.currentTimeMillis()}.png"
                val res = EduFileSaver.saveBytes(this, bos.toByteArray(), fileName, "image/png")
                runOnUiThread {
                    if (res.ok) {
                        Toast.makeText(this, "✅ حُفظت الصورة في مجلدي (Images)", Toast.LENGTH_LONG).show()
                        EduFileSaver.shareFile(this, res.filePath, "image/png")
                    } else {
                        Toast.makeText(this, "❌ تعذر الحفظ: ${res.error}", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "❌ خطأ: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun exportAllPagesPdf() {
        val w = canvasView.width.coerceAtLeast(1080)
        val h = canvasView.height.coerceAtLeast(1520)
        val snapshotPages = pages.map { it.toList() }
        val mode = canvasView.bgMode
        Toast.makeText(this, "⏳ جارٍ تصدير السبورة PDF...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            try {
                val doc = PdfDocument()
                snapshotPages.forEachIndexed { idx, strokeList ->
                    val pageInfo = PdfDocument.PageInfo.Builder(w, h, idx + 1).create()
                    val page = doc.startPage(pageInfo)
                    canvasView.drawSnapshot(page.canvas, strokeList, w, h, mode, pageBgBitmaps[idx])
                    doc.finishPage(page)
                }
                val bos = ByteArrayOutputStream()
                doc.writeTo(bos)
                doc.close()
                val fileName = "EduTech_Whiteboard_${System.currentTimeMillis()}.pdf"
                val res = EduFileSaver.saveBytes(this, bos.toByteArray(), fileName, "application/pdf")
                runOnUiThread {
                    if (res.ok) {
                        Toast.makeText(this, "✅ حُفظت السبورة PDF في Downloads/EduTech_Mindset/PDF", Toast.LENGTH_LONG).show()
                        EduFileSaver.shareFile(this, res.filePath, "application/pdf")
                    } else {
                        Toast.makeText(this, "❌ تعذر الحفظ: ${res.error}", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "❌ خطأ التصدير: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun makePill(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 11.5f
            isAllCaps = false
            minWidth = 0
            minimumWidth = 0
            minHeight = 0
            minimumHeight = 0
            background = GradientDrawable().apply {
                setColor(Color.parseColor(bgHex))
                cornerRadius = 24f
            }
            setPadding(18, 9, 18, 9)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(5, 3, 5, 3) }
            setOnClickListener { onClick() }
        }
    }

    override fun onDestroy() {
        if (isRecordingAudio) stopVoiceRecording()
        recHandler.removeCallbacksAndMessages(null)
        ioExecutor.shutdownNow()
        super.onDestroy()
    }

    inner class WhiteboardView(ctx: Context) : View(ctx) {
        var currentTool = Tool.PEN
        var currentColor = Color.parseColor("#0F172A")
        var bgMode = BgMode.WHITE
        var penThickness = 7f
        private var bgBitmap: Bitmap? = null
        private var strokes = mutableListOf<Stroke>()
        private var redoList = mutableListOf<Stroke>()
        private var activeStroke: Stroke? = null
        private val laserHandler = Handler(Looper.getMainLooper())
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 46f
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG)

        fun bindStrokes(list: MutableList<Stroke>, redo: MutableList<Stroke>, bg: Bitmap?) {
            strokes = list
            redoList = redo
            bgBitmap = bg
            if (bg != null) bgMode = BgMode.IMAGE
            invalidate()
        }

        fun setBg(mode: BgMode) {
            bgMode = mode
            if (mode != BgMode.IMAGE) {
                bgBitmap = null
                pageBgBitmaps.remove(currentPageIndex)
            }
            if (mode == BgMode.CHALKBOARD && currentColor == Color.parseColor("#0F172A")) {
                currentColor = Color.WHITE
            } else if (mode != BgMode.CHALKBOARD && currentColor == Color.WHITE) {
                currentColor = Color.parseColor("#0F172A")
            }
            invalidate()
        }

        fun setBgImage(bmp: Bitmap) {
            bgBitmap = bmp
            bgMode = BgMode.IMAGE
            invalidate()
        }

        fun addTextStroke(x: Float, y: Float, txt: String) {
            strokes.add(Stroke(Tool.TEXT, currentColor, 46f, Path(), x, y, x, y, txt))
            redoList.clear()
            invalidate()
        }

        fun undo() {
            if (strokes.isNotEmpty()) {
                redoList.add(strokes.removeAt(strokes.lastIndex))
                invalidate()
            }
        }

        fun redo() {
            if (redoList.isNotEmpty()) {
                strokes.add(redoList.removeAt(redoList.lastIndex))
                invalidate()
            }
        }

        fun clearAll() {
            strokes.clear()
            redoList.clear()
            invalidate()
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            val x = event.x
            val y = event.y
            if (currentTool == Tool.TEXT) {
                if (event.actionMasked == MotionEvent.ACTION_UP) {
                    promptAddTextAt(x, y)
                }
                return true
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val path = Path().apply { moveTo(x, y) }
                    val w = when (currentTool) {
                        Tool.HIGHLIGHTER -> penThickness * 3.8f
                        Tool.ERASER -> 42f
                        Tool.LASER -> 12f
                        else -> penThickness
                    }
                    val col = when (currentTool) {
                        Tool.ERASER -> if (bgMode == BgMode.CHALKBOARD) Color.parseColor("#0B3B2E") else Color.WHITE
                        Tool.HIGHLIGHTER -> Color.argb(95, Color.red(currentColor), Color.green(currentColor), Color.blue(currentColor))
                        Tool.LASER -> Color.parseColor("#FF2D55")
                        else -> currentColor
                    }
                    val st = Stroke(currentTool, col, w, path, x, y, x, y)
                    activeStroke = st
                    strokes.add(st)
                    redoList.clear()
                    invalidate()
                }
                MotionEvent.ACTION_MOVE -> {
                    activeStroke?.let { st ->
                        st.endX = x
                        st.endY = y
                        if (st.tool in listOf(Tool.PEN, Tool.HIGHLIGHTER, Tool.ERASER, Tool.LASER)) {
                            st.path.lineTo(x, y)
                        }
                        invalidate()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val finished = activeStroke
                    activeStroke = null
                    if (finished?.tool == Tool.LASER) {
                        laserHandler.postDelayed({
                            strokes.remove(finished)
                            invalidate()
                        }, 900L)
                    }
                    invalidate()
                }
            }
            return true
        }

        override fun onDraw(canvas: Canvas) {
            drawSnapshot(canvas, strokes, width, height, bgMode, bgBitmap)
        }

        fun drawSnapshot(canvas: Canvas, list: List<Stroke>, w: Int, h: Int, mode: BgMode, customBg: Bitmap?) {
            if (mode == BgMode.IMAGE && customBg != null && !customBg.isRecycled) {
                canvas.drawColor(Color.parseColor("#0F172A"))
                val fit = minOf(w.toFloat() / customBg.width.coerceAtLeast(1), h.toFloat() / customBg.height.coerceAtLeast(1))
                val dw = customBg.width * fit
                val dh = customBg.height * fit
                val left = (w - dw) / 2f
                val top = (h - dh) / 2f
                canvas.drawBitmap(customBg, null, RectF(left, top, left + dw, top + dh), null)
            } else when (mode) {
                BgMode.CHALKBOARD -> canvas.drawColor(Color.parseColor("#0B3B2E"))
                BgMode.LINED -> {
                    canvas.drawColor(Color.parseColor("#FFFDF7"))
                    gridPaint.color = Color.parseColor("#CBD5E1")
                    gridPaint.strokeWidth = 2f
                    var y = 120f
                    while (y < h) {
                        canvas.drawLine(0f, y, w.toFloat(), y, gridPaint)
                        y += 68f
                    }
                }
                BgMode.GRID_AXES -> {
                    canvas.drawColor(Color.WHITE)
                    gridPaint.color = Color.parseColor("#E2E8F0")
                    gridPaint.strokeWidth = 1.5f
                    var x = 0f
                    while (x < w) { canvas.drawLine(x, 0f, x, h.toFloat(), gridPaint); x += 56f }
                    var y = 0f
                    while (y < h) { canvas.drawLine(0f, y, w.toFloat(), y, gridPaint); y += 56f }
                    gridPaint.color = Color.parseColor("#0284C7")
                    gridPaint.strokeWidth = 4f
                    canvas.drawLine(w / 2f, 0f, w / 2f, h.toFloat(), gridPaint)
                    canvas.drawLine(0f, h / 2f, w.toFloat(), h / 2f, gridPaint)
                }
                else -> canvas.drawColor(Color.WHITE)
            }
            for (st in list) {
                if (st.tool == Tool.TEXT) {
                    textPaint.color = st.color
                    canvas.drawText(st.textContent, st.startX, st.startY, textPaint)
                    continue
                }
                paint.color = st.color
                paint.strokeWidth = st.width
                when (st.tool) {
                    Tool.LINE -> canvas.drawLine(st.startX, st.startY, st.endX, st.endY, paint)
                    Tool.ARROW -> {
                        canvas.drawLine(st.startX, st.startY, st.endX, st.endY, paint)
                        val angle = atan2((st.endY - st.startY).toDouble(), (st.endX - st.startX).toDouble())
                        val len = 30.0
                        canvas.drawLine(st.endX, st.endY, (st.endX - len * cos(angle - 0.5)).toFloat(), (st.endY - len * sin(angle - 0.5)).toFloat(), paint)
                        canvas.drawLine(st.endX, st.endY, (st.endX - len * cos(angle + 0.5)).toFloat(), (st.endY - len * sin(angle + 0.5)).toFloat(), paint)
                    }
                    Tool.RECT -> canvas.drawRect(st.startX, st.startY, st.endX, st.endY, paint)
                    Tool.CIRCLE -> {
                        val r = hypot((st.endX - st.startX).toDouble(), (st.endY - st.startY).toDouble()).toFloat()
                        canvas.drawCircle(st.startX, st.startY, r, paint)
                    }
                    else -> canvas.drawPath(st.path, paint)
                }
            }
        }
    }
}
