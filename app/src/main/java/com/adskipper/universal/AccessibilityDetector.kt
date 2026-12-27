package com.adskipper.universal

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import kotlin.math.min

/** Layer 1: reads the accessibility tree and finds labelled dismiss controls. */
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
                    val r = w.root ?: continue
                    if (r.packageName?.toString() == svc.packageName) {
                        recycle(r)
                        continue
                    }
                    roots.add(r)
                }
            }
        } catch (e: Exception) {
            // fall back to the active window below
        }
        if (roots.isEmpty()) {
            val r = svc.rootInActiveWindow
            if (r != null) {
                if (r.packageName?.toString() != svc.packageName) roots.add(r) else recycle(r)
            }
        }
        var pkg = ""
        for (r in roots) {
            r.packageName?.toString()?.let { if (it.isNotEmpty()) st.pkgs.add(it) }
            if (pkg.isEmpty()) pkg = r.packageName?.toString() ?: ""
            walk(r, 0, st, null)
            recycle(r)
        }
        return ScreenSnapshot(pkg, st.texts, st.ids, st.cands, st.sdk, st.countdown, st.nodes, st.forbidden, ArrayList(st.pkgs))
    }

    private fun walk(node: AccessibilityNodeInfo, depth: Int, st: St, clickAncestor: Rect?) {
        if (depth > 40 || st.nodes > 2500) return
        st.nodes++
        if (!node.isVisibleToUser) return
        val r = Rect()
        node.getBoundsInScreen(r)
        val cls = node.className?.toString() ?: ""
        val id = node.viewIdResourceName ?: ""
        val isLargeContainer = st.sw > 0 && st.sh > 0 &&
            r.width() >= st.sw * 0.60f && r.height() >= st.sh * 0.55f
        if (AdContext.hasFullscreenSdkActivity(cls) || (isLargeContainer && (AdContext.hasSdkHint(cls) || AdContext.hasSdkHint(id)))) {
            st.sdk = true
        }
        if (id.isNotEmpty() && st.ids.size < 300) st.ids.add(id)

        val effClick: Rect? = if (node.isClickable && !r.isEmpty) Rect(r) else clickAncestor

        val labels = ArrayList<String>(2)
        val t = node.text?.toString()
        if (t != null && t.isNotBlank()) labels.add(t)
        val d = node.contentDescription?.toString()
        if (d != null && d.isNotBlank()) labels.add(d)
        for (l in labels) {
            if (st.texts.size < 400) st.texts.add(l.take(80))
            if (!r.isEmpty && st.forbidden.size < 60 && Safety.isForbiddenLabel(l)) st.forbidden.add(Rect(r))
            consider(node, r, l, st, effClick, id)
        }

        if (labels.isEmpty() && node.isClickable && node.isEnabled && !node.isEditable && node.childCount == 0 && !r.isEmpty) {
            val dens = App.instance.resources.displayMetrics.density
            val wd = r.width() / dens
            val hd = r.height() / dens
            val menu = st.menu
            val squareish = r.width() <= r.height() * 1.4f && r.height() <= r.width() * 1.4f
            if (wd in 14f..64f && hd in 14f..64f && squareish && (menu == null || !Rect.intersects(menu, r)) &&
                st.cands.count { it.note == "unlabeled clickable icon" } < 12
            ) {
                st.cands.add(
                    Candidate(Source.ACCESSIBILITY, "unlabeled icon", Rect(r), 0.5f, weak = true, note = "unlabeled clickable icon")
                )
            }
        }

        val n = node.childCount
        for (i in 0 until n) {
            val c = node.getChild(i) ?: continue
            walk(c, depth + 1, st, effClick)
            recycle(c)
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
        if (node.isEditable) return
        if (r.isEmpty || r.width() < 8 || r.height() < 8) return
        if (area(r) > st.screenArea / 2) return
        val menu = st.menu
        if (menu != null && Rect.intersects(menu, r)) return

        val clickable = clickRect != null
        var tapRect = Rect(r)
        if (clickRect != null && !clickRect.isEmpty && area(clickRect) <= st.screenArea * 15 / 100) {
            tapRect = Rect(clickRect)
        }
        var score = if (clickable) 0.80f else 0.55f
        val idl = id.lowercase()
        if (idl.contains("skip") || idl.contains("close") || idl.contains("dismiss")) score += 0.08f
        val weak = kind == Labels.Kind.WEAK
        if (weak) score = min(score, 0.50f)
        st.cands.add(
            Candidate(
                Source.ACCESSIBILITY, label.trim(), Rect(r), min(score, 0.92f), tapRect,
                pending = !node.isEnabled, weak = weak,
                note = if (clickable) "clickable" else "text-only"
            )
        )
    }

    @Suppress("DEPRECATION")
    private fun recycle(n: AccessibilityNodeInfo) {
        try {
            n.recycle()
        } catch (e: Exception) {
            // ignore
        }
    }
}
