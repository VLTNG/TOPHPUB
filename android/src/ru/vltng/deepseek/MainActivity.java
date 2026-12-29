package ru.vltng.deepseek;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.DialogInterface;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.provider.OpenableColumns;
import android.util.Base64;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.graphics.drawable.Drawable;
import android.speech.RecognitionListener;
import android.speech.RecognizerIntent;
import android.speech.SpeechRecognizer;
import android.speech.tts.TextToSpeech;
import android.speech.tts.UtteranceProgressListener;
import android.speech.tts.Voice;
import android.widget.ImageView;
import android.text.InputType;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;
import org.json.JSONTokener;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FileNotFoundException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MainActivity extends Activity {
    // instance palette (set by applyTheme)
    private int BG, SIDEBAR, PANEL, STRIP, ACCENT, TEXT, MUTED, BORDER, ASSIST, RED, WHITE, HINT, SEND_BG, SEND_FG, SCRIM;
    private boolean darkTheme = true;

    private static final String API_URL_DEFAULT = "https://api.deepseek.com/chat/completions";
    private static final String SHARE_API = "https://chat.deepseek.com/api/v0/share/content?share_id=";
    private static final String PREFS = "deepseek_app";
    private static final String DEFAULT_MODEL = "deepseek-flash";
    private static final String[] DEEPSEEK_MODELS = {"deepseek-flash", "deepseek-v4-pro"};
    private static final String DEFAULT_SYSTEM = "Ты — дружелюбный помощник. Отвечай по-русски, понятно и по делу.";
    private static final String[] DEFAULT_MODELS_CSV = {"deepseek-flash,deepseek-v4-pro"};
    private static final int DEFAULT_CONTEXT = 500;
    private static final int DISPLAY_LIMIT = 200;
    private static final int MAX_MEMORIES = 200;

    // personalization option lists
    private static final String[] STYLE_OPTS = {"По умолчанию", "Дружелюбный", "Профессиональный", "Прямой и краткий", "Тёплый и поддерживающий"};
    private static final String[] FRIEND_OPTS = {"По умолчанию", "Сдержанная", "Дружелюбная", "Очень дружелюбная"};
    private static final String[] ENTHUS_OPTS = {"По умолчанию", "Спокойный", "Умеренный", "Высокий"};
    private static final String[] EMOJI_OPTS = {"По умолчанию", "Никогда", "Редко", "Иногда", "Часто"};
    private static final String[] VISUAL_OPTS = {"По умолчанию", "Минимум", "Умеренно", "Максимум"};
    private static final String[] LIST_OPTS = {"По умолчанию", "Минимум", "Умеренно", "Максимум"};

    private SharedPreferences prefs;
    private ChatDb db;
    private LinearLayout messagesBox;
    private ScrollView scroll;
    private EditText input;
    private ImageView sendBtn;
    private TextView attachChip;
    private Attachment pendingAttachment;
    private ImageView micBtn;
    private static final int REQ_MIC_PERM = 7601;
    private SpeechRecognizer speechRecognizer;
    private boolean recognizerListening = false;
    private int voiceListenMode = 0; // 0 none, 1 dictation, 2 voice chat
    private int pendingVoiceMode = 0;
    private boolean voiceChatActive = false;
    private FrameLayout rootView;
    private FrameLayout voiceOverlay;
    private VoiceOrb voiceOrb;
    private TextView voiceStatus;
    private TextView voiceTranscript;
    private static final int REQ_PICK_IMAGE = 7301;
    private static final int REQ_PICK_DOC = 7302;
    private TextView statusView;
    private TextView memRow;
    private TextView headerTitle;
    private LinearLayout drawerPanel;
    private View drawerScrim;
    private LinearLayout drawerChats;
    private boolean sending = false;
    private long currentChatId = 0;
    private TextToSpeech tts;
    private boolean ttsReady = false;
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());

    private static class Msg { long id; String role; String content; int tokens; String attachment = ""; }
    private static class Attachment {
        byte[] data;
        String name = "";
        String mime = "application/octet-stream";
        boolean image = false;
        String purpose = "user_data";
        String fileId = "";
    }
    private static class Chat { long id; String title; }
    private static class Mem { long id; String text; }
    private static class Provider {
        String id = "";
        String name = "";
        String base = "";
        String key = "";
        String models = "";
        Provider copy() {
            Provider p = new Provider();
            p.id = id; p.name = name; p.base = base; p.key = key; p.models = models;
            return p;
        }
    }

    private interface BalanceCb { void onBalance(String text); }

    private static class ChatDb extends SQLiteOpenHelper {
        ChatDb(Context c) { super(c, "deepseek_chat.db", null, 3); }
        @Override
        public void onCreate(SQLiteDatabase d) {
            d.execSQL("CREATE TABLE chats(_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
            d.execSQL("CREATE TABLE messages(_id INTEGER PRIMARY KEY AUTOINCREMENT, chat_id INTEGER NOT NULL DEFAULT 0, role TEXT NOT NULL, content TEXT NOT NULL, attachment TEXT NOT NULL DEFAULT '', tokens INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL)");
            d.execSQL("CREATE TABLE memories(_id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at INTEGER NOT NULL)");
        }
        @Override
        public void onUpgrade(SQLiteDatabase d, int oldV, int newV) {
            if (oldV < 3) {
                try { d.execSQL("ALTER TABLE messages ADD COLUMN attachment TEXT NOT NULL DEFAULT ''"); } catch (Exception ignored) {}
            }
            if (oldV < 2) {
                d.execSQL("CREATE TABLE IF NOT EXISTS chats(_id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL)");
                d.execSQL("CREATE TABLE IF NOT EXISTS memories(_id INTEGER PRIMARY KEY AUTOINCREMENT, text TEXT NOT NULL, created_at INTEGER NOT NULL)");
                try { d.execSQL("ALTER TABLE messages ADD COLUMN chat_id INTEGER NOT NULL DEFAULT 0"); } catch (Exception ignored) {}
                boolean hasMessages = false;
                Cursor c = d.rawQuery("SELECT COUNT(*) FROM messages", null);
                if (c.moveToFirst()) hasMessages = c.getInt(0) > 0;
                c.close();
                if (hasMessages) {
                    long now = System.currentTimeMillis();
                    ContentValues cv = new ContentValues();
                    cv.put("title", "История");
                    cv.put("created_at", now);
                    cv.put("updated_at", now);
                    long chatId = d.insert("chats", null, cv);
                    ContentValues up = new ContentValues();
                    up.put("chat_id", chatId);
                    d.update("messages", up, "chat_id=0 OR chat_id IS NULL", null);
                }
            }
        }
    }

    private void applyTheme() {
        darkTheme = !"light".equals(prefs.getString("theme", "dark"));
        if (darkTheme) {
            BG = Color.parseColor("#212121");
            SIDEBAR = Color.parseColor("#171717");
            PANEL = Color.parseColor("#2F2F2F");
            STRIP = Color.parseColor("#171717");
            ACCENT = Color.parseColor("#10A37F");
            TEXT = Color.parseColor("#ECECEC");
            MUTED = Color.parseColor("#A5A5A5");
            BORDER = Color.parseColor("#3D3D3D");
            ASSIST = Color.parseColor("#212121");
            RED = Color.parseColor("#F87171");
            WHITE = Color.parseColor("#FFFFFF");
            HINT = Color.parseColor("#8E8E8E");
            SEND_BG = Color.parseColor("#FFFFFF");
            SEND_FG = Color.parseColor("#000000");
            SCRIM = Color.parseColor("#99000000");
        } else {
            BG = Color.parseColor("#FFFFFF");
            SIDEBAR = Color.parseColor("#F9F9F9");
            PANEL = Color.parseColor("#F4F4F4");
            STRIP = Color.parseColor("#F9F9F9");
            ACCENT = Color.parseColor("#10A37F");
            TEXT = Color.parseColor("#0D0D0D");
            MUTED = Color.parseColor("#6E6E6E");
            BORDER = Color.parseColor("#E5E5E5");
            ASSIST = Color.parseColor("#FFFFFF");
            RED = Color.parseColor("#DC2626");
            WHITE = Color.parseColor("#0D0D0D");
            HINT = Color.parseColor("#8E8E8E");
            SEND_BG = Color.parseColor("#0D0D0D");
            SEND_FG = Color.parseColor("#FFFFFF");
            SCRIM = Color.parseColor("#66000000");
        }
    }

    private int dp(int v) { return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()); }

    private GradientDrawable rounded(int color, int radiusDp, int strokeColor, int strokeDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        if (strokeColor != 0) g.setStroke(dp(strokeDp), strokeColor);
        return g;
    }

    private int dialogTheme() {
        return darkTheme ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        applyTheme();
        Window w = getWindow();
        w.setStatusBarColor(BG);
        w.setNavigationBarColor(BG);
        try {
            int vis = 0;
            if (!darkTheme && android.os.Build.VERSION.SDK_INT >= 23) {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (android.os.Build.VERSION.SDK_INT >= 26) vis |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
            }
            w.getDecorView().setSystemUiVisibility(vis);
        } catch (Exception ignored) {}

        if (!prefs.getBoolean("ctx_500", false)) {
            int oldCtx = prefs.getInt("context_limit", DEFAULT_CONTEXT);
            if (oldCtx == 40 || !prefs.contains("context_limit")) {
                prefs.edit().putInt("context_limit", 500).putBoolean("ctx_500", true).apply();
            } else {
                prefs.edit().putBoolean("ctx_500", true).apply();
            }
        }
        if (!prefs.contains("memory_enabled")) prefs.edit().putBoolean("memory_enabled", true).apply();
        if (!prefs.contains("auto_memory")) prefs.edit().putBoolean("auto_memory", true).apply();
        if (!prefs.contains("voice_reply")) prefs.edit().putBoolean("voice_reply", false).apply();
        ensureDefaultProvider();
        db = new ChatDb(this);
        initTts();

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        rootView = root;

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setBackgroundColor(BG);

        // Header
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setBackgroundColor(BG);
        header.setPadding(dp(6), dp(6), dp(6), dp(4));

        ImageView menuBtn = iconView(R.drawable.ic_menu, TEXT, 24);
        menuBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        menuBtn.setOnClickListener(v -> openDrawer());
        header.addView(menuBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        headerTitle = new TextView(this);
        headerTitle.setText(getModel() + "  ▾");
        headerTitle.setTextColor(TEXT);
        headerTitle.setTextSize(16);
        headerTitle.setTypeface(Typeface.DEFAULT_BOLD);
        headerTitle.setGravity(Gravity.CENTER);
        headerTitle.setSingleLine(true);
        headerTitle.setEllipsize(TextUtils.TruncateAt.END);
        headerTitle.setPadding(dp(8), dp(8), dp(8), dp(8));
        headerTitle.setOnClickListener(v -> showModelDialog());
        header.addView(headerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        ImageView voiceBtn = iconView(R.drawable.ic_voice, TEXT, 22);
        voiceBtn.setPadding(dp(11), dp(11), dp(11), dp(11));
        voiceBtn.setOnClickListener(v -> requestMicForMode(2));
        header.addView(voiceBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));

        ImageView newBtn = iconView(R.drawable.ic_edit, TEXT, 22);
        newBtn.setPadding(dp(11), dp(11), dp(11), dp(11));
        newBtn.setOnClickListener(v -> newChat());
        header.addView(newBtn, new LinearLayout.LayoutParams(dp(44), dp(44)));
        content.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        scroll = new ScrollView(this);
        scroll.setBackgroundColor(BG);
        scroll.setFillViewport(true);
        messagesBox = new LinearLayout(this);
        messagesBox.setOrientation(LinearLayout.VERTICAL);
        messagesBox.setPadding(dp(14), dp(4), dp(14), dp(14));
        scroll.addView(messagesBox, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        LinearLayout inputArea = new LinearLayout(this);
        inputArea.setOrientation(LinearLayout.VERTICAL);
        inputArea.setBackgroundColor(BG);
        inputArea.setPadding(dp(12), dp(4), dp(12), dp(2));

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(rounded(PANEL, 26, BORDER, 1));
        pill.setPadding(dp(6), dp(4), dp(4), dp(4));

        attachChip = new TextView(this);
        attachChip.setTextColor(MUTED);
        attachChip.setTextSize(12);
        attachChip.setPadding(dp(10), dp(2), dp(10), dp(4));
        attachChip.setVisibility(View.GONE);
        attachChip.setOnClickListener(v -> clearPendingAttachment());
        inputArea.addView(attachChip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        ImageView attachBtn = iconView(R.drawable.ic_attach, MUTED, 22);
        attachBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        attachBtn.setOnClickListener(v -> showAttachMenu());
        pill.addView(attachBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        input = new EditText(this);
        input.setHint("Спросите что-нибудь");
        input.setHintTextColor(HINT);
        input.setTextColor(TEXT);
        input.setBackground(null);
        input.setTextSize(16);
        input.setPadding(dp(2), dp(10), dp(8), dp(10));
        input.setMaxLines(5);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        input.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        input.setMinHeight(dp(44));
        pill.addView(input, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        micBtn = iconView(R.drawable.ic_mic, MUTED, 22);
        micBtn.setPadding(dp(7), dp(7), dp(7), dp(7));
        micBtn.setOnClickListener(v -> toggleDictation());
        pill.addView(micBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        sendBtn = iconView(R.drawable.ic_arrow_up, SEND_FG, 22);
        sendBtn.setPadding(dp(9), dp(9), dp(9), dp(9));
        sendBtn.setBackground(rounded(SEND_BG, 21, 0, 0));
        sendBtn.setOnClickListener(v -> sendMessage());
        pill.addView(sendBtn, new LinearLayout.LayoutParams(dp(42), dp(42)));
        inputArea.addView(pill, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView credit = new TextView(this);
        credit.setText("by vltng");
        credit.setTextColor(MUTED);
        credit.setTextSize(9);
        credit.setGravity(Gravity.END);
        credit.setPadding(0, dp(2), dp(6), dp(2));
        inputArea.addView(credit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        content.addView(inputArea, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(content, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawerScrim = new View(this);
        drawerScrim.setBackgroundColor(SCRIM);
        drawerScrim.setVisibility(View.GONE);
        drawerScrim.setOnClickListener(v -> closeDrawer());
        root.addView(drawerScrim, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        drawerPanel = buildDrawer();
        drawerPanel.setVisibility(View.GONE);
        FrameLayout.LayoutParams panelLp = new FrameLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.MATCH_PARENT);
        panelLp.gravity = Gravity.START;
        root.addView(drawerPanel, panelLp);

        setContentView(root);

        currentChatId = 0;
        loadHistory();
        updateStatus();
        if (activeProvider().key.trim().length() == 0) {
            messagesBox.post(this::showSettingsDialog);
        }
    }

    private LinearLayout buildDrawer() {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackgroundColor(SIDEBAR);
        panel.setPadding(dp(8), dp(10), dp(8), dp(8));

        LinearLayout brandRow = new LinearLayout(this);
        brandRow.setOrientation(LinearLayout.HORIZONTAL);
        brandRow.setGravity(Gravity.CENTER_VERTICAL);
        brandRow.setPadding(dp(10), dp(8), dp(10), dp(10));
        ImageView brandIcon = new ImageView(this);
        brandIcon.setImageResource(R.drawable.tophub_logo);
        brandIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        LinearLayout.LayoutParams bilp = new LinearLayout.LayoutParams(dp(34), dp(34));
        bilp.rightMargin = dp(8);
        brandRow.addView(brandIcon, bilp);

        TextView brand = new TextView(this);
        brand.setText("TopHub");
        brand.setTextColor(TEXT);
        brand.setTextSize(20);
        brand.setTypeface(Typeface.DEFAULT_BOLD);
        brandRow.addView(brand);
        panel.addView(brandRow);

        TextView newRow = new TextView(this);
        newRow.setText("Новый чат");
        newRow.setTextColor(TEXT);
        newRow.setTextSize(15);
        newRow.setPadding(dp(12), dp(12), dp(12), dp(12));
        putIcon(newRow, R.drawable.ic_edit, TEXT);
        newRow.setOnClickListener(v -> newChat());
        panel.addView(newRow);

        TextView chatsLabel = new TextView(this);
        chatsLabel.setText("Чаты");
        chatsLabel.setTextColor(MUTED);
        chatsLabel.setTextSize(12);
        chatsLabel.setPadding(dp(12), dp(14), dp(12), dp(6));
        panel.addView(chatsLabel);

        ScrollView chatScroll = new ScrollView(this);
        chatScroll.setBackgroundColor(SIDEBAR);
        drawerChats = new LinearLayout(this);
        drawerChats.setOrientation(LinearLayout.VERTICAL);
        chatScroll.addView(drawerChats, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        panel.addView(chatScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(1));
        dlp.setMargins(dp(6), dp(6), dp(6), dp(4));
        panel.addView(divider, dlp);

        statusView = new TextView(this);
        statusView.setTextColor(MUTED);
        statusView.setTextSize(10);
        statusView.setPadding(dp(12), dp(4), dp(12), dp(4));
        panel.addView(statusView);

        memRow = new TextView(this);
        memRow.setText("Воспоминания");
        memRow.setTextColor(TEXT);
        memRow.setTextSize(14);
        memRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        putIcon(memRow, R.drawable.ic_memory, TEXT);
        memRow.setOnClickListener(v -> { closeDrawer(); showMemorySettingsDialog(); });
        panel.addView(memRow);

        TextView setRow = new TextView(this);
        setRow.setText("Настройки");
        setRow.setTextColor(TEXT);
        setRow.setTextSize(14);
        setRow.setPadding(dp(12), dp(10), dp(12), dp(10));
        putIcon(setRow, R.drawable.ic_settings, TEXT);
        setRow.setOnClickListener(v -> { closeDrawer(); showSettingsDialog(); });
        panel.addView(setRow);

        TextView credit = new TextView(this);
        credit.setText("by vltng");
        credit.setTextColor(MUTED);
        credit.setTextSize(9);
        credit.setGravity(Gravity.END);
        credit.setPadding(dp(6), dp(2), dp(8), dp(2));
        panel.addView(credit, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return panel;
    }

    private void openDrawer() {
        if (drawerPanel.getVisibility() == View.VISIBLE) return;
        refreshBalanceIfStale(activeProvider());
        refreshDrawerChats();
        drawerScrim.setVisibility(View.VISIBLE);
        drawerScrim.setAlpha(0f);
        drawerScrim.animate().alpha(1f).setDuration(180).start();
        drawerPanel.setVisibility(View.VISIBLE);
        drawerPanel.setTranslationX(-dp(300));
        drawerPanel.animate().translationX(0f).setDuration(180).start();
    }

    private void closeDrawer() {
        if (drawerPanel.getVisibility() != View.VISIBLE) return;
        drawerScrim.animate().alpha(0f).setDuration(160).withEndAction(() -> drawerScrim.setVisibility(View.GONE)).start();
        drawerPanel.animate().translationX(-dp(300)).setDuration(160).withEndAction(() -> drawerPanel.setVisibility(View.GONE)).start();
    }

    private void refreshDrawerChats() {
        if (drawerChats == null) return;
        drawerChats.removeAllViews();
        List<Chat> chats = getChats();
        if (chats.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("Чатов пока нет");
            empty.setTextColor(MUTED);
            empty.setTextSize(13);
            empty.setPadding(dp(12), dp(8), dp(12), dp(8));
            drawerChats.addView(empty);
        }
        for (final Chat ch : chats) {
            TextView row = new TextView(this);
            row.setText(ch.title);
            row.setTextColor(TEXT);
            row.setTextSize(14);
            row.setSingleLine(true);
            row.setEllipsize(TextUtils.TruncateAt.END);
            row.setPadding(dp(12), dp(11), dp(12), dp(11));
            if (ch.id == currentChatId) {
                row.setBackground(rounded(PANEL, 10, 0, 0));
                row.setTypeface(Typeface.DEFAULT_BOLD);
            } else {
                row.setBackground(rounded(SIDEBAR, 10, 0, 0));
                row.setTypeface(Typeface.DEFAULT);
            }
            row.setOnClickListener(v -> selectChat(ch.id));
            row.setOnLongClickListener(v -> { confirmDeleteChat(ch); return true; });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(1), 0, dp(1));
            drawerChats.addView(row, lp);
        }
        if (memRow != null) memRow.setText("Воспоминания (" + getMemories().size() + ")");
    }

    private void selectChat(long id) {
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        stopSpeaking();
        currentChatId = id;
        loadHistory();
        updateStatus();
        closeDrawer();
    }

    private void confirmDeleteChat(final Chat ch) {
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Удалить чат?")
                .setMessage(ch.title)
                .setPositiveButton("Удалить", (d, w) -> {
                    deleteChat(ch.id);
                    if (currentChatId == ch.id) {
                        List<Chat> rest = getChats();
                        currentChatId = rest.isEmpty() ? 0 : rest.get(0).id;
                        loadHistory();
                    }
                    updateStatus();
                    refreshDrawerChats();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void newChat() {
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        stopSpeaking();
        currentChatId = 0;
        loadHistory();
        updateStatus();
        closeDrawer();
        input.requestFocus();
    }

    // ---------- TTS ----------

    private void initTts() {
        try {
            tts = new TextToSpeech(this, status -> {
                if (status == TextToSpeech.SUCCESS) {
                    ttsReady = true;
                    applyVoiceSettings();
                }
            });
        } catch (Exception ignored) {}
    }

    private void applyVoiceSettings() {
        if (tts == null) return;
        try {
            String wanted = prefs.getString("tts_voice", "");
            Voice chosen = null;
            if (tts.getVoices() != null) {
                for (Voice v : tts.getVoices()) {
                    if (wanted.length() > 0 && wanted.equals(v.getName())) { chosen = v; break; }
                }
                if (chosen == null && wanted.length() == 0) {
                    int bestScore = -1;
                    for (Voice v : tts.getVoices()) {
                        Locale loc = v.getLocale();
                        if (loc == null || !"ru".equals(loc.getLanguage())) continue;
                        int score = v.getQuality();
                        if (score > bestScore) { bestScore = score; chosen = v; }
                    }
                }
            }
            if (chosen != null) tts.setVoice(chosen);
            else tts.setLanguage(new Locale("ru", "RU"));
            float rate = prefs.getFloat("tts_rate", 1.0f);
            if (rate < 0.5f) rate = 0.5f;
            if (rate > 2.0f) rate = 2.0f;
            tts.setSpeechRate(rate);
        } catch (Exception ignored) {}
    }

    private void maybeSpeak(String text) {
        if (!prefs.getBoolean("voice_reply", false)) return;
        if (!ttsReady || tts == null || text == null || text.trim().length() == 0) return;
        try {
            applyVoiceSettings();
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "ds_reply");
        } catch (Exception ignored) {}
    }

    private void stopSpeaking() {
        if (ttsReady && tts != null) {
            try { tts.stop(); } catch (Exception ignored) {}
        }
    }

    // ---------- voice input & voice chat ----------

    private void toggleDictation() {
        if (voiceChatActive) return;
        if (voiceListenMode == 1) {
            stopVoiceListen();
            return;
        }
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        if (voiceListenMode == 2) stopVoiceListen();
        requestMicForMode(1);
    }

    private void requestMicForMode(int mode) {
        pendingVoiceMode = mode;
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_MIC_PERM);
            return;
        }
        startVoiceMode(mode);
    }

    private void startVoiceMode(int mode) {
        if (mode == 2) openVoiceChat();
        else startVoiceListen(1);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_MIC_PERM) return;
        boolean ok = grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (!ok) {
            Toast.makeText(this, "Нужно разрешение на микрофон", Toast.LENGTH_SHORT).show();
            pendingVoiceMode = 0;
            return;
        }
        int mode = pendingVoiceMode;
        pendingVoiceMode = 0;
        if (mode != 0) startVoiceMode(mode);
    }

    private Intent buildRecognizerIntent() {
        Intent i = new Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM);
        i.putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ru-RU");
        i.putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true);
        i.putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1);
        i.putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, getPackageName());
        return i;
    }

    private void ensureRecognizer() throws Exception {
        if (speechRecognizer != null) return;
        if (!SpeechRecognizer.isRecognitionAvailable(this)) throw new Exception("На телефоне нет сервиса распознавания речи (нужен Google/системный распознаватель)");
        speechRecognizer = SpeechRecognizer.createSpeechRecognizer(this);
        speechRecognizer.setRecognitionListener(new RecognitionListener() {
            @Override public void onReadyForSpeech(Bundle params) {
                if (voiceListenMode == 1) input.setHint("Говорите…");
            }
            @Override public void onBeginningOfSpeech() {}
            @Override public void onRmsChanged(float rmsdB) {
                if (voiceListenMode == 2 && voiceOrb != null) voiceOrb.setLevel(rmsdB / 10f);
            }
            @Override public void onBufferReceived(byte[] buffer) {}
            @Override public void onEndOfSpeech() {
                if (voiceListenMode == 2 && voiceStatus != null) voiceStatus.setText("Обрабатываю…");
            }
            @Override public void onError(int error) {
                recognizerListening = false;
                int mode = voiceListenMode;
                if (mode == 1) {
                    voiceListenMode = 0;
                    if (micBtn != null) micBtn.setColorFilter(MUTED);
                    input.setHint("Спросите что-нибудь");
                    String msg = (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
                            ? "Не расслышал, попробуй ещё" : ("Ошибка распознавания (" + error + ")");
                    Toast.makeText(MainActivity.this, msg, Toast.LENGTH_SHORT).show();
                } else if (mode == 2) {
                    voiceListenMode = 0;
                    if (!voiceChatActive) return;
                    if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT
                            || error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                        if (voiceStatus != null) voiceStatus.setText("Не расслышал, говори ещё…");
                        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.LISTENING);
                        main.postDelayed(() -> {
                            if (voiceChatActive && !sending && voiceListenMode == 0) startVoiceListen(2);
                        }, 900);
                    } else if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
                        closeVoiceChat();
                        Toast.makeText(MainActivity.this, "Нужно разрешение на микрофон", Toast.LENGTH_SHORT).show();
                    } else if (error == SpeechRecognizer.ERROR_NETWORK || error == SpeechRecognizer.ERROR_NETWORK_TIMEOUT) {
                        if (voiceStatus != null) voiceStatus.setText("Нет сети для распознавания. Нажми на круг, чтобы повторить");
                        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
                    } else {
                        if (voiceStatus != null) voiceStatus.setText("Ошибка распознавания (" + error + "). Нажми на круг, чтобы повторить");
                        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
                    }
                } else {
                    voiceListenMode = 0;
                }
            }
            @Override public void onResults(Bundle results) {
                recognizerListening = false;
                String text = firstSpeechResult(results);
                handleSpeechText(text);
            }
            @Override public void onPartialResults(Bundle partialResults) {
                if (voiceListenMode != 2) return;
                String text = firstSpeechResult(partialResults);
                if (text != null && text.length() > 0 && voiceTranscript != null) voiceTranscript.setText(text);
            }
            @Override public void onEvent(int eventType, Bundle params) {}
        });
    }

    private String firstSpeechResult(Bundle b) {
        if (b == null) return "";
        ArrayList<String> list = b.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION);
        if (list == null || list.isEmpty()) return "";
        String s = list.get(0);
        return s == null ? "" : s.trim();
    }

    private void startVoiceListen(int mode) {
        if (speechRecognizer != null && recognizerListening) {
            try { speechRecognizer.cancel(); } catch (Exception ignored) {}
            recognizerListening = false;
        }
        try {
            ensureRecognizer();
        } catch (Exception e) {
            Toast.makeText(this, e.getMessage(), Toast.LENGTH_LONG).show();
            if (mode == 2 && voiceStatus != null) {
                voiceStatus.setText("Распознавание речи недоступно");
                if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
            }
            return;
        }
        voiceListenMode = mode;
        try {
            speechRecognizer.startListening(buildRecognizerIntent());
            recognizerListening = true;
            if (mode == 1) {
                if (micBtn != null) micBtn.setColorFilter(ACCENT);
                input.setHint("Говорите…");
            } else if (mode == 2) {
                if (voiceStatus != null) voiceStatus.setText("Слушаю…");
                if (voiceOrb != null) voiceOrb.setState(VoiceOrb.LISTENING);
            }
        } catch (Exception e) {
            recognizerListening = false;
            voiceListenMode = 0;
            Toast.makeText(this, "Не удалось запустить микрофон", Toast.LENGTH_SHORT).show();
            if (mode == 2 && voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
        }
    }

    private void stopVoiceListen() {
        int mode = voiceListenMode;
        if (speechRecognizer != null && recognizerListening) {
            try { speechRecognizer.cancel(); } catch (Exception ignored) {}
        }
        recognizerListening = false;
        voiceListenMode = 0;
        if (mode == 1) {
            if (micBtn != null) micBtn.setColorFilter(MUTED);
            input.setHint("Спросите что-нибудь");
        }
    }

    private void handleSpeechText(String text) {
        int mode = voiceListenMode;
        voiceListenMode = 0;
        recognizerListening = false;
        if (text == null) text = "";
        text = text.trim();
        if (mode == 1) {
            if (micBtn != null) micBtn.setColorFilter(MUTED);
            input.setHint("Спросите что-нибудь");
            if (text.length() == 0) {
                Toast.makeText(this, "Не расслышал, попробуй ещё", Toast.LENGTH_SHORT).show();
                return;
            }
            String cur = input.getText().toString();
            if (cur.length() > 0 && !cur.endsWith(" ") && !cur.endsWith("\n")) cur = cur + " ";
            input.setText(cur + text);
            input.setSelection(input.getText().length());
            input.requestFocus();
        } else if (mode == 2 && voiceChatActive) {
            if (text.length() == 0) {
                if (voiceStatus != null) voiceStatus.setText("Не расслышал, говори ещё…");
                main.postDelayed(() -> {
                    if (voiceChatActive && !sending && voiceListenMode == 0) startVoiceListen(2);
                }, 700);
                return;
            }
            if (sending) return;
            if (voiceTranscript != null) voiceTranscript.setText("Вы: " + text);
            if (voiceStatus != null) voiceStatus.setText("Думает…");
            if (voiceOrb != null) voiceOrb.setState(VoiceOrb.THINKING);
            input.setText(text);
            sendMessage();
        }
    }

    private void ensureVoiceOverlay() {
        if (voiceOverlay != null || rootView == null) return;
        FrameLayout ov = new FrameLayout(this);
        ov.setBackgroundColor(0xFF000000);
        ov.setClickable(true);

        ImageView close = iconView(R.drawable.ic_close, TEXT, 24);
        close.setPadding(dp(12), dp(12), dp(12), dp(12));
        close.setOnClickListener(v -> closeVoiceChat());
        FrameLayout.LayoutParams clp = new FrameLayout.LayoutParams(dp(48), dp(48));
        clp.gravity = Gravity.TOP | Gravity.START;
        clp.setMargins(dp(10), dp(10), 0, 0);
        ov.addView(close, clp);

        TextView title = new TextView(this);
        title.setText("Голосовой чат");
        title.setTextColor(TEXT);
        title.setTextSize(16);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams tlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.gravity = Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        tlp.setMargins(0, dp(22), 0, 0);
        ov.addView(title, tlp);

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        voiceOrb = new VoiceOrb(this);
        voiceOrb.setOnClickListener(v -> onOrbClick());
        col.addView(voiceOrb, new LinearLayout.LayoutParams(dp(230), dp(230)));

        voiceStatus = new TextView(this);
        voiceStatus.setText("Нажми на круг");
        voiceStatus.setTextColor(TEXT);
        voiceStatus.setTextSize(18);
        voiceStatus.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(28);
        col.addView(voiceStatus, slp);

        voiceTranscript = new TextView(this);
        voiceTranscript.setText("");
        voiceTranscript.setTextColor(MUTED);
        voiceTranscript.setTextSize(14);
        voiceTranscript.setGravity(Gravity.CENTER);
        voiceTranscript.setMaxLines(6);
        voiceTranscript.setPadding(dp(24), dp(14), dp(24), 0);
        col.addView(voiceTranscript, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout.LayoutParams llp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        llp.gravity = Gravity.CENTER;
        ov.addView(col, llp);

        TextView hint = new TextView(this);
        hint.setText("Нажми на круг, чтобы остановить или продолжить");
        hint.setTextColor(0xFF6E6E6E);
        hint.setTextSize(12);
        hint.setGravity(Gravity.CENTER);
        FrameLayout.LayoutParams hlp = new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hlp.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        hlp.setMargins(dp(20), 0, dp(20), dp(28));
        ov.addView(hint, hlp);

        rootView.addView(ov, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        voiceOverlay = ov;
    }

    private void openVoiceChat() {
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        if (activeProvider().key.trim().length() == 0) {
            Toast.makeText(this, "Сначала добавь API-ключ в настройках", Toast.LENGTH_SHORT).show();
            showSettingsDialog();
            return;
        }
        ensureVoiceOverlay();
        if (voiceOverlay == null) return;
        stopVoiceListen();
        stopSpeaking();
        hideKeyboard();
        voiceChatActive = true;
        voiceOverlay.setVisibility(View.VISIBLE);
        if (voiceTranscript != null) voiceTranscript.setText("");
        if (voiceStatus != null) voiceStatus.setText("Слушаю…");
        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.LISTENING);
        startVoiceListen(2);
    }

    private void closeVoiceChat() {
        voiceChatActive = false;
        stopVoiceListen();
        stopSpeaking();
        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
        if (voiceOverlay != null) voiceOverlay.setVisibility(View.GONE);
        if (input != null) input.setHint("Спросите что-нибудь");
    }

    private void onOrbClick() {
        if (!voiceChatActive) return;
        int st = voiceOrb == null ? VoiceOrb.IDLE : voiceOrb.getState();
        if (st == VoiceOrb.SPEAKING) {
            stopSpeaking();
            if (voiceStatus != null) voiceStatus.setText("Слушаю…");
            if (voiceListenMode == 0 && !sending) startVoiceListen(2);
            return;
        }
        if (voiceListenMode == 2 && recognizerListening) {
            stopVoiceListen();
            if (voiceStatus != null) voiceStatus.setText("Пауза. Нажми на круг, чтобы продолжить");
            if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
            return;
        }
        if (sending) return;
        voiceListenMode = 0;
        startVoiceListen(2);
    }

    private void speakVoiceChat(String text) {
        if (!voiceChatActive) return;
        if (!ttsReady || tts == null || text == null || text.trim().length() == 0) {
            main.postDelayed(this::onVoiceReplyDone, 900);
            return;
        }
        try {
            applyVoiceSettings();
            tts.setOnUtteranceProgressListener(new UtteranceProgressListener() {
                @Override public void onStart(String utteranceId) {}
                @Override public void onDone(String utteranceId) {
                    if ("voice_chat".equals(utteranceId)) main.post(() -> onVoiceReplyDone());
                }
                @Override public void onError(String utteranceId) {
                    if ("voice_chat".equals(utteranceId)) main.post(() -> onVoiceReplyDone());
                }
                @Override public void onError(String utteranceId, int errorCode) {
                    if ("voice_chat".equals(utteranceId)) main.post(() -> onVoiceReplyDone());
                }
                @Override public void onStop(String utteranceId, boolean interrupted) {}
            });
            tts.speak(text, TextToSpeech.QUEUE_FLUSH, null, "voice_chat");
        } catch (Exception e) {
            main.postDelayed(this::onVoiceReplyDone, 900);
        }
    }

    private void onVoiceReplyDone() {
        if (!voiceChatActive || sending) return;
        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.LISTENING);
        if (voiceStatus != null) voiceStatus.setText("Слушаю…");
        main.postDelayed(() -> {
            if (voiceChatActive && !sending && voiceListenMode == 0) startVoiceListen(2);
        }, 300);
    }

    // ---------- prefs/providers ----------

    private String getModel() {
        String m = prefs.getString("model", DEFAULT_MODEL);
        return m == null || m.trim().length() == 0 ? DEFAULT_MODEL : m.trim();
    }
    private String getUserInstructions() {
        String s = prefs.getString("system_prompt", DEFAULT_SYSTEM);
        return s == null ? DEFAULT_SYSTEM : s;
    }
    private int getContextLimit() {
        int n = prefs.getInt("context_limit", DEFAULT_CONTEXT);
        if (n < 2) n = 2;
        if (n > 2000) n = 2000;
        return n;
    }
    private boolean memoryEnabled() { return prefs.getBoolean("memory_enabled", true); }
    private boolean autoMemory() { return prefs.getBoolean("auto_memory", true); }

    private List<Provider> loadProviders() {
        List<Provider> out = new ArrayList<>();
        try {
            JSONArray arr = new JSONArray(prefs.getString("providers", "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                Provider p = new Provider();
                p.id = o.optString("id", "");
                p.name = o.optString("name", "");
                p.base = o.optString("base", "");
                p.key = o.optString("key", "");
                p.models = o.optString("models", "");
                if (p.id.length() == 0) p.id = "p" + System.currentTimeMillis() + i;
                out.add(p);
            }
        } catch (Exception ignored) {}
        return out;
    }

    private void saveProviders(List<Provider> list) {
        JSONArray arr = new JSONArray();
        try {
            for (Provider p : list) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                o.put("base", p.base);
                o.put("key", p.key);
                o.put("models", p.models);
                arr.put(o);
            }
        } catch (Exception ignored) {}
        prefs.edit().putString("providers", arr.toString()).apply();
    }

    private void ensureDefaultProvider() {
        List<Provider> ps = loadProviders();
        if (ps.isEmpty()) {
            Provider p = new Provider();
            p.id = "deepseek";
            p.name = "DeepSeek";
            p.base = "https://api.deepseek.com";
            p.key = prefs.getString("api_key", "");
            p.models = "deepseek-flash,deepseek-v4-pro";
            ps.add(p);
            saveProviders(ps);
            prefs.edit().putString("active_provider_id", p.id).apply();
        }
    }

    private Provider activeProvider() {
        ensureDefaultProvider();
        List<Provider> ps = loadProviders();
        String id = prefs.getString("active_provider_id", "");
        for (Provider p : ps) if (p.id.equals(id)) return p;
        Provider first = ps.get(0);
        prefs.edit().putString("active_provider_id", first.id).apply();
        return first;
    }

    private static String[] splitModels(String csv) {
        if (csv == null) return new String[0];
        String[] raw = csv.split("[,\\n;]+");
        List<String> out = new ArrayList<>();
        for (String s : raw) {
            String t = s.trim();
            if (t.length() > 0 && !out.contains(t)) out.add(t);
        }
        return out.toArray(new String[0]);
    }

    private String normalizeBase(String raw) {
        String b = raw == null ? "" : raw.trim();
        if (b.length() == 0) return "https://api.deepseek.com";
        while (b.endsWith("/")) b = b.substring(0, b.length() - 1);
        if (b.toLowerCase(Locale.US).endsWith("/chat/completions")) {
            b = b.substring(0, b.length() - "/chat/completions".length());
        }
        if (!b.matches("(?i)^https?://.*")) b = "https://" + b;
        String low = b.toLowerCase(Locale.US);
        String host;
        String path = "";
        try {
            java.net.URL u = new java.net.URL(b);
            host = u.getHost() == null ? "" : u.getHost().toLowerCase(Locale.US);
            path = u.getPath() == null ? "" : u.getPath();
            while (path.endsWith("/")) path = path.substring(0, path.length() - 1);
        } catch (Exception e) {
            return b;
        }
        if (host.equals("openai.com") || host.equals("www.openai.com")) return "https://api.openai.com/v1";
        if (host.equals("api.openai.com")) {
            if (path.length() == 0 || path.equals("/v1")) return "https://api.openai.com/v1";
            return "https://api.openai.com" + path;
        }
        if (host.equals("openrouter.ai") || host.equals("www.openrouter.ai")) {
            if (path.length() == 0) return "https://openrouter.ai/api/v1";
            return "https://" + host + path;
        }
        if (host.equals("deepseek.com") || host.equals("www.deepseek.com")) return "https://api.deepseek.com";
        if (host.equals("groq.com") || host.equals("www.groq.com")) return "https://api.groq.com/openai/v1";
        if (host.equals("api.groq.com") && path.length() == 0) return "https://api.groq.com/openai/v1";
        if (host.equals("mistral.ai") || host.equals("www.mistral.ai")) return "https://api.mistral.ai/v1";
        if (host.equals("together.xyz") || host.equals("www.together.xyz")) return "https://api.together.xyz/v1";
        return b;
    }

    private String chatEndpoint(Provider p) {
        String base = normalizeBase(p == null ? "" : p.base);
        if (base.endsWith("/chat/completions")) return base;
        return base + "/chat/completions";
    }

    private Provider providerForModel(String model) {
        ensureDefaultProvider();
        List<Provider> ps = loadProviders();
        for (Provider p : ps) {
            for (String m : splitModels(p.models)) if (m.equals(model) && p.key.trim().length() > 0) return p;
        }
        return activeProvider();
    }

    private String personalizationPrompt() {
        StringBuilder sb = new StringBuilder();
        String style = prefs.getString("p_style", "0");
        if (!"0".equals(style)) {
            String[] map = {"", "Дружелюбный", "Профессиональный", "Прямой и краткий", "Тёплый и поддерживающий"};
            try { sb.append("Стиль и тон ответов: ").append(map[Integer.parseInt(style)]).append(". "); } catch (Exception ignored) {}
        }
        String fr = prefs.getString("p_friend", "0");
        if (!"0".equals(fr)) {
            String[] map = {"", "Сдержанно", "Дружелюбно", "Очень дружелюбно"};
            try { sb.append("Дружелюбие: ").append(map[Integer.parseInt(fr)]).append(". "); } catch (Exception ignored) {}
        }
        String en = prefs.getString("p_enthus", "0");
        if (!"0".equals(en)) {
            String[] map = {"", "Спокойно", "Умеренно", "С воодушевлением"};
            try { sb.append("Энтузиазм: ").append(map[Integer.parseInt(en)]).append(". "); } catch (Exception ignored) {}
        }
        String em = prefs.getString("p_emoji", "0");
        if (!"0".equals(em)) {
            String[] map = {"", "Никогда не используй эмодзи.", "Используй эмодзи редко.", "Используй эмодзи иногда.", "Используй эмодзи часто."};
            try { sb.append(map[Integer.parseInt(em)]).append(" "); } catch (Exception ignored) {}
        }
        String vis = prefs.getString("p_visual", "0");
        if (!"0".equals(vis)) {
            String[] map = {"", "Минимум визуальных элементов: только текст.", "Умеренно используй визуальные элементы и таблицы.", "Максимум визуального и интерактивного контента."};
            try { sb.append(map[Integer.parseInt(vis)]).append(" "); } catch (Exception ignored) {}
        }
        String lst = prefs.getString("p_lists", "0");
        if (!"0".equals(lst)) {
            String[] map = {"", "Минимум заголовков и списков, отвечай связным текстом.", "Умеренно используй заголовки и списки.", "Широко используй заголовки и списки."};
            try { sb.append(map[Integer.parseInt(lst)]).append(" "); } catch (Exception ignored) {}
        }
        return sb.toString().trim();
    }

    // ---------- DB ----------

    private List<Chat> getChats() {
        List<Chat> out = new ArrayList<>();
        Cursor c = db.getReadableDatabase().query("chats", new String[]{"_id", "title"}, null, null, null, null, "updated_at DESC");
        while (c.moveToNext()) {
            Chat ch = new Chat(); ch.id = c.getLong(0); ch.title = c.getString(1); out.add(ch);
        }
        c.close();
        return out;
    }
    private Chat getChat(long id) {
        if (id <= 0) return null;
        Cursor c = db.getReadableDatabase().query("chats", new String[]{"_id", "title"}, "_id=?", new String[]{String.valueOf(id)}, null, null, null);
        Chat ch = null;
        if (c.moveToFirst()) { ch = new Chat(); ch.id = c.getLong(0); ch.title = c.getString(1); }
        c.close();
        return ch;
    }
    private long createChat(String title) {
        long now = System.currentTimeMillis();
        ContentValues v = new ContentValues();
        v.put("title", title); v.put("created_at", now); v.put("updated_at", now);
        return db.getWritableDatabase().insert("chats", null, v);
    }
    private void touchChat(long id, String title) {
        ContentValues v = new ContentValues();
        v.put("updated_at", System.currentTimeMillis());
        if (title != null) v.put("title", title);
        db.getWritableDatabase().update("chats", v, "_id=?", new String[]{String.valueOf(id)});
    }
    private void deleteChat(long id) {
        SQLiteDatabase w = db.getWritableDatabase();
        w.delete("messages", "chat_id=?", new String[]{String.valueOf(id)});
        w.delete("chats", "_id=?", new String[]{String.valueOf(id)});
    }
    private String makeTitle(String text) {
        String t = text == null ? "" : text.replace('\n', ' ').trim();
        if (t.length() == 0) return "Новый чат";
        if (t.length() > 38) return t.substring(0, 38) + "…";
        return t;
    }
    private long ensureChatForSend(String firstText) {
        if (currentChatId == 0 || getChat(currentChatId) == null) currentChatId = createChat(makeTitle(firstText));
        else if (countMessages(currentChatId) == 0) touchChat(currentChatId, makeTitle(firstText));
        return currentChatId;
    }
    private List<Msg> getLastMessages(long chatId, int limit) {
        List<Msg> out = new ArrayList<>();
        if (chatId <= 0) return out;
        Cursor c = db.getReadableDatabase().query("messages", new String[]{"_id", "role", "content", "tokens", "attachment"},
                "chat_id=?", new String[]{String.valueOf(chatId)}, null, null, "_id DESC", String.valueOf(limit));
        while (c.moveToNext()) {
            Msg m = new Msg(); m.id = c.getLong(0); m.role = c.getString(1); m.content = c.getString(2); m.tokens = c.getInt(3);
            m.attachment = c.isNull(4) ? "" : c.getString(4);
            out.add(0, m);
        }
        c.close();
        return out;
    }
    private int countMessages(long chatId) {
        if (chatId <= 0) return 0;
        Cursor c = db.getReadableDatabase().rawQuery("SELECT COUNT(*) FROM messages WHERE chat_id=?", new String[]{String.valueOf(chatId)});
        int n = 0; if (c.moveToFirst()) n = c.getInt(0); c.close(); return n;
    }
    private long getTotalTokens() {
        Cursor c = db.getReadableDatabase().rawQuery("SELECT COALESCE(SUM(tokens),0) FROM messages", null);
        long n = 0; if (c.moveToFirst()) n = c.getLong(0); c.close(); return n;
    }
    private long insertMessage(long chatId, String role, String content, int tokens) {
        ContentValues v = new ContentValues();
        v.put("chat_id", chatId); v.put("role", role); v.put("content", content); v.put("tokens", tokens); v.put("created_at", System.currentTimeMillis());
        long id = db.getWritableDatabase().insert("messages", null, v);
        touchChat(chatId, null);
        return id;
    }
    private void updateMessageAttachment(long id, String fileId) {
        ContentValues v = new ContentValues();
        v.put("attachment", fileId == null ? "" : fileId);
        db.getWritableDatabase().update("messages", v, "_id=?", new String[]{String.valueOf(id)});
    }
    private void deleteMessage(long id) { db.getWritableDatabase().delete("messages", "_id=?", new String[]{String.valueOf(id)}); }
    private List<Mem> getMemories() {
        List<Mem> out = new ArrayList<>();
        Cursor c = db.getReadableDatabase().query("memories", new String[]{"_id", "text"}, null, null, null, null, "_id DESC");
        while (c.moveToNext()) { Mem m = new Mem(); m.id = c.getLong(0); m.text = c.getString(1); out.add(m); }
        c.close();
        return out;
    }
    private long addMemory(String text) {
        String t = text == null ? "" : text.trim();
        if (t.length() < 2) return 0;
        if (t.length() > 400) t = t.substring(0, 400);
        for (Mem m : getMemories()) if (m.text.toLowerCase(Locale.ROOT).equals(t.toLowerCase(Locale.ROOT))) return 0;
        ContentValues v = new ContentValues();
        v.put("text", t); v.put("created_at", System.currentTimeMillis());
        return db.getWritableDatabase().insert("memories", null, v);
    }
    private void deleteMemory(long id) { db.getWritableDatabase().delete("memories", "_id=?", new String[]{String.valueOf(id)}); }

    private String buildSystemPrompt() {
        StringBuilder sb = new StringBuilder();
        String instr = getUserInstructions().trim();
        if (instr.length() > 0) sb.append(instr);
        String pers = personalizationPrompt();
        if (pers.length() > 0) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("Настройки стиля ответов: ").append(pers);
        }
        if (memoryEnabled()) {
            List<Mem> mems = getMemories();
            if (!mems.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("Сохранённые воспоминания о пользователе (используй их естественно, не перечисляй списком):\n");
                for (Mem m : mems) sb.append("- ").append(m.text).append("\n");
            }
        }
        return sb.toString();
    }

    // ---------- UI helpers ----------

    private void updateStatus() {
        int count = countMessages(currentChatId);
        long tokens = getTotalTokens();
        String mem = memoryEnabled() ? ("память " + getMemories().size()) : "память выкл";
        String bal = balanceCache(activeProvider());
        String balLine = bal.length() > 0 ? ("\nБаланс: " + bal) : "";
        if (statusView != null) statusView.setText("В контекст: " + getContextLimit() + " · в чате: " + count + " · токенов: " + tokens + " · " + mem + balLine);
        if (memRow != null) memRow.setText("Воспоминания (" + getMemories().size() + ")");
        headerTitle.setText(getModel() + "  ▾");
        if (drawerPanel != null && drawerPanel.getVisibility() == View.VISIBLE) refreshDrawerChats();
    }

    private void copyToClipboard(String text) {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) { cm.setPrimaryClip(ClipData.newPlainText("TopHub", text)); Toast.makeText(this, "Скопировано", Toast.LENGTH_SHORT).show(); }
        } catch (Exception ignored) {}
    }

    private void addBubble(String role, String text) {
        boolean user = "user".equals(role);
        if (user) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setGravity(Gravity.END);
            row.setPadding(0, dp(5), 0, dp(5));
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextColor(TEXT);
            tv.setTextSize(16);
            tv.setLineSpacing(0, 1.18f);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(15), dp(11), dp(15), dp(11));
            tv.setBackground(rounded(PANEL, 20, 0, 0));
            tv.setMaxWidth((int) (getResources().getDisplayMetrics().widthPixels * 0.80f));
            row.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            messagesBox.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            TextView tv = new TextView(this);
            tv.setText(text);
            tv.setTextColor(TEXT);
            tv.setTextSize(16);
            tv.setLineSpacing(0, 1.22f);
            tv.setTextIsSelectable(true);
            tv.setPadding(dp(2), dp(10), dp(2), dp(10));
            tv.setOnLongClickListener(v -> { copyToClipboard(text); return true; });
            messagesBox.addView(tv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    private View suggestionChip(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(TEXT);
        tv.setTextSize(13);
        tv.setPadding(dp(14), dp(12), dp(14), dp(12));
        tv.setBackground(rounded(PANEL, 18, BORDER, 1));
        tv.setGravity(Gravity.CENTER_VERTICAL);
        tv.setOnClickListener(v -> {
            input.setText(text);
            input.setSelection(input.getText().length());
            input.requestFocus();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.setMargins(dp(4), dp(4), dp(4), dp(4));
        tv.setLayoutParams(lp);
        return tv;
    }

    private void addWelcome() {
        LinearLayout w = new LinearLayout(this);
        w.setOrientation(LinearLayout.VERTICAL);
        w.setGravity(Gravity.CENTER_HORIZONTAL);
        w.setPadding(0, dp(64), 0, dp(16));

        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.tophub_logo);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        w.addView(logo, new LinearLayout.LayoutParams(dp(76), dp(76)));

        TextView title = new TextView(this);
        title.setText("Чем помочь?");
        title.setTextColor(TEXT);
        title.setTextSize(24);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        tlp.topMargin = dp(18);
        w.addView(title, tlp);

        TextView sub = new TextView(this);
        sub.setText("Спроси что-нибудь или выбери подсказку");
        sub.setTextColor(MUTED);
        sub.setTextSize(13);
        sub.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(6); slp.bottomMargin = dp(20);
        w.addView(sub, slp);

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.addView(suggestionChip("Придумай идею подарка"));
        row1.addView(suggestionChip("Помоги с кодом"));
        w.addView(row1, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(suggestionChip("Составь план на день"));
        row2.addView(suggestionChip("Объясни простыми словами"));
        w.addView(row2, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        messagesBox.addView(w, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void loadHistory() {
        messagesBox.removeAllViews();
        List<Msg> list = currentChatId > 0 ? getLastMessages(currentChatId, DISPLAY_LIMIT) : new ArrayList<>();
        if (list.isEmpty()) { addWelcome(); return; }
        for (Msg m : list) addBubble(m.role, m.content);
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));
    }

    // ---------- attachments ----------

    private void showAttachMenu() {
        if (sending) return;
        String[] items = {"Фото или скриншот", "Документ (PDF, Word, Excel, TXT)", "Видео"};
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Прикрепить")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                        i.setType("image/*");
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        try { startActivityForResult(Intent.createChooser(i, "Выбрать изображение"), REQ_PICK_IMAGE); }
                        catch (Exception e) { Toast.makeText(this, "Нет приложения для выбора файлов", Toast.LENGTH_SHORT).show(); }
                    } else if (which == 1) {
                        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                        i.addCategory(Intent.CATEGORY_OPENABLE);
                        i.setType("*/*");
                        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                                "application/pdf", "application/msword",
                                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                "application/vnd.ms-powerpoint",
                                "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                "application/vnd.ms-excel",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                "text/plain", "text/markdown", "text/csv", "application/json", "application/epub+zip"
                        });
                        try { startActivityForResult(Intent.createChooser(i, "Выбрать документ"), REQ_PICK_DOC); }
                        catch (Exception e) { Toast.makeText(this, "Нет приложения для выбора файлов", Toast.LENGTH_SHORT).show(); }
                    } else {
                        new AlertDialog.Builder(this, dialogTheme())
                                .setTitle("Видео")
                                .setMessage("DeepSeek API пока не принимает видеофайлы. Пришли кадр из видео или скриншот — их deepseek-flash понимает.")
                                .setPositiveButton("Понятно", null)
                                .show();
                    }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (resultCode != RESULT_OK || data == null || data.getData() == null) return;
        if (requestCode != REQ_PICK_IMAGE && requestCode != REQ_PICK_DOC) return;
        final Uri uri = data.getData();
        final boolean isImage = requestCode == REQ_PICK_IMAGE;
        final String displayName = queryDisplayName(uri, isImage ? "image.jpg" : "document.pdf");
        Toast.makeText(this, "Подготовка файла…", Toast.LENGTH_SHORT).show();
        executor.execute(() -> {
            try {
                final Attachment att = isImage ? prepareImage(uri, displayName) : prepareDocument(uri, displayName);
                main.post(() -> {
                    pendingAttachment = att;
                    showAttachChip();
                    Toast.makeText(this, "Прикреплено: " + att.name, Toast.LENGTH_SHORT).show();
                });
            } catch (final Exception e) {
                main.post(() -> Toast.makeText(this, "Не удалось прикрепить: " + friendlyError(e), Toast.LENGTH_LONG).show());
            }
        });
    }

    private String queryDisplayName(Uri uri, String fallback) {
        Cursor c = null;
        try {
            c = getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
            if (c != null && c.moveToFirst()) {
                String n = c.getString(0);
                if (n != null && n.trim().length() > 0) return n.trim();
            }
        } catch (Exception ignored) {
        } finally {
            if (c != null) c.close();
        }
        String p = uri.getLastPathSegment();
        return p != null && p.length() > 0 ? p : fallback;
    }

    private byte[] readAllBytes(InputStream is, long maxBytes) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        long total = 0;
        int n;
        while ((n = is.read(buf)) > 0) {
            total += n;
            if (total > maxBytes) throw new Exception("файл слишком большой");
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }

    private Attachment prepareImage(Uri uri, String displayName) throws Exception {
        byte[] raw;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) throw new FileNotFoundException("файл не открылся");
            raw = readAllBytes(is, 40L * 1024 * 1024);
        }
        BitmapFactory.Options bounds = new BitmapFactory.Options();
        bounds.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(raw, 0, raw.length, bounds);
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw new Exception("не удалось прочитать изображение");
        int maxSide = 2400;
        int sample = 1;
        int w = bounds.outWidth, h = bounds.outHeight;
        while (w / sample > maxSide || h / sample > maxSide) sample *= 2;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inSampleSize = sample;
        opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
        Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, opts);
        if (bmp == null) throw new Exception("не удалось открыть изображение");
        float scale = 1f;
        if (Math.max(bmp.getWidth(), bmp.getHeight()) > maxSide) {
            scale = maxSide / (float) Math.max(bmp.getWidth(), bmp.getHeight());
        }
        Bitmap outBmp = bmp;
        if (scale < 1f) {
            outBmp = Bitmap.createScaledBitmap(bmp, Math.max(1, Math.round(bmp.getWidth() * scale)), Math.max(1, Math.round(bmp.getHeight() * scale)), true);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        outBmp.compress(Bitmap.CompressFormat.JPEG, 90, out);
        if (outBmp != bmp) outBmp.recycle();
        bmp.recycle();
        Attachment a = new Attachment();
        a.data = out.toByteArray();
        String base = displayName;
        int dot = base.lastIndexOf('.');
        if (dot > 0) base = base.substring(0, dot);
        a.name = base + ".jpg";
        a.mime = "image/jpeg";
        a.image = true;
        a.purpose = "user_data";
        return a;
    }

    private Attachment prepareDocument(Uri uri, String displayName) throws Exception {
        byte[] data;
        try (InputStream is = getContentResolver().openInputStream(uri)) {
            if (is == null) throw new FileNotFoundException("файл не открылся");
            data = readAllBytes(is, 25L * 1024 * 1024);
        }
        String mime = getContentResolver().getType(uri);
        if (mime == null) mime = guessMime(displayName);
        String low = displayName.toLowerCase(Locale.US);
        Attachment a = new Attachment();
        a.data = data;
        a.name = displayName;
        a.mime = mime;
        a.image = false;
        boolean rich = low.endsWith(".pdf") || low.endsWith(".doc") || low.endsWith(".docx") || low.endsWith(".ppt") || low.endsWith(".pptx");
        a.purpose = rich ? "rich_layout_recognition" : "user_data";
        return a;
    }

    private String guessMime(String name) {
        String n = name.toLowerCase(Locale.US);
        if (n.endsWith(".pdf")) return "application/pdf";
        if (n.endsWith(".docx")) return "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
        if (n.endsWith(".doc")) return "application/msword";
        if (n.endsWith(".pptx")) return "application/vnd.openxmlformats-officedocument.presentationml.presentation";
        if (n.endsWith(".ppt")) return "application/vnd.ms-powerpoint";
        if (n.endsWith(".xlsx")) return "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
        if (n.endsWith(".xls")) return "application/vnd.ms-excel";
        if (n.endsWith(".txt")) return "text/plain";
        if (n.endsWith(".md")) return "text/markdown";
        if (n.endsWith(".csv")) return "text/csv";
        if (n.endsWith(".json")) return "application/json";
        if (n.endsWith(".epub")) return "application/epub+zip";
        return "application/octet-stream";
    }

    private void showAttachChip() {
        if (attachChip == null) return;
        if (pendingAttachment == null) {
            attachChip.setVisibility(View.GONE);
            return;
        }
        attachChip.setText("📎 " + pendingAttachment.name + "   ✕");
        attachChip.setVisibility(View.VISIBLE);
    }

    private void clearPendingAttachment() {
        pendingAttachment = null;
        showAttachChip();
    }

    private boolean isDeepSeekBase(String base) {
        return normalizeBase(base).toLowerCase(Locale.US).contains("api.deepseek.com");
    }

    private String filesEndpoint(Provider p) {
        String base = normalizeBase(p == null ? "" : p.base);
        if (base.endsWith("/chat/completions")) base = base.substring(0, base.length() - "/chat/completions".length());
        if (base.endsWith("/v1")) base = base.substring(0, base.length() - 3);
        return base + "/files";
    }

    private String uploadFile(Provider p, Attachment a) throws Exception {
        String boundary = "----DeepSeekClient" + System.currentTimeMillis();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        String safeName = a.name.replace("\"", "_").replace("\r", "").replace("\n", "");
        body.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write("Content-Disposition: form-data; name=\"purpose\"\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        body.write(a.purpose.getBytes(StandardCharsets.UTF_8));
        body.write(("\r\n--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Disposition: form-data; name=\"file\"; filename=\"" + safeName + "\"\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(("Content-Type: " + a.mime + "\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(a.data);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        HttpURLConnection conn = (HttpURLConnection) new URL(filesEndpoint(p)).openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(30000);
        conn.setReadTimeout(180000);
        conn.setRequestProperty("Content-Type", "multipart/form-data; boundary=" + boundary);
        conn.setRequestProperty("Authorization", "Bearer " + p.key.trim());
        conn.setDoOutput(true);
        try (OutputStream os = conn.getOutputStream()) { os.write(body.toByteArray()); }
        int code = conn.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        String raw = sb.toString();
        if (code < 200 || code >= 300) {
            String detail = "HTTP " + code;
            try {
                JSONObject err = new JSONObject(raw);
                if (err.optJSONObject("error") != null) detail += ": " + err.optJSONObject("error").optString("message", raw);
                else detail += ": " + raw;
            } catch (Exception ignored) {}
            throw new Exception("загрузка файла: " + detail);
        }
        JSONObject o = new JSONObject(raw);
        String id = o.optString("id", "");
        if (id.length() == 0) throw new Exception("загрузка файла: сервер не вернул file_id");
        return id;
    }

    // ---------- sending ----------

    private void sendMessage() {
        if (sending) return;
        String rawText = input.getText().toString().trim();
        final Attachment att = pendingAttachment;
        if (rawText.length() == 0 && att == null) return;
        Provider active = activeProvider();
        if (active.key.trim().length() == 0) {
            Toast.makeText(this, "Сначала добавь API-ключ в настройках", Toast.LENGTH_SHORT).show();
            showSettingsDialog();
            return;
        }
        if (att != null && isDeepSeekBase(active.base) && !"deepseek-flash".equals(getModel())) {
            prefs.edit().putString("model", "deepseek-flash").apply();
            updateStatus();
            Toast.makeText(this, "Для файлов и картинок включена модель deepseek-flash", Toast.LENGTH_SHORT).show();
        }
        final String text = rawText.length() > 0 ? rawText : (att.image ? "Что на этом изображении?" : "Прочитай документ и кратко перескажи главное.");
        final String displayText = att == null ? text : (text + "\n📎 " + att.name);
        stopSpeaking();
        pendingAttachment = null;
        showAttachChip();
        sending = true;
        sendBtn.setAlpha(0.35f);
        input.setEnabled(false);
        input.setText("");
        hideKeyboard();

        final long chatId = ensureChatForSend(text);
        final boolean firstMessage = countMessages(chatId) == 0;
        if (firstMessage) messagesBox.removeAllViews();
        addBubble("user", displayText);
        final long userMsgId = insertMessage(chatId, "user", displayText, 0);
        updateStatus();

        final LinearLayout thinkingRow = new LinearLayout(this);
        thinkingRow.setPadding(dp(2), dp(8), dp(2), dp(8));
        TextView think = new TextView(this);
        think.setText("Думает…");
        think.setTextColor(MUTED);
        think.setTextSize(15);
        thinkingRow.addView(think);
        messagesBox.addView(thinkingRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        scroll.post(() -> scroll.fullScroll(View.FOCUS_DOWN));

        executor.execute(() -> {
            String inlineData = null;
            try {
                if (att != null) {
                    Provider p = providerForModel(getModel());
                    if (isDeepSeekBase(p.base)) {
                        String fid = uploadFile(p, att);
                        att.fileId = fid;
                        updateMessageAttachment(userMsgId, fid);
                    } else if (att.image) {
                        inlineData = "data:image/jpeg;base64," + Base64.encodeToString(att.data, Base64.NO_WRAP);
                    } else {
                        throw new Exception("документы поддерживаются только через DeepSeek API");
                    }
                }
                final JSONObject resp = callApi(chatId, inlineData);
                final String answer = extractContent(resp);
                if (answer.length() == 0) throw new Exception("Пустой ответ от API");
                int usageTokens = 0;
                JSONObject usage = resp.optJSONObject("usage");
                if (usage != null) usageTokens = usage.optInt("total_tokens", 0);
                insertMessage(chatId, "assistant", answer, usageTokens);
                main.post(() -> {
                    if (currentChatId == chatId) {
                        messagesBox.removeView(thinkingRow);
                        addBubble("assistant", answer);
                    }
                    sending = false;
                    sendBtn.setAlpha(1f);
                    input.setEnabled(true);
                    updateStatus();
                    if (voiceChatActive) {
                        if (voiceStatus != null) voiceStatus.setText("Говорю…");
                        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.SPEAKING);
                        if (voiceTranscript != null) voiceTranscript.setText(answer);
                        speakVoiceChat(answer);
                    } else {
                        maybeSpeak(answer);
                    }
                });
                if (memoryEnabled() && autoMemory()) {
                    try { extractMemories(att == null ? text : text + " [вложение: " + att.name + "]", answer); main.post(this::updateStatus); } catch (Exception ignored) {}
                }
            } catch (final Exception e) {
                main.post(() -> {
                    messagesBox.removeView(thinkingRow);
                    int n = messagesBox.getChildCount();
                    if (n > 0) messagesBox.removeViewAt(n - 1);
                    deleteMessage(userMsgId);
                    addBubble("assistant", "Ошибка: " + friendlyError(e));
                    input.setText(rawText);
                    if (att != null && pendingAttachment == null) { pendingAttachment = att; showAttachChip(); }
                    sending = false;
                    sendBtn.setAlpha(1f);
                    input.setEnabled(true);
                    updateStatus();
                    if (voiceChatActive) {
                        if (voiceStatus != null) voiceStatus.setText("Ошибка");
                        if (voiceOrb != null) voiceOrb.setState(VoiceOrb.IDLE);
                        if (voiceTranscript != null) voiceTranscript.setText(friendlyError(e));
                    }
                });
            }
        });
    }

    private String extractContent(JSONObject resp) {
        try {
            JSONArray choices = resp.optJSONArray("choices");
            if (choices == null || choices.length() == 0) return "";
            JSONObject msg = choices.getJSONObject(0).optJSONObject("message");
            if (msg == null) return "";
            String content = msg.optString("content", "");
            if (content == null || content.trim().length() == 0) content = msg.optString("reasoning_content", "");
            return content == null ? "" : content.trim();
        } catch (Exception e) { return ""; }
    }

    private String friendlyError(Exception e) {
        String m = e.getMessage();
        if (m == null) return "сеть недоступна";
        if (m.contains("401")) return "неверный API-ключ";
        if (m.contains("402")) return "недостаточно средств на балансе";
        if (m.contains("429")) return "слишком много запросов к API (лимит). Подожди минуту или выбери модель подешевле / другого провайдера. " + m;
        if (m.contains("403")) return "доступ запрещён (403). Проверь базовый URL: для OpenAI должен быть https://api.openai.com/v1, ключ — из platform.openai.com. " + m;
        if (m.contains("404")) return "модель не найдена (404). Открой настройки → «API-ключи и модели», у провайдера нажми «Загрузить модели» и выбери точный ID из списка (например gpt-4o-mini, а не openai). " + m;
        return m;
    }

    private JSONObject callApi(long chatId, String inlineData) throws Exception {
        List<Msg> context = new ArrayList<>(getLastMessages(chatId, getContextLimit()));
        Provider p = providerForModel(getModel());
        Exception last = null;
        for (int pass = 0; pass < 4; pass++) {
            JSONArray arr = buildRequestMessages(context, inlineData);
            try {
                return sendChatRequest(p, arr, getModel(), 4096);
            } catch (Exception e) {
                last = e;
                String m = e.getMessage() == null ? "" : e.getMessage().toLowerCase(Locale.US);
                boolean ctx = m.contains("context") || m.contains("too many tokens") || m.contains("token limit")
                        || m.contains("too many messages") || m.contains("maximum") || m.contains("слишком много");
                if (!ctx || context.size() <= 3) throw e;
                int keep = Math.max(2, context.size() / 2);
                if (keep >= context.size()) keep = context.size() - 1;
                context = new ArrayList<>(context.subList(context.size() - keep, context.size()));
            }
        }
        throw last == null ? new Exception("не удалось выполнить запрос") : last;
    }

    private JSONArray buildRequestMessages(List<Msg> context, String inlineData) throws Exception {
        JSONArray arr = new JSONArray();
        String sys = buildSystemPrompt();
        if (sys.trim().length() > 0) {
            JSONObject s = new JSONObject();
            s.put("role", "system"); s.put("content", sys);
            arr.put(s);
        }
        for (int i = 0; i < context.size(); i++) {
            Msg m = context.get(i);
            if (!"assistant".equals(m.role) && !"user".equals(m.role)) continue;
            JSONObject o = new JSONObject();
            o.put("role", m.role);
            if ("user".equals(m.role) && m.attachment != null && m.attachment.length() > 0) {
                JSONArray blocks = new JSONArray();
                JSONObject tb = new JSONObject();
                tb.put("type", "text"); tb.put("text", m.content);
                blocks.put(tb);
                JSONObject fb = new JSONObject();
                fb.put("type", "file"); fb.put("file_id", m.attachment);
                blocks.put(fb);
                o.put("content", blocks);
            } else if ("user".equals(m.role) && inlineData != null && i == context.size() - 1) {
                JSONArray blocks = new JSONArray();
                JSONObject tb = new JSONObject();
                tb.put("type", "text"); tb.put("text", m.content);
                blocks.put(tb);
                JSONObject img = new JSONObject();
                img.put("type", "image_url");
                JSONObject url = new JSONObject();
                url.put("url", inlineData);
                img.put("image_url", url);
                blocks.put(img);
                o.put("content", blocks);
            } else {
                o.put("content", m.content);
            }
            arr.put(o);
        }
        return arr;
    }

    private JSONObject sendChatRequest(Provider p, JSONArray messages, String model, int maxTokens) throws Exception {
        JSONObject body = new JSONObject();
        body.put("model", model);
        body.put("messages", messages);
        body.put("stream", false);
        body.put("max_tokens", maxTokens);
        boolean triedMax = false;
        boolean triedDev = false;
        int rateRetries = 0;
        for (int attempt = 0; attempt < 6; attempt++) {
            String raw;
            int code;
            HttpURLConnection conn = (HttpURLConnection) new URL(chatEndpoint(p)).openConnection();
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(30000);
            conn.setReadTimeout(180000);
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8");
            conn.setRequestProperty("Authorization", "Bearer " + p.key.trim());
            conn.setDoOutput(true);
            byte[] payload = body.toString().getBytes(StandardCharsets.UTF_8);
            try (OutputStream os = conn.getOutputStream()) { os.write(payload); }
            code = conn.getResponseCode();
            InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
            }
            conn.disconnect();
            raw = sb.toString();
            if (code >= 200 && code < 300) return new JSONObject(raw);
            String lowRaw = raw.toLowerCase(Locale.US);
            if (code == 429 && rateRetries < 2) {
                rateRetries++;
                long waitMs = 2500L * rateRetries;
                String ra = conn.getHeaderField("Retry-After");
                if (ra != null) {
                    try {
                        long sec = Long.parseLong(ra.trim());
                        if (sec > 0 && sec <= 20) waitMs = sec * 1000L;
                    } catch (Exception ignored) {}
                }
                try { Thread.sleep(waitMs); } catch (InterruptedException ignored) {}
                continue;
            }
            if (code == 400 && !triedMax && lowRaw.contains("max_tokens")) {
                triedMax = true;
                body.remove("max_tokens");
                body.put("max_completion_tokens", maxTokens);
                continue;
            }
            if (code == 400 && !triedDev && (lowRaw.contains("system") || lowRaw.contains("developer")) && lowRaw.contains("role")) {
                triedDev = true;
                for (int i = 0; i < messages.length(); i++) {
                    JSONObject m = messages.optJSONObject(i);
                    if (m != null && "system".equals(m.optString("role"))) m.put("role", "developer");
                }
                body.put("messages", messages);
                continue;
            }
            String detail = "HTTP " + code;
            try {
                JSONObject err = new JSONObject(raw);
                if (err.optJSONObject("error") != null) detail = detail + ": " + err.optJSONObject("error").optString("message", raw);
                else detail = detail + ": " + raw;
            } catch (Exception ignored) {}
            throw new Exception(detail);
        }
        throw new Exception("не удалось выполнить запрос");
    }

    // ---------- memory extraction ----------

    private void extractMemories(String userText, String assistantText) throws Exception {
        List<Mem> existing = getMemories();
        if (existing.size() >= MAX_MEMORIES) return;
        StringBuilder ex = new StringBuilder();
        for (Mem m : existing) ex.append("- ").append(m.text).append("\n");
        JSONArray arr = new JSONArray();
        JSONObject s = new JSONObject();
        s.put("role", "system");
        s.put("content", "Ты извлекаешь долговременные факты о пользователе из диалога для функции памяти. " +
                "Верни ТОЛЬКО JSON-массив строк без пояснений. Запоминай только устойчивые предпочтения, важные факты, имена, проекты, привычки. " +
                "Не записывай мелочи, разовые просьбы и то, что уже есть в списке. Если нового важного нет, верни [].");
        arr.put(s);
        JSONObject u = new JSONObject();
        u.put("role", "user");
        u.put("content", "Уже сохранено:\n" + (ex.length() == 0 ? "(пусто)" : ex.toString()) +
                "\nНовый диалог:\nПользователь: " + trimForMemory(userText) + "\nАссистент: " + trimForMemory(assistantText));
        arr.put(u);
        List<Provider> ps = loadProviders();
        Provider p = null;
        String model = DEFAULT_MODEL;
        for (Provider cand : ps) {
            for (String m : splitModels(cand.models)) {
                if (m.equals(DEFAULT_MODEL) && cand.key.trim().length() > 0) { p = cand; break; }
            }
            if (p != null) break;
        }
        if (p == null) {
            p = providerForModel(getModel());
            String[] ms = splitModels(p.models);
            model = ms.length > 0 ? ms[0] : getModel();
        }
        JSONObject resp = sendChatRequest(p, arr, model, 500);
        String raw = extractContent(resp);
        int a = raw.indexOf('['), b = raw.lastIndexOf(']');
        if (a < 0 || b <= a) return;
        JSONArray items = new JSONArray(raw.substring(a, b + 1));
        int added = 0;
        for (int i = 0; i < items.length() && added < 3 && existing.size() + added < MAX_MEMORIES; i++) {
            String fact = items.optString(i, "").trim();
            if (fact.length() < 3 || fact.length() > 300) continue;
            if (addMemory(fact) > 0) added++;
        }
    }

    private String trimForMemory(String s) {
        if (s == null) return "";
        s = s.trim();
        if (s.length() > 3000) return s.substring(0, 3000) + "…";
        return s;
    }

    // ---------- model chooser ----------

    private static class ModelEntry { String label; String pid; String model; }

    private List<ModelEntry> allModelEntries() {
        List<ModelEntry> out = new ArrayList<>();
        String activeId = activeProvider().id;
        for (Provider p : loadProviders()) {
            for (String m : splitModels(p.models)) {
                ModelEntry e = new ModelEntry();
                e.pid = p.id; e.model = m;
                e.label = (p.id.equals(activeId) ? "★ " : "   ") + p.name + " · " + m;
                out.add(e);
            }
        }
        String cur = getModel();
        boolean found = false;
        for (ModelEntry e : out) if (e.model.equals(cur) && e.pid.equals(activeId)) found = true;
        if (!found) {
            ModelEntry e = new ModelEntry();
            e.pid = activeId; e.model = cur; e.label = "★ " + activeProvider().name + " · " + cur;
            out.add(0, e);
        }
        return out;
    }

    private void showModelDialog() {
        final List<ModelEntry> entries = allModelEntries();
        String[] labels = new String[entries.size()];
        int checked = -1;
        String cur = getModel();
        String activeId = activeProvider().id;
        for (int i = 0; i < entries.size(); i++) {
            labels[i] = entries.get(i).label;
            if (entries.get(i).model.equals(cur) && entries.get(i).pid.equals(activeId)) checked = i;
        }
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("Модель");
        b.setSingleChoiceItems(labels, checked, (d, which) -> {
            ModelEntry e = entries.get(which);
            prefs.edit().putString("active_provider_id", e.pid).putString("model", e.model).apply();
            updateStatus();
            d.dismiss();
        });
        b.setNeutralButton("API-ключи…", (d, w) -> showApiSettingsDialog());
        b.setNegativeButton("Отмена", null);
        b.show();
    }

    // ---------- main settings ----------

    private LinearLayout settingsRow(String title, String subtitle, String value, int titleColor, View.OnClickListener onClick) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(12), dp(16), dp(12));
        row.setBackground(rounded(PANEL, 14, 0, 0));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title);
        t.setTextColor(titleColor == 0 ? TEXT : titleColor);
        t.setTextSize(15);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        if (subtitle != null && subtitle.length() > 0) {
            TextView s = new TextView(this);
            s.setText(subtitle);
            s.setTextColor(MUTED);
            s.setTextSize(12);
            s.setPadding(0, dp(2), 0, 0);
            col.addView(s);
        }
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView v = new TextView(this);
        v.setText(value == null ? "›" : (value + "  ›"));
        v.setTextColor(MUTED);
        v.setTextSize(13);
        v.setPadding(dp(8), 0, 0, 0);
        row.addView(v);
        row.setOnClickListener(onClick);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(4), 0, dp(4));
        row.setLayoutParams(lp);
        return row;
    }

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText("Настройки");
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPadding(dp(4), dp(4), dp(4), dp(12));
        box.addView(title);

        Provider active = activeProvider();
        int keyCount = 0;
        for (Provider p : loadProviders()) if (p.key.trim().length() > 0) keyCount++;
        box.addView(settingsRow("API-ключи и модели", "DeepSeek, OpenAI, OpenRouter и другие API", String.valueOf(keyCount), 0, v -> showApiSettingsDialog()));
        box.addView(settingsRow("Персонализация", "Стиль, тон, эмодзи, пользовательские инструкции", "", 0, v -> showPersonalizationDialog()));
        box.addView(settingsRow("Память", (memoryEnabled() ? "Включена" : "Выключена") + (autoMemory() ? ", авто" : ""), String.valueOf(getMemories().size()), 0, v -> showMemorySettingsDialog()));
        box.addView(settingsRow("Голос", prefs.getBoolean("voice_reply", false) ? "Озвучка включена" : "Озвучка выключена", "", 0, v -> showVoiceDialog()));
        box.addView(settingsRow("Тема", "Чёрная или белая", "light".equals(prefs.getString("theme", "dark")) ? "Белая" : "Чёрная", 0, v -> showThemeDialog()));
        box.addView(settingsRow("Контекст", "Сколько последних сообщений отправлять в модель", String.valueOf(getContextLimit()), 0, v -> showContextDialog()));
        String activeBal = balanceCache(active);
        box.addView(settingsRow("Активный API", active.name + " · " + getModel() + (activeBal.length() > 0 ? " · баланс " + activeBal : ""), chatEndpoint(active), 0, v -> showApiSettingsDialog()));
        box.addView(settingsRow("Импорт старого чата", "Добавить диалог по ссылке chat.deepseek.com/share/…", "", 0, v -> { showImportDialog(); }));
        box.addView(settingsRow("Очистить кэш", "Удалить все чаты и сообщения", "", RED, v -> confirmClearCache()));
        box.addView(settingsRow("О приложении", "TopHub · by vltng", "", 0, v -> Toast.makeText(this, "by vltng", Toast.LENGTH_SHORT).show()));

        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setView(box);
        b.setNegativeButton("Закрыть", null);
        AlertDialog dlg = b.create();
        dlg.show();
    }

    // ---------- API keys / providers ----------

    private String balanceUrl(Provider p) {
        if (p == null) return null;
        String low = (p.base == null ? "" : p.base).toLowerCase(Locale.US);
        if (low.contains("api.deepseek.com")) return "https://api.deepseek.com/user/balance";
        if (low.contains("openrouter.ai")) return "https://openrouter.ai/api/v1/credits";
        return null;
    }

    private String balanceCache(Provider p) {
        if (p == null || p.id == null) return "";
        return prefs.getString("balance_" + p.id, "");
    }

    private void refreshBalanceIfStale(Provider p) {
        if (p == null || p.key == null || p.key.trim().length() == 0) return;
        long ts = prefs.getLong("balance_ts_" + p.id, 0L);
        if (System.currentTimeMillis() - ts > 60000L) refreshBalance(p, null, false);
    }

    private void refreshBalance(final Provider p, final BalanceCb cb, final boolean force) {
        if (p == null || p.key == null || p.key.trim().length() == 0) {
            if (cb != null) cb.onBalance("ключ не задан");
            return;
        }
        final String url = balanceUrl(p);
        if (url == null) {
            if (cb != null) cb.onBalance("нет данных для этого API");
            return;
        }
        final String pkey = p.key.trim();
        final String pid = p.id;
        new Thread(() -> {
            String res = null;
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(10000);
                conn.setReadTimeout(10000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("Authorization", "Bearer " + pkey);
                int code = conn.getResponseCode();
                InputStream is = (code >= 200 && code < 300) ? conn.getInputStream() : conn.getErrorStream();
                StringBuilder sb = new StringBuilder();
                if (is != null) {
                    BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                    br.close();
                }
                conn.disconnect();
                if (code == 200) {
                    JSONObject o = new JSONObject(sb.toString());
                    if (url.contains("openrouter")) {
                        JSONObject d = o.optJSONObject("data");
                        if (d != null) {
                            double total = d.optDouble("total_credits", 0);
                            double usage = d.optDouble("total_usage", 0);
                            res = String.format(Locale.US, "$%.2f", Math.max(0.0, total - usage));
                        }
                    } else {
                        JSONArray arr = o.optJSONArray("balance_infos");
                        if (arr != null && arr.length() > 0) {
                            StringBuilder nz = new StringBuilder();
                            String zero = null;
                            for (int i = 0; i < arr.length(); i++) {
                                JSONObject bi = arr.optJSONObject(i);
                                if (bi == null) continue;
                                String tb = bi.optString("total_balance", "").trim();
                                String cur = bi.optString("currency", "").trim();
                                if (tb.length() == 0) continue;
                                String part = (tb + " " + cur).trim();
                                double val = 0;
                                try { val = Double.parseDouble(tb); } catch (Exception ignored) {}
                                if (val > 0) {
                                    if (nz.length() > 0) nz.append(" · ");
                                    nz.append(part);
                                } else if (zero == null) {
                                    zero = part;
                                }
                            }
                            if (nz.length() > 0) res = nz.toString();
                            else if (zero != null) res = zero;
                        }
                    }
                    if (res == null) res = "нет данных";
                } else if (code == 401) {
                    res = "ошибка ключа";
                } else {
                    res = "HTTP " + code;
                }
            } catch (Exception e) {
                res = null;
            }
            final String out = res;
            if (out != null) {
                if (!out.startsWith("HTTP") && !out.equals("ошибка ключа") && !out.equals("нет данных")) {
                    prefs.edit().putString("balance_" + pid, out).putLong("balance_ts_" + pid, System.currentTimeMillis()).apply();
                }
                main.post(() -> {
                    if (cb != null) cb.onBalance(out);
                    updateStatus();
                });
            } else if (cb != null) {
                main.post(() -> cb.onBalance("нет связи"));
            }
        }).start();
    }

    private void showApiSettingsDialog() {
        final List<Provider> ps = loadProviders();
        final String activeId = activeProvider().id;
        CharSequence[] items = new CharSequence[ps.size()];
        for (int i = 0; i < ps.size(); i++) {
            Provider p = ps.get(i);
            String mask = p.key.length() <= 6 ? (p.key.length() == 0 ? "нет ключа" : "••••") : ("••••" + p.key.substring(p.key.length() - 4));
            String bal = balanceCache(p);
            items[i] = (p.id.equals(activeId) ? "★ " : "☆ ") + p.name + "\n" + p.base + " · " + mask + (bal.length() > 0 ? "\nОстаток: " + bal : "");
        }
        for (Provider p : ps) refreshBalanceIfStale(p);
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("API-ключи и модели");
        b.setItems(items, (d, which) -> { d.dismiss(); showProviderForm(ps.get(which)); });
        b.setPositiveButton("＋ Добавить API", (d, w) -> showProviderForm(null));
        b.setNegativeButton("Закрыть", null);
        b.show();
    }

    private List<String> fetchModelIds(String base, String key) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(base + "/models").openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(20000);
        conn.setReadTimeout(30000);
        conn.setRequestProperty("Accept", "application/json");
        conn.setRequestProperty("Authorization", "Bearer " + key);
        int code = conn.getResponseCode();
        InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
        StringBuilder sb = new StringBuilder();
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) sb.append(line);
            }
        }
        conn.disconnect();
        String raw = sb.toString();
        if (code < 200 || code >= 300) {
            String detail = "HTTP " + code;
            try {
                JSONObject err = new JSONObject(raw);
                if (err.optJSONObject("error") != null) detail += ": " + err.optJSONObject("error").optString("message", raw);
            } catch (Exception ignored) {}
            throw new Exception(detail);
        }
        JSONArray arr = null;
        try {
            Object root = new JSONTokener(raw).nextValue();
            if (root instanceof JSONObject) {
                JSONObject o = (JSONObject) root;
                arr = o.optJSONArray("data");
                if (arr == null) arr = o.optJSONArray("models");
            } else if (root instanceof JSONArray) {
                arr = (JSONArray) root;
            }
        } catch (Exception ignored) {}
        List<String> all = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                Object it = arr.opt(i);
                String id = null;
                if (it instanceof JSONObject) {
                    JSONObject o = (JSONObject) it;
                    id = o.optString("id", o.optString("name", ""));
                } else if (it instanceof String) {
                    id = (String) it;
                }
                if (id != null) {
                    id = id.trim();
                    if (id.length() > 0 && !all.contains(id)) all.add(id);
                }
            }
        }
        List<String> chat = new ArrayList<>();
        String[] skip = {"embedding", "tts-", "whisper", "dall-e", "moderation", "transcribe", "realtime", "audio-", "image-", "sora"};
        for (String id : all) {
            String low = id.toLowerCase(Locale.US);
            boolean bad = false;
            for (String sk : skip) if (low.contains(sk)) { bad = true; break; }
            if (!bad) chat.add(id);
        }
        if (chat.isEmpty()) chat.addAll(all);
        Collections.sort(chat, String.CASE_INSENSITIVE_ORDER);
        return chat;
    }

    private void showModelPicker(List<String> ids, final EditText modelsEt) {
        final String[] items = ids.toArray(new String[0]);
        final boolean[] checked = new boolean[items.length];
        List<String> current = new ArrayList<>();
        for (String m : splitModels(modelsEt.getText().toString())) current.add(m);
        for (int i = 0; i < items.length; i++) checked[i] = current.contains(items[i]);
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("Выбери модели");
        b.setMultiChoiceItems(items, checked, (d, which, isChecked) -> checked[which] = isChecked);
        b.setPositiveButton("Выбрать", (d, w) -> {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < items.length; i++) {
                if (checked[i]) {
                    if (sb.length() > 0) sb.append(", ");
                    sb.append(items[i]);
                }
            }
            if (sb.length() == 0) Toast.makeText(this, "Ничего не выбрано", Toast.LENGTH_SHORT).show();
            else modelsEt.setText(sb.toString());
        });
        b.setNegativeButton("Отмена", null);
        b.show();
    }

    private void showProviderForm(final Provider existing) {
        final boolean isNew = existing == null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(PANEL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));

        box.addView(label("Название (например DeepSeek, OpenAI, OpenRouter)"));
        final EditText nameEt = field(isNew ? "" : existing.name, "DeepSeek");
        box.addView(nameEt);

        box.addView(label("Базовый URL API (OpenAI: https://api.openai.com/v1)"));
        final EditText baseEt = field(isNew ? "" : existing.base, "https://api.openai.com/v1");
        box.addView(baseEt);

        box.addView(label("API-ключ"));
        final EditText keyEt = field(isNew ? "" : existing.key, "sk-...");
        keyEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        box.addView(keyEt);

        box.addView(label("Модели через запятую (точные ID, например gpt-4o-mini, gpt-4.1-mini)"));
        final EditText modelsEt = field(isNew ? "" : existing.models, "gpt-4o-mini, gpt-4.1-mini");
        modelsEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.addView(modelsEt);

        TextView loadModelsBtn = new TextView(this);
        loadModelsBtn.setText("⬇ Загрузить список моделей из API");
        loadModelsBtn.setTextColor(ACCENT);
        loadModelsBtn.setTextSize(14);
        loadModelsBtn.setTypeface(Typeface.DEFAULT_BOLD);
        loadModelsBtn.setPadding(dp(10), dp(10), dp(10), dp(10));
        loadModelsBtn.setBackgroundColor(STRIP);
        LinearLayout.LayoutParams lmLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lmLp.topMargin = dp(6);
        lmLp.bottomMargin = dp(4);
        box.addView(loadModelsBtn, lmLp);
        loadModelsBtn.setOnClickListener(v -> {
            final String b = normalizeBase(baseEt.getText().toString());
            final String k = keyEt.getText().toString().trim();
            if (k.length() == 0) { Toast.makeText(this, "Сначала введи API-ключ", Toast.LENGTH_SHORT).show(); return; }
            Toast.makeText(this, "Загружаю модели…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    final List<String> ids = fetchModelIds(b, k);
                    main.post(() -> {
                        if (ids.isEmpty()) Toast.makeText(this, "API не вернул список моделей", Toast.LENGTH_LONG).show();
                        else showModelPicker(ids, modelsEt);
                    });
                } catch (Exception e) {
                    main.post(() -> Toast.makeText(this, "Не удалось загрузить: " + friendlyError(e), Toast.LENGTH_LONG).show());
                }
            }).start();
        });

        if (!isNew && existing.key != null && existing.key.trim().length() > 0) {
            final TextView balView = new TextView(this);
            balView.setTextColor(MUTED);
            balView.setTextSize(12);
            balView.setPadding(0, dp(10), 0, dp(2));
            String cached = balanceCache(existing);
            balView.setText("Остаток на балансе: " + (cached.length() > 0 ? cached : "запрос…"));
            box.addView(balView);
            refreshBalance(existing, s -> balView.setText("Остаток на балансе: " + s), true);
        }

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(PANEL);
        sv.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle(isNew ? "Новый API" : "Изменить API");
        b.setView(sv);
        b.setPositiveButton("Сохранить", null);
        if (!isNew) {
            b.setNeutralButton("Сделать активным", (d, w) -> {
                prefs.edit().putString("active_provider_id", existing.id).apply();
                updateStatus();
                Toast.makeText(this, "Активный API: " + existing.name, Toast.LENGTH_SHORT).show();
                showApiSettingsDialog();
            });
            b.setNegativeButton("Удалить", (d, w) -> confirmDeleteProvider(existing));
        } else {
            b.setNegativeButton("Отмена", null);
        }
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(d -> {
            if (!isNew) {
                Button neg = dlg.getButton(DialogInterface.BUTTON_NEGATIVE);
                if (neg != null) neg.setTextColor(RED);
            }
            dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
                String name = nameEt.getText().toString().trim();
                String base = baseEt.getText().toString().trim();
                String key = keyEt.getText().toString().trim();
                String models = modelsEt.getText().toString().trim();
                if (name.length() == 0) { Toast.makeText(this, "Введи название", Toast.LENGTH_SHORT).show(); return; }
                if (base.length() == 0) {
                    if (name.toLowerCase(Locale.ROOT).contains("openai")) base = "https://api.openai.com/v1";
                    else base = "https://api.deepseek.com";
                }
                base = normalizeBase(base);
                if (models.length() == 0) {
                    if (name.toLowerCase(Locale.ROOT).contains("deepseek")) models = "deepseek-flash,deepseek-v4-pro";
                    else { Toast.makeText(this, "Укажи хотя бы одну модель", Toast.LENGTH_SHORT).show(); return; }
                }
                List<Provider> ps = loadProviders();
                Provider target;
                if (isNew) {
                    target = new Provider();
                    target.id = "p" + System.currentTimeMillis();
                    ps.add(target);
                } else {
                    target = null;
                    for (Provider p : ps) if (p.id.equals(existing.id)) target = p;
                    if (target == null) { target = existing.copy(); ps.add(target); }
                }
                target.name = name; target.base = base; target.key = key;
                target.models = joinModels(splitModels(models));
                saveProviders(ps);
                if (isNew && prefs.getString("active_provider_id", "").length() == 0) {
                    prefs.edit().putString("active_provider_id", target.id).apply();
                }
                String[] newMs = splitModels(target.models);
                if (isNew && newMs.length > 0) {
                    prefs.edit().putString("active_provider_id", target.id).putString("model", newMs[0]).apply();
                } else {
                    String activeIdNow = prefs.getString("active_provider_id", "");
                    String curModel = prefs.getString("model", "");
                    boolean curValid = false;
                    for (String m : newMs) if (m.equals(curModel)) curValid = true;
                    if (target.id.equals(activeIdNow) && newMs.length > 0 && !curValid) {
                        prefs.edit().putString("model", newMs[0]).apply();
                    }
                }
                updateStatus();
                dlg.dismiss();
                Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
                showApiSettingsDialog();
            });
        });
        dlg.show();
    }

    private static String joinModels(String[] models) {
        StringBuilder sb = new StringBuilder();
        for (String m : models) {
            if (sb.length() > 0) sb.append(",");
            sb.append(m);
        }
        return sb.toString();
    }

    private void confirmDeleteProvider(final Provider p) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Удалить API?")
                .setMessage(p.name + " (" + p.base + ")")
                .setPositiveButton("Удалить", (d, w) -> {
                    List<Provider> ps = loadProviders();
                    if (ps.size() <= 1) { Toast.makeText(this, "Нужен хотя бы один API", Toast.LENGTH_SHORT).show(); return; }
                    List<Provider> rest = new ArrayList<>();
                    for (Provider q : ps) if (!q.id.equals(p.id)) rest.add(q);
                    saveProviders(rest);
                    if (p.id.equals(prefs.getString("active_provider_id", ""))) {
                        Provider first = rest.get(0);
                        String[] ms = splitModels(first.models);
                        prefs.edit().putString("active_provider_id", first.id)
                                .putString("model", ms.length > 0 ? ms[0] : DEFAULT_MODEL).apply();
                    }
                    updateStatus();
                    showApiSettingsDialog();
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ---------- personalization ----------

    private LinearLayout optionRow(String title, String subtitle, final String[] opts, final String prefKey, int marginTop) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(marginTop), 0, dp(4));
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        TextView t = new TextView(this);
        t.setText(title); t.setTextColor(TEXT); t.setTextSize(15); t.setTypeface(Typeface.DEFAULT_BOLD);
        col.addView(t);
        TextView s = new TextView(this);
        s.setText(subtitle); s.setTextColor(MUTED); s.setTextSize(12); s.setPadding(0, dp(2), 0, 0);
        col.addView(s);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        final TextView val = new TextView(this);
        int idx = 0;
        try { idx = Integer.parseInt(prefs.getString(prefKey, "0")); } catch (Exception ignored) {}
        if (idx < 0 || idx >= opts.length) idx = 0;
        val.setText(opts[idx] + "  ▾");
        val.setTextColor(TEXT);
        val.setTextSize(13);
        val.setPadding(dp(10), dp(6), dp(10), dp(6));
        val.setBackground(rounded(BG, 14, BORDER, 1));
        row.addView(val);
        row.setOnClickListener(v -> {
            int cur = 0;
            try { cur = Integer.parseInt(prefs.getString(prefKey, "0")); } catch (Exception ignored) {}
            if (cur < 0 || cur >= opts.length) cur = 0;
            new AlertDialog.Builder(this, dialogTheme())
                    .setTitle(title)
                    .setSingleChoiceItems(opts, cur, (dd, which) -> {
                        prefs.edit().putString(prefKey, String.valueOf(which)).apply();
                        val.setText(opts[which] + "  ▾");
                        dd.dismiss();
                    })
                    .setNegativeButton("Отмена", null).show();
        });
        return row;
    }

    private void showPersonalizationDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(16), dp(12), dp(16), dp(12));

        TextView title = new TextView(this);
        title.setText("Персонализация");
        title.setTextColor(TEXT);
        title.setTextSize(22);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView desc = new TextView(this);
        desc.setText("Выбери, что помощник будет запоминать и как он будет отвечать");
        desc.setTextColor(MUTED); desc.setTextSize(12); desc.setPadding(0, dp(2), 0, dp(8));
        box.addView(desc);

        box.addView(optionRow("Базовый стиль и тон", "Выбери общий тон ответов", STYLE_OPTS, "p_style", 6));
        box.addView(optionRow("Дружелюбие", "Насколько дружелюбными будут ответы", FRIEND_OPTS, "p_friend", 8));
        box.addView(optionRow("Энтузиазм", "Насколько жизнерадостными будут ответы", ENTHUS_OPTS, "p_enthus", 8));
        box.addView(optionRow("Эмодзи", "Как часто использовать эмодзи в ответах", EMOJI_OPTS, "p_emoji", 8));
        box.addView(optionRow("Визуальные ответы", "Стандартные ответы или больше визуального контента", VISUAL_OPTS, "p_visual", 8));
        box.addView(optionRow("Заголовки и списки", "Как часто использовать заголовки и списки", LIST_OPTS, "p_lists", 8));

        TextView il = label("Пользовательские инструкции");
        il.setTextSize(15);
        il.setTextColor(TEXT);
        il.setTypeface(Typeface.DEFAULT_BOLD);
        il.setPadding(0, dp(14), 0, dp(2));
        box.addView(il);
        TextView idesc = new TextView(this);
        idesc.setText("Добавь инструкции и контекст для всех чатов");
        idesc.setTextColor(MUTED); idesc.setTextSize(12); idesc.setPadding(0, 0, 0, dp(4));
        box.addView(idesc);
        final EditText sysEt = field(getUserInstructions(), DEFAULT_SYSTEM);
        sysEt.setMinLines(4);
        sysEt.setMaxLines(8);
        sysEt.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        box.addView(sysEt);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(box);
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setView(sv);
        b.setPositiveButton("Сохранить", (d, w) -> {
            prefs.edit().putString("system_prompt", sysEt.getText().toString()).apply();
            updateStatus();
            Toast.makeText(this, "Персонализация сохранена", Toast.LENGTH_SHORT).show();
        });
        b.setNegativeButton("Закрыть", null);
        b.show();
    }

    // ---------- memory settings ----------

    private void showMemorySettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));

        TextView title = new TextView(this);
        title.setText("Память");
        title.setTextColor(TEXT); title.setTextSize(22); title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        TextView desc = new TextView(this);
        desc.setText("Помощник запоминает предпочтения и важные факты из чатов и использует их в ответах.");
        desc.setTextColor(MUTED); desc.setTextSize(12); desc.setPadding(0, dp(2), 0, dp(8));
        box.addView(desc);

        final CheckBox enCb = new CheckBox(this);
        enCb.setText("Включить память");
        enCb.setTextColor(TEXT); enCb.setTextSize(15); enCb.setChecked(memoryEnabled());
        box.addView(enCb);

        final CheckBox autoCb = new CheckBox(this);
        autoCb.setText("Автоматически запоминать важное из чатов");
        autoCb.setTextColor(TEXT); autoCb.setTextSize(15); autoCb.setChecked(autoMemory());
        box.addView(autoCb);

        TextView manage = new TextView(this);
        manage.setText("Управление воспоминаниями (" + getMemories().size() + ")  ›");
        manage.setTextColor(ACCENT); manage.setTextSize(15); manage.setTypeface(Typeface.DEFAULT_BOLD);
        manage.setPadding(0, dp(14), 0, dp(6));
        manage.setOnClickListener(v -> {
            prefs.edit().putBoolean("memory_enabled", enCb.isChecked()).putBoolean("auto_memory", autoCb.isChecked()).apply();
            updateStatus();
            showMemoriesDialog();
        });
        box.addView(manage);

        new AlertDialog.Builder(this, dialogTheme())
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    prefs.edit().putBoolean("memory_enabled", enCb.isChecked()).putBoolean("auto_memory", autoCb.isChecked()).apply();
                    updateStatus();
                    Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Закрыть", null).show();
    }

    private void showMemoriesDialog() {
        final List<Mem> mems = getMemories();
        CharSequence[] items = new CharSequence[mems.size()];
        for (int i = 0; i < mems.size(); i++) items[i] = mems.get(i).text;
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("Воспоминания (" + mems.size() + ")");
        if (mems.isEmpty()) b.setMessage("Пока пусто. Сюда попадают важные факты и предпочтения из диалогов.");
        else b.setItems(items, (d, which) -> confirmDeleteMemory(mems.get(which)));
        b.setPositiveButton("Добавить", (d, w) -> showAddMemoryDialog());
        if (!mems.isEmpty()) {
            b.setNeutralButton("Удалить все", (d, w) -> new AlertDialog.Builder(this, dialogTheme())
                    .setTitle("Удалить все воспоминания?")
                    .setMessage("Сохранённые факты о тебе будут удалены.")
                    .setPositiveButton("Удалить", (dd, ww) -> {
                        db.getWritableDatabase().delete("memories", null, null);
                        updateStatus(); showMemoriesDialog();
                    })
                    .setNegativeButton("Отмена", null).show());
        }
        b.setNegativeButton("Закрыть", null);
        b.show();
    }

    private void confirmDeleteMemory(final Mem m) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Удалить воспоминание?")
                .setMessage(m.text)
                .setPositiveButton("Удалить", (d, w) -> { deleteMemory(m.id); updateStatus(); showMemoriesDialog(); })
                .setNegativeButton("Отмена", null).show();
    }

    private void showAddMemoryDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(PANEL);
        box.setPadding(dp(20), dp(14), dp(20), dp(6));
        box.addView(label("Что запомнить о тебе"));
        final EditText et = field("", "Например: люблю краткие ответы без воды");
        et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        et.setMinLines(2);
        box.addView(et);
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("Новое воспоминание");
        b.setView(box);
        b.setPositiveButton("Сохранить", null);
        b.setNegativeButton("Отмена", null);
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(d -> dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String t = et.getText().toString().trim();
            if (t.length() < 2) { Toast.makeText(this, "Слишком коротко", Toast.LENGTH_SHORT).show(); return; }
            addMemory(t); updateStatus(); dlg.dismiss(); showMemoriesDialog();
        }));
        dlg.show();
    }

    // ---------- voice ----------

    private void showVoiceDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(BG);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));

        TextView title = new TextView(this);
        title.setText("Голос");
        title.setTextColor(TEXT); title.setTextSize(22); title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);

        final CheckBox voiceCb = new CheckBox(this);
        voiceCb.setText("Озвучивать ответы голосом");
        voiceCb.setTextColor(TEXT); voiceCb.setTextSize(15);
        voiceCb.setChecked(prefs.getBoolean("voice_reply", false));
        box.addView(voiceCb);

        box.addView(label("Голос синтезатора речи"));
        final TextView voiceVal = new TextView(this);
        final List<String[]> voices = new ArrayList<>();
        voices.add(new String[]{"", "Авто (лучший русский голос)"});
        if (ttsReady && tts != null) {
            try {
                if (tts.getVoices() != null) {
                    List<Voice> ru = new ArrayList<>();
                    List<Voice> other = new ArrayList<>();
                    for (Voice v : tts.getVoices()) {
                        if (v.getLocale() != null && "ru".equals(v.getLocale().getLanguage())) ru.add(v); else other.add(v);
                    }
                    for (Voice v : ru) voices.add(new String[]{v.getName(), v.getName() + " · ru · качество " + v.getQuality()});
                    for (Voice v : other) voices.add(new String[]{v.getName(), v.getName() + " · " + (v.getLocale() != null ? v.getLocale().toLanguageTag() : "?")});
                }
            } catch (Exception ignored) {}
        }
        String curVoice = prefs.getString("tts_voice", "");
        String curLabel = "Авто (лучший русский голос)";
        for (String[] v : voices) if (v[0].equals(curVoice)) curLabel = v[1];
        voiceVal.setText(curLabel + "  ▾");
        voiceVal.setTextColor(TEXT); voiceVal.setTextSize(14);
        voiceVal.setPadding(dp(12), dp(10), dp(12), dp(10));
        voiceVal.setBackground(rounded(PANEL, 12, BORDER, 1));
        final String[] selectedVoice = {curVoice};
        voiceVal.setOnClickListener(v -> {
            String[] labels = new String[voices.size()];
            int checked = 0;
            for (int i = 0; i < voices.size(); i++) {
                labels[i] = voices.get(i)[1];
                if (voices.get(i)[0].equals(selectedVoice[0])) checked = i;
            }
            new AlertDialog.Builder(this, dialogTheme())
                    .setTitle("Выбери голос")
                    .setSingleChoiceItems(labels, checked, (dd, which) -> {
                        selectedVoice[0] = voices.get(which)[0];
                        voiceVal.setText(labels[which] + "  ▾");
                        prefs.edit().putString("tts_voice", selectedVoice[0]).apply();
                        applyVoiceSettings();
                        speakSample();
                        dd.dismiss();
                    })
                    .setNegativeButton("Отмена", null).show();
        });
        box.addView(voiceVal);

        box.addView(label("Скорость речи"));
        LinearLayout speedRow = new LinearLayout(this);
        speedRow.setOrientation(LinearLayout.HORIZONTAL);
        final float[] rates = {0.8f, 1.0f, 1.2f, 1.4f};
        final String[] rateLabels = {"0.8×", "1.0×", "1.2×", "1.4×"};
        final TextView[] rateChips = new TextView[rates.length];
        float curRate = prefs.getFloat("tts_rate", 1.0f);
        for (int i = 0; i < rates.length; i++) {
            final int idx = i;
            TextView chip = new TextView(this);
            chip.setText(rateLabels[i]);
            chip.setGravity(Gravity.CENTER);
            chip.setTextSize(13);
            boolean active = Math.abs(rates[i] - curRate) < 0.05f;
            chip.setTextColor(active ? Color.WHITE : TEXT);
            chip.setBackground(rounded(active ? ACCENT : PANEL, 12, active ? 0 : BORDER, active ? 0 : 1));
            chip.setPadding(dp(6), dp(8), dp(6), dp(8));
            chip.setOnClickListener(v -> {
                prefs.edit().putFloat("tts_rate", rates[idx]).apply();
                for (int j = 0; j < rateChips.length; j++) {
                    boolean a = j == idx;
                    rateChips[j].setTextColor(a ? Color.WHITE : TEXT);
                    rateChips[j].setBackground(rounded(a ? ACCENT : PANEL, 12, a ? 0 : BORDER, a ? 0 : 1));
                }
                applyVoiceSettings();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lp.rightMargin = dp(4);
            rateChips[i] = chip;
            speedRow.addView(chip, lp);
        }
        box.addView(speedRow);

        TextView test = new TextView(this);
        test.setText("▶  Проверить голос");
        test.setTextColor(ACCENT); test.setTextSize(15); test.setTypeface(Typeface.DEFAULT_BOLD);
        test.setPadding(0, dp(14), 0, dp(6));
        test.setOnClickListener(v -> {
            stopSpeaking();
            applyVoiceSettings();
            speakSample();
        });
        box.addView(test);

        TextView note = new TextView(this);
        note.setText("Качество зависит от установленного на телефоне синтезатора речи. Русские голоса Google обычно звучат естественнее; если их нет, установи «Речь Google» и русский голос в настройках Android.");
        note.setTextColor(MUTED); note.setTextSize(11); note.setPadding(0, dp(4), 0, dp(4));
        box.addView(note);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(BG);
        sv.addView(box);
        new AlertDialog.Builder(this, dialogTheme())
                .setView(sv)
                .setPositiveButton("Сохранить", (d, w) -> {
                    prefs.edit().putBoolean("voice_reply", voiceCb.isChecked())
                            .putString("tts_voice", selectedVoice[0]).apply();
                    applyVoiceSettings();
                    updateStatus();
                    Toast.makeText(this, "Сохранено", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Закрыть", null).show();
    }

    private void speakSample() {
        if (!ttsReady || tts == null) { Toast.makeText(this, "Синтезатор речи ещё не готов", Toast.LENGTH_SHORT).show(); return; }
        try {
            applyVoiceSettings();
            tts.speak("Привет! Так я буду озвучивать ответы.", TextToSpeech.QUEUE_FLUSH, null, "ds_test");
        } catch (Exception ignored) {}
    }

    // ---------- theme / context / clear ----------

    private void showThemeDialog() {
        final String[] opts = {"Чёрная", "Белая"};
        int cur = "light".equals(prefs.getString("theme", "dark")) ? 1 : 0;
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Тема")
                .setSingleChoiceItems(opts, cur, (d, which) -> {
                    prefs.edit().putString("theme", which == 0 ? "dark" : "light").apply();
                    d.dismiss();
                    recreate();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void showContextDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(PANEL);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));
        box.addView(label("Сколько последних сообщений отправлять в модель (2–2000)"));
        final EditText ctxEt = field(String.valueOf(getContextLimit()), "500");
        ctxEt.setInputType(InputType.TYPE_CLASS_NUMBER);
        box.addView(ctxEt);
        LinearLayout presets = new LinearLayout(this);
        presets.setOrientation(LinearLayout.HORIZONTAL);
        presets.setPadding(0, dp(6), 0, 0);
        int[] presetVals = {20, 40, 100, 250, 500, 1000};
        for (int pv : presetVals) {
            final int preset = pv;
            TextView chip = new TextView(this);
            chip.setText(String.valueOf(preset));
            chip.setTextColor(TEXT); chip.setTextSize(12); chip.setGravity(Gravity.CENTER);
            chip.setBackground(rounded(BG, 12, BORDER, 1));
            chip.setPadding(dp(4), dp(6), dp(4), dp(6));
            chip.setOnClickListener(v -> ctxEt.setText(String.valueOf(preset)));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            clp.rightMargin = dp(4);
            presets.addView(chip, clp);
        }
        box.addView(presets);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Контекст")
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    int ctx;
                    try { ctx = Integer.parseInt(ctxEt.getText().toString().trim()); } catch (Exception e) { ctx = DEFAULT_CONTEXT; }
                    if (ctx < 2) ctx = 2;
                    if (ctx > 2000) ctx = 2000;
                    prefs.edit().putInt("context_limit", ctx).apply();
                    updateStatus();
                })
                .setNegativeButton("Отмена", null).show();
    }

    private void confirmClearCache() {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("Очистить кэш?")
                .setMessage("Все чаты и сообщения на телефоне будут удалены. API-ключи, настройки и воспоминания останутся.")
                .setPositiveButton("Очистить", (d, w) -> {
                    SQLiteDatabase wdb = db.getWritableDatabase();
                    wdb.delete("messages", null, null);
                    wdb.delete("chats", null, null);
                    try { wdb.execSQL("VACUUM"); } catch (Exception ignored) {}
                    currentChatId = 0;
                    loadHistory();
                    updateStatus();
                    Toast.makeText(this, "Кэш очищен", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Отмена", null).show();
    }

    // ---------- import shared chat ----------

    private void showImportDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(8));
        box.setBackgroundColor(PANEL);
        TextView desc = new TextView(this);
        desc.setText("Вставь ссылку на общий чат DeepSeek вида https://chat.deepseek.com/share/... Сообщения добавятся в текущий чат, и модель сможет их читать.");
        desc.setTextColor(MUTED); desc.setTextSize(13); desc.setLineSpacing(0, 1.2f);
        box.addView(desc);
        box.addView(label("Ссылка на чат"));
        final EditText linkEt = field("", "https://chat.deepseek.com/share/...");
        linkEt.setSingleLine(true);
        box.addView(linkEt);
        AlertDialog.Builder b = new AlertDialog.Builder(this, dialogTheme());
        b.setTitle("Импорт старого чата");
        b.setView(box);
        b.setPositiveButton("Импортировать", null);
        b.setNegativeButton("Отмена", null);
        final AlertDialog dlg = b.create();
        dlg.setOnShowListener(d -> dlg.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v -> {
            String link = linkEt.getText().toString().trim();
            String shareId = extractShareId(link);
            if (shareId == null) { Toast.makeText(this, "Не вижу ссылку вида .../share/ID", Toast.LENGTH_LONG).show(); return; }
            dlg.dismiss();
            importSharedChat(shareId);
        }));
        dlg.show();
    }

    private String extractShareId(String link) {
        if (link == null) return null;
        String s = link.trim();
        if (s.length() == 0) return null;
        Matcher m = Pattern.compile("/share/([A-Za-z0-9_-]+)").matcher(s);
        if (m.find()) return m.group(1);
        m = Pattern.compile("[?&]share_id=([A-Za-z0-9_-]+)").matcher(s);
        if (m.find()) return m.group(1);
        if (s.matches("[A-Za-z0-9_-]{6,64}")) return s;
        return null;
    }

    private void importSharedChat(final String shareId) {
        if (sending) { Toast.makeText(this, "Подожди, идёт ответ модели", Toast.LENGTH_SHORT).show(); return; }
        sending = true;
        sendBtn.setAlpha(0.35f);
        statusView.setText("Импортирую чат…");
        executor.execute(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(SHARE_API + shareId).openConnection();
                conn.setRequestMethod("GET");
                conn.setConnectTimeout(30000);
                conn.setReadTimeout(120000);
                conn.setRequestProperty("Accept", "application/json");
                conn.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Mobile Safari/537.36");
                int code = conn.getResponseCode();
                InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
                StringBuilder sb = new StringBuilder();
                if (is != null) {
                    try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = br.readLine()) != null) sb.append(line);
                    }
                }
                conn.disconnect();
                if (code != 200) throw new Exception("HTTP " + code);
                JSONObject root = new JSONObject(sb.toString());
                JSONObject data = root.optJSONObject("data");
                JSONObject biz = data != null ? data.optJSONObject("biz_data") : null;
                JSONArray msgs = biz != null ? biz.optJSONArray("messages") : null;
                if (msgs == null) throw new Exception("В ответе нет сообщений чата");
                List<String[]> toImport = new ArrayList<>();
                for (int i = 0; i < msgs.length(); i++) {
                    JSONObject m = msgs.optJSONObject(i);
                    if (m == null) continue;
                    String role = m.optString("role", "").toLowerCase(Locale.ROOT);
                    String dbRole = role.contains("user") ? "user" : (role.contains("assistant") ? "assistant" : null);
                    if (dbRole == null) continue;
                    JSONArray frags = m.optJSONArray("fragments");
                    if (frags == null) continue;
                    StringBuilder text = new StringBuilder();
                    for (int j = 0; j < frags.length(); j++) {
                        JSONObject f = frags.optJSONObject(j);
                        if (f == null) continue;
                        String type = f.optString("type", "");
                        if ("REQUEST".equals(type) || "RESPONSE".equals(type)) {
                            String c = f.optString("content", "");
                            if (c != null && c.length() > 0) {
                                if (text.length() > 0) text.append("\n\n");
                                text.append(c);
                            }
                        }
                    }
                    if (text.length() > 0) toImport.add(new String[]{dbRole, text.toString()});
                }
                if (toImport.isEmpty()) throw new Exception("Сообщений для импорта нет");
                long chatId = currentChatId;
                String firstUser = null;
                for (String[] m : toImport) if ("user".equals(m[0])) { firstUser = m[1]; break; }
                if (chatId <= 0 || getChat(chatId) == null) chatId = createChat(firstUser != null ? makeTitle(firstUser) : "Импорт DeepSeek");
                else if (countMessages(chatId) == 0 && firstUser != null) touchChat(chatId, makeTitle(firstUser));
                SQLiteDatabase wdb = db.getWritableDatabase();
                wdb.beginTransaction();
                try {
                    long now = System.currentTimeMillis();
                    for (String[] m : toImport) {
                        ContentValues v = new ContentValues();
                        v.put("chat_id", chatId); v.put("role", m[0]); v.put("content", m[1]); v.put("tokens", 0); v.put("created_at", now);
                        wdb.insert("messages", null, v);
                    }
                    ContentValues cu = new ContentValues();
                    cu.put("updated_at", now);
                    wdb.update("chats", cu, "_id=?", new String[]{String.valueOf(chatId)});
                    wdb.setTransactionSuccessful();
                } finally { wdb.endTransaction(); }
                final long finalChatId = chatId;
                final int count = toImport.size();
                main.post(() -> {
                    currentChatId = finalChatId;
                    sending = false;
                    sendBtn.setAlpha(1f);
                    loadHistory();
                    updateStatus();
                    refreshDrawerChats();
                    Toast.makeText(this, "Импортировано сообщений: " + count, Toast.LENGTH_LONG).show();
                });
            } catch (final Exception e) {
                main.post(() -> {
                    sending = false;
                    sendBtn.setAlpha(1f);
                    updateStatus();
                    Toast.makeText(this, "Не удалось импортировать: " + friendlyError(e), Toast.LENGTH_LONG).show();
                });
            }
        });
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(input.getWindowToken(), 0);
    }

    private ImageView iconView(int res, int tint, int sizeDp) {
        ImageView iv = new ImageView(this);
        iv.setImageResource(res);
        iv.setColorFilter(tint);
        iv.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return iv;
    }

    private void putIcon(TextView tv, int res, int tint) {
        try {
            Drawable d = getResources().getDrawable(res, getTheme()).mutate();
            d.setTint(tint);
            int sz = dp(19);
            d.setBounds(0, 0, sz, sz);
            tv.setCompoundDrawables(d, null, null, null);
            tv.setCompoundDrawablePadding(dp(10));
        } catch (Exception ignored) {}
    }

    private TextView label(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(MUTED);
        tv.setTextSize(12);
        tv.setPadding(0, dp(8), 0, dp(4));
        return tv;
    }

    private EditText field(String value, String hint) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(hint);
        et.setHintTextColor(HINT);
        et.setTextColor(TEXT);
        et.setTextSize(15);
        et.setBackground(rounded(BG, 10, BORDER, 1));
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        return et;
    }

    @Override
    public void onBackPressed() {
        if (voiceOverlay != null && voiceOverlay.getVisibility() == View.VISIBLE) { closeVoiceChat(); return; }
        if (drawerPanel != null && drawerPanel.getVisibility() == View.VISIBLE) { closeDrawer(); return; }
        super.onBackPressed();
    }

    @Override
    protected void onDestroy() {
        voiceChatActive = false;
        if (speechRecognizer != null) {
            try { speechRecognizer.cancel(); speechRecognizer.destroy(); } catch (Exception ignored) {}
            speechRecognizer = null;
        }
        super.onDestroy();
        executor.shutdownNow();
        if (db != null) db.close();
        if (tts != null) {
            try { tts.stop(); tts.shutdown(); } catch (Exception ignored) {}
        }
    }
}
