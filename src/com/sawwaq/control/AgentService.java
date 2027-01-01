package com.sawwaq.control;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.pm.ServiceInfo;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Runs the loop: read the accessibility tree, decide (rule first, model second), act, repeat.
 * Everything the user needs to see or stop lives here: the floating stop button, the
 * confirmation card, and the notification.
 */
public class AgentService extends Service {

    public static final String ACT_START = "com.sawwaq.START";
    public static final String ACT_STOP = "com.sawwaq.STOP";
    public static final String EXTRA_GOAL = "goal";
    public static final String EXTRA_CODE = "code";
    public static final String EXTRA_DATA = "data";
    public static final String EXTRA_TEST = "test";

    private static final String CHANNEL = "sawwaq_run";
    private static final int NOTIF_ID = 4111;
    private static final int NOTIF_RESUME = 4112;

    // state the UI reads
    public static volatile boolean running = false;
    public static volatile String state = "متوقف";
    public static volatile int steps = 0;
    public static volatile int calls = 0;
    public static volatile long startedAt = 0;
    public static volatile String stopReason = "";
    public static volatile String lastReason = "";
    public static volatile boolean listening = false;
    public static volatile boolean armed = false;
    public static volatile String micNote = "";
    private volatile long armedUntil = 0;
    private long lastIgnoredAt = 0;
    private static final String WAKE = "سواق";
    private volatile String pendingCommand = null;
    private volatile boolean closing = false;
    private Voice voice;
    private Recorder recorder;
    private volatile long lastSpeechAt = 0;
    private volatile boolean serverVoice = false;

    private MediaProjection projection;
    private Cap cap;
    private Thread worker;
    private volatile int stopMode = 0; // 0 = go, 1 = stop after this step, 2 = stop now
    private String goal = "";
    private final Handler ui = new Handler(Looper.getMainLooper());

    private WindowManager wm;
    private LinearLayout overlayCard;
    private TextView overlayState, overlayMic, overlayStop;
    private WindowManager.LayoutParams stopLp;
    private View confirmCard;
    private CountDownLatch confirmLatch;
    private volatile boolean confirmed = false;

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onCreate() {
        super.onCreate();
        Log.init(this);
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        channel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        try {
            return handle(intent, flags, startId);
        } catch (Throwable t) {
            Log.add(Log.Kind.ERR, "خطأ في بدء الخدمة: " + t.getClass().getSimpleName(),
                    U.clip(String.valueOf(t.getMessage()), 120));
            try { finish("خطأ داخلي"); } catch (Throwable ignored) { }
            return START_NOT_STICKY;
        }
    }

    private int handle(Intent intent, int flags, int startId) {
        if (intent == null) return START_NOT_STICKY;
        String action = intent.getAction();
        if (ACT_STOP.equals(action)) {
            startInForeground(false);
            stopMode = 2;
            finish("اتوقفت بأمر منك");
            return START_NOT_STICKY;
        }
        if (ACT_START.equals(action)) {
            if (running) {
                Log.add(Log.Kind.WARN, "في جلسة شغالة بالفعل", "");
                return START_NOT_STICKY;
            }
            startInForeground(true);
            goal = intent.getStringExtra(EXTRA_GOAL);
            if (goal == null) goal = "";
            int code = intent.getIntExtra(EXTRA_CODE, 0);
            Intent data = intent.getParcelableExtra(EXTRA_DATA);
            if (!beginProjection(code, data)) {
                finish("مقدرتش أبدأ تصوير الشاشة");
                return START_NOT_STICKY;
            }
            if (intent.getBooleanExtra(EXTRA_TEST, false)) {
                testCapture();
                return START_NOT_STICKY;
            }
            if (!SawwaqA11y.ready()) {
                finish("خدمة الوصول مش مفعّلة");
                return START_NOT_STICKY;
            }
            startLoop();
        }
        return START_NOT_STICKY;
    }

