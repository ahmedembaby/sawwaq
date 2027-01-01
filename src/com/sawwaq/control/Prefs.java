package com.sawwaq.control;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;

import java.security.KeyStore;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

/**
 * Settings. The API key (when a provider needs one) is encrypted with a key held in the
 * Android keystore, so the plaintext never touches disk and never leaves the device
 * except to the provider the user chose.
 */
public class Prefs {

    private static final String FILE = "sawwaq";
    private static final String KS = "AndroidKeyStore";
    private static final String ALIAS = "sawwaq_store";

    public static final String DEFAULT_ENDPOINT = "https://api.kilo.ai/api/gateway";
    public static final String DEFAULT_MODEL = "nvidia/nemotron-3.5-super-vl:free";
    public static final String DEFAULT_FALLBACK = "kilo-auto/free";

    public static SharedPreferences sp(Context c) {
        return c.getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    public static String endpoint(Context c) {
        String v = sp(c).getString("endpoint", DEFAULT_ENDPOINT);
        return v == null || v.trim().isEmpty() ? DEFAULT_ENDPOINT : v.trim();
    }

    public static String model(Context c) {
        String v = sp(c).getString("model", DEFAULT_MODEL);
        return v == null || v.trim().isEmpty() ? DEFAULT_MODEL : v.trim();
    }

    public static String fallback(Context c) {
        String v = sp(c).getString("fallback", DEFAULT_FALLBACK);
        return v == null ? "" : v.trim();
    }

    public static int maxSteps(Context c) { return sp(c).getInt("maxSteps", 250); }
    public static int maxMinutes(Context c) { return sp(c).getInt("maxMinutes", 45); }
    public static int stepDelay(Context c) { return sp(c).getInt("stepDelay", 600); }
    public static int minGapSec(Context c) { return sp(c).getInt("minGap", 18); }
    public static int perHour(Context c) { return sp(c).getInt("perHour", 190); }
    public static boolean confirmDanger(Context c) { return sp(c).getBoolean("confirmDanger", true); }
    public static boolean visionFallback(Context c) { return sp(c).getBoolean("visionFallback", true); }
    public static boolean listen(Context c) { return sp(c).getBoolean("listen", true); }
    public static final String DEFAULT_STT = "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free";

    public static String sttModel(Context c) {
        String v = sp(c).getString("sttModel", DEFAULT_STT);
        return (v == null || v.trim().isEmpty()) ? DEFAULT_STT : v.trim();
    }

    /** "kilo" or "gemini": the provider tried first. The other is the automatic fallback. */
    public static String provider(Context c) {
        String v = sp(c).getString("provider", "kilo");
        return "gemini".equals(v) ? "gemini" : "kilo";
    }

    public static String geminiModel(Context c) {
        String v = sp(c).getString("geminiModel", "gemini-3.8-flash");
        return (v == null || v.trim().isEmpty()) ? "gemini-3.8-flash" : v.trim();
    }

    public static boolean wakeOn(Context c) { return sp(c).getBoolean("wakeOn", true); }

    public static String wakePhrase(Context c) {
        String v = sp(c).getString("wakePhrase", "يا كابتن");
        return (v == null || v.trim().isEmpty()) ? "يا كابتن" : v.trim();
    }

    /** The word the recogniser actually has to catch: the last word of the phrase. */
    public static String wakeKey(Context c) {
        String[] p = U.norm(wakePhrase(c)).split(" ");
        return p.length == 0 ? "كابتن" : p[p.length - 1];
    }

    public static void put(Context c, String k, String v) {
        sp(c).edit().putString(k, v).apply();
    }

    public static void put(Context c, String k, int v) {
        sp(c).edit().putInt(k, v).apply();
    }

    public static void put(Context c, String k, boolean v) {
        sp(c).edit().putBoolean(k, v).apply();
    }

    // ---- encrypted key storage -------------------------------------------------

    private static SecretKey key() throws Exception {
        KeyStore ks = KeyStore.getInstance(KS);
        ks.load(null);
        if (!ks.containsAlias(ALIAS)) {
            KeyGenerator kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KS);
            kg.init(new KeyGenParameterSpec.Builder(ALIAS,
                    KeyProperties.PURPOSE_ENCRYPT | KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build());
            kg.generateKey();
        }
        return (SecretKey) ks.getKey(ALIAS, null);
    }

    public static void setGeminiKey(Context c, String plain) {
        store(c, "gkey", plain);
    }

    public static String getGeminiKey(Context c) {
        return load(c, "gkey");
    }

    public static void setGroqKey(Context c, String plain) {
        store(c, "qkey", plain);
    }

    public static String getGroqKey(Context c) {
        return load(c, "qkey");
    }

    public static void setApiKey(Context c, String plain) {
        store(c, "apikey", plain);
    }

    public static String getApiKey(Context c) {
        return load(c, "apikey");
    }

    private static void store(Context c, String slot, String plain) {
        try {
            if (plain == null || plain.trim().isEmpty()) {
                sp(c).edit().remove(slot).apply();
                return;
            }
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.ENCRYPT_MODE, key());
            byte[] iv = ci.getIV();
            byte[] ct = ci.doFinal(plain.trim().getBytes("UTF-8"));
            String packed = Base64.encodeToString(iv, Base64.NO_WRAP) + "."
                    + Base64.encodeToString(ct, Base64.NO_WRAP);
            sp(c).edit().putString(slot, packed).apply();
        } catch (Exception e) {
            Log.add(Log.Kind.ERR, "مقدرتش أشفّر المفتاح: " + e.getClass().getSimpleName(), "");
        }
    }

    private static String load(Context c, String slot) {
        String packed = sp(c).getString(slot, "");
        if (packed == null || packed.isEmpty() || !packed.contains(".")) return "";
        try {
            String[] p = packed.split("\\.", 2);
            byte[] iv = Base64.decode(p[0], Base64.NO_WRAP);
            byte[] ct = Base64.decode(p[1], Base64.NO_WRAP);
            Cipher ci = Cipher.getInstance("AES/GCM/NoPadding");
            ci.init(Cipher.DECRYPT_MODE, key(), new GCMParameterSpec(128, iv));
            return new String(ci.doFinal(ct), "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    public static boolean hasApiKey(Context c) {
        return !getApiKey(c).isEmpty();
    }
}
