package com.adskipper.universal

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.min

/**
 * Layer 1: reads the accessibility tree and finds labelled dismiss controls.
 * Hardened with full try/catch + finally node recycling so closing windows or dying
 * game/ad processes NEVER leak binder handles or crash the AccessibilityService.
 */
object AccessibilityDetector {

    private class St(val sw: Int, val sh: Int, val menu: Rect?) {
        val screenArea: Long = sw.toLong() * sh.toLong()
        val texts = ArrayList<String>()
        val ids = ArrayList<String>()
        val cands = ArrayList<Candidate>()
        var sdk = false
        var countdown = false
        var nodes = 0
        val forbidden = ArrayList<Rect>()
        val pkgs = LinkedHashSet<String>()
    }

    fun scan(svc: AdAccessibilityService, menu: Rect?, sw: Int, sh: Int): ScreenSnapshot {
        val st = St(sw, sh, menu)
        val roots = ArrayList<AccessibilityNodeInfo>()
        try {
            val wins = svc.windows
            if (wins != null) {
                for (w in wins.sortedByDescending { it.layer }) {
                    if (w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                    val r = try { w.root } catch (_: Throwable) { null } ?: continue
                    val rPkg = try { r.packageName?.toString() } catch (_: Throwable) { null }
                    if (rPkg == svc.packageName) {
                        recycle(r)
                        continue
                    }
                    roots.add(r)
                }
            }
        } catch (_: Throwable) {
            // Fall back to the active window below
        }
        if (roots.isEmpty()) {
            val r = try { svc.rootInActiveWindow } catch (_: Throwable) { null }
            if (r != null) {
                val rPkg = try { r.packageName?.toString() } catch (_: Throwable) { null }
                if (rPkg != svc.packageName) roots.add(r) else recycle(r)
            }
        }
        var pkg = ""
        for (r in roots) {
            try {
                val rPkg = r.packageName?.toString().orEmpty()
                if (rPkg.isNotEmpty()) st.pkgs.add(rPkg)
                if (pkg.isEmpty()) pkg = rPkg
                walk(r, 0, st, null)
            } catch (_: Throwable) {
                // Window died mid-traversal; ignore cleanly
            } finally {
                recycle(r)
            }
        }
        return ScreenSnapshot(pkg, st.texts, st.ids, st.cands, st.sdk, st.countdown, st.nodes, st.forbidden, ArrayList(st.pkgs))
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, st: St, clickAncestor: Rect?) {
        if (depth > 32 || st.nodes > 1600) return
        st.nodes++
        val visible = try { node.isVisibleToUser } catch (_: Throwable) { return }
        if (!visible) return
        val r = Rect()
        try { node.getBoundsInScreen(r) } catch (_: Throwable) { return }
        val cls = try { node.className?.toString().orEmpty() } catch (_: Throwable) { "" }
        val id = try { node.viewIdResourceName.orEmpty() } catch (_: Throwable) { "" }

        val isLargeContainer = st.sw > 0 && st.sh > 0 &&
            r.width() >= st.sw * 0.55f && r.height() >= st.sh * 0.50f
        if (AdContext.hasFullscreenSdkActivity(cls) || (isLargeContainer && (AdContext.hasSdkHint(cls) || AdContext.hasSdkHint(id)))) {
            st.sdk = true
        }
        // Only record view IDs on large containers or explicit skip/close controls so tiny embedded banners never trigger false positives!
        if (id.isNotEmpty() && st.ids.size < 200) {
            val idLower = id.lowercase()
            if (isLargeContainer || idLower.contains("skip") || idLower.contains("close") || idLower.contains("dismiss")) {
                st.ids.add(id)
            }
        }

        val isNodeClickable = try { node.isClickable } catch (_: Throwable) { false }
        val effClick: Rect? = if (isNodeClickable && !r.isEmpty) Rect(r) else clickAncestor

        val labels = ArrayList<String>(2)
        val t = try { node.text?.toString() } catch (_: Throwable) { null }
        if (!t.isNullOrBlank()) labels.add(t)
        val d = try { node.contentDescription?.toString() } catch (_: Throwable) { null }
        if (!d.isNullOrBlank() && d != t) labels.add(d)
        for (l in labels) {
            if (st.texts.size < 320) st.texts.add(l.take(80))
            if (!r.isEmpty && st.forbidden.size < 60 && Safety.isForbiddenLabel(l)) st.forbidden.add(Rect(r))
            consider(node, r, l, st, effClick, id)
        }

        val childCount = try { node.childCount } catch (_: Throwable) { 0 }
        if (labels.isEmpty() && isNodeClickable && childCount == 0 && !r.isEmpty) {
            val enabled = try { node.isEnabled } catch (_: Throwable) { false }
            val editable = try { node.isEditable } catch (_: Throwable) { true }
            if (enabled && !editable) {
                val dens = App.instance.resources.displayMetrics.density
                val wd = r.width() / dens
                val hd = r.height() / dens
                val menu = st.menu
                val squareish = r.width() <= r.height() * 1.4f && r.height() <= r.width() * 1.4f
                val fx = if (st.sw > 0) r.centerX().toFloat() / st.sw else 0.5f
                val fy = if (st.sh > 0) r.centerY().toFloat() / st.sh else 0.5f
                val inCornerOrTop = fy <= 0.28f && (fx <= 0.26f || fx >= 0.74f)
                if (inCornerOrTop && wd in 16f..60f && hd in 16f..60f && squareish &&
                    (menu == null || !Rect.intersects(menu, r)) &&
                    st.cands.count { it.note == "unlabeled clickable icon" } < 8
                ) {
                    st.cands.add(
                        Candidate(Source.ACCESSIBILITY, "unlabeled icon", Rect(r), 0.52f, weak = true, note = "unlabeled clickable icon")
                    )
                }
            }
        }

        for (i in 0 until childCount) {
            val c = try { node.getChild(i) } catch (_: Throwable) { null } ?: continue
            try {
                walk(c, depth + 1, st, effClick)
            } catch (_: Throwable) {
                // Child detached mid-walk
            } finally {
                recycle(c)
            }
        }
    }

    private fun area(r: Rect): Long = r.width().toLong() * r.height().toLong()

    private fun consider(node: AccessibilityNodeInfo, r: Rect, label: String, st: St, clickRect: Rect?, id: String) {
        val kind = Labels.classify(label) ?: return
        if (kind == Labels.Kind.COUNTDOWN) {
            st.countdown = true
            st.cands.add(Candidate(Source.ACCESSIBILITY, label.trim(), Rect(r), 0f, pending = true, note = "countdown"))
            return
        }
        val editable = try { node.isEditable } catch (_: Throwable) { true }
        val enabled = try { node.isEnabled } catch (_: Throwable) { false }
        if (editable) return
        if (r.isEmpty || r.width() < 8 || r.height() < 8) return
        if (st.screenArea > 0L && area(r) > st.screenArea / 2) return
        val menu = st.menu
        if (menu != null && Rect.intersects(menu, r)) return

        val clickable = clickRect != null
        var tapRect = Rect(r)
        if (clickRect != null && !clickRect.isEmpty && (st.screenArea <= 0L || area(clickRect) <= st.screenArea * 15 / 100)) {
            tapRect = Rect(clickRect)
        }
        var score = when {
            kind == Labels.Kind.SKIP && clickable -> 0.88f
            kind == Labels.Kind.CLOSE && clickable -> 0.82f
            clickable -> 0.78f
            kind == Labels.Kind.SKIP -> 0.62f
            else -> 0.54f
        }
        val idl = id.lowercase()
        if (idl.contains("skip") || idl.contains("close") || idl.contains("dismiss")) score += 0.08f
        val weak = kind == Labels.Kind.WEAK
        if (weak) score = min(score, 0.48f)
        st.cands.add(
            Candidate(
                Source.ACCESSIBILITY, label.trim(), Rect(r), min(score, 0.96f), tapRect,
                pending = !enabled, weak = weak,
                note = if (clickable) "clickable" else "text-only"
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun recycle(n: AccessibilityNodeInfo) {
        try {
            n.recycle()
        } catch (_: Throwable) {
            // ignore
        }
    }
}
