package com.sawwaq.control;

import android.content.Context;

import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/**
 * Talks to an OpenAI-compatible chat endpoint (Kilo's gateway by default) and turns the
 * reply into a small batch of actions. Calls are budgeted: the free gateways throttle per
 * hour, so the loop asks for several actions at once and executes them without asking again.
 */
public class Llm {

    public static class Action {
        public String doName = "";
        public String match = "";
        public String text = "";
        public String dir = "";
        public String app = "";
        public String summary = "";
        public String question = "";
        public String reason = "";
        public int x = -1, y = -1, ms = 600;
    }

    public static class Reply {
        public List<Action> actions = new ArrayList<>();
        public String reason = "";
        public String model = "";
        public String error = "";
        public boolean ok() { return error.isEmpty() && !actions.isEmpty(); }
    }

    private static final String SYS =
            "أنت تشغّل تطبيق يتحكم في شاشة أندرويد من خلال شجرة الوصول (accessibility).\n"
          + "توصلك قائمة العناصر الظاهرة على الشاشة الآن: رقم العنصر، نوعه، النص، الوصف، المعرّف، وإحداثياته.\n"
          + "مهمتك: تنفّذ طلب المستخدم بخطوات صغيرة. أعد JSON فقط، من غير أي كلام حواليه.\n"
          + "\n"
          + "الشكل المطلوب:\n"
          + "{\"reason\":\"سبب مختصر بالعربي\",\"actions\":[{\"do\":\"tap\",\"match\":\"نص العنصر\"}]}\n"
          + "\n"
          + "الأفعال المسموحة فقط:\n"
          + "tap — يضغط عنصر. لازم match: النص أو الوصف كما هو مكتوب في القائمة.\n"
          + "type — يكتب في حقل. لازم match (أو \"\" لأول حقل كتابة) و text.\n"
          + "scroll — dir: up أو down.\n"
          + "back, home, recents — أزرار النظام.\n"
          + "open_app — app: اسم التطبيق كما يظهر للمستخدم.\n"
          + "wait — ms: مدة الانتظار.\n"
          + "done — summary: ملخص قصير لما تم.\n"
          + "ask — question: لما تحتاج قرار من المستخدم.\n"
          + "\n"
          + "قواعد:\n"
          + "- استخدم match بنص موجود حرفياً في القائمة، ومتخترعش إحداثيات.\n"
          + "- خطط من 1 لـ 4 أفعال في الرد الواحد لما تكون واثق من التسلسل.\n"
          + "- لو الشاشة فيها حقل كتابة فاضي ومحتاج تكتب فيه، ابدأ بـ tap عليه وبعدها type.\n"
          + "- لو مفيش عنصر مناسب، استخدم scroll أو back بدل التخمين.\n"
          + "- متكررش نفس الفعل اللي فشل قبل كده.\n"
          + "- لو المطلوب خلص، أعد done.\n"
          + "- متعملش أي فعل مالي أو حذف أو إرسال لشخص جديد من غير ما المستخدم يأكد (التطبيق بيسأله).\n";

    // ---- rate budget -----------------------------------------------------------

    private static final ArrayDeque<Long> HOUR = new ArrayDeque<>();
    private static long lastCallAt = 0;

    public static synchronized int callsThisHour() {
        long now = System.currentTimeMillis();
        while (!HOUR.isEmpty() && now - HOUR.peekFirst() > 3600_000L) HOUR.pollFirst();
        return HOUR.size();
    }

    public static synchronized void noteCall() {
        HOUR.addLast(System.currentTimeMillis());
        lastCallAt = System.currentTimeMillis();
    }

    /** Seconds to wait before the next call is allowed (0 = go now). */
    public static int waitSeconds(Context c) {
        long now = System.currentTimeMillis();
        int perHour = Prefs.perHour(c);
        int gap = Prefs.minGapSec(c);
        if (callsThisHour() >= perHour) {
            Long oldest = HOUR.peekFirst();
            if (oldest == null) return 0;
            return (int) Math.max(1, (oldest + 3600_000L - now) / 1000);
        }
        long since = now - lastCallAt;
        if (since < gap * 1000L) return (int) ((gap * 1000L - since) / 1000) + 1;
        return 0;
    }

