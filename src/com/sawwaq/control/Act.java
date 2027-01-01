package com.sawwaq.control;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.List;

/** Executes one action against the live screen, and decides what needs a human OK first. */
public class Act {

    public static class Out {
        public final boolean ok;
        public final String note;
        public Out(boolean ok, String note) { this.ok = ok; this.note = note; }
    }

    private static final String[] DANGER = {
            "دفع", "ادفع", "شراء", "اشتري", "تأكيد الدفع", "تحويل", "ارسال", "إرسال", "حذف",
            "امسح", "الغاء", "إلغاء الحساب", "كلمة السر", "باسورد", "رصيد", "محفظه", "بنك",
            "pay", "buy", "purchase", "delete", "send", "transfer", "order", "checkout", "subscribe"
    };

    private static final String[] FINANCE_PKG = {
            "bank", "wallet", "pay", "instapay", "fawry", "valu", "vodafone.cash"
    };

    public static boolean needsConfirm(Llm.Action a, List<Tree.N> nodes) {
        String blob = U.norm(a.match + " " + a.text + " " + a.app + " " + a.summary);
        for (String d : DANGER) {
            if (blob.contains(U.norm(d))) return true;
        }
        String pkg = Tree.pkg(nodes).toLowerCase();
        for (String f : FINANCE_PKG) {
            if (pkg.contains(f)) return true;
        }
        return false;
    }

    public static Out run(AccessibilityService svc, Llm.Action a) {
        if (svc == null) return new Out(false, "خدمة الوصول مش شغالة");
        String d = a.doName == null ? "" : a.doName;
        switch (d) {
            case "tap": return tap(svc, a.match);
            case "type": return type(svc, a);
            case "scroll": return scroll(svc, a.dir);
            case "back": svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK); return new Out(true, "رجوع");
            case "home": svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME); return new Out(true, "الرئيسية");
            case "recents": svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_RECENTS); return new Out(true, "التطبيقات");
            case "open_app": return openApp(svc, a.app);
            case "wait": sleep(Math.max(200, Math.min(5000, a.ms))); return new Out(true, "انتظار");
            case "tap_xy": return tapXY(svc, a.x, a.y);
            default: return new Out(false, "فعل مش معروف: " + d);
        }
    }

    public static Out tap(AccessibilityService svc, String match) {
        if (match == null || match.trim().isEmpty()) return new Out(false, "مفيش عنصر محدد للضغط");
        AccessibilityNodeInfo n = Tree.find(svc, match, false);
        if (n == null) return new Out(false, "مش لاقي عنصر بالاسم: " + U.clip(match, 40));
        AccessibilityNodeInfo target = Tree.clickable(n);
        if (target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return new Out(true, "ضغط: " + U.clip(match, 40));
        Rect r = new Rect();
        target.getBoundsInScreen(r);
        if (r.width() <= 0 || r.height() <= 0) return new Out(false, "العنصر مالوش مساحة على الشاشة");
        boolean g = tapXY(svc, r.centerX(), r.centerY()).ok;
        return new Out(g, g ? "ضغط بالإحداثيات: " + U.clip(match, 40) : "الضغط فشل");
    }

    public static Out type(AccessibilityService svc, Llm.Action a) {
        AccessibilityNodeInfo n = (a.match == null || a.match.trim().isEmpty())
                ? Tree.firstEditable(svc)
                : Tree.find(svc, a.match, true);
        if (n == null) n = Tree.firstEditable(svc);
        if (n == null) return new Out(false, "مفيش حقل كتابة على الشاشة");
        AccessibilityNodeInfo field = n;
        AccessibilityNodeInfo cur = n;
        int depth = 0;
        while (cur != null && !cur.isEditable() && depth++ < 5) cur = cur.getParent();
        if (cur != null && cur.isEditable()) field = cur;
        field.performAction(AccessibilityNodeInfo.ACTION_FOCUS);
        Bundle b = new Bundle();
        b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.text);
        boolean ok = field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
        return new Out(ok, ok ? "كتب: " + U.clip(a.text, 30) : "الكتابة اترفضت");
    }

    public static Out scroll(AccessibilityService svc, String dir) {
        boolean back = "up".equalsIgnoreCase(dir) || "back".equalsIgnoreCase(dir);
        AccessibilityNodeInfo s = Tree.firstScrollable(svc);
        if (s != null) {
            int act = back ? AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                    : AccessibilityNodeInfo.ACTION_SCROLL_FORWARD;
            if (s.performAction(act)) return new Out(true, back ? "تمرير لأعلى" : "تمرير لأسفل");
        }
        return swipe(svc, back);
    }

    public static Out swipe(AccessibilityService svc, boolean up) {
        int w = svc.getResources().getDisplayMetrics().widthPixels;
        int h = svc.getResources().getDisplayMetrics().heightPixels;
        int cx = w / 2;
        int y1 = up ? (int) (h * 0.35) : (int) (h * 0.75);
        int y2 = up ? (int) (h * 0.75) : (int) (h * 0.35);
        return gesture(svc, cx, y1, cx, y2, 300);
    }

    public static Out tapXY(AccessibilityService svc, int x, int y) {
        if (x < 0 || y < 0) return new Out(false, "إحداثيات غير صالحة");
        return gesture(svc, x, y, x, y, 60);
    }

    private static Out gesture(AccessibilityService svc, int x1, int y1, int x2, int y2, int ms) {
        Path p = new Path();
        p.moveTo(x1, y1);
        if (x1 != x2 || y1 != y2) p.lineTo(x2, y2);
        GestureDescription.StrokeDescription st = new GestureDescription.StrokeDescription(p, 0, ms);
        GestureDescription gd = new GestureDescription.Builder().addStroke(st).build();
        boolean ok = svc.dispatchGesture(gd, null, null);
        return new Out(ok, ok ? "إيماءة" : "الإيماءة اترفضت");
    }

    public static Out openApp(Context c, String label) {
        if (label == null || label.trim().isEmpty()) return new Out(false, "مفيش اسم تطبيق");
        PackageManager pm = c.getPackageManager();
        if (label.contains(".")) {
            Intent direct = pm.getLaunchIntentForPackage(label.trim());
            if (direct != null) {
                direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                try {
                    c.startActivity(direct);
                    return new Out(true, "فتح: " + label.trim());
                } catch (Exception ignored) { }
            }
        }
        Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> apps = pm.queryIntentActivities(main, 0);
        ResolveInfo best = null;
        int bestScore = 0;
        for (ResolveInfo ri : apps) {
            String name = ri.loadLabel(pm).toString();
            int s = Tree.score(name, label);
            if (s > bestScore) { bestScore = s; best = ri; }
        }
        if (best == null || bestScore < 40) return new Out(false, "مش لاقي تطبيق اسمه: " + label);
        Intent i = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        i.setClassName(best.activityInfo.packageName, best.activityInfo.name);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try {
            c.startActivity(i);
            return new Out(true, "فتح: " + best.loadLabel(pm));
        } catch (Exception e) {
            return new Out(false, "مقدرتش أفتح التطبيق");
        }
    }

    public static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }
}
