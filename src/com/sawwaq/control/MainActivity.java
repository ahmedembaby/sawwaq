package com.sawwaq.control;

import android.Manifest;
import android.app.Activity;
import android.app.DownloadManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Color;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.speech.RecognizerIntent;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.List;

/** Setup, the command box, and the run log. Arabic RTL, dark, purple. */
public class MainActivity extends Activity {

    private static final int REQ_CAP = 7001;
    private static final int REQ_SPEECH = 7002;
    private static final int REQ_NOTIF = 7003;
    private static final int REQ_MIC = 7004;

    private LinearLayout root;
    private TextView statusPill;
    private TextView a11yState, capState, overlayState;
    private TextView counters, budgetLine;
    private LinearLayout logBox;
    private EditText goalBox;
    private Handler tick;
    private TextView resumeBtn;
    private LinearLayout updateCard;
    private TextView updateTitle, updateBody, updateGo;
    private Update.Info pendingUpdate;
    private long downloadingId = -1;
    private boolean captureTestOnly = false;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        Log.init(this);
        getWindow().getDecorView().setLayoutDirection(View.LAYOUT_DIRECTION_RTL);
        build();
        tick = new Handler(Looper.getMainLooper());
        Log.listen(logListener);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_NOTIF);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        Intent in = getIntent();
        if (in != null && in.getBooleanExtra("resume", false)) {
            in.removeExtra("resume");
            String pending = Prefs.sp(this).getString("pendingGoal", "");
            if (!pending.isEmpty()) goalBox.setText(pending);
            askCapture();
        }
        refresh();
        checkUpdate(false);
        tick.removeCallbacks(ticker);
        tick.post(ticker);
    }

    @Override
    protected void onPause() {
        super.onPause();
        tick.removeCallbacks(ticker);
    }

    @Override
    protected void onDestroy() {
        Log.unlisten(logListener);
        super.onDestroy();
    }

    private final Runnable ticker = new Runnable() {
        @Override
        public void run() {
            refreshCounters();
            tick.postDelayed(this, 1000);
        }
    };

    // ---- UI ---------------------------------------------------------------------

    private void build() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(U.BG);
        sv.setFillViewport(true);
        root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p = U.dp(this, 16);
        root.setPadding(p, p, p, U.dp(this, 40));
        sv.addView(root, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));
        setContentView(sv);

        // header
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        TextView title = U.tv(this, "سوّاق", 30, U.TXT, true);
        head.addView(title);
        head.addView(U.tv(this, "بيتحكم في الموبايل بالشجرة أولاً، والصورة لما تحتاج", 13, U.MUTED, false));
        statusPill = U.tv(this, "متوقف", 12, U.MUTED, true);
        statusPill.setGravity(Gravity.CENTER);
        statusPill.setPadding(U.dp(this, 12), U.dp(this, 5), U.dp(this, 12), U.dp(this, 5));
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pillLp.topMargin = U.dp(this, 8);
        head.addView(statusPill, pillLp);
        root.addView(head, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, 0));

        // last crash, if any, straight from the file it was written to
        String crash = App.read(this);
        if (!crash.isEmpty()) {
            LinearLayout crashCard = U.card(this);
            crashCard.setBackground(U.box(U.CARD2, U.BAD, 18, this));
            crashCard.addView(U.tv(this, "التطبيق قفل آخر مرة — ده السبب", 15, U.BAD, true));
            TextView crashText = U.tv(this, U.clip(crash, 1400), 10, U.MUTED, false);
            crashText.setTextIsSelectable(true);
            crashCard.addView(crashText);
            TextView clear = U.button(this, "امسح التنبيه", U.CARD);
            clear.setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    App.clear(MainActivity.this);
                    v.setVisibility(View.GONE);
                }
            });
            crashCard.addView(clear, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
            root.addView(crashCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));
        }

        // in-app update
        updateCard = U.card(this);
        updateCard.setVisibility(View.GONE);
        updateTitle = U.tv(this, "", 15, U.TXT, true);
        updateBody = U.tv(this, "", 12, U.MUTED, false);
        updateBody.setPadding(0, U.dp(this, 6), 0, 0);
        updateCard.addView(updateTitle);
        updateCard.addView(updateBody);
        LinearLayout upRow = new LinearLayout(this);
        upRow.setOrientation(LinearLayout.HORIZONTAL);
        updateGo = U.button(this, "نزّل وثبّت", U.PURPLE);
        TextView later = U.button(this, "بعدين", U.CARD2);
        LinearLayout.LayoutParams u1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams u2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        u1.setMarginEnd(U.dp(this, 8));
        upRow.addView(updateGo, u1);
        upRow.addView(later, u2);
        updateCard.addView(upRow, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        updateGo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { downloadAndInstall(); }
        });
        later.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                if (pendingUpdate != null) {
                    Prefs.put(MainActivity.this, "declinedTag", pendingUpdate.tag);
                    Prefs.put(MainActivity.this, "declinedAt", (int) (System.currentTimeMillis() / 1000));
                }
                updateCard.setVisibility(View.GONE);
            }
        });
        root.addView(updateCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));

        // permissions
        LinearLayout permCard = U.card(this);
        permCard.addView(U.tv(this, "الصلاحيات", 17, U.TXT, true));
        a11yState = permRow(permCard, "خدمة الوصول",
                "بيضغط ويسحب ويكتب مكانك. من غيرها يقدر يبص بس.",
                "افتح الإعدادات", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                    }
                });
        capState = permRow(permCard, "تصوير الشاشة",
                "الصورة اللي الموديل بيشوفها لما الشجرة مش كفاية. أندرويد بيطلبها كل جلسة.",
                "جرّب دلوقتي", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        captureTestOnly = true;
                        requestCapture();
                    }
                });
        overlayState = permRow(permCard, "الظهور فوق التطبيقات",
                "عشان زرار الإيقاف يفضل في إيدك وانت جوه أي تطبيق.",
                "افتح الإعدادات", new View.OnClickListener() {
                    @Override
                    public void onClick(View v) {
                        Intent i = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                                Uri.parse("package:" + getPackageName()));
                        startActivity(i);
                    }
                });
        root.addView(permCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 16)));

        // provider
        LinearLayout provCard = U.card(this);
        provCard.addView(U.tv(this, "المزود", 17, U.TXT, true));
        provCard.addView(U.tv(this, "Kilo بيشتغل من غير مفتاح. لو حطيت مفتاح بيتشفر على الموبايل "
                + "ومش بيطلع منه غير للمزود.", 12, U.MUTED, false));
        EditText endpoint = field(provCard, "العنوان", Prefs.endpoint(this), false);
        EditText model = field(provCard, "الموديل", Prefs.model(this), false);
        EditText fallback = field(provCard, "البديل لو الموديل مش متاح", Prefs.fallback(this), false);
        EditText key = field(provCard, "المفتاح (اختياري)", "", true);
        if (Prefs.hasApiKey(this)) key.setHint("محفوظ ومشفر — سيب الحقل فاضي عشان يفضل زي ما هو");
        TextView note = U.tv(this, "تنبيه: المزودات المجانية بتسجّل الطلبات وبتستخدمها في تحسين خدماتها. "
                + "يعني اللي على شاشتك ممكن يتقرا عندهم. لو ده مش مناسب، استخدم مفتاح مدفوع.",
                12, U.WARN, false);
        note.setPadding(0, U.dp(this, 8), 0, 0);
        provCard.addView(note);
        Switch preferGemini = new Switch(this);
        preferGemini.setText("استخدم Gemini الأول (لو المفتاح متسجل)");
        preferGemini.setTextColor(U.TXT);
        preferGemini.setTextSize(13);
        preferGemini.setChecked("gemini".equals(Prefs.provider(this)));
        preferGemini.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, "provider", v ? "gemini" : "kilo");
                toast(v ? "Gemini الأول، وKilo بديل تلقائي" : "Kilo الأول، وGemini بديل تلقائي");
            }
        });
        provCard.addView(preferGemini, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
        provCard.addView(U.tv(this, "التبديل تلقائي: لو المزود الأول وقع أو خلص، التطبيق بيكمل على التاني "
                + "من غير ما تفتح الإعدادات.", 11, U.MUTED, false));

        EditText gkey = field(provCard, "مفتاح Gemini (اختياري)", "", true);
        if (!Prefs.getGeminiKey(this).isEmpty()) gkey.setHint("محفوظ ومشفر");
        provCard.addView(U.tv(this, "المفتاح ده بيتستخدم في حاجة واحدة: تفريغ صوتك لنص لما موديلات "
                + "Kilo المجانية تكون واقعة. متشفر على الموبايل ومش بيتبعت لحد غير جوجل، "
                + "ومش مطلوب عشان التطبيق يشتغل.", 11, U.MUTED, false));

        EditText qkey = field(provCard, "مفتاح Groq (اختياري)", "", true);
        if (!Prefs.getGroqKey(this).isEmpty()) qkey.setHint("محفوظ ومشفر");
        provCard.addView(U.tv(this, "Groq بيفرّغ بصوت ويسبر: أسرع وأرخص، بس حصته ١٠٠ طلب في اليوم — "
                + "لو خلصت بيوقف ١٥ دقيقة وبيرجع لوحده.", 11, U.MUTED, false));

        final TextView voiceStatus = U.tv(this, "", 11, U.MUTED, false);
        voiceStatus.setPadding(0, U.dp(this, 8), 0, 0);
        provCard.addView(voiceStatus);
        final Runnable paintVoice = new Runnable() {
            @Override
            public void run() {
                StringBuilder b = new StringBuilder();
                b.append("موديلات الصوت بالترتيب:\n");
                for (String m : Llm.sttChain(MainActivity.this)) b.append("• ").append(m).append('\n');
                String last = Prefs.sp(MainActivity.this).getString("lastSttModel", "");
                b.append("آخر واحد رد: ").append(last.isEmpty() ? "لسه" : last).append('\n');
                if (Llm.sttCooldownUntil > System.currentTimeMillis()) {
                    b.append("واقف مؤقتاً لـ ").append((Llm.sttCooldownUntil - System.currentTimeMillis()) / 1000).append("ث");
                } else if (!Llm.lastSttError.isEmpty()) {
                    b.append("آخر خطأ: ").append(Llm.lastSttError);
                }
                b.append("\nالمزودات: Kilo (من غير مفتاح) · Gemini ")
                        .append(Prefs.getGeminiKey(MainActivity.this).isEmpty() ? "بدون مفتاح" : "بمفتاح")
                        .append(" · Groq ")
                        .append(Prefs.getGroqKey(MainActivity.this).isEmpty() ? "بدون مفتاح" : "بمفتاح")
                        .append(" · كلمة السر ")
                        .append(Prefs.wakeOn(MainActivity.this) ? "مقفولة" : "مفتوحة");
                b.append("\nالمزود الشغال: ").append(Llm.activeProvider.isEmpty() ? "لسه مجرّبش" : Llm.activeProvider);
                if (!Llm.lastFallbackReason.isEmpty()) b.append("\nآخر تبديل: ").append(Llm.lastFallbackReason);
                voiceStatus.setText(b.toString());
            }
        };
        paintVoice.run();
        LinearLayout voiceRow = new LinearLayout(this);
        voiceRow.setOrientation(LinearLayout.HORIZONTAL);
        TextView refreshStt = U.button(this, "حدّث موديلات الصوت", U.CARD2);
        TextView showStt = U.button(this, "اعرض الحالة", U.CARD2);
        LinearLayout.LayoutParams v1 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams v2 = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        v1.setMarginEnd(U.dp(this, 8));
        voiceRow.addView(refreshStt, v1);
        voiceRow.addView(showStt, v2);
        provCard.addView(voiceRow, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
        refreshStt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Llm.refreshSttCatalogue(MainActivity.this);
                toast("بجيب القائمة…");
            }
        });
        showStt.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { paintVoice.run(); }
        });

        TextView save = U.button(this, "حفظ الإعدادات", U.PURPLE_D);
        save.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.put(MainActivity.this, "endpoint", endpoint.getText().toString().trim());
                Prefs.put(MainActivity.this, "model", model.getText().toString().trim());
                Prefs.put(MainActivity.this, "fallback", fallback.getText().toString().trim());
                String k = key.getText().toString().trim();
                if (!k.isEmpty()) Prefs.setApiKey(MainActivity.this, k);
                String qk = qkey.getText().toString().trim();
                if (!qk.isEmpty()) {
                    Prefs.setGroqKey(MainActivity.this, qk);
                    qkey.setText("");
                    qkey.setHint("محفوظ ومشفر");
                }
                String gk = gkey.getText().toString().trim();
                if (!gk.isEmpty()) {
                    Prefs.setGeminiKey(MainActivity.this, gk);
                    gkey.setText("");
                    gkey.setHint("محفوظ ومشفر");
                    Llm.refreshGeminiModels(MainActivity.this);
                }
                key.setText("");
                key.setHint(Prefs.hasApiKey(MainActivity.this)
                        ? "محفوظ ومشفر — سيب الحقل فاضي عشان يفضل زي ما هو" : "المفتاح (اختياري)");
                toast("اتحفظ");
            }
        });
        provCard.addView(save, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));
        root.addView(provCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));

        // task
        LinearLayout taskCard = U.card(this);
        taskCard.addView(U.tv(this, "المهمة", 17, U.TXT, true));
        goalBox = new EditText(this);
        goalBox.setHint("اختياري — تقدر تسيبه فاضي وتقول أمرك بالصوت بعد ما تشارك الشاشة");
        goalBox.setTextColor(U.TXT);
        goalBox.setHintTextColor(U.MUTED);
        goalBox.setTextSize(15);
        goalBox.setMinLines(2);
        goalBox.setGravity(Gravity.TOP | Gravity.START);
        goalBox.setBackground(U.box(U.CARD2, U.STROKE, 12, this));
        goalBox.setPadding(U.dp(this, 12), U.dp(this, 10), U.dp(this, 12), U.dp(this, 10));
        taskCard.addView(goalBox, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView mic = U.button(this, "🎤 اتكلم", U.CARD2);
        TextView go = U.button(this, "شارك الشاشة وابدأ", U.PURPLE);
        LinearLayout.LayoutParams l1 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        LinearLayout.LayoutParams l2 = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        l1.setMarginEnd(U.dp(this, 8));
        row.addView(mic, l1);
        row.addView(go, l2);
        taskCard.addView(row, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        mic.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                speak();
            }
        });
        go.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startRun();
            }
        });
        root.addView(taskCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));

        // session
        LinearLayout sesCard = U.card(this);
        sesCard.addView(U.tv(this, "الجلسة", 17, U.TXT, true));
        counters = U.tv(this, "", 14, U.TXT, false);
        counters.setPadding(0, U.dp(this, 6), 0, 0);
        sesCard.addView(counters);
        budgetLine = U.tv(this, "", 12, U.MUTED, false);
        sesCard.addView(budgetLine);
        resumeBtn = U.button(this, "استئناف آخر مهمة", U.CARD2);
        resumeBtn.setVisibility(View.GONE);
        resumeBtn.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                String pending = Prefs.sp(MainActivity.this).getString("pendingGoal", "");
                if (!pending.isEmpty()) goalBox.setText(pending);
                askCapture();
            }
        });
        sesCard.addView(resumeBtn, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));

        Switch wakeSw = new Switch(this);
        wakeSw.setText("كلمة السر قبل كل أمر (موصى به)");
        wakeSw.setTextColor(U.TXT);
        wakeSw.setTextSize(13);
        wakeSw.setChecked(Prefs.wakeOn(this));
        wakeSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, "wakeOn", v);
            }
        });
        sesCard.addView(wakeSw, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        EditText wakeField = field(sesCard, "كلمة السر", Prefs.wakePhrase(this), false);
        TextView wakeNote = U.tv(this, "الافتراضي «يا كابتن»، وبيفهم كمان «يا سوّاق». من غير الكلمة دي "
                + "التطبيق بيسمع ومش بينفّذ، وبيسجّل إنه سمع كلام وماتحركش. "
                + "ولو قفلت الكلمة، كل حاجة تقولها هتتنفّذ — بما فيها كلامك مع الناس.",
                11, U.WARN, false);
        sesCard.addView(wakeNote);
        TextView saveWake = U.button(this, "حفظ كلمة السر", U.CARD2);
        saveWake.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                Prefs.put(MainActivity.this, "wakePhrase", wakeField.getText().toString().trim());
                toast("اتحفظت: " + Prefs.wakePhrase(MainActivity.this));
            }
        });
        sesCard.addView(saveWake, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));

        Switch listenSw = new Switch(this);
        listenSw.setText("اسمعني وانت شغال (الميكروفون)");
        listenSw.setTextColor(U.TXT);
        listenSw.setTextSize(13);
        listenSw.setChecked(Prefs.listen(this));
        listenSw.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, "listen", v);
            }
        });
        sesCard.addView(listenSw, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        TextView listenNote = U.tv(this, "الميكروفون بيفضل شغال طول الجلسة، وده بيستهلك بطارية أكتر "
                + "وبيسخّن الموبايل. أي حاجة تقولها بتنفّذ فوراً وتلغي الخطة اللي ماشية.",
                11, U.MUTED, false);
        sesCard.addView(listenNote);

        TextView stop = U.button(this, "إيقاف", U.BAD);
        stop.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startService(new Intent(MainActivity.this, AgentService.class)
                        .setAction(AgentService.ACT_STOP));
            }
        });
        sesCard.addView(stop, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        TextView caveat = U.tv(this, "الإيقاف مش بيرجّع اللي اتعمل: اللي اتبعت خلاص اتبعت.",
                11, U.MUTED, false);
        caveat.setPadding(0, U.dp(this, 6), 0, 0);
        sesCard.addView(caveat);

        LinearLayout limits = new LinearLayout(this);
        limits.setOrientation(LinearLayout.HORIZONTAL);
        EditText mins = smallField(limits, "دقايق", String.valueOf(Prefs.maxMinutes(this)));
        EditText stp = smallField(limits, "خطوات", String.valueOf(Prefs.maxSteps(this)));
        sesCard.addView(limits, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));
        TextView saveLimits = U.button(this, "حفظ الحدود", U.CARD2);
        saveLimits.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                try {
                    Prefs.put(MainActivity.this, "maxMinutes",
                            Math.max(1, Integer.parseInt(mins.getText().toString().trim())));
                    Prefs.put(MainActivity.this, "maxSteps",
                            Math.max(5, Integer.parseInt(stp.getText().toString().trim())));
                    toast("اتحفظت الحدود");
                } catch (Exception e) {
                    toast("أرقام غير صحيحة");
                }
            }
        });
        sesCard.addView(saveLimits, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));

        TextView checkUpd = U.button(this, "اتأكد من التحديث", U.CARD2);
        checkUpd.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) { checkUpdate(true); }
        });
        sesCard.addView(checkUpd, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));

        Switch confirm = new Switch(this);
        confirm.setText("اسألني قبل أي دفع أو حذف أو إرسال");
        confirm.setTextColor(U.TXT);
        confirm.setTextSize(13);
        confirm.setChecked(Prefs.confirmDanger(this));
        confirm.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, "confirmDanger", v);
            }
        });
        sesCard.addView(confirm, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 10)));

        Switch vision = new Switch(this);
        vision.setText("استخدم صورة لما الشجرة مش مفهومة");
        vision.setTextColor(U.TXT);
        vision.setTextSize(13);
        vision.setChecked(Prefs.visionFallback(this));
        vision.setOnCheckedChangeListener(new android.widget.CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(android.widget.CompoundButton b, boolean v) {
                Prefs.put(MainActivity.this, "visionFallback", v);
            }
        });
        sesCard.addView(vision);
        root.addView(sesCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));

        // log
        LinearLayout logCard = U.card(this);
        logCard.addView(U.tv(this, "السجل", 17, U.TXT, true));
        logBox = new LinearLayout(this);
        logBox.setOrientation(LinearLayout.VERTICAL);
        logCard.addView(logBox, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
        root.addView(logCard, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 12)));

        rebuildLog();
        refresh();
    }

    private TextView permRow(LinearLayout parent, String title, String desc,
                             String action, View.OnClickListener click) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(U.box(U.CARD2, U.STROKE, 14, this));
        int p = U.dp(this, 12);
        box.setPadding(p, p, p, p);
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = U.tv(this, title, 15, U.TXT, true);
        TextView state = U.tv(this, "…", 12, U.MUTED, true);
        LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        top.addView(t, tl);
        top.addView(state);
        box.addView(top);
        box.addView(U.tv(this, desc, 12, U.MUTED, false));
        TextView btn = U.button(this, action, U.PURPLE_D);
        btn.setOnClickListener(click);
        box.addView(btn, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
        parent.addView(box, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 8)));
        return state;
    }

    private EditText field(LinearLayout parent, String label, String value, boolean password) {
        parent.addView(U.tv(this, label, 12, U.MUTED, false));
        EditText e = new EditText(this);
        e.setText(value);
        e.setTextColor(U.TXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        if (password) {
            e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        e.setBackground(U.box(U.CARD2, U.STROKE, 10, this));
        e.setPadding(U.dp(this, 10), U.dp(this, 8), U.dp(this, 10), U.dp(this, 8));
        parent.addView(e, U.lp(LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT, U.dp(this, 4)));
        return e;
    }

    private EditText smallField(LinearLayout row, String hint, String value) {
        EditText e = new EditText(this);
        e.setText(value);
        e.setHint(hint);
        e.setTextColor(U.TXT);
        e.setTextSize(13);
        e.setSingleLine(true);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setBackground(U.box(U.CARD2, U.STROKE, 10, this));
        e.setPadding(U.dp(this, 10), U.dp(this, 8), U.dp(this, 10), U.dp(this, 8));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMarginEnd(U.dp(this, 8));
        row.addView(e, lp);
        return e;
    }

    // ---- state ------------------------------------------------------------------

    private void refresh() {
        boolean a11y = SawwaqA11y.ready() || a11yEnabledInSettings();
        paint(a11yState, a11y, "مفعّلة", "مقفولة");
        boolean overlay = Settings.canDrawOverlays(this);
        paint(overlayState, overlay, "مسموحة", "مرفوضة");
        capState.setText("كل جلسة");
        capState.setTextColor(U.MUTED);

        boolean run = AgentService.running;
        if (resumeBtn != null) {
            String pending = Prefs.sp(this).getString("pendingGoal", "");
            boolean show = !run && !pending.isEmpty();
            resumeBtn.setVisibility(show ? View.VISIBLE : View.GONE);
            if (show) resumeBtn.setText("استئناف: " + U.clip(pending, 40));
        }
        statusPill.setText(run ? "شغال" : "متوقف");
        statusPill.setBackground(U.box(run ? U.OK : U.CARD2, 0, 20, this));
        statusPill.setTextColor(run ? Color.BLACK : U.MUTED);
        refreshCounters();
    }

    private void paint(TextView v, boolean ok, String yes, String no) {
        v.setText(ok ? "✓ " + yes : "✗ " + no);
        v.setTextColor(ok ? U.OK : U.BAD);
    }

    private void refreshCounters() {
        if (counters == null) return;
        boolean run = AgentService.running;
        long t = run ? System.currentTimeMillis() - AgentService.startedAt : 0;
        counters.setText("الحالة: " + AgentService.state
                + "\nخطوات: " + AgentService.steps
                + " · استدعاءات موديل: " + AgentService.calls
                + (run ? " · الوقت: " + U.mmss(t) : "")
                + (run ? (AgentService.listening
                        ? (AgentService.armed ? " · 🎤 اتكلم دلوقتي" : " · 🎤 بيسمع")
                        : " · 🔇 مش بيسمع") : ""));
        budgetLine.setText("ميزانية الموديل: " + Llm.callsThisHour() + " من "
                + Prefs.perHour(this) + " في الساعة · أقل فاصل "
                + Prefs.minGapSec(this) + "ث"
                + (AgentService.lastReason.isEmpty() ? "" : "\nآخر سبب: " + U.clip(AgentService.lastReason, 90)));
    }

    private boolean a11yEnabledInSettings() {
        try {
            String s = Settings.Secure.getString(getContentResolver(),
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            return s != null && s.contains(getPackageName() + "/" + SawwaqA11y.class.getName());
        } catch (Exception e) {
            return false;
        }
    }

    // ---- actions ----------------------------------------------------------------

    private void startRun() {
        String g = goalBox.getText().toString().trim();
        if (!SawwaqA11y.ready() && !a11yEnabledInSettings()) {
            toast("فعّل خدمة الوصول الأول");
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            return;
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("فعّل الظهور فوق التطبيقات عشان زرار الإيقاف");
        }
        if (Prefs.listen(this) && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC);
            return;
        }
        askCapture();
    }

    private void askCapture() {
        captureTestOnly = false;
        requestCapture();
    }

    /** Whole-screen sharing only: the agent has to work across apps, so a single-app share is useless. */
    private void requestCapture() {
        MediaProjectionManager mpm = (MediaProjectionManager) getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        try {
            Intent i;
            if (Build.VERSION.SDK_INT >= 34) {
                i = mpm.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
            } else {
                i = mpm.createScreenCaptureIntent();
            }
            startActivityForResult(i, REQ_CAP);
        } catch (Throwable t) {
            toast("مقدرتش أطلب تصوير الشاشة");
        }
    }

    private void speak() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ar-EG");
        i.putExtra(RecognizerIntent.EXTRA_PROMPT, "اتكلم وأنا أنفّذ");
        try {
            startActivityForResult(i, REQ_SPEECH);
        } catch (Exception e) {
            toast("مفيش محرك كلام على الجهاز");
        }
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] perms, int[] granted) {
        super.onRequestPermissionsResult(req, perms, granted);
        if (req == REQ_MIC) {
            if (granted.length > 0 && granted[0] == PackageManager.PERMISSION_GRANTED) {
                askCapture();
            } else {
                toast("من غير ميكروفون هينفّذ من غير ما يسمعك");
                askCapture();
            }
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_CAP) {
            if (res != RESULT_OK || data == null) {
                toast("لازم توافق على تصوير الشاشة");
                return;
            }
            try {
                Intent svc = new Intent(this, AgentService.class)
                        .setAction(AgentService.ACT_START)
                        .putExtra(AgentService.EXTRA_GOAL, goalBox.getText().toString().trim())
                        .putExtra(AgentService.EXTRA_CODE, res)
                        .putExtra(AgentService.EXTRA_DATA, data)
                        .putExtra(AgentService.EXTRA_TEST, captureTestOnly);
                if (Build.VERSION.SDK_INT >= 26) startForegroundService(svc);
                else startService(svc);
                toast("بدأت");
            } catch (Throwable t) {
                Log.add(Log.Kind.ERR, "مقدرتش أبدأ الخدمة: " + t.getClass().getSimpleName(),
                        U.clip(String.valueOf(t.getMessage()), 120));
                toast("مقدرتش أبدأ — شوف السجل");
            }
            refresh();
        } else if (req == REQ_SPEECH) {
            if (res == RESULT_OK && data != null) {
                ArrayList<String> r = data.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS);
                if (r != null && !r.isEmpty()) goalBox.setText(r.get(0));
            }
        }
    }

    // ---- log --------------------------------------------------------------------

    private final Log.Listener logListener = new Log.Listener() {
        @Override
        public void onLog(Log.Entry e) {
            runOnUiThread(new Runnable() {
                @Override
                public void run() {
                    rebuildLog();
                }
            });
        }
    };

    private void rebuildLog() {
        if (logBox == null) return;
        logBox.removeAllViews();
        List<Log.Entry> items = Log.all();
        int from = Math.max(0, items.size() - 40);
        if (items.isEmpty()) {
            logBox.addView(U.tv(this, "مفيش حاجة لسه.", 13, U.MUTED, false));
            return;
        }
        for (int i = from; i < items.size(); i++) {
            Log.Entry e = items.get(i);
            int color = U.TXT;
            switch (e.kind) {
                case STEP: color = U.OK; break;
                case MODEL: color = U.PURPLE; break;
                case USER: color = 0xFF38BDF8; break;
                case WARN: color = U.WARN; break;
                case ERR: case STOP: color = U.BAD; break;
                default: color = U.MUTED;
            }
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            TextView t = U.tv(this, e.time() + "  " + e.text, 12, color, false);
            row.addView(t);
            if (!e.reason.isEmpty()) {
                row.addView(U.tv(this, e.reason, 11, U.MUTED, false));
            }
            row.setPadding(0, U.dp(this, 5), 0, U.dp(this, 5));
            logBox.addView(row);
        }
    }

    // ---- in-app update -----------------------------------------------------------

    private void checkUpdate(boolean manual) {
        try { checkUpdateInner(manual); } catch (Throwable t) {
            Log.add(Log.Kind.WARN, "فحص التحديث وقع: " + t.getClass().getSimpleName(), "");
        }
    }

    private void checkUpdateInner(boolean manual) {
        long last = Prefs.sp(this).getLong("lastCheckAt", 0L);
        if (!manual && System.currentTimeMillis() - last < 6L * 3600L * 1000L) return;
        Prefs.sp(this).edit().putLong("lastCheckAt", System.currentTimeMillis()).apply();
        if (manual) toast("بتأكد من GitHub…");
        Update.checkAsync(this, new Update.Cb() {
            @Override
            public void onResult(Update.Info i) {
                runOnUiThread(new Runnable() {
                    @Override
                    public void run() { applyUpdate(i, manual); }
                });
            }
        });
    }

    private void applyUpdate(Update.Info i, boolean manual) {
        if (i == null) return;
        if (!i.error.isEmpty()) {
            // The repo may not exist yet. Automatic checks stay silent; a manual one says why.
            if (manual) {
                Log.add(Log.Kind.INFO, "التحديث: " + i.error, "");
                toast(i.error);
            }
            return;
        }
        if (!i.newer) {
            if (manual) {
                String mine = "";
                try {
                    mine = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
                } catch (Exception ignored) { }
                toast("عندك آخر نسخة (" + mine + ")");
            }
            Log.add(Log.Kind.INFO, "مفيش تحديث جديد", "آخر إصدار: " + i.tag);
            return;
        }
        String declinedTag = Prefs.sp(this).getString("declinedTag", "");
        int declinedAt = Prefs.sp(this).getInt("declinedAt", 0);
        boolean recentlyDeclined = declinedTag.equals(i.tag)
                && (System.currentTimeMillis() / 1000 - declinedAt) < 3L * 24 * 3600;
        if (recentlyDeclined && !manual) return;
        pendingUpdate = i;
        updateTitle.setText("تحديث متاح: " + i.tag);
        String notes = i.notes == null ? "" : i.notes.trim();
        updateBody.setText((notes.isEmpty() ? "من غير تفاصيل." : U.clip(notes, 320))
                + "\n\nأندرويد مش بيسمح بتثبيت صامت: التنزيل أوتوماتيك، والتثبيت بتأكيد منك.");
        updateCard.setVisibility(View.VISIBLE);
        Log.add(Log.Kind.INFO, "فيه تحديث " + i.tag, i.htmlUrl);
    }

    private void downloadAndInstall() {
        final Update.Info i = pendingUpdate;
        if (i == null || i.apkUrl.isEmpty()) return;
        if (Build.VERSION.SDK_INT >= 26 && !getPackageManager().canRequestPackageInstalls()) {
            toast("لازم تسمح للتطبيق ده بتثبيت تطبيقات");
            try {
                startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + getPackageName())));
            } catch (Exception e) {
                startActivity(new Intent(Settings.ACTION_SECURITY_SETTINGS));
            }
            return;
        }
        try {
            DownloadManager dm = (DownloadManager) getSystemService(Context.DOWNLOAD_SERVICE);
            DownloadManager.Request r = new DownloadManager.Request(Uri.parse(i.apkUrl));
            r.setTitle("سوّاق " + i.tag);
            r.setDescription("بينزّل التحديث");
            r.setMimeType("application/vnd.android.package-archive");
            r.setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            r.setDestinationInExternalFilesDir(this, "updates", "sawwaq-" + i.tag + ".apk");
            downloadingId = dm.enqueue(r);
            updateGo.setText("بينزّل…");
            updateGo.setEnabled(false);
            toast("بدأ التنزيل");
            waitForDownload(dm, downloadingId);
        } catch (Exception e) {
            toast("مقدرتش أبدأ التنزيل");
            updateGo.setEnabled(true);
            updateGo.setText("نزّل وثبّت");
        }
    }

    private void waitForDownload(final DownloadManager dm, final long id) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                for (int i = 0; i < 300; i++) {
                    try { Thread.sleep(1000); } catch (InterruptedException ignored) { }
                    Cursor cur = null;
                    try {
                        cur = dm.query(new DownloadManager.Query().setFilterById(id));
                        if (cur != null && cur.moveToFirst()) {
                            int status = cur.getInt(cur.getColumnIndex(DownloadManager.COLUMN_STATUS));
                            if (status == DownloadManager.STATUS_SUCCESSFUL) {
                                final Uri uri = dm.getUriForDownloadedFile(id);
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() { install(uri); }
                                });
                                return;
                            }
                            if (status == DownloadManager.STATUS_FAILED) {
                                runOnUiThread(new Runnable() {
                                    @Override
                                    public void run() {
                                        toast("التنزيل فشل — جرب تاني");
                                        updateGo.setEnabled(true);
                                        updateGo.setText("نزّل وثبّت");
                                    }
                                });
                                return;
                            }
                        }
                    } catch (Exception ignored) {
                    } finally {
                        if (cur != null) cur.close();
                    }
                }
            }
        }, "sawwaq-dl").start();
    }

    private void install(Uri uri) {
        if (uri == null) {
            toast("مقدرتش ألاقي الملف بعد التنزيل");
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(i);
            toast("أكد التثبيت من الشاشة اللي هتفتح");
            updateGo.setEnabled(true);
            updateGo.setText("نزّل وثبّت");
        } catch (Exception e) {
            toast("مقدرتش أفتح شاشة التثبيت");
        }
    }

    private void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }
}