    private void startInForeground(boolean withProjection) {
        Intent open = new Intent(this, MainActivity.class);
        PendingIntent pi = PendingIntent.getActivity(this, 0, open,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Intent stop = new Intent(this, AgentService.class).setAction(ACT_STOP);
        PendingIntent stopPi = Build.VERSION.SDK_INT >= 26
                ? PendingIntent.getForegroundService(this, 1, stop,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE)
                : PendingIntent.getService(this, 1, stop,
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
        b.setContentTitle("سوّاق شغال")
                .setContentText("بيشوف الشاشة وينفّذ المهمة")
                .setSmallIcon(android.R.drawable.ic_menu_compass)
                .setOngoing(true)
                .setContentIntent(pi)
                .addAction(new Notification.Action.Builder(
                        android.graphics.drawable.Icon.createWithResource(this,
                                android.R.drawable.ic_menu_close_clear_cancel),
                        "إيقاف", stopPi).build());
        Notification n = b.build();
        startWithTypes(n, withProjection, true);
    }

    /**
     * Starts the foreground service, stepping down the declared types if the system refuses
     * one of them. A refused type must not take the app down with it: the run stops, it does
     * not crash.
     */
    private void startWithTypes(Notification n, boolean withProjection, boolean allowMic) {
        int type = 0;
        if (withProjection) type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION;
        if (withProjection && allowMic && Prefs.listen(this) && canRecord()) {
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        }
        type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
        try {
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, type);
            else startForeground(NOTIF_ID, n);
        } catch (Throwable t) {
            Log.add(Log.Kind.WARN, "النظام رفض نوع الخدمة (" + type + "): " + t.getClass().getSimpleName(),
                    "هجرب من غير الميكروفون");
            if (allowMic) {
                startWithTypes(n, withProjection, false);
            } else {
                int plain = ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE;
                try {
                    if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIF_ID, n, plain);
                    else startForeground(NOTIF_ID, n);
                } catch (Throwable t2) {
                    Log.add(Log.Kind.ERR, "مقدرتش أشغّل الخدمة في المقدمة", "");
                    throw new RuntimeException(t2);
                }
            }
        }
    }

    private boolean canRecord() {
        return checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
    }

