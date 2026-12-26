package com.adskipper.universal

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

enum class EngineState { STOPPED, RUNNING, PAUSED }

/**
 * The single detection engine. The app screen and the floating menu both drive this object.
 *
 * Loop: cheap accessibility scan -> (only if an ad looks likely, or every few seconds) screenshot + OCR + icon scan
 * -> fuse results -> tap only when confident -> re-scan. An "ad session" lasts until the ad signals are gone,
 * the timeout passes, or the max tap count is reached.
 */
object Engine {
    @Volatile var state = EngineState.STOPPED
        private set
    @Volatile var status = "Stopped"
        private set
    @Volatile var adsDetected = 0
        private set
    @Volatile var taps = 0
        private set
    @Volatile var dismissed = 0
        private set
    @Volatile var scans = 0
        private set

    private val main = Handler(Looper.getMainLooper())
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val pendingNotify = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null

    private class Session(val startedAt: Long) {
        var taps = 0
        var lowScans = 0
    }

    private class TapRec(var count: Int, var at: Long, var sig: IntArray?)
    private class Cache(val ocr: OcrDetector.OcrResult, val icons: List<Candidate>, val visual: List<Candidate>)

    private var session: Session? = null
    private var cooldownUntil = 0L
    private var hotUntil = 0L
    private var lastHeavyAt = 0L
    private var lastTapAt = 0L
    private var lastTapSig: IntArray? = null
    private var cache: Cache? = null
    private val history = HashMap<String, TapRec>()
    private var lastBlock: String? = null
    private var lastOcrLog = ""
    private var lastVerdictLog = ""
    private var warnedNoFrame = false
    private var warnedBlank = false
    private var lastCoordLog = ""
    private var lastAppLog = ""
    private var lastVendingLog = ""
    private var lastBlankLogAt = 0L