    // ---- request ---------------------------------------------------------------

    public static Reply decide(Context c, String goal, List<String> history,
                               String treePrompt, String jpegBase64) {
        Reply out = new Reply();
        for (String prov : providerChain(c)) {
            Reply r = "gemini".equals(prov)
                    ? decideGemini(c, goal, history, treePrompt, jpegBase64)
                    : decideKilo(c, goal, history, treePrompt, jpegBase64);
            if (r.ok()) {
                activeProvider = prov;
                return r;
            }
            lastFallbackReason = prov + ": " + r.error;
            Log.add(Log.Kind.WARN, "المزود " + prov + " مردّش — بجرّب التاني",
                    U.clip(r.error, 90));
        }
        out.error = lastFallbackReason.isEmpty() ? "مفيش رد من أي مزود" : lastFallbackReason;
        return out;
    }

    private static Reply decideGemini(Context c, String goal, List<String> history,
                                      String treePrompt, String jpegBase64) {
        Reply rep = new Reply();
        String key = Prefs.getGeminiKey(c);
        if (key == null || key.isEmpty()) {
            rep.error = "مفيش مفتاح Gemini";
            return rep;
        }
        StringBuilder user = new StringBuilder();
        user.append("طلب المستخدم: ").append(goal).append("\n\n");
        if (!history.isEmpty()) {
            user.append("الخطوات اللي اتعملت:\n");
            int from = Math.max(0, history.size() - 8);
            for (int i = from; i < history.size(); i++) user.append("- ").append(history.get(i)).append('\n');
        }
        user.append("\nعناصر الشاشة الحالية:\n").append(treePrompt == null ? "" : treePrompt);
        String model = Prefs.geminiModel(c);
        StringBuilder b = new StringBuilder();
        b.append("{\"system_instruction\":{\"parts\":[{\"text\":\"").append(U.esc(SYS)).append("\"}]},");
        b.append("\"contents\":[{\"parts\":[{\"text\":\"").append(U.esc(user.toString())).append("\"}");
        if (jpegBase64 != null && !jpegBase64.isEmpty()) {
            b.append(",{\"inline_data\":{\"mime_type\":\"image/jpeg\",\"data\":\"").append(jpegBase64).append("\"}}");
        }
        b.append("]}],\"generationConfig\":{\"temperature\":0.1,\"maxOutputTokens\":500}}");
        HttpResult r = post("https://generativelanguage.googleapis.com/v1beta/models/"
                + model + ":generateContent?key=" + key, "", b.toString());
        if (r.code < 200 || r.code >= 300) {
            rep.error = "Gemini HTTP " + r.code;
            return rep;
        }
        noteCall();
        String text = readGemini(r.body);
        if (text == null) {
            rep.error = "Gemini مردّش نص";
            return rep;
        }
        Reply parsed = parseActions(text);
        parsed.model = "gemini:" + model;
        return parsed;
    }

