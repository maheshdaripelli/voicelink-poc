package com.voicelink.poc;

import android.Manifest;
import android.app.Activity;
import android.app.NotificationManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.*;

public final class MainActivity extends Activity {
    private final int INK = Color.rgb(24, 45, 40);
    private final int MUTED = Color.rgb(91, 111, 103);
    private final int GREEN = Color.rgb(17, 107, 90);
    private final int BG = Color.rgb(243, 246, 244);
    private final Handler handler = new Handler(Looper.getMainLooper());
    private RadioGroup roles;
    private RadioButton tx, rx;
    private EditText server, token;
    private CheckBox consent;
    private Button start, stop;
    private TextView status, detail, accessLabel;
    private boolean previouslyRunning;
    private long pendingUntil = 0;
    private final Runnable ticker = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, 400); }
    };

    private int dp(float n) { return (int)(n * getResources().getDisplayMetrics().density + 0.5f); }

    private GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color); d.setCornerRadius(dp(radius));
        return d;
    }

    private TextView label(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s); t.setTextSize(sp); t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return t;
    }

    private void add(LinearLayout parent, android.view.View child, int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p.topMargin = dp(top); parent.addView(child, p);
    }

    private LinearLayout panel() {
        LinearLayout c = new LinearLayout(this);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setPadding(dp(18),dp(18),dp(18),dp(18));
        c.setBackground(rounded(Color.WHITE, 20));
        return c;
    }

    private EditText field(String hint, int type) {
        EditText t = new EditText(this);
        t.setTextSize(15); t.setTextColor(INK); t.setHintTextColor(MUTED);
        t.setSingleLine(true); t.setHint(hint); t.setInputType(type);
        t.setPadding(dp(13),dp(13),dp(13),dp(13));
        t.setBackground(rounded(BG, 10));
        // Never retain access tokens in saved activity state.
        t.setSaveEnabled(false);
        return t;
    }

    private Button button(String title, int background, int foreground) {
        Button b = new Button(this);
        b.setText(title); b.setAllCaps(false); b.setTextSize(16);
        b.setTextColor(foreground); b.setBackgroundTintList(ColorStateList.valueOf(background));
        b.setMinHeight(dp(53));
        return b;
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        AudioSessionService.createChannel(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(BG);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(22),dp(25),dp(22),dp(28));
        root.setGravity(Gravity.TOP);
        scroll.addView(root);
        setContentView(scroll);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars());
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return insets;
            });
        }

        add(root, label("VoiceLink", 32, INK, true), 0);
        add(root, label("Private live audio sharing", 16, MUTED, false), 4);

        LinearLayout live = panel();
        status = label("Ready", 22, GREEN, true);
        detail = label("Choose a role to begin a paired session.", 14, MUTED, false);
        add(live, status, 0); add(live, detail, 6);
        add(root, live, 22);

        LinearLayout config = panel();
        add(config, label("This device", 15, INK, true), 0);
        roles = new RadioGroup(this); roles.setOrientation(RadioGroup.HORIZONTAL);
        tx = new RadioButton(this); tx.setId(android.view.View.generateViewId());
        tx.setText("Transmit"); tx.setTextColor(INK);
        rx = new RadioButton(this); rx.setId(android.view.View.generateViewId());
        rx.setText("Receive"); rx.setTextColor(INK);
        roles.addView(tx, new RadioGroup.LayoutParams(0, -2, 1));
        roles.addView(rx, new RadioGroup.LayoutParams(0, -2, 1));
        roles.check(tx.getId());
        add(config, roles, 8);
        add(config, label("Relay address", 14, INK, true), 15);
        server = field("wss://voice.example.com", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        add(config, server, 7);
        accessLabel = label("Transmitter access token", 14, INK, true);
        add(config, accessLabel, 15);
        token = field("Enter private device token", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        add(config, token, 7);

        consent = new CheckBox(this);
        consent.setTextColor(INK); consent.setTextSize(14);
        consent.setText("Everyone present agrees to this live audio session of up to 8 hours.");
        consent.setSaveEnabled(false);
        add(config, consent, 14);
        add(root, config, 14);

        start = button("Start sharing", GREEN, Color.WHITE);
        stop = button("Stop session", Color.rgb(230, 235, 231), INK);
        add(root, start, 14); add(root, stop, 4);
        TextView note = label("One session lasts up to 8 hours after pairing. Stop anytime. Disconnect ends sharing. Audio is not recorded.", 13, MUTED, false);
        add(root, note, 12);

        roles.setOnCheckedChangeListener((group, id) -> {
            boolean transmitting = id == tx.getId();
            accessLabel.setText(transmitting ? "Transmitter access token" : "Receiver access token");
            start.setText(transmitting ? "Start sharing" : "Start listening");
            consent.setText(transmitting
                    ? "Everyone present agrees to this live audio session of up to 8 hours."
                    : "I am authorized to listen to this live audio session of up to 8 hours.");
            consent.setChecked(false);
            token.setText("");
        });
        start.setOnClickListener(v -> startSession());
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, AudioSessionService.class));
            pendingUntil = 0;
            consent.setChecked(false);
        });
        refresh();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private boolean notificationsAvailable() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        return nm.areNotificationsEnabled() &&
                nm.getNotificationChannel(AudioSessionService.CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private void startSession() {
        if (AudioSessionService.running) return;
        String role = tx.isChecked() ? SessionConfig.TX : SessionConfig.RX;
        String base = server.getText().toString().trim();
        String key = token.getText().toString().trim();
        try { SessionConfig.endpoint(base, role); }
        catch (IllegalArgumentException e) { toast(e.getMessage()); return; }
        if (!SessionConfig.validToken(key)) { toast("Enter the assigned private token."); return; }
        if (!consent.isChecked()) { toast("Confirm consent before starting."); return; }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 1);
            toast("Allow notifications, then tap Start again.");
            return;
        }
        if (!notificationsAvailable()) { toast("Enable VoiceLink notifications before starting."); return; }
        if (SessionConfig.TX.equals(role) && checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, 2);
            toast("Allow microphone access, then tap Start again.");
            return;
        }
        Intent i = new Intent(this, AudioSessionService.class)
                .setAction(AudioSessionService.START)
                .putExtra("base", base).putExtra("role", role).putExtra("token", key)
                .putExtra("consent", true);
        try {
            startForegroundService(i);
            pendingUntil = android.os.SystemClock.elapsedRealtime() + 1500;
            consent.setChecked(false);
            refresh();
        } catch (RuntimeException e) { toast("Could not start. Keep the app open and try again."); }
    }

    private void refresh() {
        boolean running = AudioSessionService.running;
        boolean locked = running || android.os.SystemClock.elapsedRealtime() < pendingUntil;
        status.setText(running ? "Session active" : locked ? "Starting" : "Ready");
        detail.setText(AudioSessionService.status);
        tx.setEnabled(!locked); rx.setEnabled(!locked);
        server.setEnabled(!locked); token.setEnabled(!locked);
        consent.setEnabled(!locked); start.setEnabled(!locked);
        stop.setEnabled(running);
        if (!running && previouslyRunning) consent.setChecked(false);
        previouslyRunning = running;
    }

    @Override protected void onResume() { super.onResume(); handler.post(ticker); }
    @Override protected void onPause() { handler.removeCallbacks(ticker); super.onPause(); }
}
