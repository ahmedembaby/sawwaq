package com.sawwaq.control;

import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;

import java.util.ArrayList;

/**
 * Keeps the microphone listening for as long as a run lasts.
 * Android's recogniser ends after every utterance, so this restarts it immediately;
 * if the recogniser itself dies (a known failure after repeated errors) it is rebuilt.
 */
public class Voice implements RecognitionListener {

    public interface Sink {
        void onCommand(String text);
        void onMicState(boolean live, String note);
    }

    private final Context ctx;
    private final Sink sink;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final AudioManager am;

    private SpeechRecognizer rec;
    private AudioFocusRequest focusReq;
    private volatile boolean running;
    private volatile boolean paused;
    private int consecutiveErrors;
    private int sessions;
    private long startedAt;
    private boolean live;
    private boolean everReady;
    private int noMatchStreak;
    private int silentNoMatch;
    private boolean triedNoLanguage;
    private int lastLoggedError = -1;
    private long lastErrorLogAt = 0;

    public Voice(Context c, Sink s) {
        this.ctx = c.getApplicationContext();
        this.sink = s;
        this.am = (AudioManager) ctx.getSystemService(Context.AUDIO_SERVICE);
    }

    public void start() {
        if (running) return;
        running = true;
        paused = false;
        consecutiveErrors = 0;
        sessions = 0;
        startedAt = System.currentTimeMillis();
        main.post(new Runnable() {
            @Override
            public void run() {
                if (!SpeechRecognizer.isRecognitionAvailable(ctx)) {
                    Log.add(Log.Kind.WARN, "مفيش محرك كلام على الجهاز", "الاستماع مش هيشتغل");
                    running = false;
                    return;
                }
                focus();
                listen();
            }
        });
        Log.add(Log.Kind.INFO, "بجرّب أشغّل المستمع", "الميكروفون بيتفتح دلوقتي");
    }

    public void stop() {
        running = false;
        live = false;
        try { sink.onMicState(false, ""); } catch (Throwable ignored) { }
        main.post(new Runnable() {
            @Override
            public void run() {
                try { if (rec != null) rec.destroy(); } catch (Throwable ignored) { }
                rec = null;
                abandon();
            }
        });
    }

    public boolean isRunning() {
        return running;
    }

    /** True once the recogniser has actually reported ready at least once. */
    public boolean everReady() {
        return everReady;
    }

