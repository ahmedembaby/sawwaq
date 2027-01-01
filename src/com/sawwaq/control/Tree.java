package com.sawwaq.control;

import android.accessibilityservice.AccessibilityService;
import android.graphics.Rect;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Reads the accessibility node tree and finds nodes by their visible label. */
public class Tree {

    public static class N {
        public int i;
        public String cls = "", text = "", desc = "", vid = "", pkg = "";
        public Rect b = new Rect();
        public boolean click, edit, scroll, checked, checkable;
    }

    /** Breadth-first dump of the nodes worth showing to a model. */
    public static List<N> dump(AccessibilityNodeInfo root, int max) {
        List<N> out = new ArrayList<>();
        if (root == null) return out;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int idx = 0;
        int guard = 0;
        while (!q.isEmpty() && out.size() < max && guard++ < 900) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            String t = n.getText() == null ? "" : n.getText().toString();
            String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
            boolean interesting = n.isClickable() || n.isEditable() || n.isScrollable()
                    || n.isCheckable() || !t.trim().isEmpty() || !d.trim().isEmpty();
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            boolean onScreen = r.width() > 1 && r.height() > 1 && r.top >= 0 && r.left >= 0;
            if (interesting && onScreen) {
                N x = new N();
                x.i = idx++;
                CharSequence cn = n.getClassName();
                x.cls = cn == null ? "" : shortCls(cn.toString());
                x.text = t.length() > 120 ? t.substring(0, 120) : t;
                x.desc = d.length() > 120 ? d.substring(0, 120) : d;
                CharSequence vid = n.getViewIdResourceName();
                x.vid = vid == null ? "" : vid.toString();
                CharSequence p = n.getPackageName();
                x.pkg = p == null ? "" : p.toString();
                x.b = r;
                x.click = n.isClickable();
                x.edit = n.isEditable();
                x.scroll = n.isScrollable();
                x.checkable = n.isCheckable();
                x.checked = n.isChecked();
                out.add(x);
            }
            for (int k = 0; k < n.getChildCount(); k++) {
                AccessibilityNodeInfo ch = n.getChild(k);
                if (ch != null) q.add(ch);
            }
        }
        return out;
    }

    private static String shortCls(String full) {
        int dot = full.lastIndexOf('.');
        return dot >= 0 ? full.substring(dot + 1) : full;
    }

    /** Compact one-line-per-node form sent to the model. */
    public static String toPrompt(List<N> nodes) {
        StringBuilder b = new StringBuilder();
        for (N n : nodes) {
            b.append('n').append(n.i).append(" | ").append(n.cls);
            if (!n.text.isEmpty()) b.append(" | text=\"").append(U.esc(U.clip(n.text, 60))).append('"');
            if (!n.desc.isEmpty()) b.append(" | desc=\"").append(U.esc(U.clip(n.desc, 60))).append('"');
            if (!n.vid.isEmpty()) b.append(" | id=").append(n.vid);
            if (n.click) b.append(" | click");
            if (n.edit) b.append(" | edit");
            if (n.scroll) b.append(" | scroll");
            if (n.checkable) b.append(n.checked ? " | checked" : " | unchecked");
            b.append(" | bounds=").append(n.b.left).append(',').append(n.b.top)
                    .append(',').append(n.b.right).append(',').append(n.b.bottom);
            b.append('\n');
        }
        return b.toString();
    }

    /** Changes when the screen content changes; used to detect a stuck loop. */
    public static String signature(List<N> nodes, String pkg) {
        StringBuilder b = new StringBuilder(pkg == null ? "" : pkg);
        for (N n : nodes) {
            b.append('|').append(n.text).append(n.desc).append(n.b.left).append(n.b.top);
        }
        return Integer.toHexString(b.toString().hashCode()) + ":" + nodes.size();
    }

    public static String pkg(List<N> nodes) {
        for (N n : nodes) if (!n.pkg.isEmpty()) return n.pkg;
        return "";
    }

    // ---- matching ---------------------------------------------------------------

    public static int score(String label, String match) {
        if (label == null || match == null) return 0;
        String a = U.norm(label), m = U.norm(match);
        if (m.isEmpty() || a.isEmpty()) return 0;
        if (a.equals(m)) return 100;
        if (a.startsWith(m) || m.startsWith(a)) return 78;
        if (a.contains(m)) return 64;
        if (m.contains(a) && a.length() >= 3) return 52;
        // token overlap
        String[] mt = m.split(" ");
        String[] at = a.split(" ");
        int hit = 0;
        for (String w : mt) {
            if (w.length() < 3) continue;
            for (String v : at) if (v.equals(w)) { hit++; break; }
        }
        if (hit > 0) return 30 + Math.min(15, hit * 5);
        return 0;
    }

    /** Best node for a label, preferring clickable/editable nodes. */
    public static AccessibilityNodeInfo find(AccessibilityService svc, String match, boolean wantEdit) {
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return null;
        AccessibilityNodeInfo best = null;
        int bestScore = 0;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 900) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            String t = n.getText() == null ? "" : n.getText().toString();
            String d = n.getContentDescription() == null ? "" : n.getContentDescription().toString();
            int s = Math.max(score(t, match), score(d, match));
            if (s > 0) {
                if (wantEdit && n.isEditable()) s += 25;
                if (!wantEdit && n.isClickable()) s += 12;
                if (s > bestScore) {
                    bestScore = s;
                    best = n;
                }
            }
            for (int k = 0; k < n.getChildCount(); k++) {
                AccessibilityNodeInfo ch = n.getChild(k);
                if (ch != null) q.add(ch);
            }
        }
        return bestScore >= 30 ? best : null;
    }

    /** Nearest ancestor that can be clicked (labels usually live inside a clickable row). */
    public static AccessibilityNodeInfo clickable(AccessibilityNodeInfo n) {
        AccessibilityNodeInfo cur = n;
        int depth = 0;
        while (cur != null && depth++ < 6) {
            if (cur.isClickable()) return cur;
            cur = cur.getParent();
        }
        return n;
    }

    public static AccessibilityNodeInfo firstScrollable(AccessibilityService svc) {
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 600) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isScrollable()) return n;
            for (int k = 0; k < n.getChildCount(); k++) {
                AccessibilityNodeInfo ch = n.getChild(k);
                if (ch != null) q.add(ch);
            }
        }
        return null;
    }

    public static AccessibilityNodeInfo firstEditable(AccessibilityService svc) {
        AccessibilityNodeInfo root = svc.getRootInActiveWindow();
        if (root == null) return null;
        ArrayDeque<AccessibilityNodeInfo> q = new ArrayDeque<>();
        q.add(root);
        int guard = 0;
        while (!q.isEmpty() && guard++ < 600) {
            AccessibilityNodeInfo n = q.poll();
            if (n == null) continue;
            if (n.isEditable()) return n;
            for (int k = 0; k < n.getChildCount(); k++) {
                AccessibilityNodeInfo ch = n.getChild(k);
                if (ch != null) q.add(ch);
            }
        }
        return null;
    }
}
