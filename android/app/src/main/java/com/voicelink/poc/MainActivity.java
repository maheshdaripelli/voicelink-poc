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
import android.os.SystemClock;
import android.view.View;
import java.util.Locale;
import android.net.Uri;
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
    private PairingClient pairing;
    private long pairingGeneration;
    private String pairingCode = "";
    private String pairingMessage = "";
    private DeviceCredentials credentials;
    private CheckBox consent;
    private Button start, stop, forget, pair, approvalPage;
    private TextView status, detail, pairingLabel, credentialHint, timer, setupWarning;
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
        credentials = new DeviceCredentials(this);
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
        timer = label("00:00:00 / 08:00:00", 22, GREEN, true);
        timer.setVisibility(View.GONE);
        add(live, timer, 10);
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
        String initialRole = AudioSessionService.running ? AudioSessionService.activeRole : credentials.lastRole();
        roles.check(SessionConfig.RX.equals(initialRole) ? rx.getId() : tx.getId());
        add(config, roles, 8);
        pairingLabel = label("Device authorization", 15, INK, true);
        add(config, pairingLabel, 15);
        credentialHint = label("Pair this device once to authorize its role.", 13, MUTED, false);
        add(config, credentialHint, 6);
        pair = button("Pair this device", GREEN, Color.WHITE);
        add(config, pair, 7);
        approvalPage = button("Open owner approval page", Color.rgb(230, 235, 231), INK);
        add(config, approvalPage, 4);
        forget = button("Forget saved credential", Color.rgb(230, 235, 231), INK);
        add(config, forget, 4);
        setupWarning = label("", 13, MUTED, false);
        add(config, setupWarning, 4);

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
            credentials.setLastRole(selectedRole());
            consent.setChecked(false);
            pairingMessage = "";
            updateRoleLabels();
            updateSetup();
        });
        forget.setOnClickListener(v -> {
            if (AudioSessionService.running || SystemClock.elapsedRealtime() < pendingUntil) return;
            new android.app.AlertDialog.Builder(this)
                    .setTitle("Forget this device credential?")
                    .setMessage("You will need to pair this device again.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Forget", (dialog, which) -> {
                        if (AudioSessionService.running || SystemClock.elapsedRealtime() < pendingUntil) return;
                        if (!credentials.forget(selectedRole())) toast("Could not remove the saved credential.");
                        pairingMessage = "";
                        consent.setChecked(false);
                        updateSetup();
                    }).show();
        });
        pair.setOnClickListener(v -> {
            if (pairing != null) {
                cancelPairing();
                pairingMessage = "Pairing cancelled.";
                refresh();
            } else beginPairing();
        });
        approvalPage.setOnClickListener(v -> {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(PairingClient.APPROVAL_PAGE))); }
            catch (RuntimeException e) { toast("Open the owner approval page in a browser."); }
        });
        updateRoleLabels();
        start.setOnClickListener(v -> startSession());
        stop.setOnClickListener(v -> {
            stopService(new Intent(this, AudioSessionService.class));
            pendingUntil = 0;
            consent.setChecked(false);
        });
        refresh();
    }

    private String selectedRole() { return tx.isChecked() ? SessionConfig.TX : SessionConfig.RX; }

    private void updateRoleLabels() {
        boolean transmitting = tx.isChecked();
        pairingLabel.setText(transmitting ? "Transmitter authorization" : "Receiver authorization");
        start.setText(transmitting ? "Start sharing" : "Start listening");
        consent.setText(transmitting
                ? "Everyone present agrees to this live audio session of up to 8 hours."
                : "I am authorized to listen to this live audio session of up to 8 hours.");
    }

    private void updateSetup() {
        boolean saved = credentials.hasSaved(selectedRole());
        boolean waiting = pairing != null;
        pair.setVisibility(saved ? View.GONE : View.VISIBLE);
        pair.setText(waiting ? "Cancel pairing" : "Pair this device");
        forget.setVisibility(saved ? View.VISIBLE : View.GONE);
        approvalPage.setVisibility(waiting && !pairingCode.isEmpty() ? View.VISIBLE : View.GONE);
        credentialHint.setText(saved
                ? "Device authorized. Credentials are stored securely."
                : waiting ? (pairingCode.isEmpty() ? "Requesting a pairing code..."
                    : "Pairing code: " + pairingCode + "\nApprove this code on the owner page within five minutes.")
                : "Pair this device once to authorize its role. No access token needed in the app.");
        String warning = pairingMessage.isEmpty() ? AudioSessionService.credentialNotice : pairingMessage;
        setupWarning.setText(warning);
        setupWarning.setVisibility(warning.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void cancelPairing() {
        ++pairingGeneration;
        if (pairing != null) pairing.cancel();
        pairing = null;
        pairingCode = "";
    }

    private void beginPairing() {
        if (AudioSessionService.running || SystemClock.elapsedRealtime() < pendingUntil || pairing != null
                || credentials.hasSaved(selectedRole())) return;
        final String role = selectedRole();
        final long generation = ++pairingGeneration;
        pairingCode = "";
        pairingMessage = "";
        consent.setChecked(false);
        pairing = new PairingClient(role, new PairingClient.Events() {
            @Override public void code(String code) { handler.post(() -> {
                if (generation != pairingGeneration || pairing == null) return;
                pairingCode = code;
                refresh();
            }); }
            @Override public void approved(String approvedRole, String credential) { handler.post(() -> {
                if (generation != pairingGeneration || pairing == null) return;
                boolean saved = credentials.save(approvedRole, credential);
                cancelPairing();
                pairingMessage = saved ? "Device paired. Confirm consent to start a session."
                        : "Could not securely save the credential. Pair again.";
                consent.setChecked(false);
                refresh();
            }); }
            @Override public void failed(String message) { handler.post(() -> {
                if (generation != pairingGeneration || pairing == null) return;
                cancelPairing();
                pairingMessage = message;
                refresh();
            }); }
        });
        new Thread(pairing, "VoiceLinkPairing").start();
        refresh();
    }

    private void toast(String text) { Toast.makeText(this, text, Toast.LENGTH_LONG).show(); }

    private boolean notificationsAvailable() {
        NotificationManager nm = getSystemService(NotificationManager.class);
        return nm.areNotificationsEnabled() &&
                nm.getNotificationChannel(AudioSessionService.CHANNEL).getImportance() != NotificationManager.IMPORTANCE_NONE;
    }

    private void startSession() {
        if (AudioSessionService.running || SystemClock.elapsedRealtime() < pendingUntil) return;
        String role = selectedRole();
        if (pairing != null || !credentials.hasSaved(role)) { toast("Pair this device first."); return; }
        String key;
        try { key = credentials.load(role); }
        catch (java.security.GeneralSecurityException e) {
            toast("Saved authorization is unavailable. Forget and pair again.");
            return;
        }
        if (!SessionConfig.validToken(key)) { toast("Pair this device again."); return; }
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
                .putExtra("role", role).putExtra("token", key)
                .putExtra("remember", false).putExtra("consent", true);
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
        if (running && AudioSessionService.activeRole != null &&
                !AudioSessionService.activeRole.equals(selectedRole())) {
            roles.check(SessionConfig.RX.equals(AudioSessionService.activeRole) ? rx.getId() : tx.getId());
        }
        long since = AudioSessionService.liveSinceElapsed;
        String info = AudioSessionService.status;
        status.setText(running ? (since > 0 ? "Live session" : info.startsWith("Waiting") ? "Waiting for pairing" : "Connecting")
                : locked ? "Starting" : "Ready");
        detail.setText(info);
        timer.setVisibility(running && since > 0 ? View.VISIBLE : View.GONE);
        if (running && since > 0) {
            long elapsed = Math.max(0, Math.min(8 * 3600L, (SystemClock.elapsedRealtime() - since) / 1000));
            timer.setText(String.format(Locale.US, "%02d:%02d:%02d / 08:00:00",
                    elapsed / 3600, elapsed / 60 % 60, elapsed % 60));
        }
        boolean pairingNow = pairing != null;
        boolean authorized = credentials.hasSaved(selectedRole());
        tx.setEnabled(!locked && !pairingNow); rx.setEnabled(!locked && !pairingNow);
        pair.setEnabled(!locked); forget.setEnabled(!locked && !pairingNow);
        consent.setEnabled(!locked && !pairingNow && authorized);
        start.setEnabled(!locked && !pairingNow && authorized);
        stop.setEnabled(running);
        updateSetup();
        if (!running && previouslyRunning) consent.setChecked(false);
        previouslyRunning = running;
    }

    @Override protected void onResume() { super.onResume(); handler.post(ticker); }
    @Override protected void onDestroy() { cancelPairing(); super.onDestroy(); }
    @Override protected void onPause() { handler.removeCallbacks(ticker); super.onPause(); }
}
