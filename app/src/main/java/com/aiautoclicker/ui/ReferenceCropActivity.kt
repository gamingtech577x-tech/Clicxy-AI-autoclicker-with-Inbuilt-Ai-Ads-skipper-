package com.aiautoclicker.ui

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import com.aiautoclicker.AiAutoClickerApp
import com.aiautoclicker.core.NormalizedRect
import com.aiautoclicker.core.RuntimeState
import com.aiautoclicker.core.SkipReference
import com.aiautoclicker.databinding.ActivityReferenceCropBinding
import com.aiautoclicker.util.applySystemBarInsets
import java.io.File
import java.io.FileOutputStream
import java.util.UUID
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Interactive cropper allowing the user to mark an exact icon-only Skip button on an imported
 * image or captured screenshot and save it privately for genuine visual template matching.
 */
class ReferenceCropActivity : AppCompatActivity() {

    private lateinit var binding: ActivityReferenceCropBinding
    private var sourceBitmap: Bitmap? = null
    private var cropView: ImageCropView? = null
    private var tempSourcePath: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityReferenceCropBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnCancelCrop.setOnClickListener { finish() }

        val uriStr = intent.getStringExtra(EXTRA_IMAGE_URI)
        tempSourcePath = intent.getStringExtra(EXTRA_TEMP_PATH)

        val bmp = when {
            !uriStr.isNullOrBlank() -> loadBitmapFromUri(Uri.parse(uriStr))
            !tempSourcePath.isNullOrBlank() -> BitmapFactory.decodeFile(tempSourcePath)
            else -> null
        }

        if (bmp == null) {
            Toast.makeText(this, "Could not load image", Toast.LENGTH_SHORT).show()
            finish()
            return
        }

        sourceBitmap = bmp
        val cv = ImageCropView(this, bmp)
        cropView = cv
        binding.cropContainer.addView(
            cv,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val count = AiAutoClickerApp.instance.repository.loadSkipReferences().size
        binding.etRefName.setText("Skip Icon ${count + 1}")

        binding.sbRefConf.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                binding.tvRefConf.text = "Confidence threshold: ${60 + progress}%"
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        binding.btnSaveCrop.setOnClickListener { saveCroppedReference() }
    }

    override fun onDestroy() {
        tempSourcePath?.let { runCatching { File(it).delete() } }
        sourceBitmap?.recycle()
        sourceBitmap = null
        super.onDestroy()
    }

    private fun loadBitmapFromUri(uri: Uri): Bitmap? {
        return runCatching {
            contentResolver.openInputStream(uri)?.use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        }.getOrNull()
    }

    private fun saveCroppedReference() {
        val bmp = sourceBitmap ?: return
        val cv = cropView ?: return
        val norm = cv.getNormalizedCropRect()

        val x = (norm.left * bmp.width).roundToInt().coerceIn(0, bmp.width - 1)
        val y = (norm.top * bmp.height).roundToInt().coerceIn(0, bmp.height - 1)
        val w = ((norm.right - norm.left) * bmp.width).roundToInt().coerceIn(8, bmp.width - x)
        val h = ((norm.bottom - norm.top) * bmp.height).roundToInt().coerceIn(8, bmp.height - y)

        val cropped = Bitmap.createBitmap(bmp, x, y, w, h)
        val repo = AiAutoClickerApp.instance.repository
        val id = UUID.randomUUID().toString()
        val outFile = File(repo.skipRefsDir, "ref_$id.png")

        val savedOk = runCatching {
            FileOutputStream(outFile).use { fos ->
                cropped.compress(Bitmap.CompressFormat.PNG, 100, fos)
            }
        }.isSuccess
        cropped.recycle()

        if (!savedOk) {
            Toast.makeText(this, "Failed to save reference crop", Toast.LENGTH_SHORT).show()
            return
        }

        val name = binding.etRefName.text.toString().trim().ifBlank { "Skip Icon" }
        val threshold = (60 + binding.sbRefConf.progress) / 100f
        val ref = SkipReference(
            id = id,
            name = name,
            imagePath = outFile.absolutePath,
            roi = norm,
            width = w,
            height = h,
            enabled = true,
            confidenceThreshold = threshold
        )
        val list = repo.addSkipReference(ref)
        RuntimeState.setSkipReferences(list)
        AiAutoClickerApp.instance.automationEngine.invalidateTemplateCache()
        Toast.makeText(this, "Saved reference '$name' (${w}×${h}px)", Toast.LENGTH_SHORT).show()
        finish()
    }

