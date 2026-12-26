package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect

enum class Source { ACCESSIBILITY, OCR, ICON, VISUAL }

/** One possible dismiss control found by one detection layer. All rects are in real screen pixels. */
class Candidate(
    val source: Source,
    val label: String,
    val rect: Rect,
    val score: Float,
    val tapRect: Rect = rect,
    val pending: Boolean = false,
    val weak: Boolean = false,
    val note: String = ""
)

class OcrLine(val text: String, val rect: Rect, val words: List<OcrLine> = emptyList())

class ScreenSnapshot(
    val pkg: String,
    val texts: List<String>,
    val ids: List<String>,
    val candidates: List<Candidate>,
    val sdkHint: Boolean,
    val countdown: Boolean,
    val nodeCount: Int,
    val forbidden: List<Rect> = emptyList(),
    val pkgs: List<String> = emptyList()
)

class Frame(val bitmap: Bitmap, val scale: Float, val changed: Boolean)