    private void listen() {
        if (!running || paused) return;
        if (rec == null) {
            try {
                rec = SpeechRecognizer.createSpeechRecognizer(ctx);
                rec.setRecognitionListener(this);
            } catch (Throwable t) {
                Log.add(Log.Kind.WARN, "مقدرتش أفتح محرك الكلام", "");
                running = false;
                return;
            }
        }
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        if (!triedNoLanguage) i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, false);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 900);
        i.putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 600);
        sessions++;
        if (sessions % 40 == 0) {
            // rebuild now and then: the recogniser degrades after many restarts
            try { rec.destroy(); } catch (Throwable ignored) { }
            rec = null;
            main.postDelayed(new Runnable() {
                @Override
                public void run() { listen(); }
            }, 200);
            return;
        }
        try {
            rec.startListening(i);
        } catch (Throwable t) {
            restart(900);
        }
    }

    private void restart(final long delayMs) {
        if (!running) return;
        main.postDelayed(new Runnable() {
            @Override
            public void run() { listen(); }
        }, delayMs);
    }

    // ---- audio focus ------------------------------------------------------------

    private void focus() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                AudioAttributes attrs = new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build();
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(new AudioManager.OnAudioFocusChangeListener() {
                            @Override
                            public void onAudioFocusChange(int change) {
                                if (change == AudioManager.AUDIOFOCUS_LOSS) {
                                    paused = true;
                                    try { if (rec != null) rec.cancel(); } catch (Throwable ignored) { }
                                    Log.add(Log.Kind.WARN, "الصوت اتسحب من تطبيق تاني — هستنى وأرجع أسمع", "");
                                    main.postDelayed(new Runnable() {
                                        @Override
                                        public void run() {
                                            paused = false;
                                            focus();
                                            listen();
                                        }
                                    }, 4000);
                                }
                            }
                        })
                        .build();
                am.requestAudioFocus(focusReq);
            }
        } catch (Throwable ignored) { }
    }

    private void abandon() {
        try {
            if (Build.VERSION.SDK_INT >= 26 && focusReq != null) am.abandonAudioFocusRequest(focusReq);
        } catch (Throwable ignored) { }
        focusReq = null;
    }

    // ---- recogniser callbacks ---------------------------------------------------

    @Override
    public void onResults(Bundle results) {
        everReady = true;
        consecutiveErrors = 0;
        noMatchStreak = 0;
        ArrayList<String> list = results == null ? null
                : results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list != null && !list.isEmpty()) {
            String text = list.get(0);
            if (text != null && text.trim().length() > 1) {
                sink.onCommand(text.trim());
            }
        }
        restart(140);
    }

    @Override
    public void onError(int error) {
        if (!running) return;
        everReady = true;

        // 6 and 7 are what a continuous listener hears all day: silence, or a sentence
        // that was not meant for us. They are not faults and must not disturb anything.
        if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
            noMatchStreak++;
            consecutiveErrors = 0;
            long now0 = System.currentTimeMillis();
            if (now0 - lastErrorLogAt > 30000) {
                lastErrorLogAt = now0;
                Log.add(Log.Kind.INFO, "سمعت صوت من غير كلام مفهوم",
                        "عادي — المستمع رجع يسمع تاني");
            }
            if (noMatchStreak >= 4 && !triedNoLanguage) {
                triedNoLanguage = true;
                noMatchStreak = 0;
                Log.add(Log.Kind.INFO, "مفيش كلام عربي مفهوم — هجرب لغة الجهاز",
                        "لو ده استمر: نزّل اللغة العربية للتحويل الصوتي من إعدادات الجهاز");
                restart(300);
                return;
            }
            if (noMatchStreak > 0 && noMatchStreak % 8 == 0 && triedNoLanguage) {
                Log.add(Log.Kind.WARN, "لسه مش فاهم الكلام",
                        "نزّل حزمة اللغة العربية: إعدادات ← الإدارة العامة ← اللغة ← التحويل الصوتي");
            }
            restart(150);
            return;
        }

        live = false;
        try { sink.onMicState(false, name(error)); } catch (Throwable ignored) { }
        long now = System.currentTimeMillis();
        if (error != lastLoggedError || now - lastErrorLogAt > 15000) {
            lastLoggedError = error;
            lastErrorLogAt = now;
            Log.add(Log.Kind.WARN, "عطل في المستمع: " + name(error) + " (" + error + ")", hint(error));
        }
        if ((error == 12 || error == 13) && !triedNoLanguage) {
            // language not supported here: fall back to whatever the device is set to
            triedNoLanguage = true;
            Log.add(Log.Kind.INFO, "اللغة العربية مش متاحة للمستمع — هجرب لغة الجهاز", "");
            restart(400);
            return;
        }
        switch (error) {
            case SpeechRecognizer.ERROR_NO_MATCH:
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT:
                consecutiveErrors = 0;
                restart(150);
                return;
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS:
                Log.add(Log.Kind.WARN, "مفيش صلاحية ميكروفون", "الاستماع وقف");
                running = false;
                return;
            case SpeechRecognizer.ERROR_NETWORK:
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT:
                restart(2500);
                return;
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY:
            case SpeechRecognizer.ERROR_CLIENT:
            default:
                consecutiveErrors++;
                if (consecutiveErrors >= 3) {
                    try { if (rec != null) rec.destroy(); } catch (Throwable ignored) { }
                    rec = null;
                    consecutiveErrors = 0;
                    restart(1200);
                } else {
                    restart(600);
                }
        }
    }

    static String name(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_NETWORK_TIMEOUT: return "انتهاء وقت الشبكة";
            case SpeechRecognizer.ERROR_NETWORK: return "مشكلة شبكة";
            case SpeechRecognizer.ERROR_AUDIO: return "خطأ تسجيل صوت";
            case SpeechRecognizer.ERROR_SERVER: return "خطأ سيرفر";
            case SpeechRecognizer.ERROR_CLIENT: return "خطأ عميل";
            case SpeechRecognizer.ERROR_SPEECH_TIMEOUT: return "مفيش كلام";
            case SpeechRecognizer.ERROR_NO_MATCH: return "مفهمتش الكلام";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "المستمع مشغول";
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "مفيش صلاحية ميكروفون";
            case 11: return "خدمة الكلام مش موجودة";
            case 12: return "اللغة مش مدعومة";
            case 13: return "اللغة مش متاحة";
            default: return "خطأ غير معروف";
        }
    }

    static String hint(int e) {
        switch (e) {
            case SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS: return "لازم تسمح بالميكروفون من إعدادات التطبيق";
            case 11: return "الجهاز مفيهوش خدمة تحويل كلام — جرّب تكتب الأمر";
            case 12: case 13: return "محرك الكلام مش بيعرف عربي — هجرب لغة الجهاز";
            case SpeechRecognizer.ERROR_RECOGNIZER_BUSY: return "هدّي وأجرب تاني";
            case SpeechRecognizer.ERROR_NETWORK: return "التحويل بيحتاج نت";
            default: return "";
        }
    }

    @Override public void onReadyForSpeech(Bundle params) { }
    @Override public void onBeginningOfSpeech() { everReady = true; }
    @Override public void onRmsChanged(float rmsdB) { }
    @Override public void onBufferReceived(byte[] buffer) { }
    @Override public void onEndOfSpeech() { }
    @Override public void onPartialResults(Bundle partialResults) { }
    @Override public void onEvent(int eventType, Bundle params) { }
}