    private class ImageCropView(
        context: android.content.Context,
        private val bitmap: Bitmap
    ) : View(context) {

        private val density = context.resources.displayMetrics.density
        private val drawBounds = RectF()
        private var cropRect = NormalizedRect(0.35f, 0.35f, 0.65f, 0.55f)
        private var dragHandle = 0 // 0=none, 1=move, 2=TL, 3=TR, 4=BL, 5=BR
        private var lastX = 0f
        private var lastY = 0f

        private val scrimPaint = Paint().apply { color = Color.argb(120, 0, 0, 0) }
        private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(45, 212, 191)
            style = Paint.Style.STROKE
            strokeWidth = 2.5f * density
        }
        private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(20, 184, 166)
            style = Paint.Style.FILL
        }
        private val handleStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.STROKE
            strokeWidth = 2f * density
        }

        fun getNormalizedCropRect(): NormalizedRect = cropRect.clamped()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val vw = width.toFloat()
            val vh = height.toFloat()
            val scale = min(vw / bitmap.width.toFloat(), vh / bitmap.height.toFloat())
            val dw = bitmap.width * scale
            val dh = bitmap.height * scale
            val dl = (vw - dw) / 2f
            val dt = (vh - dh) / 2f
            drawBounds.set(dl, dt, dl + dw, dt + dh)
            canvas.drawBitmap(bitmap, null, drawBounds, null)

            val cl = dl + cropRect.left * dw
            val ct = dt + cropRect.top * dh
            val cr = dl + cropRect.right * dw
            val cb = dt + cropRect.bottom * dh

            canvas.drawRect(dl, dt, dl + dw, ct, scrimPaint)
            canvas.drawRect(dl, cb, dl + dw, dt + dh, scrimPaint)
            canvas.drawRect(dl, ct, cl, cb, scrimPaint)
            canvas.drawRect(cr, ct, dl + dw, cb, scrimPaint)
            canvas.drawRect(cl, ct, cr, cb, borderPaint)

            val r = 10f * density
            for ((hx, hy) in listOf(cl to ct, cr to ct, cl to cb, cr to cb)) {
                canvas.drawCircle(hx, hy, r, handlePaint)
                canvas.drawCircle(hx, hy, r, handleStroke)
            }
        }

        override fun onTouchEvent(event: MotionEvent): Boolean {
            if (drawBounds.width() <= 1f || drawBounds.height() <= 1f) return false
            val x = event.x
            val y = event.y
            val cl = drawBounds.left + cropRect.left * drawBounds.width()
            val ct = drawBounds.top + cropRect.top * drawBounds.height()
            val cr = drawBounds.left + cropRect.right * drawBounds.width()
            val cb = drawBounds.top + cropRect.bottom * drawBounds.height()
            val hit = 28f * density

            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    dragHandle = when {
                        abs(x - cl) <= hit && abs(y - ct) <= hit -> 2
                        abs(x - cr) <= hit && abs(y - ct) <= hit -> 3
                        abs(x - cl) <= hit && abs(y - cb) <= hit -> 4
                        abs(x - cr) <= hit && abs(y - cb) <= hit -> 5
                        x in cl..cr && y in ct..cb -> 1
                        else -> 0
                    }
                    lastX = x
                    lastY = y
                    return dragHandle != 0
                }

                MotionEvent.ACTION_MOVE -> {
                    if (dragHandle == 0) return false
                    val dx = (x - lastX) / drawBounds.width()
                    val dy = (y - lastY) / drawBounds.height()
                    val minSpan = 0.04f
                    var l = cropRect.left
                    var t = cropRect.top
                    var r = cropRect.right
                    var b = cropRect.bottom

                    when (dragHandle) {
                        1 -> {
                            val w = r - l
                            val h = b - t
                            l = (l + dx).coerceIn(0f, 1f - w)
                            t = (t + dy).coerceIn(0f, 1f - h)
                            r = l + w
                            b = t + h
                        }
                        2 -> {
                            l = (l + dx).coerceIn(0f, r - minSpan)
                            t = (t + dy).coerceIn(0f, b - minSpan)
                        }
                        3 -> {
                            r = (r + dx).coerceIn(l + minSpan, 1f)
                            t = (t + dy).coerceIn(0f, b - minSpan)
                        }
                        4 -> {
                            l = (l + dx).coerceIn(0f, r - minSpan)
                            b = (b + dy).coerceIn(t + minSpan, 1f)
                        }
                        5 -> {
                            r = (r + dx).coerceIn(l + minSpan, 1f)
                            b = (b + dy).coerceIn(t + minSpan, 1f)
                        }
                    }
                    cropRect = NormalizedRect(l, t, r, b)
                    lastX = x
                    lastY = y
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    dragHandle = 0
                    return true
                }
            }
            return super.onTouchEvent(event)
        }
    }

    companion object {
        const val EXTRA_IMAGE_URI = "extra_image_uri"
        const val EXTRA_TEMP_PATH = "extra_temp_path"
    }
}