    private static Reply decideKilo(Context c, String goal, List<String> history,
                                    String treePrompt, String jpegBase64) {
        Reply out = new Reply();
        String endpoint = Prefs.endpoint(c);
        String key = Prefs.getApiKey(c);

        List<String> chain = new ArrayList<>();
        chain.add(Prefs.model(c));
        String fb = Prefs.fallback(c);
        if (fb != null && !fb.isEmpty()) {
            for (String s : fb.split(",")) {
                String t = s.trim();
                if (!t.isEmpty() && !chain.contains(t)) chain.add(t);
            }
        }

        StringBuilder user = new StringBuilder();
        user.append("طلب المستخدم: ").append(goal).append("\n\n");
        if (!history.isEmpty()) {
            user.append("الخطوات اللي اتعملت:\n");
            int from = Math.max(0, history.size() - 8);
            for (int i = from; i < history.size(); i++) user.append("- ").append(history.get(i)).append('\n');
            user.append('\n');
        }
        if (treePrompt != null && !treePrompt.isEmpty()) {
            user.append("عناصر الشاشة الحالية:\n").append(treePrompt);
        } else {
            user.append("الشاشة الحالية: الصورة المرفقة.\n");
        }

        String lastErr = "";
        for (String model : chain) {
            boolean vision = jpegBase64 != null && !jpegBase64.isEmpty();
            String body = buildBody(model, user.toString(), jpegBase64);
            String base = endpoint.replaceAll("/+$", "");
            String url;
            if (base.endsWith("/chat/completions")) url = base;
            else if (base.endsWith("/v1")) url = base + "/chat/completions";
            else url = base + "/v1/chat/completions";
            HttpResult r = post(url, key, body);
            if (r.code >= 200 && r.code < 300) {
                Reply p = parse(r.body);
                p.model = model;
                if (p.ok()) {
                    noteCall();
                    return p;
                }
                lastErr = "رد غير مفهوم من " + model;
                continue;
            }
            lastErr = describe(r.code, r.body) + " من " + model;
            boolean imageRefused = vision && (r.code == 400 || r.code == 404 || r.code == 415)
                    && (r.body.toLowerCase().contains("image") || r.body.contains("صورة"));
            if (imageRefused) {
                // The tree is the default anyway: ask the same model again without the screenshot.
                Log.add(Log.Kind.INFO, "الموديل " + model + " نص بس — هبعت الشجرة من غير صورة", "");
                HttpResult r2 = post(url, key, buildBody(model, user.toString(), null));
                if (r2.code >= 200 && r2.code < 300) {
                    Reply p2 = parse(r2.body);
                    p2.model = model;
                    if (p2.ok()) {
                        noteCall();
                        return p2;
                    }
                }
                lastErr = "الموديل " + model + " مش بيدعم الصورة ومردّش بالشجرة";
                continue; // next model in the chain
            }
            Log.add(Log.Kind.WARN, "الموديل " + model + " مردّش (" + r.code + ")", U.clip(r.body, 160));
            if (r.code != 429 && r.code != 503 && r.code < 500) break;
        }
        out.error = lastErr.isEmpty() ? "مفيش رد من الموديل" : lastErr;
        return out;
    }

    private static String buildBody(String model, String userText, String jpeg) {
        StringBuilder b = new StringBuilder();
        b.append("{\"model\":\"").append(U.esc(model)).append("\",");
        b.append("\"max_tokens\":500,\"temperature\":0.1,");
        b.append("\"messages\":[{\"role\":\"system\",\"content\":\"").append(U.esc(SYS)).append("\"},");
        b.append("{\"role\":\"user\",\"content\":");
        if (jpeg == null || jpeg.isEmpty()) {
            b.append('"').append(U.esc(userText)).append('"');
        } else {
            b.append("[{\"type\":\"text\",\"text\":\"").append(U.esc(userText)).append("\"},");
            b.append("{\"type\":\"image_url\",\"image_url\":{\"url\":\"data:image/jpeg;base64,")
                    .append(jpeg).append("\"}}]");
        }
        b.append("}]}");
        return b.toString();
    }

    static class HttpResult { int code; String body = ""; }

    /** Human words for a transport failure, so the log does not just say -1. */
    static String describe(int code, String body) {
        if (code == -1) {
            String b = body == null ? "" : body;
            if (b.contains("UnknownHost")) return "مفيش اتصال بالإنترنت (DNS)";
            if (b.contains("Timeout") || b.contains("SocketTimeout")) return "الاتصال بطيء — انتهى الوقت";
            if (b.contains("SSL") || b.contains("Certificate")) return "مشكلة شهادة أمان";
            if (b.contains("Connect")) return "مقدرتش أوصل للسيرفر";
            return "مفيش اتصال (" + b + ")";
        }
        return "HTTP " + code;
    }