    fun addListener(l: () -> Unit) { listeners.addIfAbsent(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }

    fun notifyChanged() {
        if (pendingNotify.compareAndSet(false, true)) {
            main.post {
                pendingNotify.set(false)
                for (l in listeners) l()
            }
        }
    }

    fun resetStats() {
        adsDetected = 0
        taps = 0
        dismissed = 0
        scans = 0
        notifyChanged()
    }

    private fun setStatus(s: String) {
        if (s != status) {
            status = s
            notifyChanged()
        }
    }

    private fun resetSessionState() {
        session = null
        cooldownUntil = 0L
        hotUntil = 0L
        lastHeavyAt = 0L
        lastTapAt = 0L
        lastTapSig = null
        cache = null
        history.clear()
        lastBlock = null
        lastOcrLog = ""
        lastVerdictLog = ""
        warnedNoFrame = false
        warnedBlank = false
        lastCoordLog = ""
        lastAppLog = ""
        DismissVerifier.reset()
        Safety.resetLog()
    }

    // ---------- controls (used by the app screen AND the floating menu) ----------

    @Synchronized
    fun start(): Boolean {
        if (state == EngineState.PAUSED) { resume(); return true }
        if (state == EngineState.RUNNING) return true
        if (!MonitorService.isRunning) {
            DebugLog.add("Cannot start: switch on 'Enable Ad Skipper' first")
            return false
        }
        resetSessionState()
        state = EngineState.RUNNING
        status = "Monitoring - no advertisement"
        DebugLog.add("START (test mode: ${Prefs.testMode}, threshold ${Prefs.threshold}%)")
        job = scope.launch { runLoop() }
        notifyChanged()
        return true
    }

    @Synchronized
    fun pause() {
        if (state != EngineState.RUNNING) return
        state = EngineState.PAUSED
        status = "Paused"
        DebugLog.add("PAUSE")
        notifyChanged()
    }

    @Synchronized
    fun resume() {
        if (state != EngineState.PAUSED) return
        state = EngineState.RUNNING
        status = "Monitoring - no advertisement"
        DebugLog.add("RESUME")
        notifyChanged()
    }

    @Synchronized
    fun stop() {
        if (state == EngineState.STOPPED) return
        state = EngineState.STOPPED
        job?.cancel()
        job = null
        status = "Stopped"
        DebugLog.add("STOP")
        notifyChanged()
    }

    // ---------- loop ----------

    private suspend fun runLoop() {
        while (currentCoroutineContext().isActive) {
            if (state == EngineState.STOPPED) return
            if (state == EngineState.PAUSED) { delay(300); continue }
            val wait = try {
                tick()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                DebugLog.add("Error: ${e.javaClass.simpleName} ${e.message}")
                1500L
            }
            delay(max(150L, wait))
        }
    }

    private fun sticky(now: Long): Boolean = session != null && now - lastTapAt < 5000L

    private suspend fun tick(): Long {
        val now = SystemClock.elapsedRealtime()
        val svc = AdAccessibilityService.instance
        if (svc == null) {
            setStatus("Accessibility service is not connected")
            return 1500L
        }
        val cap = MonitorService.capturer
        if (cap == null) {
            setStatus("Screen capture is not active")
            return 1500L
        }
        scans++
        var sw = cap.realW
        var sh = cap.realH
        val menu = MonitorService.menuBounds()

        // ---- Layer 1 (cheap, every tick) ----
        val snap = AccessibilityDetector.scan(svc, menu, sw, sh)
        val winClass = if (AdAccessibilityService.lastPkg == snap.pkg) AdAccessibilityService.lastClass else ""

        // ---- Safety: never act on payment / password / protected apps ----
        // The Play Store's install sheet that pops up INSIDE an ad is owned by the Play Store package. It is only
        // treated as an overlay when another app window is visible underneath it (or the window is an inline sheet).
        val playOverlay = snap.pkg.contains("vending") &&
            (snap.pkgs.distinct().size >= 2 || winClass.lowercase().contains("inline"))
        if (snap.pkg.contains("vending")) {
            val m = if (playOverlay) "Play Store window is an overlay on another app (packages: ${snap.pkgs.distinct().joinToString()}, class: $winClass) - scanning it"
                    else "Play Store window is the full Play Store app (packages: ${snap.pkgs.distinct().joinToString()}, class: $winClass) - ignoring it"
            if (m != lastVendingLog) { DebugLog.add(m); lastVendingLog = m }
        }
        val block = AdContext.blockReason(snap.pkg, Labels.normalize(snap.texts.joinToString(" ")), playOverlay)
        if (block != null) {
            if (block != lastBlock) { DebugLog.add("Not scanning: $block"); lastBlock = block }
            setStatus("Ignoring protected screen")
            return 1200L
        }
        lastBlock = null

        val accAd = AdContext.score(snap.texts, snap.ids, snap.sdkHint, winClass, snap.countdown, sticky(now))

        // ---- Layers 2 and 3 (heavy) only when useful ----
        val heavy = session != null || accAd.score >= 0.2f || now < hotUntil || now - lastHeavyAt >= Prefs.idleMs
        var cands: List<Candidate> = snap.candidates
        var adResult = accAd
        var sig: IntArray? = null
        var scannedHeavy = false
        val zones = ArrayList<android.graphics.Rect>(snap.forbidden)

        if (heavy) {
            val frame = cap.grab()
            if (frame == null) {
                if (!warnedNoFrame) { DebugLog.add("No screen frame available yet"); warnedNoFrame = true }
            } else {
                warnedNoFrame = false
                lastHeavyAt = now
                val s = signature(frame.bitmap)
                sig = s
                if (isBlank(s)) {
                    if (!warnedBlank || now - lastBlankLogAt > 8000L) {
                        DebugLog.add("Blank/black frame: protected content or capture limited. OCR and icon scan skipped - only the accessibility tree can be used for this screen")
                        warnedBlank = true
                        lastBlankLogAt = now
                    }
                } else {
                    warnedBlank = false
                    reportTransition(s)
                    // The capturer may have just re-configured (rotation): always use the size that matches THIS frame.
                    sw = cap.realW
                    sh = cap.realH
                    val bw = frame.bitmap.width
                    val bh = frame.bitmap.height
                    val coordMsg = "Coordinates: real screen ${sw}x$sh, capture bitmap ${bw}x$bh, scale x=${"%.3f".format(sw.toFloat() / bw)} y=${"%.3f".format(sh.toFloat() / bh)}, density ${"%.2f".format(App.instance.resources.displayMetrics.density)}. All candidate/tap coordinates below are REAL screen pixels"
                    if (coordMsg != lastCoordLog) { DebugLog.add(coordMsg); lastCoordLog = coordMsg }
                    if (!Coords.aspectMatches(bw, bh, sw, sh)) {
                        DebugLog.add("Coordinate mismatch: capture ${bw}x$bh does not match screen ${sw}x$sh. Skipping this frame instead of guessing")
                        return Prefs.activeMs
                    }
                    scannedHeavy = true
                    val old = cache
                    val isFresh = frame.changed || old == null
                    val c: Cache = if (!isFresh && old != null) {
                        old
                    } else {
                        val ocr = OcrDetector.analyze(frame, menu, sw, sh)
                        val icons = IconDetector.analyze(frame, menu, sw, sh)
                        val visual = XIconDetector.analyze(frame, menu, sw, sh) + SkipIconDetector.analyze(frame, menu, sw, sh)
                        val fresh = Cache(ocr, icons, visual)
                        cache = fresh
                        fresh
                    }
                    adResult = AdContext.score(
                        snap.texts + c.ocr.texts, snap.ids, snap.sdkHint, winClass,
                        snap.countdown || c.ocr.countdown, sticky(now)
                    )
                    // ---- Layer 3c: app-install advertisement recognition (needs several independent indicators) ----
                    val app = AppInstallDetector.analyze(snap.texts + c.ocr.texts, c.ocr.lines, sw, sh)
                    if (app.isAd) {
                        adResult = AdContext.Result(
                            minOf(1f, adResult.score + app.boost),
                            adResult.reasons + "app-install ad (${app.indicators.joinToString("+")})",
                            adResult.countdown
                        )
                        val m = AppInstallDetector.describe(app)
                        if (m != lastAppLog) { DebugLog.add(m); lastAppLog = m }
                    } else lastAppLog = ""
                    for (l in c.ocr.lines) if (Safety.isForbiddenLabel(l.text)) zones.add(l.rect)
                    val textRects = ArrayList<Rect>()
                    for (ln in c.ocr.lines) {
                        if (Labels.classify(ln.text) != null) continue
                        if (ln.words.isEmpty()) textRects.add(ln.rect)
                        else for (w in ln.words) if (w.text.trim().length >= 2) textRects.add(w.rect)
                    }
                    val verified = DismissVerifier.verify(
                        c.visual, isFresh, adResult.score, app, zones, textRects, sw, sh
                    )
                    // a visual candidate replaces any older ICON candidate at the same spot
                    val oldIcons = c.icons.filter { ic -> verified.none { v -> Rect.intersects(v.rect, ic.rect) } }
                    cands = snap.candidates + c.ocr.cands + oldIcons + verified
                    logOcr(c)
                }
            }
        }

        // ---- Safety gate: coordinates must be on screen and never on Install/Open/Buy/Download-style controls ----
        cands = Safety.filter(cands, zones, sw, sh)

        // ---- Session state machine ----
        val ad = adResult.score
        val existing = session
        val s: Session
        if (existing == null) {
            if (ad >= 0.4f && now >= cooldownUntil) {
                s = Session(now)
                session = s
                adsDetected++
                hotUntil = now + 4000L
                DebugLog.add("AD DETECTED score=${"%.2f".format(ad)} (${adResult.reasons.joinToString()})")
                notifyChanged()
            } else {
                if (ad >= 0.25f) hotUntil = max(hotUntil, now + 3000L)
                setStatus(if (ad >= 0.25f) "Possible ad - watching" else "Monitoring - no advertisement")
                return if (hotUntil > now) Prefs.activeMs else 1000L
            }
        } else {
            s = existing
            if (scannedHeavy) {
                if (ad < 0.2f && !adResult.countdown) s.lowScans++ else s.lowScans = 0
                if (s.lowScans >= 3) {
                    finishSession(s)
                    return 1000L
                }
                if (now - s.startedAt > Prefs.timeoutSec * 1000L) {
                    abortSession("timeout after ${Prefs.timeoutSec}s", now)
                    return 1000L
                }
            }
        }
        if (s.taps >= Prefs.maxTaps) {
            abortSession("max taps (${Prefs.maxTaps}) reached", now)
            return 1000L
        }

        // ---- Layer 4: decide ----
        val verdict = Decision.evaluate(cands, ad, Prefs.threshold)
        logVerdict(verdict, ad)
        val chosen = verdict.chosen
        if (chosen == null) {
            val waiting = adResult.countdown || cands.any { it.pending }
            setStatus(if (waiting) "Ad detected - waiting for Skip button" else "Ad detected - looking for a safe dismiss control")
            return Prefs.activeMs
        }
        return attemptTap(svc, chosen, sig, now, s)
    }

    private suspend fun attemptTap(
        svc: AdAccessibilityService,
        f: Decision.Fused,
        sig: IntArray?,
        now: Long,
        s: Session
    ): Long {
        val key = "${f.tapX / 48}_${f.tapY / 48}_${Labels.normalize(f.label).take(10)}"
        val rec = history[key]
        if (rec != null) {
            if (now - rec.at < 2500L) {
                setStatus("Waiting for the screen to react")
                return Prefs.activeMs
            }
            val recSig = rec.sig
            val unchanged = sig != null && recSig != null && sigDiff(sig, recSig) < 4f
            if (rec.count >= 3 || (rec.count >= 2 && unchanged)) {
                val m = "Not tapping '${f.label}' again: already tapped ${rec.count}x and nothing changed"
                if (m != lastVerdictLog) { DebugLog.add(m); lastVerdictLog = m }
                setStatus("Ad detected - dismiss control not responding")
                return Prefs.activeMs
            }
        }

        val capNow = MonitorService.capturer
        val badCoord = if (capNow == null) null else Coords.check(f.rect, f.tapX, f.tapY, capNow.realW, capNow.realH)
        if (badCoord != null) {
            val m = "REFUSED to tap '${f.label}': $badCoord"
            if (m != lastVerdictLog) { DebugLog.add(m); lastVerdictLog = m }
            setStatus("Ad detected - rejected an out-of-bounds control")
            return Prefs.activeMs
        }
        val where = "(${f.tapX},${f.tapY}) [${Coords.describe(f.tapX, f.tapY, capNow)}]"
        val why = f.parts.joinToString("+") { "${it.source.name.take(3)}:${"%.2f".format(it.score)}" }
        val conf = "%.2f".format(f.confidence)

        if (Prefs.testMode) {
            history[key] = TapRec(rec?.count ?: 0, now, sig)
            DebugLog.add("TEST MODE - would tap '${f.label}' at $where conf=$conf [$why] stage=${s.taps + 1}")
            setStatus("TEST: would tap '${f.label}'")
            return Prefs.activeMs
        }

        val ok = svc.tap(f.tapX, f.tapY)
        val t = SystemClock.elapsedRealtime()
        history[key] = TapRec((rec?.count ?: 0) + 1, t, sig)
        if (ok) {
            taps++
            s.taps++
            lastTapAt = t
            lastTapSig = sig
            hotUntil = t + 4000L
            DebugLog.add("TAP #$taps '${f.label}' at $where conf=$conf [$why]")
            setStatus("Tapped '${f.label}' - re-scanning")
            notifyChanged()
        } else {
            DebugLog.add("TAP FAILED at $where (gesture cancelled or not accepted)")
            setStatus("Tap failed")
        }
        return 600L
    }

    private fun finishSession(s: Session) {
        if (s.taps > 0) {
            dismissed++
            DebugLog.add("Ad dismissed after ${s.taps} tap(s): normal app content is back")
            setStatus("Ad dismissed - monitoring")
        } else {
            DebugLog.add("Ad is no longer visible (no tap was needed)")
            setStatus("Monitoring - no advertisement")
        }
        session = null
        history.clear()
        hotUntil = 0L
        notifyChanged()
    }

    private fun abortSession(reason: String, now: Long) {
        DebugLog.add("Ad session ended: $reason. Pausing detection for 10s")
        session = null
        history.clear()
        cooldownUntil = now + 10_000L
        setStatus("Ad could not be dismissed - monitoring")
    }

    // ---------- logging helpers ----------

    private fun logOcr(c: Cache) {
        val ocr = c.ocr.cands.joinToString { "'${it.label}'${if (it.pending) "(countdown)" else ""}@${it.rect.centerX()},${it.rect.centerY()}" }
        val icons = c.icons.take(3).joinToString { "X@${it.rect.centerX()},${it.rect.centerY()}:${"%.2f".format(it.score)}" }
        val line = "OCR ${c.ocr.texts.size} lines | hits: ${ocr.ifEmpty { "none" }} | icons: ${icons.ifEmpty { "none" }}"
        if (line != lastOcrLog && (session != null || ocr.isNotEmpty())) {
            DebugLog.add(line)
            lastOcrLog = line
        }
    }

    private fun logVerdict(v: Decision.Verdict, ad: Float) {
        val msg = if (v.fused.isEmpty()) {
            "No tap: ${v.reason} (ad=${"%.2f".format(ad)})"
        } else {
            val top = v.fused.take(3).joinToString("; ") {
                "'${it.label}'@(${it.tapX},${it.tapY}) conf=${"%.2f".format(it.confidence)}"
            }
            if (v.chosen != null) "Candidates: $top (ad=${"%.2f".format(ad)})"
            else "No tap: ${v.reason} | $top (ad=${"%.2f".format(ad)})"
        }
        if (msg != lastVerdictLog) {
            DebugLog.add(msg)
            lastVerdictLog = msg
        }
    }

    private fun reportTransition(sig: IntArray) {
        val ts = lastTapSig ?: return
        if (SystemClock.elapsedRealtime() - lastTapAt < 250L) return
        val d = sigDiff(sig, ts)
        DebugLog.add("Screen after tap: ${if (d >= 6f) "CHANGED" else "UNCHANGED"} (diff=${"%.1f".format(d)})")
        lastTapSig = null
    }

    // ---------- tiny screen fingerprint (16x32 brightness grid) ----------

    private fun signature(bmp: Bitmap): IntArray {
        val small = Bitmap.createScaledBitmap(bmp, 16, 32, true)
        val px = IntArray(16 * 32)
        small.getPixels(px, 0, 16, 0, 0, 16, 32)
        if (small !== bmp) small.recycle()
        val out = IntArray(px.size)
        for (i in px.indices) {
            val c = px[i]
            out[i] = ((((c shr 16) and 0xFF) * 299) + (((c shr 8) and 0xFF) * 587) + ((c and 0xFF) * 114)) / 1000
        }
        return out
    }

    private fun sigDiff(a: IntArray, b: IntArray): Float {
        val n = min(a.size, b.size)
        if (n == 0) return 0f
        var s = 0L
        for (i in 0 until n) s += abs(a[i] - b[i])
        return s.toFloat() / n
    }

    private fun isBlank(sig: IntArray): Boolean {
        var lo = 255
        var hi = 0
        var sum = 0L
        for (v in sig) {
            if (v < lo) lo = v
            if (v > hi) hi = v
            sum += v
        }
        return hi - lo < 6 && sum / sig.size < 12
    }
}
