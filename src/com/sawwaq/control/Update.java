package com.sawwaq.control;

import android.content.Context;
import android.content.pm.PackageManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;

/** Checks GitHub Releases for a newer build. Read-only, no account, no token. */
public class Update {

    public static final String OWNER = "ahmedembaby";
    public static final String REPO = "sawwaq";

    public static class Info {
        public String tag = "";
        public String notes = "";
        public String apkUrl = "";
        public String htmlUrl = "";
        public String error = "";
        public int version = 0;
        public int mine = 0;
        public boolean newer = false;
    }

    public interface Cb { void onResult(Info i); }

    public static void checkAsync(final Context c, final Cb cb) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                final Info i = check(c);
                if (cb != null) cb.onResult(i);
            }
        }, "sawwaq-update").start();
    }

    public static Info check(Context c) {
        Info out = new Info();
        out.mine = myVersion(c);
        HttpURLConnection con = null;
        try {
            URL u = new URL("https://api.github.com/repos/" + OWNER + "/" + REPO + "/releases/latest");
            con = (HttpURLConnection) u.openConnection();
            con.setConnectTimeout(12000);
            con.setReadTimeout(15000);
            con.setRequestProperty("Accept", "application/vnd.github+json");
            con.setRequestProperty("User-Agent", "sawwaq-android");
            int code = con.getResponseCode();
            if (code == 404) {
                out.error = "مفيش إصدار منشور على GitHub لسه";
                return out;
            }
            if (code == 403 || code == 429) {
                out.error = "GitHub رفض الطلب مؤقتاً (حد الطلبات) — هجرب تاني بعدين";
                return out;
            }
            if (code < 200 || code >= 300) {
                out.error = "GitHub رد " + code;
                return out;
            }
            String body = read(con.getInputStream());
            JSONObject o = new JSONObject(body);
            out.tag = o.optString("tag_name", "");
            out.notes = o.optString("body", "");
            out.htmlUrl = o.optString("html_url", "");
            out.version = parse(out.tag);
            JSONArray assets = o.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    String name = a.optString("name", "").toLowerCase();
                    if (name.endsWith(".apk")) {
                        out.apkUrl = a.optString("browser_download_url", "");
                        break;
                    }
                }
            }
            out.newer = out.version > out.mine;
            if (out.newer && out.apkUrl.isEmpty()) {
                out.error = "فيه إصدار أحدث (" + out.tag + ") بس مفيش APK مرفوع معاه";
                out.newer = false;
            }
        } catch (Exception e) {
            out.error = "مفيش نت أو GitHub مش متاح";
        } finally {
            if (con != null) con.disconnect();
        }
        return out;
    }

    /** "v1.3" or "1.3" -> 1003, so 1.10 is newer than 1.9. */
    public static int parse(String tag) {
        if (tag == null) return 0;
        String t = tag.trim().toLowerCase().replace("v", "");
        String[] parts = t.split("[^0-9]+");
        int major = 0, minor = 0, patch = 0;
        try { if (parts.length > 0 && !parts[0].isEmpty()) major = Integer.parseInt(parts[0]); } catch (Exception ignored) { }
        try { if (parts.length > 1 && !parts[1].isEmpty()) minor = Integer.parseInt(parts[1]); } catch (Exception ignored) { }
        try { if (parts.length > 2 && !parts[2].isEmpty()) patch = Integer.parseInt(parts[2]); } catch (Exception ignored) { }
        return major * 1000000 + minor * 1000 + patch;
    }

    public static int myVersion(Context c) {
        try {
            String v = c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
            return parse(v);
        } catch (PackageManager.NameNotFoundException e) {
            return 0;
        }
    }

    private static String read(InputStream is) throws Exception {
        BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
        StringBuilder sb = new StringBuilder();
        String line;
        while ((line = br.readLine()) != null) sb.append(line).append('\n');
        br.close();
        return sb.toString();
    }
}