    private static HttpResult post(String url, String key, String body) {
        HttpResult r = new HttpResult();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("POST");
            con.setConnectTimeout(12000);
            con.setReadTimeout(30000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", "application/json");
            con.setRequestProperty("Accept", "application/json");
            if (key != null && !key.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + key);
            byte[] payload = body.getBytes("UTF-8");
            con.setFixedLengthStreamingMode(payload.length);
            OutputStream os = con.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();
            r.code = con.getResponseCode();
            InputStream is = r.code >= 400 ? con.getErrorStream() : con.getInputStream();
            if (is != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                br.close();
                r.body = sb.toString();
            }
        } catch (Exception e) {
            r.code = -1;
            r.body = e.getClass().getSimpleName() + ": " + e.getMessage();
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    public static volatile String activeProvider = "";
    public static volatile boolean sttBusy = false;
    public static volatile long groqCooldownUntil = 0;
    public static final String GROQ_MODEL = "whisper-large-v3-turbo";
    public static volatile String lastFallbackReason = "";

    /** Preferred provider first, the other one second when it is usable. */
    public static java.util.List<String> providerChain(Context c) {
        java.util.List<String> out = new ArrayList<>();
        String pref = Prefs.provider(c);
        boolean hasGemini = !Prefs.getGeminiKey(c).isEmpty();
        if ("gemini".equals(pref)) {
            if (hasGemini) out.add("gemini");
            out.add("kilo");
        } else {
            out.add("kilo");
            if (hasGemini) out.add("gemini");
        }
        return out;
    }

    public static final String[] STT_FALLBACKS = {
            "nvidia/nemotron-3-nano-omni-30b-a3b-reasoning:free"
    };
    public static volatile long sttCooldownUntil = 0;
    public static volatile String lastSttModel = "";
    public static volatile String lastSttError = "";

    /** Models worth trying for audio, best first: the chosen one, the live catalogue, then built-ins. */
    public static List<String> sttChain(Context c) {
        List<String> out = new ArrayList<>();
        out.add(Prefs.sttModel(c));
        String cached = Prefs.sp(c).getString("sttCatalogue", "");
        if (cached != null && !cached.isEmpty()) {
            for (String s : cached.split(",")) {
                String t = s.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        for (String s : STT_FALLBACKS) if (!out.contains(s)) out.add(s);
        return out;
    }

    /** Asks the gateway which free models accept audio and remembers them for the rotation. */
    public static void refreshSttCatalogue(Context c) {
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpResult r = get(Prefs.endpoint(c).replaceAll("/+$", "") + "/v1/models", Prefs.getApiKey(c));
                if (r.code < 200 || r.code >= 300) {
                    Log.add(Log.Kind.WARN, "مقدرتش أجيب قائمة موديلات الصوت", "HTTP " + r.code);
                    return;
                }
                try {
                    JSONArray data = new JSONObject(r.body).optJSONArray("data");
                    StringBuilder ids = new StringBuilder();
                    int n = 0;
                    for (int i = 0; data != null && i < data.length(); i++) {
                        JSONObject m = data.optJSONObject(i);
                        if (m == null || !m.optBoolean("isFree", false)) continue;
                        JSONObject arch = m.optJSONObject("architecture");
                        JSONArray mods = arch == null ? null : arch.optJSONArray("input_modalities");
                        boolean audio = false;
                        for (int k = 0; mods != null && k < mods.length(); k++) {
                            if ("audio".equals(mods.optString(k))) audio = true;
                        }
                        if (!audio) continue;
                        if (n++ > 0) ids.append(',');
                        ids.append(m.optString("id", ""));
                    }
                    Prefs.put(c, "sttCatalogue", ids.toString());
                    Log.add(Log.Kind.INFO, "موديلات الصوت المجانية: " + n, ids.toString());
                } catch (Throwable t) {
                    Log.add(Log.Kind.WARN, "قائمة موديلات الصوت مش مفهومة", "");
                }
            }
        }, "sawwaq-stt-list").start();
    }

    private static HttpResult get(String url, String key) {
        HttpResult r = new HttpResult();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setConnectTimeout(12000);
            con.setReadTimeout(20000);
            con.setRequestProperty("Accept", "application/json");
            con.setRequestProperty("User-Agent", "sawwaq-android");
            if (key != null && !key.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + key);
            r.code = con.getResponseCode();
            InputStream is = r.code >= 400 ? con.getErrorStream() : con.getInputStream();
            if (is != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                br.close();
                r.body = sb.toString();
            }
        } catch (Exception e) {
            r.code = -1;
            r.body = e.getClass().getSimpleName();
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    /** Sends one recorded utterance to a model that reads audio; rotates on a dead provider. */
    public static String transcribe(Context c, byte[] wav) {
        if (wav == null || wav.length < 8000) return null;
        long now = System.currentTimeMillis();
        if (now < sttCooldownUntil) {
            lastSttError = "كل موديلات الصوت واقعة — هستنى " + ((sttCooldownUntil - now) / 1000) + "ث";
            return null;
        }
        sttBusy = true;
        try {
        String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
        String prompt = "فرّغ الكلام المسموع في الملف. اكتب النص بس من غير أي شرح، "
                + "وبنفس اللغة اللي اتكلم بيها. لو مفيش كلام مفهوم اكتب: فاضي";
        String base = Prefs.endpoint(c).replaceAll("/+$", "");
        String url = base.endsWith("/chat/completions") ? base
                : (base.endsWith("/v1") ? base + "/chat/completions" : base + "/v1/chat/completions");

        List<String> chain = sttChain(c);
        String lastErr = "";

        String groq = transcribeGroq(c, wav);
        if (groq != null && !groq.isEmpty()) {
            Log.add(Log.Kind.INFO, "التفريغ من " + lastSttModel, U.clip(groq, 90));
            return groq;
        }

        if (!Prefs.getGeminiKey(c).isEmpty()) {
            String g0 = transcribeGemini(c, wav);
            if (g0 != null && !g0.isEmpty()) {
                Log.add(Log.Kind.INFO, "التفريغ من " + lastSttModel, U.clip(g0, 90));
                return g0;
            }
        }
        for (String model : chain) {
            for (int attempt = 0; attempt < 2; attempt++) {
                StringBuilder b = new StringBuilder();
                b.append("{\"model\":\"").append(U.esc(model)).append("\",\"max_tokens\":400,\"temperature\":0,");
                b.append("\"messages\":[{\"role\":\"user\",\"content\":[");
                b.append("{\"type\":\"text\",\"text\":\"").append(U.esc(prompt)).append("\"},");
                b.append("{\"type\":\"input_audio\",\"input_audio\":{\"data\":\"").append(b64)
                        .append("\",\"format\":\"wav\"}}]}]}");
                HttpResult r = post(url, Prefs.getApiKey(c), b.toString());
                if (r.code >= 200 && r.code < 300) {
                    noteCall();
                    String text = readTranscript(r.body);
                    if (text != null && !text.isEmpty()) {
                        lastSttModel = model;
                        Prefs.put(c, "lastSttModel", model);
                        Log.add(Log.Kind.INFO, "التفريغ من " + model, U.clip(text, 90));
                        return text;
                    }
                    lastErr = model + ": رجع نص فاضي";
                    Log.add(Log.Kind.WARN, "الموديل رجع نص فاضي", model);
                    break; // a live model that returns nothing: move on, do not retry it
                }
                lastErr = model + ": HTTP " + r.code;
                if (r.code == 429 || r.code == 503 || r.code >= 500) {
                    Log.add(Log.Kind.WARN, "الصوت: " + model + " رد " + r.code, "هجرب تاني أو أبدّل");
                    sleep(attempt == 0 ? 500 : 1500);
                    continue;
                }
                break; // a definitive refusal: try the next model
            }
        }
        String g = transcribeGemini(c, wav);
        if (g != null && !g.isEmpty()) {
            Log.add(Log.Kind.INFO, "التفريغ من " + lastSttModel, U.clip(g, 90));
            return g;
        }
        sttCooldownUntil = System.currentTimeMillis() + 120_000L;
        lastSttError = lastErr;
        Log.add(Log.Kind.WARN, "كل موديلات الصوت فشلت — هجرب تاني بعد دقيقتين",
                "آخر رد: " + lastErr);
        return null;
        } finally {
            sttBusy = false;
        }
    }

    /** Groq's Whisper: fast and cheap, but 100 requests a day, so a 429 parks it for a while. */
    private static String transcribeGroq(Context c, byte[] wav) {
        String key = Prefs.getGroqKey(c);
        if (key == null || key.isEmpty()) return null;
        if (System.currentTimeMillis() < groqCooldownUntil) return null;
        String boundary = "----sawwaq" + System.currentTimeMillis();
        try {
            java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
            java.io.ByteArrayOutputStream head = new java.io.ByteArrayOutputStream();
            String part1 = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                    + GROQ_MODEL + "\r\n";
            String part2 = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"response_format\"\r\n\r\njson\r\n";
            String part3 = "--" + boundary + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"a.wav\"\r\n"
                    + "Content-Type: audio/wav\r\n\r\n";
            body.write(part1.getBytes("UTF-8"));
            body.write(part2.getBytes("UTF-8"));
            body.write(part3.getBytes("UTF-8"));
            body.write(wav);
            body.write(("\r\n--" + boundary + "--\r\n").getBytes("UTF-8"));
            HttpResult r = postBytes("https://api.groq.com/openai/v1/audio/transcriptions", key,
                    "multipart/form-data; boundary=" + boundary, body.toByteArray());
            if (r.code >= 200 && r.code < 300) {
                noteCall();
                String text = new JSONObject(r.body).optString("text", "");
                if (!isEmptyAnswer(text)) {
                    lastSttModel = "groq:" + GROQ_MODEL;
                    Prefs.put(c, "lastSttModel", lastSttModel);
                    return text;
                }
                Log.add(Log.Kind.WARN, "Groq رجع نص فاضي", "");
                return null;
            }
            if (r.code == 429) {
                groqCooldownUntil = System.currentTimeMillis() + 15 * 60_000L;
                Log.add(Log.Kind.WARN, "Groq خلص حصته — واقف ١٥ دقيقة", U.clip(r.body, 100));
            } else {
                Log.add(Log.Kind.WARN, "Groq رد " + r.code, U.clip(r.body, 100));
            }
            return null;
        } catch (Throwable t) {
            Log.add(Log.Kind.WARN, "Groq وقع: " + t.getClass().getSimpleName(), "");
            return null;
        }
    }

    private static HttpResult postBytes(String url, String key, String contentType, byte[] payload) {
        HttpResult r = new HttpResult();
        HttpURLConnection con = null;
        try {
            con = (HttpURLConnection) new URL(url).openConnection();
            con.setRequestMethod("POST");
            con.setConnectTimeout(15000);
            con.setReadTimeout(60000);
            con.setDoOutput(true);
            con.setRequestProperty("Content-Type", contentType);
            if (key != null && !key.isEmpty()) con.setRequestProperty("Authorization", "Bearer " + key);
            con.setFixedLengthStreamingMode(payload.length);
            java.io.OutputStream os = con.getOutputStream();
            os.write(payload);
            os.flush();
            os.close();
            r.code = con.getResponseCode();
            java.io.InputStream is = r.code >= 400 ? con.getErrorStream() : con.getInputStream();
            if (is != null) {
                BufferedReader br = new BufferedReader(new InputStreamReader(is, "UTF-8"));
                StringBuilder sb = new StringBuilder();
                String line;
                while ((line = br.readLine()) != null) sb.append(line).append('\n');
                br.close();
                r.body = sb.toString();
            }
        } catch (Exception e) {
            r.code = -1;
            r.body = e.getClass().getSimpleName();
        } finally {
            if (con != null) con.disconnect();
        }
        return r;
    }

    /** Second path: Gemini takes audio as input tokens on its free tier. Only used when a key exists. */
    private static String transcribeGemini(Context c, byte[] wav) {
        String key = Prefs.getGeminiKey(c);
        if (key == null || key.isEmpty()) return null;
        String b64 = Base64.encodeToString(wav, Base64.NO_WRAP);
        String prompt = "فرّغ الكلام في المقطع. اكتب النص بس، بنفس اللغة. لو مفيش كلام مفهوم اكتب: فاضي";
        java.util.List<String> models = geminiModels(c);
        for (String model : models) {
            StringBuilder b = new StringBuilder();
            b.append("{\"contents\":[{\"parts\":[{\"text\":\"").append(U.esc(prompt)).append("\"},");
            b.append("{\"inline_data\":{\"mime_type\":\"audio/wav\",\"data\":\"").append(b64).append("\"}}]}]}");
            for (int attempt = 0; attempt < 2; attempt++) {
                HttpResult r = post("https://generativelanguage.googleapis.com/v1beta/models/"
                        + model + ":generateContent?key=" + key, "", b.toString());
                if (r.code >= 200 && r.code < 300) {
                    String text = readGemini(r.body);
                    if (text != null && !text.isEmpty()) {
                        lastSttModel = "gemini:" + model;
                        Prefs.put(c, "lastSttModel", lastSttModel);
                        return text;
                    }
                    break;
                }
                Log.add(Log.Kind.WARN, "Gemini " + model + " رد " + r.code, "");
                if (r.code == 429 || r.code == 503 || r.code >= 500) {
                    sleep(attempt == 0 ? 600 : 1500);
                    continue;
                }
                break; // 400/404: wrong model name or bad key, try the next one
            }
        }
        return null;
    }

    /** Real ids only: the configured one, then whatever the API listed for this key. */
    static java.util.List<String> geminiModels(Context c) {
        java.util.List<String> out = new ArrayList<>();
        String cached0 = Prefs.sp(c).getString("geminiCatalogue", "");
        if (cached0 != null) {
            for (String s : cached0.split(",")) {
                String t = s.trim();
                if (t.contains("transcribe") && !out.contains(t)) out.add(t);
            }
        }
        out.add(Prefs.geminiModel(c));
        String cached = Prefs.sp(c).getString("geminiCatalogue", "");
        if (cached != null && !cached.isEmpty()) {
            for (String s : cached.split(",")) {
                String t = s.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        if (!out.contains("gemini-3.8-flash")) out.add("gemini-3.8-flash");
        return out;
    }

    /** Asks Gemini which models this key can actually call, instead of guessing ids. */
    public static void refreshGeminiModels(Context c) {
        final String key = Prefs.getGeminiKey(c);
        if (key == null || key.isEmpty()) return;
        new Thread(new Runnable() {
            @Override
            public void run() {
                HttpResult r = get("https://generativelanguage.googleapis.com/v1beta/models?key=" + key, "");
                if (r.code < 200 || r.code >= 300) {
                    Log.add(Log.Kind.WARN, "مقدرتش أجيب موديلات Gemini", "HTTP " + r.code);
                    return;
                }
                try {
                    JSONArray arr = new JSONObject(r.body).optJSONArray("models");
                    StringBuilder ids = new StringBuilder();
                    int n = 0;
                    for (int i = 0; arr != null && i < arr.length(); i++) {
                        JSONObject m = arr.optJSONObject(i);
                        if (m == null) continue;
                        JSONArray methods = m.optJSONArray("supportedGenerationMethods");
                        boolean gen = false;
                        for (int k = 0; methods != null && k < methods.length(); k++) {
                            if ("generateContent".equals(methods.optString(k))) gen = true;
                        }
                        if (!gen) continue;
                        String name = m.optString("name", "");
                        if (name.startsWith("models/")) name = name.substring(7);
                        if (!name.contains("flash") && !name.contains("transcribe")) continue;
                        if (n++ > 0) ids.append(',');
                        ids.append(name);
                    }
                    Prefs.put(c, "geminiCatalogue", ids.toString());
                    Log.add(Log.Kind.INFO, "موديلات Gemini المتاحة: " + n, ids.toString());
                    boolean hasTranscribe = ids.toString().contains("transcribe");
                    if (hasTranscribe) {
                        Log.add(Log.Kind.INFO, "موديل التفريغ gemini-transcribe متاح لمفتاحك",
                                "هيتبعت الأول قبل أي موديل تاني");
                    } else {
                        Log.add(Log.Kind.WARN, "gemini-transcribe مش معروض لمفتاحك",
                                "يعني إعداد في حساب جوجل مش مشكلة في التطبيق — هكمل بباقي الموديلات");
                    }
                } catch (Throwable t) {
                    Log.add(Log.Kind.WARN, "قائمة موديلات Gemini مش مفهومة", "");
                }
            }
        }, "sawwaq-gem").start();
    }

    private static String readGemini(String body) {
        try {
            JSONObject root = new JSONObject(body);
            JSONArray cands = root.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) return null;
            JSONObject content = cands.getJSONObject(0).optJSONObject("content");
            JSONArray parts = content == null ? null : content.optJSONArray("parts");
            StringBuilder sb = new StringBuilder();
            for (int i = 0; parts != null && i < parts.length(); i++) {
                JSONObject part = parts.optJSONObject(i);
                if (part != null) sb.append(part.optString("text", ""));
            }
            String text = sb.toString().trim();
            if (isEmptyAnswer(text)) return null;
            return text;
        } catch (Throwable t) {
            return null;
        }
    }

    /** "null", empty, or the model's own "nothing here" answer — never real speech. */
    static boolean isEmptyAnswer(String s) {
        if (s == null) return true;
        String t = s.trim();
        if (t.isEmpty()) return true;
        if (t.equalsIgnoreCase("null") || t.equals("فاضي") || t.equals("فارغ")) return true;
        if (t.length() < 12 && (t.contains("فاضي") || t.toLowerCase().contains("no speech"))) return true;
        return false;
    }

    private static String readTranscript(String body) {
        try {
            JSONObject root = new JSONObject(body);
            JSONObject msg = root.getJSONArray("choices").getJSONObject(0).optJSONObject("message");
            if (msg == null) return null;
            String content = msg.optString("content", "");
            if (content == null || content.trim().isEmpty()) {
                String reas = msg.optString("reasoning", "");
                int q1 = reas.indexOf('"'), q2 = reas.lastIndexOf('"');
                if (q1 >= 0 && q2 > q1 + 1) content = reas.substring(q1 + 1, q2);
            }
            if (content == null) return null;
            content = content.trim();
            if (isEmptyAnswer(content)) return null;
            return content;
        } catch (Throwable t) {
            return null;
        }
    }

    private static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
    }

    // ---- parsing ---------------------------------------------------------------

    public static Reply parseActions(String content) {
        Reply rep = new Reply();
        String json = extractJson(content);
        if (json == null) {
            rep.error = "مفيش JSON في الرد";
            return rep;
        }
        try {
            JSONObject o = new JSONObject(json);
            rep.reason = o.optString("reason", "");
            JSONArray acts = o.optJSONArray("actions");
            if (acts == null) {
                if (o.has("do")) acts = new JSONArray().put(o);
                else { rep.error = "مفيش actions"; return rep; }
            }
            for (int i = 0; i < acts.length() && i < 6; i++) {
                JSONObject a = acts.optJSONObject(i);
                if (a == null) continue;
                Action ac = new Action();
                ac.doName = a.optString("do", "").trim().toLowerCase();
                ac.match = a.optString("match", "");
                ac.text = a.optString("text", "");
                ac.dir = a.optString("dir", "down");
                ac.app = a.optString("app", "");
                ac.summary = a.optString("summary", "");
                ac.question = a.optString("question", "");
                ac.reason = a.optString("reason", rep.reason);
                ac.x = a.optInt("x", -1);
                ac.y = a.optInt("y", -1);
                ac.ms = a.optInt("ms", 600);
                if (!ac.doName.isEmpty()) rep.actions.add(ac);
            }
            if (rep.actions.isEmpty()) rep.error = "مفيش أفعال";
        } catch (Throwable t) {
            rep.error = "رد مش JSON سليم";
        }
        return rep;
    }

    public static Reply parse(String body) {
        Reply rep = new Reply();
        try {
            JSONObject root = new JSONObject(body);
            JSONArray choices = root.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                rep.error = "رد فاضي";
                return rep;
            }
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            String content = msg == null ? "" : msg.optString("content", "");
            return parseActions(content);
        } catch (Exception e) {
            rep.error = "رد مش JSON سليم";
        }
        return rep;
    }

    private static String extractJson(String s) {
        if (s == null) return null;
        int a = s.indexOf('{');
        int b = s.lastIndexOf('}');
        if (a < 0 || b <= a) return null;
        return s.substring(a, b + 1);
    }
}
