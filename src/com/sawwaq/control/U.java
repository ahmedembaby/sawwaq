package com.sawwaq.control;

import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.widget.LinearLayout;
import android.widget.TextView;

/** Small shared helpers: colors, dp, Arabic normalization, JSON escaping. */
public class U {

    public static final int BG       = Color.parseColor("#0E0B16");
    public static final int CARD     = Color.parseColor("#191325");
    public static final int CARD2    = Color.parseColor("#221A33");
    public static final int STROKE   = Color.parseColor("#2E2445");
    public static final int PURPLE   = Color.parseColor("#8B5CF6");
    public static final int PURPLE_D = Color.parseColor("#6D28D9");
    public static final int TXT      = Color.parseColor("#EDE9FE");
    public static final int MUTED    = Color.parseColor("#9C93B8");
    public static final int OK       = Color.parseColor("#34D399");
    public static final int WARN     = Color.parseColor("#FBBF24");
    public static final int BAD      = Color.parseColor("#F87171");

    public static int dp(Context c, float v) {
        return (int) (v * c.getResources().getDisplayMetrics().density + 0.5f);
    }

    public static GradientDrawable box(int fill, int stroke, float radiusDp, Context c) {
        GradientDrawable g = new GradientDrawable();
        g.setShape(GradientDrawable.RECTANGLE);
        g.setColor(fill);
        g.setCornerRadius(dp(c, radiusDp));
        if (stroke != 0) g.setStroke(dp(c, 1), stroke);
        return g;
    }

    public static TextView tv(Context c, String text, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setText(text);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setLineSpacing(dp(c, 3), 1f);
        if (bold) t.setTypeface(t.getTypeface(), android.graphics.Typeface.BOLD);
        return t;
    }

    public static LinearLayout card(Context c) {
        LinearLayout l = new LinearLayout(c);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setBackground(box(CARD, STROKE, 18, c));
        int p = dp(c, 14);
        l.setPadding(p, p, p, p);
        return l;
    }

    public static LinearLayout.LayoutParams lp(int w, int h, int topMargin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(w, h);
        p.topMargin = topMargin;
        return p;
    }

    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
    }

    public static TextView button(Context c, String text, int fill) {
        TextView b = tv(c, text, 15, Color.WHITE, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(box(fill, 0, 14, c));
        int ph = dp(c, 16), pv = dp(c, 12);
        b.setPadding(ph, pv, ph, pv);
        b.setClickable(true);
        b.setFocusable(true);
        return b;
    }

    /** Arabic-aware normalization used for matching node labels against the command. */
    public static String norm(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch >= 0x064B && ch <= 0x0652) continue; // tashkeel
            if (ch == 0x0670 || ch == 0x0640) continue; // dagger alef, tatweel
            switch (ch) {
                case 0x0623: case 0x0625: case 0x0622: ch = 0x0627; break; // alef forms
                case 0x0649: ch = 0x064A; break;                            // alef maqsura
                case 0x0629: ch = 0x0647; break;                            // ta marbuta
                case 0x0624: ch = 0x0648; break;                            // waw hamza
                case 0x0626: ch = 0x064A; break;                            // ya hamza
                default: break;
            }
            char low = Character.toLowerCase(ch);
            if (low == '\n' || low == '\t') low = ' ';
            b.append(low);
        }
        String out = b.toString().replaceAll("\\s+", " ").trim();
        return out;
    }

    public static String esc(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (ch < 0x20) b.append(' ');
                    else b.append(ch);
            }
        }
        return b.toString();
    }

    public static String clip(String s, int max) {
        if (s == null) return "";
        s = s.replace('\n', ' ');
        return s.length() <= max ? s : s.substring(0, max) + "…";
    }

    public static String mmss(long ms) {
        long s = ms / 1000;
        return String.format(java.util.Locale.US, "%02d:%02d", s / 60, s % 60);
    }
}
