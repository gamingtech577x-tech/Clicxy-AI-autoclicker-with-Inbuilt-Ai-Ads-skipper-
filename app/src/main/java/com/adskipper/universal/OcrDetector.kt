package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Layer 2: on-device text recognition (Google ML Kit). */
object OcrDetector {
    class OcrResult(val cands: List<Candidate>, val texts: List<String>, val countdown: Boolean, val lines: List<OcrLine> = emptyList())

    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    private suspend fun read(bmp: Bitmap): List<OcrLine> = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { res ->
                val out = ArrayList<OcrLine>()
                for (b in res.textBlocks) {
                    for (ln in b.lines) {
                        val bb = ln.boundingBox ?: continue
                        val words = ArrayList<OcrLine>()
                        for (el in ln.elements) {
                            val eb = el.boundingBox ?: continue
                            words.add(OcrLine(el.text, Rect(eb)))
                        }
                        out.add(OcrLine(ln.text, Rect(bb), words))
                    }
                }
                if (cont.isActive) cont.resume(out)
            }
            .addOnFailureListener { e ->
                if (cont.isActive) cont.resumeWithException(e)
            }
    }

    private fun scaled(r: Rect, sc: Coords.Scale): Rect = Coords.toReal(r, sc)

    suspend fun analyze(frame: Frame, menu: Rect?, sw: Int, sh: Int): OcrResult {
        val lines = read(frame.bitmap)
        val inv = Coords.scaleFor(frame.bitmap.width, frame.bitmap.height, sw, sh)
        val cands = ArrayList<Candidate>()
        val texts = ArrayList<String>()
        var countdown = false
        val realLines = ArrayList<OcrLine>()
        val screenArea = sw.toLong() * sh.toLong()

        for (l in lines) {
            texts.add(l.text.take(80))
            val r = scaled(l.rect, inv)
            if (r.isEmpty) continue
            realLines.add(OcrLine(l.text.take(80), r, l.words.map { OcrLine(it.text, scaled(it.rect, inv)) }))
            if (menu != null && Rect.intersects(menu, r)) continue
            if (r.width().toLong() * r.height().toLong() > screenArea / 10) continue
            val label = l.text.trim()
            when (Labels.classify(l.text)) {
                Labels.Kind.COUNTDOWN -> {
                    countdown = true
                    cands.add(Candidate(Source.OCR, label, r, 0f, pending = true, note = "countdown"))
                }
                Labels.Kind.SKIP, Labels.Kind.CLOSE -> {
                    val n = Labels.normalize(l.text)
                    val s = when {
                        n.endsWith(" ad") || n.endsWith(" ads") || n.contains("advertisement") || n.endsWith(" video") -> 0.86f
                        else -> 0.78f
                    }
                    cands.add(Candidate(Source.OCR, label, r, s, note = "ocr text"))
                }
                Labels.Kind.GLYPH -> {
                    if (r.width() <= sw * 0.12f && r.height() <= sh * 0.08f) {
                        cands.add(Candidate(Source.OCR, label, r, 0.45f, note = "ocr glyph"))
                    }
                }
                Labels.Kind.WEAK -> {
                    cands.add(Candidate(Source.OCR, label, r, 0.45f, weak = true, note = "ocr weak"))
                }
                null -> {
                    // "Ad 0:12 | Skip >" can come back as one line: check the first and last word.
                    val ws = l.words
                    if (ws.size in 2..5) {
                        for (w in listOf(ws.first(), ws.last())) {
                            val k = Labels.classify(w.text)
                            if (k == Labels.Kind.SKIP || k == Labels.Kind.CLOSE) {
                                val wr = scaled(w.rect, inv)
                                if (menu == null || !Rect.intersects(menu, wr)) {
                                    cands.add(Candidate(Source.OCR, w.text.trim(), wr, 0.5f, note = "ocr word"))
                                    break
                                }
                            }
                        }
                    }
                }
            }
        }
        return OcrResult(cands, texts, countdown, realLines)
    }
}