    private void channel() {
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            NotificationChannel ch = new NotificationChannel(CHANNEL, "تشغيل سوّاق",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private boolean beginProjection(int code, Intent data) {
        if (code == 0 || data == null) return false;
        try {
            MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            projection = mpm.getMediaProjection(code, data);
            if (projection == null) return false;
            projection.registerCallback(new MediaProjection.Callback() {
                @Override
                public void onStop() {
                    captureLost("النظام سحب إذن التصوير");
                }
            }, new Handler(Looper.getMainLooper()));
            cap = new Cap(this, projection);
            return true;
        } catch (Throwable t) {
            Log.add(Log.Kind.ERR, "خطأ في تصوير الشاشة: " + t.getClass().getSimpleName(), "");
            return false;
        }
    }

    // ---- the loop ---------------------------------------------------------------

    /** Consent was just granted: confirm a frame actually arrives, then stop. No run starts. */
    private void testCapture() {
        try {
            String frame = cap == null ? null : cap.jpeg(760, 60);
            if (frame == null) {
                Log.add(Log.Kind.WARN, "التصوير شغال بس الصورة سودة",
                        "النظام بيحمي المحتوى دلوقتي — مش مشكلة في التطبيق");
            } else {
                Log.add(Log.Kind.INFO, "التصوير شغال ✓", "الصورة وصلت");
            }
        } catch (Throwable t) {
            Log.add(Log.Kind.ERR, "اختبار التصوير وقع: " + t.getClass().getSimpleName(), "");
        }
        finish("اختبار تصوير");
    }

    /** After a stretch with no words from the device recogniser, record and let the model read it. */
    private void watchVoice() {
        ui.postDelayed(new Runnable() {
            @Override
            public void run() {
                if (!running) return;
                if (!serverVoice && Prefs.listen(AgentService.this)
                        && System.currentTimeMillis() - lastSpeechAt > 25000) {
                    switchToServerVoice();
                }
                ui.postDelayed(this, 10000);
            }
        }, 10000);
    }

    private void switchToServerVoice() {
        serverVoice = true;
        if (voice != null) { voice.stop(); voice = null; }
        listening = false;
        Log.add(Log.Kind.INFO, "الجهاز مش بيفهم الكلام — هسجل وأبعته للموديل يفرّغه",
                "أول كلام هيتحول لنص ويتنفّذ");
        recorder = new Recorder(this, new Recorder.Sink() {
            @Override
            public void onText(String text) {
                onSpeech(text);
            }

            @Override
            public void onState(boolean live, String note) {
                listening = live;
                micNote = note == null ? "" : note;
                refreshOverlay();
            }
        });
        recorder.start();
        lastSpeechAt = System.currentTimeMillis();
        refreshOverlay();
    }

    private void startLoop() {
        running = true;
        steps = 0;
        calls = 0;
        stopMode = 0;
        stopReason = "";
        startedAt = System.currentTimeMillis();
        state = "شغال";
        showOverlay();
        if (Prefs.listen(this) && canRecord()) {
            voice = new Voice(this, new Voice.Sink() {
                @Override
                public void onCommand(String text) {
                    onSpeech(text);
                }

                @Override
                public void onMicState(boolean live, String note) {
                    listening = live;
                    micNote = note == null ? "" : note;
                    refreshOverlay();
                }
            });
            voice.start();
            lastSpeechAt = System.currentTimeMillis();
            ui.postDelayed(new Runnable() {
                @Override
                public void run() {
                    if (running && voice != null && !voice.everReady()) {
                        Log.add(Log.Kind.WARN, "الميكروفون مش بيرد",
                                micNote.isEmpty() ? "المستمع مفتحش — جرّب تكتب الأمر" : micNote);
                        refreshOverlay();
                    }
                }
            }, 6000);
            watchVoice();
        } else if (Prefs.listen(this)) {
            Log.add(Log.Kind.WARN, "مفيش صلاحية ميكروفون", "الاستماع مش هيشتغل في الجلسة دي");
        }
        Log.add(Log.Kind.INFO, "ابدأ: " + U.clip(goal, 90), "");
        worker = new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    loop();
                } catch (Throwable t) {
                    Log.add(Log.Kind.ERR, "خطأ داخلي في الحلقة: " + t.getClass().getSimpleName(),
                            U.clip(String.valueOf(t.getMessage()), 120));
                    finish("خطأ داخلي");
                }
            }
        }, "sawwaq-loop");
        worker.start();
    }

    private void loop() {
        List<String> history = new ArrayList<>();
        String lastKey = "";
        int sameCount = 0;
        String lastSig = "";
        int stagnant = 0;
        int maxSteps = Prefs.maxSteps(this);
        long maxMs = Prefs.maxMinutes(this) * 60000L;

        while (running) {
            if (pendingCommand != null) {
                goal = pendingCommand;
                pendingCommand = null;
                history.clear();
                lastSig = "";
                stagnant = 0;
                steps = 0;
                startedAt = System.currentTimeMillis();
                Log.add(Log.Kind.USER, "بسمعك: " + U.clip(goal, 80), "الخطة القديمة اتلغت");
            }
            if (stopMode != 0) break;
            if (armed && System.currentTimeMillis() > armedUntil) {
                armed = false;
                refreshOverlay();
            }
            if (goal.isEmpty()) {
                state = "مستني أمرك";
                refreshOverlay();
                if (System.currentTimeMillis() - startedAt > maxMs) { stopReason = "وصلت لحد الوقت المسموح"; break; }
                sleep(350);
                continue;
            }
            if (steps >= maxSteps) { stopReason = "وصلت لحد " + maxSteps + " خطوة"; break; }
            if (System.currentTimeMillis() - startedAt > maxMs) { stopReason = "وصلت لحد الوقت المسموح"; break; }

            SawwaqA11y a11y = SawwaqA11y.get();
            if (a11y == null) { stopReason = "خدمة الوصول اتقفلت"; break; }

            AccessibilityNodeInfo root = a11y.getRootInActiveWindow();
            List<Tree.N> nodes = Tree.dump(root, 120);
            String pkg = Tree.pkg(nodes);
            String sig = Tree.signature(nodes, pkg);
            if (sig.equals(lastSig)) {
                stagnant++;
                if (stagnant >= 3) { stopReason = "الشاشة مش بتتغير"; break; }
            } else {
                stagnant = 0;
                lastSig = sig;
            }

            List<Llm.Action> batch = new ArrayList<>();
            Llm.Action det = deterministic(nodes, pkg);
            if (det != null) {
                batch.add(det);
                Log.add(Log.Kind.STEP, "قاعدة: " + det.doName + " " + U.clip(det.match, 40),
                        "من غير استدعاء موديل");
            } else {
                Llm.Reply reply = askModel(nodes, history, null);
                if (reply == null || !reply.ok()) {
                    String img = null;
                    if (Prefs.visionFallback(this) && cap != null) img = cap.jpeg(760, 60);
                    if (img == null && Prefs.visionFallback(this)) {
                        Log.add(Log.Kind.WARN, "الصورة طلعت سودة — النظام بيحمي المحتوى دلوقتي",
                                "هكمل بالشجرة بس");
                    }
                    if (img != null) {
                        Log.add(Log.Kind.MODEL, "الموديل محتاج يشوف الشاشة", "");
                        reply = askModel(nodes, history, img);
                    }
                }
                if (reply == null || !reply.ok()) {
                    if (nodes.isEmpty()) stopReason = "الشاشة مش مقروءة (ممكن تكون محمية أو التطبيق واقف)";
                    else stopReason = reply == null ? "ميزانية الموديل خلصت أو مفيش رد" : reply.error;
                    break;
                }
                lastReason = reply.reason;
                batch.addAll(reply.actions);
                Log.add(Log.Kind.MODEL, "خطة من " + reply.model + " (" + reply.actions.size() + " خطوة)",
                        U.clip(reply.reason, 120));
            }

            boolean replan = false;
            for (Llm.Action a : batch) {
                if (!running || stopMode != 0) break;
                if (pendingCommand != null) { replan = true; break; }
                String d = a.doName;
                if ("done".equals(d)) {
                    Log.add(Log.Kind.STEP, "خلصت: " + U.clip(a.summary, 80), a.reason);
                    goal = "";
                    state = "مستني أمرك";
                    history.clear();
                    refreshOverlay();
                    break;
                }
                if ("ask".equals(d)) {
                    Log.add(Log.Kind.WARN, "محتاج قرار منك: " + U.clip(a.question, 100), a.reason);
                    goal = "";
                    state = "مستني ردك";
                    refreshOverlay();
                    break;
                }

                String key = d + "|" + U.norm(a.match) + "|" + U.norm(a.text);
                if (key.equals(lastKey) && sig.equals(lastSig)) {
                    sameCount++;
                } else {
                    sameCount = 0;
                }
                if (sameCount >= 3) {
                    Log.add(Log.Kind.WARN, "نفس الفعل اتكرر والشاشة زي ما هي: " + U.clip(a.match, 40), "");
                    stopReason = "عالق على نفس الشاشة";
                    running = false;
                    break;
                }

                if (Prefs.confirmDanger(this) && Act.needsConfirm(a, nodes)) {
                    boolean ok = askUser("هينفّذ: " + describe(a) + "\nالسبب: " + U.clip(a.reason, 80));
                    if (!ok) {
                        Log.add(Log.Kind.STOP, "وقفت عند فعل محتاج تأكيد", describe(a));
                        stopReason = "رفضت فعل محتاج تأكيد";
                        running = false;
                        break;
                    }
                }

                Act.Out r = Act.run(SawwaqA11y.get(), a);
                lastKey = key;
                steps++;
                Log.add(r.ok ? Log.Kind.STEP : Log.Kind.WARN,
                        (r.ok ? "✓ " : "✗ ") + describe(a), U.clip(a.reason, 110));
                history.add((r.ok ? "تم: " : "فشل: ") + describe(a));
                if (!r.ok) {
                    replan = true;
                    break;
                }
                sleep(Prefs.stepDelay(this));
            }
            if (!running) break;
            if (replan) stagnant = Math.max(stagnant, 1);
            sleep(120);
        }
        finish(stopReason.isEmpty() ? "وقفت" : stopReason);
    }

    /** Only speech addressed to it becomes a command: a wake word, or an explicit "اسمعني" tap. */
    private void onSpeech(String text) {
        if (text == null) return;
        lastSpeechAt = System.currentTimeMillis();
        String norm = U.norm(text);
        boolean wake = hasWake(norm);
        boolean hot = armed || System.currentTimeMillis() < armedUntil;
        String command = null;
        if (wake) command = stripWake(text);
        else if (hot) command = text.trim();

        if (command != null && command.trim().length() > 1) {
            String why = wake ? "جت بعد كلمة «" + Prefs.wakePhrase(this) + "»"
                    : (hot ? "جت بعد ما ضغطت اسمعني" : "كلمة السر مقفولة من الإعدادات — كل كلامك بيتنفّذ");
            pendingCommand = command.trim();
            armed = false;
            armedUntil = 0;
            Log.add(Log.Kind.USER, "أمرك: " + U.clip(command, 90), why);
            refreshOverlay();
        } else if (wake) {
            armed = true;
            armedUntil = System.currentTimeMillis() + 12000L;
            state = "مستني أمرك";
            Log.add(Log.Kind.INFO, "سامعك — قول الأمر", "١٢ ثانية من غير كلمة السر");
            refreshOverlay();
        } else {
            long now = System.currentTimeMillis();
            if (now - lastIgnoredAt > 8000) {
                lastIgnoredAt = now;
                Log.add(Log.Kind.INFO, "سمعت كلام عادي — مسمعتوش",
                        "من غير كلمة «" + Prefs.wakePhrase(this) + "» مش بينفّذ");
            }
        }
    }

    /** Accepted wake words: the configured one, plus the app's own name in the spellings a recogniser produces. */
    private static final String[] WAKE_ALIASES = {
            "سواق", "سواك", "سواقه", "sawwaq", "sawag", "sawwa"
    };

    private boolean hasWake(String norm) {
        if (!Prefs.wakeOn(this)) return true; // user turned the gate off on purpose
        String key = U.norm(Prefs.wakeKey(this));
        String[] toks = norm.split(" ");
        for (int i = 0; i < toks.length; i++) {
            String t = toks[i];
            boolean glued = false;
            if (t.length() > 3 && (t.startsWith("يا") || t.startsWith("هيا"))) {
                t = t.startsWith("يا") ? t.substring(2) : t.substring(3);
                glued = true;
            }
            boolean hit = t.equals(key);
            for (String a : WAKE_ALIASES) if (t.equals(a)) hit = true;
            if (!hit) continue;
            boolean atStart = (i == 0);
            boolean withYa = (i > 0 && (toks[i - 1].equals("يا") || toks[i - 1].equals("هيا")));
            if (glued || atStart || withYa) return true;
        }
        return false;
    }

    private String stripWake(String text) {
        String[] parts = text.trim().split("\\s+");
        StringBuilder b = new StringBuilder();
        boolean skipped = false;
        String key = U.norm(Prefs.wakeKey(this));
        for (String w : parts) {
            String n = U.norm(w);
            String bare = n;
            if (bare.length() > 3 && (bare.startsWith("يا") || bare.startsWith("هيا"))) {
                bare = bare.startsWith("يا") ? bare.substring(2) : bare.substring(3);
            }
            boolean isWake = bare.equals(key) || n.equals("يا") || n.equals("هيا");
            for (String a : WAKE_ALIASES) if (bare.equals(a)) isWake = true;
            if (!skipped && isWake) {
                if (!n.equals("يا") && !n.equals("هيا")) skipped = true;
                continue;
            }
            if (b.length() > 0) b.append(' ');
            b.append(w);
        }
        return b.toString().trim();
    }

    private String describe(Llm.Action a) {
        String d = a.doName;
        if (a.match != null && !a.match.isEmpty()) return d + " «" + U.clip(a.match, 32) + "»";
        if (a.text != null && !a.text.isEmpty()) return d + " «" + U.clip(a.text, 32) + "»";
        if (a.app != null && !a.app.isEmpty()) return d + " «" + a.app + "»";
        return d;
    }

    private Llm.Reply askModel(List<Tree.N> nodes, List<String> history, String img) {
        int wait = Llm.waitSeconds(this);
        if (wait > 0) {
            Log.add(Log.Kind.INFO, "استنى " + wait + "ث لحد ميزانية الموديل", "الحد " + Prefs.perHour(this) + "/ساعة");
            if (wait > 180) {
                Log.add(Log.Kind.WARN, "ميزانية الموديل خلصت", "استنى " + wait + "ث");
                return null;
            }
            sleep(wait * 1000L);
        }
        String tree = nodes.isEmpty() ? "" : Tree.toPrompt(nodes);
        if (tree.isEmpty() && img == null) return null;
        Llm.Reply r = Llm.decide(this, goal, history, tree, img);
        if (r != null && r.ok()) calls++;
        else Log.add(Log.Kind.WARN, "الموديل مردّش: " + (r == null ? "؟" : r.error), "");
        return r;
    }

    /** Rules that need no model call: switch app, tap a quoted label. */
    private Llm.Action deterministic(List<Tree.N> nodes, String pkg) {
        String[] app = appMention();
        if (app != null) {
            if (pkg == null || !pkg.equals(app[0])) {
                Llm.Action a = new Llm.Action();
                a.doName = "open_app";
                a.app = app[0];
                a.reason = "المطلوب في تطبيق «" + app[1] + "»";
                return a;
            }
        }
        String q = quoted(goal);
        if (q != null) {
            for (Tree.N n : nodes) {
                if (!n.click) continue;
                if (Tree.score(n.text, q) >= 100 || Tree.score(n.desc, q) >= 100) {
                    Llm.Action a = new Llm.Action();
                    a.doName = "tap";
                    a.match = n.text.isEmpty() ? n.desc : n.text;
                    a.reason = "نص مذكور حرفياً في طلبك";
                    return a;
                }
            }
        }
        return null;
    }

    private List<ResolveInfo> launchers;

    /** Arabic app names that never match the English launcher label. */
    private static final String[][] ALIAS = {
            {"واتساب", "com.whatsapp"}, {"وتساب", "com.whatsapp"},
            {"فيسبوك", "com.facebook.katana"}, {"فيس", "com.facebook.katana"},
            {"انستجرام", "com.instagram.android"}, {"انستقرام", "com.instagram.android"},
            {"يوتيوب", "com.google.android.youtube"}, {"تليجرام", "org.telegram.messenger"},
            {"تلجرام", "org.telegram.messenger"}, {"تيك توك", "com.zhiliaoapp.musically"},
            {"تيكتوك", "com.zhiliaoapp.musically"}, {"جيميل", "com.google.android.gm"},
            {"الرسايل", "com.google.android.apps.messaging"}, {"كروم", "com.android.chrome"},
            {"الخرايط", "com.google.android.apps.maps"}, {"الخرائط", "com.google.android.apps.maps"},
            {"الكاميرا", "com.android.camera"}, {"الاعدادات", "com.android.settings"},
            {"الإعدادات", "com.android.settings"}, {"المنبه", "com.google.android.deskclock"},
            {"سبيشل", "com.special.app"}, {"الانستجرام", "com.instagram.android"}
    };

    /** Returns {packageName, displayLabel} for the app the command names, or null. */
    private String[] appMention() {
        String g = U.norm(goal);
        for (String[] a : ALIAS) {
            if (g.contains(U.norm(a[0]))) return new String[]{a[1], a[0]};
        }
        if (launchers == null) {
            Intent main = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            launchers = getPackageManager().queryIntentActivities(main, 0);
        }
        String bestPkg = null, bestLabel = null;
        int bestLen = 0;
        for (ResolveInfo ri : launchers) {
            String label = ri.loadLabel(getPackageManager()).toString();
            String n = U.norm(label);
            if (n.length() >= 4 && g.contains(n) && n.length() > bestLen) {
                bestPkg = ri.activityInfo.packageName;
                bestLabel = label;
                bestLen = n.length();
            }
        }
        return bestPkg == null ? null : new String[]{bestPkg, bestLabel};
    }

    private String labelOf(String pkg) {
        if (pkg == null || pkg.isEmpty()) return null;
        try {
            PackageManager pm = getPackageManager();
            return pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString();
        } catch (Exception e) {
            return null;
        }
    }

    private static String quoted(String s) {
        String[][] pairs = {{"«", "»"}, {"\"", "\""}, {"“", "”"}, {"'", "'"}};
        for (String[] p : pairs) {
            int a = s.indexOf(p[0]);
            if (a < 0) continue;
            int b = s.indexOf(p[1], a + 1);
            if (b > a + 1) return s.substring(a + 1, b).trim();
        }
        return null;
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ---- stop button + confirmation ---------------------------------------------

    private void showOverlay() {
        if (overlayCard != null) return;
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    LinearLayout card = new LinearLayout(AgentService.this);
                    card.setOrientation(LinearLayout.VERTICAL);
                    card.setBackground(U.box(U.CARD2, U.PURPLE, 20, AgentService.this));
                    int p = U.dp(AgentService.this, 8);
                    card.setPadding(p, p, p, p);

                    overlayState = U.tv(AgentService.this, "🎤 بيسمع", 10, U.MUTED, false);
                    overlayState.setGravity(Gravity.CENTER);
                    card.addView(overlayState);

                    overlayMic = U.button(AgentService.this, "اسمعني", U.PURPLE_D);
                    overlayMic.setTextSize(12);
                    overlayMic.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            armed = true;
                            armedUntil = System.currentTimeMillis() + 12000L;
                            Log.add(Log.Kind.INFO, "ضغطت «اسمعني» — اتكلم من غير كلمة السر", "");
                            refreshOverlay();
                        }
                    });
                    card.addView(overlayMic, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(AgentService.this, 6)));

                    overlayStop = U.button(AgentService.this, "إيقاف", U.BAD);
                    overlayStop.setTextSize(12);
                    overlayStop.setOnTouchListener(new View.OnTouchListener() {
                        final Runnable longPress = new Runnable() {
                            @Override
                            public void run() {
                                longFired = true;
                                stopMode = 2;
                                Log.add(Log.Kind.STOP, "ضغط مطوّل: إيقاف فوري", "");
                            }
                        };
                        boolean longFired;
                        float downX, downY;

                        @Override
                        public boolean onTouch(View v, MotionEvent e) {
                            switch (e.getAction()) {
                                case MotionEvent.ACTION_DOWN:
                                    longFired = false;
                                    downX = e.getRawX();
                                    downY = e.getRawY();
                                    ui.postDelayed(longPress, 1500);
                                    return true;
                                case MotionEvent.ACTION_UP:
                                    ui.removeCallbacks(longPress);
                                    if (!longFired) {
                                        stopMode = 1;
                                        state = "بيوقف";
                                        Log.add(Log.Kind.STOP, "إيقاف بعد الخطوة الحالية", "");
                                        refreshOverlay();
                                    }
                                    return true;
                                case MotionEvent.ACTION_CANCEL:
                                    ui.removeCallbacks(longPress);
                                    return true;
                            }
                            return false;
                        }
                    });
                    card.addView(overlayStop, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(AgentService.this, 6)));

                    stopLp = new WindowManager.LayoutParams(
                            U.dp(AgentService.this, 132),
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                            PixelFormat.TRANSLUCENT);
                    stopLp.gravity = Gravity.TOP | Gravity.START;
                    stopLp.x = U.dp(AgentService.this, 10);
                    stopLp.y = U.dp(AgentService.this, 140);

                    overlayState.setOnTouchListener(new View.OnTouchListener() {
                        int startX, startY;
                        float downX, downY;
                        boolean moved;

                        @Override
                        public boolean onTouch(View v, MotionEvent e) {
                            switch (e.getAction()) {
                                case MotionEvent.ACTION_DOWN:
                                    startX = stopLp.x;
                                    startY = stopLp.y;
                                    downX = e.getRawX();
                                    downY = e.getRawY();
                                    moved = false;
                                    return true;
                                case MotionEvent.ACTION_MOVE:
                                    int dx = (int) (e.getRawX() - downX);
                                    int dy = (int) (e.getRawY() - downY);
                                    if (Math.abs(dx) > 12 || Math.abs(dy) > 12) {
                                        moved = true;
                                        stopLp.x = startX + dx;
                                        stopLp.y = startY + dy;
                                        try { wm.updateViewLayout(overlayCard, stopLp); } catch (Throwable ignored) { }
                                    }
                                    return true;
                            }
                            return false;
                        }
                    });

                    overlayCard = card;
                    wm.addView(overlayCard, stopLp);
                    refreshOverlay();
                } catch (Throwable th) {
                    Log.add(Log.Kind.WARN, "مقدرتش أعرض زرار الإيقاف",
                            "لازم صلاحية الظهور فوق التطبيقات");
                }
            }
        });
    }

    private void refreshOverlay() {
        final String sText;
        final boolean hot = armed || System.currentTimeMillis() < armedUntil;
        if (!Prefs.listen(this)) sText = "الاستماع مقفول";
        else if (Llm.sttBusy) sText = "بيفرّغ كلامك…";
        else if (serverVoice && System.currentTimeMillis() < Llm.sttCooldownUntil) sText = "الصوت واقف — اكتب أمرك";
        else if (!listening) sText = micNote.isEmpty() ? "بشغّل المستمع…" : "الميكروفون: " + micNote;
        else if (hot) sText = "اتكلم دلوقتي";
        else if (!goal.isEmpty()) sText = "بينفّذ · اسمعني";
        else sText = "بيسمع · " + Prefs.wakePhrase(this);
        final String micLabel = hot ? "بسمعك" : "اسمعني";
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (overlayState != null && !sText.contentEquals(overlayState.getText())) {
                        overlayState.setText(sText);
                    }
                    if (overlayMic != null && !micLabel.contentEquals(overlayMic.getText())) {
                        overlayMic.setText(micLabel);
                        overlayMic.setBackground(U.box(hot ? U.OK : U.PURPLE_D, 0, 14, AgentService.this));
                        overlayMic.setTextColor(hot ? Color.BLACK : Color.WHITE);
                    }
                } catch (Throwable ignored) { }
            }
        });
    }

    private void hideOverlay() {
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (overlayCard != null) wm.removeView(overlayCard);
                } catch (Throwable ignored) { }
                overlayCard = null;
            }
        });
    }

    /** Blocking yes/no card shown over whatever app is in front. Times out to "no". */
    private boolean askUser(String message) {
        confirmed = false;
        confirmLatch = new CountDownLatch(1);
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    LinearLayout card = U.card(AgentService.this);
                    card.setBackground(U.box(U.CARD2, U.WARN, 18, AgentService.this));
                    card.addView(U.tv(AgentService.this, "تأكيد مطلوب", 16, U.WARN, true));
                    card.addView(U.tv(AgentService.this, message, 14, U.TXT, false));
                    LinearLayout row = new LinearLayout(AgentService.this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    TextView ok = U.button(AgentService.this, "نفّذ", U.PURPLE_D);
                    TextView no = U.button(AgentService.this, "توقف", U.BAD);
                    LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(0,
                            LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                    lp1.setMarginEnd(U.dp(AgentService.this, 8));
                    row.addView(ok, lp1);
                    row.addView(no, lp2);
                    card.addView(row, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(AgentService.this, 10)));
                    ok.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            confirmed = true;
                            closeConfirm();
                        }
                    });
                    no.setOnClickListener(new View.OnClickListener() {
                        @Override
                        public void onClick(View v) {
                            confirmed = false;
                            closeConfirm();
                        }
                    });
                    WindowManager.LayoutParams lp = new WindowManager.LayoutParams(
                            U.dp(AgentService.this, 300),
                            WindowManager.LayoutParams.WRAP_CONTENT,
                            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
                            PixelFormat.TRANSLUCENT);
                    lp.gravity = Gravity.CENTER;
                    confirmCard = card;
                    wm.addView(confirmCard, lp);
                } catch (Throwable th) {
                    confirmed = false;
                    closeConfirm();
                }
            }
        });
        try {
            confirmLatch.await(90, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) { }
        closeConfirm();
        return confirmed;
    }

    private void closeConfirm() {
        if (confirmLatch != null) confirmLatch.countDown();
        ui.post(new Runnable() {
            @Override
            public void run() {
                try {
                    if (confirmCard != null) wm.removeView(confirmCard);
                } catch (Throwable ignored) { }
                confirmCard = null;
            }
        });
    }

    // ---- shutdown ----------------------------------------------------------------

    private void finish(String reason) {
        if (closing) return;
        closing = true;
        boolean wasRunning = running;
        running = false;
        stopMode = 2;
        state = "متوقف";
        Prefs.put(this, "pendingGoal", "");
        if (wasRunning || reason != null) {
            Log.add(Log.Kind.STOP, "وقف: " + reason, "خطوات: " + steps + " · استدعاءات: " + calls);
        }
        cleanup();
    }

    /** The projection died: stop cleanly, keep the task, and make resuming one tap. */
    private void captureLost(String why) {
        if (closing) return;
        closing = true;
        running = false;
        stopMode = 2;
        state = "محتاج تصوير الشاشة";
        Prefs.put(this, "pendingGoal", goal);
        Log.add(Log.Kind.WARN, "التصوير اتقفل: " + why,
                "دوس «استئناف» — هطلب التصوير تاني وأكمل من مكاني");
        resumeNotification();
        cleanup();
    }

    private void cleanup() {
        running = false;
        if (voice != null) { voice.stop(); voice = null; }
        if (recorder != null) { recorder.stop(); recorder = null; }
        listening = false;
        hideOverlay();
        closeConfirm();
        if (cap != null) { cap.stop(); cap = null; }
        projection = null;
        try { stopForeground(true); } catch (Throwable ignored) { }
        stopSelf();
    }

    private void resumeNotification() {
        try {
            Intent open = new Intent(this, MainActivity.class)
                    .putExtra("resume", true)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            PendingIntent pi = PendingIntent.getActivity(this, 2, open,
                    PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
            Notification.Builder b = Build.VERSION.SDK_INT >= 26
                    ? new Notification.Builder(this, CHANNEL) : new Notification.Builder(this);
            b.setContentTitle("سوّاق وقف: التصوير اتقفل")
                    .setContentText("دوس هنا عشان تديني تصوير الشاشة تاني وأكمل من مكاني")
                    .setSmallIcon(android.R.drawable.ic_menu_camera)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            nm.notify(NOTIF_RESUME, b.build());
        } catch (Throwable ignored) { }
    }

    @Override
    public void onDestroy() {
        if (!closing && running) {
            Prefs.put(this, "pendingGoal", goal);
            Log.add(Log.Kind.WARN, "الجلسة اتقفلت من النظام", "دوس «استئناف» عشان تكمل");
            resumeNotification();
        }
        running = false;
        if (voice != null) { voice.stop(); voice = null; }
        listening = false;
        hideOverlay();
        if (cap != null) { cap.stop(); cap = null; }
        super.onDestroy();
    }
}
