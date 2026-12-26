package com.aiautoclicker.engine

import android.graphics.Bitmap
import com.aiautoclicker.core.PixelRect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class OcrLineResult(
    val text: String,
    val bounds: PixelRect,
    val words: List<OcrElement>
)

data class OcrFullResult(
    val elements: List<OcrElement>,
    val lines: List<OcrLineResult>
)

class OcrEngine {

    private val recognizer = TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)

    suspend fun recognize(bitmap: Bitmap, offsetX: Int = 0, offsetY: Int = 0): List<OcrElement> {
        return recognizeFull(bitmap, offsetX, offsetY).elements
    }

    suspend fun recognizeFull(
        bitmap: Bitmap,
        offsetX: Int = 0,
        offsetY: Int = 0,
        scaleX: Float = 1f,
        scaleY: Float = 1f
    ): OcrFullResult {
        val image = InputImage.fromBitmap(bitmap, 0)
        return suspendCancellableCoroutine { cont ->
            recognizer.process(image)
                .addOnSuccessListener { visionText ->
                    if (!cont.isActive) return@addOnSuccessListener
                    val elements = mutableListOf<OcrElement>()
                    val lines = mutableListOf<OcrLineResult>()
                    for (block in visionText.textBlocks) {
                        for (line in block.lines) {
                            val lb = line.boundingBox
                            val lineWords = mutableListOf<OcrElement>()
                            for (el in line.elements) {
                                val box = el.boundingBox ?: continue
                                val pr = PixelRect(
                                    left = (box.left * scaleX).toInt() + offsetX,
                                    top = (box.top * scaleY).toInt() + offsetY,
                                    right = (box.right * scaleX).toInt() + offsetX,
                                    bottom = (box.bottom * scaleY).toInt() + offsetY
                                )
                                val oe = OcrElement(el.text, pr)
                                elements.add(oe)
                                lineWords.add(oe)
                            }
                            if (lb != null) {
                                lines.add(
                                    OcrLineResult(
                                        text = line.text,
                                        bounds = PixelRect(
                                            left = (lb.left * scaleX).toInt() + offsetX,
                                            top = (lb.top * scaleY).toInt() + offsetY,
                                            right = (lb.right * scaleX).toInt() + offsetX,
                                            bottom = (lb.bottom * scaleY).toInt() + offsetY
                                        ),
                                        words = lineWords
                                    )
                                )
                            }
                        }
                    }
                    cont.resume(OcrFullResult(elements, lines))
                }
                .addOnFailureListener { error ->
                    if (cont.isActive) {
                        cont.resumeWithException(error)
                    }
                }
        }
    }

    fun close() {
        runCatching { recognizer.close() }
    }
}
