package com.sawwaq.control;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.ByteArrayOutputStream;

/**
 * Records one utterance at a time from the microphone and hands it to the model to
 * transcribe. Used when the phone has no working speech recogniser for Arabic — the
 * audio still reaches a model that can read it.
 */
public class Recorder {

    public interface Sink {
        void onText(String text);
        void onState(boolean live, String note);
    }

    private static final int RATE = 16000;
    private static final int SPEECH_RMS = 900;      // above this we call it speech
    private static final int SILENCE_MS = 700;      // silence that ends an utterance
    private static final int MIN_SPEECH_MS = 350;
    private static final int MAX_UTTERANCE_MS = 9000;

    private final Context ctx;
    private final Sink sink;
    private volatile boolean running;
    private AudioRecord record;
    private Thread thread;
    private long lastUploadAt;

    public Recorder(Context c, Sink s) {
        this.ctx = c.getApplicationContext();
        this.sink = s;
    }

    public void start() {
        if (running) return;
        if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            Log.add(Log.Kind.WARN, "مفيش صلاحية ميكروفون", "التسجيل مش هيشتغل");
            return;
        }
        running = true;
        thread = new Thread(new Runnable() {
            @Override
            public void run() {
                loop();
            }
        }, "sawwaq-rec");
        thread.start();
    }

    public void stop() {
        running = false;
        try {
            if (record != null) record.stop();
        } catch (Throwable ignored) { }
    }

    private void loop() {
        int minBuf = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf, RATE); // at least ~0.5s of slack
        try {
            record = new AudioRecord(MediaRecorder.AudioSource.MIC, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize * 2);
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                Log.add(Log.Kind.ERR, "مقدرتش أفتح الميكروفون للتسجيل", "");
                running = false;
                sink.onState(false, "التسجيل مش شغال");
                return;
            }
            record.startRecording();
            sink.onState(true, "");
            Log.add(Log.Kind.INFO, "التسجيل شغال — اتكلم عادي",
                    "بيقطع الكلام تلقائياً ويبعته للموديل يفرّغه");

            short[] buf = new short[RATE / 50]; // 20ms
            ByteArrayOutputStream utt = new ByteArrayOutputStream();
            boolean inSpeech = false;
            int silenceMs = 0;
            int speechMs = 0;
            int totalMs = 0;

            while (running) {
                int n = record.read(buf, 0, buf.length);
                if (n <= 0) continue;
                int rms = rms(buf, n);
                if (rms > SPEECH_RMS) {
                    if (!inSpeech) {
                        inSpeech = true;
                        speechMs = 0;
                        utt.reset();
                    }
                    silenceMs = 0;
                    speechMs += 20;
                    totalMs = speechMs;
                    writeShorts(utt, buf, n);
                } else if (inSpeech) {
                    silenceMs += 20;
                    writeShorts(utt, buf, n);
                    if (silenceMs >= SILENCE_MS) {
                        inSpeech = false;
                        if (speechMs >= MIN_SPEECH_MS) handleUtterance(utt.toByteArray());
                        utt.reset();
                        speechMs = 0;
                    }
                }
                if (inSpeech && totalMs >= MAX_UTTERANCE_MS) {
                    inSpeech = false;
                    if (speechMs >= MIN_SPEECH_MS) handleUtterance(utt.toByteArray());
                    utt.reset();
                    speechMs = 0;
                }
            }
        } catch (Throwable t) {
            Log.add(Log.Kind.ERR, "التسجيل وقع: " + t.getClass().getSimpleName(), "");
            sink.onState(false, "التسجيل وقع");
        } finally {
            try { if (record != null) { record.stop(); record.release(); } } catch (Throwable ignored) { }
            record = null;
            sink.onState(false, "");
        }
    }

    private long lastCooldownLogAt = 0;

    private void handleUtterance(byte[] pcm) {
        if (pcm.length < RATE) return; // under half a second, not worth a call
        if (System.currentTimeMillis() < Llm.sttCooldownUntil) {
            if (System.currentTimeMillis() - lastCooldownLogAt > 30000) {
                lastCooldownLogAt = System.currentTimeMillis();
                Log.add(Log.Kind.INFO, "الصوت واقف مؤقتاً — اكتب أمرك دلوقتي",
                        Llm.lastSttError);
            }
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastUploadAt < 1200) return;
        lastUploadAt = now;
        Log.add(Log.Kind.INFO, "قطعت كلام (" + (pcm.length / 32) + "مث تقريباً) — ببعته يتفرّغ", "");
        byte[] wav = wav(pcm, RATE);
        String text = Llm.transcribe(ctx, wav);
        if (text == null || text.trim().isEmpty()) {
            Log.add(Log.Kind.WARN, "الموديل مردّش نص من الصوت", "هجرب تاني على الكلام الجاي");
            return;
        }
        sink.onText(text.trim());
    }

    private static int rms(short[] buf, int n) {
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += (long) buf[i] * buf[i];
        }
        return (int) Math.sqrt(sum / Math.max(1, n));
    }

    private static void writeShorts(ByteArrayOutputStream out, short[] buf, int n) {
        for (int i = 0; i < n; i++) {
            out.write(buf[i] & 0xff);
            out.write((buf[i] >> 8) & 0xff);
        }
    }

    /** Minimal 16-bit mono WAV header around raw PCM. */
    public static byte[] wav(byte[] pcm, int rate) {
        int dataLen = pcm.length;
        byte[] h = new byte[44];
        h[0] = 'R'; h[1] = 'I'; h[2] = 'F'; h[3] = 'F';
        put32(h, 4, 36 + dataLen);
        h[8] = 'W'; h[9] = 'A'; h[10] = 'V'; h[11] = 'E';
        h[12] = 'f'; h[13] = 'm'; h[14] = 't'; h[15] = ' ';
        put32(h, 16, 16);
        put16(h, 20, 1);
        put16(h, 22, 1);
        put32(h, 24, rate);
        put32(h, 28, rate * 2);
        put16(h, 32, 2);
        put16(h, 34, 16);
        h[36] = 'd'; h[37] = 'a'; h[38] = 't'; h[39] = 'a';
        put32(h, 40, dataLen);
        byte[] out = new byte[44 + dataLen];
        System.arraycopy(h, 0, out, 0, 44);
        System.arraycopy(pcm, 0, out, 44, dataLen);
        return out;
    }

    private static void put32(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
        b[off + 2] = (byte) ((v >> 16) & 0xff);
        b[off + 3] = (byte) ((v >> 24) & 0xff);
    }

    private static void put16(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xff);
        b[off + 1] = (byte) ((v >> 8) & 0xff);
    }
}
