package com.edutechmindset.app

import android.app.AlertDialog
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.pdf.PdfDocument
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.*
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.Executors

class SmartDocScannerActivity : AppCompatActivity() {

    private val scannedPages = mutableListOf<Bitmap>()
    private var enhanceContrast = true
    private lateinit var previewContainer: LinearLayout
    private lateinit var countLabel: TextView
    private var pendingCameraFile: File? = null
    private val ioExecutor = Executors.newSingleThreadExecutor()

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = pendingCameraFile
        if (ok && file != null && file.exists()) {
            decodeAndAddFile(file)
        }
    }

    private val pickImagesLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isNotEmpty()) decodeAndAddUris(uris)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#0B1120"))
            setPadding(20, 20, 20, 20)
        }

        // Top Bar
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 14)
            addView(makeBtn("✕ إغلاق", "#334155") { finish() })
            addView(TextView(this@SmartDocScannerActivity).apply {
                text = "  📷 الماسح الذكي (PDF)"
                setTextColor(Color.WHITE)
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            countLabel = TextView(this@SmartDocScannerActivity).apply {
                text = "0 صفحات"
                setTextColor(Color.parseColor("#38BDF8"))
                textSize = 13f
                typeface = Typeface.DEFAULT_BOLD
            }
            addView(countLabel)
        }
        root.addView(top)

        // Action Row (Camera + Gallery + Filter toggle)
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, 14)
            addView(makeFullBtn("📸 تصوير ورقة", "#0284C7") { launchCamera() })
            addView(makeFullBtn("🖼 من المعرض", "#4F46E5") { pickImagesLauncher.launch("image/*") })
        }
        root.addView(actions)

        val filterToggle = CheckBox(this).apply {
            text = "✨ تحسين تلقائي لوضوح الورقة والنصوص (فلتر مسح ضوئي)"
            isChecked = enhanceContrast
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            setPadding(8, 0, 8, 12)
            setOnCheckedChangeListener { _, checked -> enhanceContrast = checked }
        }
        root.addView(filterToggle)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        previewContainer = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        scroll.addView(previewContainer)
        root.addView(scroll)

        // Bottom Export Bar
        val exportBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 12, 0, 4)
            addView(makeFullBtn("📄 حفظ ومشاركة PDF الآن", "#059669") { promptAndBuildPdf() })
        }
        root.addView(exportBar)

        setContentView(root)
        renderPreviews()
    }

    private fun launchCamera() {
        try {
            val photoFile = File(cacheDir, "scan_${System.currentTimeMillis()}.jpg")
            pendingCameraFile = photoFile
            val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", photoFile)
            takePhotoLauncher.launch(uri)
        } catch (e: Exception) {
            Toast.makeText(this, "❌ تعذر فتح الكاميرا: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun decodeAndAddFile(file: File) {
        Toast.makeText(this, "⏳ جارٍ معالجة الصفحة...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            try {
                val bmp = decodeScaledBitmap(file.absolutePath)
                file.delete()
                if (bmp != null) {
                    val finalBmp = if (enhanceContrast) applyDocumentFilter(bmp) else bmp
                    runOnUiThread {
                        scannedPages.add(finalBmp)
                        renderPreviews()
                    }
                }
            } catch (_: Exception) {}
        }
    }

    private fun decodeAndAddUris(uris: List<Uri>) {
        Toast.makeText(this, "⏳ جارٍ تجهيز ${uris.size} صفحة...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            val added = mutableListOf<Bitmap>()
            uris.forEach { uri ->
                try {
                    val raw = contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                    if (raw != null) {
                        val scaled = scaleDownIfNeeded(raw, 1600)
                        if (scaled !== raw) raw.recycle()
                        added.add(if (enhanceContrast) applyDocumentFilter(scaled) else scaled)
                    }
                } catch (_: Exception) {}
            }
            runOnUiThread {
                scannedPages.addAll(added)
                renderPreviews()
            }
        }
    }

    private fun decodeScaledBitmap(path: String): Bitmap? {
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(path, opts)
        var sample = 1
        while (opts.outWidth / sample > 1600 || opts.outHeight / sample > 2200) sample *= 2
        val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sample }
        return BitmapFactory.decodeFile(path, decodeOpts)
    }

    private fun scaleDownIfNeeded(bmp: Bitmap, maxDim: Int): Bitmap {
        val maxSide = maxOf(bmp.width, bmp.height)
        if (maxSide <= maxDim) return bmp
        val ratio = maxDim.toFloat() / maxSide
        return Bitmap.createScaledBitmap(bmp, (bmp.width * ratio).toInt(), (bmp.height * ratio).toInt(), true)
    }

    private fun applyDocumentFilter(src: Bitmap): Bitmap {
        val out = Bitmap.createBitmap(src.width, src.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cm = ColorMatrix(
            floatArrayOf(
                1.35f, 0f, 0f, 0f, -35f,
                0f, 1.35f, 0f, 0f, -35f,
                0f, 0f, 1.35f, 0f, -35f,
                0f, 0f, 0f, 1f, 0f
            )
        )
        val paint = Paint().apply { colorFilter = ColorMatrixColorFilter(cm) }
        canvas.drawBitmap(src, 0f, 0f, paint)
        if (out !== src) src.recycle()
        return out
    }

    private fun renderPreviews() {
        previewContainer.removeAllViews()
        countLabel.text = "${scannedPages.size} صفحات"
        if (scannedPages.isEmpty()) {
            previewContainer.addView(TextView(this).apply {
                text = "📷 التقط صوراً للدفتر أو أوراق العمل أو اختر صوراً من المعرض، وسيدمجها التطبيق في ملف PDF واحد واضح وجاهز للمشاركة عبر واتساب."
                setTextColor(Color.parseColor("#94A3B8"))
                textSize = 14f
                gravity = Gravity.CENTER
                setPadding(24, 60, 24, 40)
            })
            return
        }

        scannedPages.forEachIndexed { idx, bmp ->
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16, 14, 16, 14)
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#1E293B"))
                    cornerRadius = 22f
                    setStroke(1, Color.parseColor("#334155"))
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { setMargins(0, 0, 0, 14) }
            }
            val head = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(this@SmartDocScannerActivity).apply {
                    text = "📄 صفحة ${idx + 1}"
                    setTextColor(Color.WHITE)
                    textSize = 14f
                    typeface = Typeface.DEFAULT_BOLD
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(makeBtn("🗑 حذف", "#991B1B") {
                    val removed = scannedPages.removeAt(idx)
                    if (!removed.isRecycled) removed.recycle()
                    renderPreviews()
                })
            }
            card.addView(head)
            card.addView(ImageView(this).apply {
                setImageBitmap(bmp)
                adjustViewBounds = true
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 460).apply {
                    setMargins(0, 10, 0, 0)
                }
            })
            previewContainer.addView(card)
        }
    }

    private fun promptAndBuildPdf() {
        if (scannedPages.isEmpty()) {
            Toast.makeText(this, "أضف صفحة واحدة على الأقل أولاً", Toast.LENGTH_SHORT).show()
            return
        }
        val input = EditText(this).apply {
            setText("EduTech_Scan_${System.currentTimeMillis() / 1000}")
            setPadding(32, 24, 32, 24)
        }
        AlertDialog.Builder(this)
            .setTitle("اسم ملف PDF")
            .setView(input)
            .setPositiveButton("حفظ ومشاركة") { _, _ ->
                val raw = input.text.toString().trim().ifEmpty { "EduTech_Scan" }
                val fileName = if (raw.lowercase().endsWith(".pdf")) raw else "$raw.pdf"
                buildPdfAsync(fileName)
            }
            .setNegativeButton("إلغاء", null)
            .show()
    }

    private fun buildPdfAsync(fileName: String) {
        val pagesSnapshot = scannedPages.toList()
        Toast.makeText(this, "⏳ جارٍ إنشاء ملف PDF (${pagesSnapshot.size} صفحات)...", Toast.LENGTH_SHORT).show()
        ioExecutor.execute {
            try {
                val doc = PdfDocument()
                pagesSnapshot.forEachIndexed { idx, bmp ->
                    val pageInfo = PdfDocument.PageInfo.Builder(bmp.width, bmp.height, idx + 1).create()
                    val page = doc.startPage(pageInfo)
                    page.canvas.drawColor(Color.WHITE)
                    page.canvas.drawBitmap(bmp, 0f, 0f, null)
                    doc.finishPage(page)
                }
                val bos = ByteArrayOutputStream()
                doc.writeTo(bos)
                doc.close()
                val res = EduFileSaver.saveBytes(this, bos.toByteArray(), fileName, "application/pdf")
                runOnUiThread {
                    if (res.ok) {
                        Toast.makeText(this, "✅ تم حفظ الملف في مجلدي: ${res.displayName}", Toast.LENGTH_LONG).show()
                        EduFileSaver.shareFile(this, res.filePath, "application/pdf")
                    } else {
                        Toast.makeText(this, "❌ تعذر الحفظ: ${res.error}", Toast.LENGTH_SHORT).show()
                    }
                }
            } catch (e: Exception) {
                runOnUiThread { Toast.makeText(this, "❌ خطأ: ${e.message}", Toast.LENGTH_SHORT).show() }
            }
        }
    }

    private fun makeFullBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 13.5f
            isAllCaps = false
            background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = 24f }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(6, 0, 6, 0)
            }
            setOnClickListener { onClick() }
        }
    }

    private fun makeBtn(label: String, bgHex: String, onClick: () -> Unit): Button {
        return Button(this).apply {
            text = label
            setTextColor(Color.WHITE)
            textSize = 12f
            isAllCaps = false
            background = GradientDrawable().apply { setColor(Color.parseColor(bgHex)); cornerRadius = 20f }
            setPadding(18, 8, 18, 8)
            setOnClickListener { onClick() }
        }
    }

    override fun onDestroy() {
        scannedPages.forEach { if (!it.isRecycled) it.recycle() }
        scannedPages.clear()
        ioExecutor.shutdownNow()
        super.onDestroy()
    }
}
