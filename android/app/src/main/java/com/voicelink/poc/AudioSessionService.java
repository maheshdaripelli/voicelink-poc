package com.voicelink.poc;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;
import okio.ByteString;

public final class AudioSessionService extends Service {
    static final String CHANNEL = "live_audio";
    static final String START = "com.voicelink.START";
    static final String STOP = "com.voicelink.STOP";
    static volatile boolean running = false;
    static volatile String activeRole = null;
    static volatile long liveSinceElapsed = 0;
    static volatile String credentialNotice = "";
    static volatile String status = "Choose a role to begin a paired session.";
    private static final int ID = 11;
    private static final int RATE = 16000;
    private static final int FRAME = 640;
    private static final long LIMIT_MS = 8 * 60 * 60 * 1000L;
    private static final long PAIRING_LIMIT_MS = 5 * 60 * 1000L;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Object mediaLock = new Object();
    private final ArrayBlockingQueue<byte[]> audioQueue = new ArrayBlockingQueue<>(10);
    private volatile boolean active;
    private boolean mediaStarted;
    private boolean transmitter;
    private boolean foreground;
    private long sharingStartedAt;
    private String pendingRole, pendingToken;
    private boolean rememberCredential;
    private AudioRecord record;
    private AudioTrack track;
    private PowerManager.WakeLock wakeLock;
    private volatile WebSocket socket;
    private Thread audioThread;
    private OkHttpClient client;
    private final Runnable timeout = () -> finish("Session ended after 8 hours.");
    private final Runnable pairingTimeout = () -> finish("Pairing expired. Start a new session locally.");
    private final Runnable checkNotification = new Runnable() {
        @Override public void run() {
            if (!active) return;
            NotificationManager nm = getSystemService(NotificationManager.class);
            NotificationChannel c = nm.getNotificationChannel(CHANNEL);
            if (!nm.areNotificationsEnabled() || c == null ||
                    c.getImportance() == NotificationManager.IMPORTANCE_NONE) {
                finish("Session stopped: notifications were disabled.");
                return;
            }
            main.postDelayed(this, 1000);
        }
    };

    static void createChannel(Context context) {
        NotificationChannel channel = new NotificationChannel(CHANNEL, "Live audio sharing",
                NotificationManager.IMPORTANCE_LOW);
        channel.setDescription("Shows an active audio session and an immediate stop control.");
        context.getSystemService(NotificationManager.class).createNotificationChannel(channel);
    }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) {
            finish("Session stopped.");
            return START_NOT_STICKY;
        }
        if (active) return START_NOT_STICKY;
        if (intent == null || !START.equals(intent.getAction()) || !intent.getBooleanExtra("consent", false)) {
            finish("A new session requires local confirmation.");
            return START_NOT_STICKY;
        }
        try {
            String role = intent.getStringExtra("role");
            String token = intent.getStringExtra("token");
            String endpoint = SessionConfig.endpoint(SessionConfig.DEFAULT_RELAY, role);
            if (!SessionConfig.validToken(token)) throw new IllegalArgumentException("Invalid token.");
            transmitter = SessionConfig.TX.equals(role);
            pendingRole = role;
            pendingToken = token;
            rememberCredential = intent.getBooleanExtra("remember", false);
            credentialNotice = "";
            liveSinceElapsed = 0;
            createChannel(this);
            NotificationManager nm = getSystemService(NotificationManager.class);
            if (!nm.areNotificationsEnabled() ||
                    nm.getNotificationChannel(CHANNEL).getImportance() == NotificationManager.IMPORTANCE_NONE) {
                throw new IllegalStateException("Enable notifications before starting.");
            }
            if (transmitter && checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED)
                throw new SecurityException("Microphone permission is required.");
            mediaStarted = false;
            sharingStartedAt = 0;
            status = transmitter ? "Connecting. Microphone not active." : "Connecting to relay.";
            Notification n = notification(status);
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(ID, n, transmitter ? ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                        : ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(ID, n);
            }
            foreground = true;
            active = true;
            activeRole = role;
            running = true;
            PowerManager pm = getSystemService(PowerManager.class);
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "VoiceLink:UserSession");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(PAIRING_LIMIT_MS);
            main.postDelayed(pairingTimeout, PAIRING_LIMIT_MS);
            main.post(checkNotification);
            client = new OkHttpClient.Builder()
                    .connectTimeout(15, TimeUnit.SECONDS)
                    .readTimeout(0, TimeUnit.MILLISECONDS)
                    .pingInterval(10, TimeUnit.SECONDS)
                    .retryOnConnectionFailure(false)
                    .followRedirects(false)
                    .followSslRedirects(false)
                    .build();
            Request request = new Request.Builder().url(endpoint)
                    .header("Authorization", "Bearer " + token).build();
            socket = client.newWebSocket(request, new Listener());
        } catch (RuntimeException e) {
            finish("Could not start. Check address, permissions and notifications.");
        }
        return START_NOT_STICKY;
    }

    // Start the bounded session timer only when this locally initiated session is paired.
    private void beginMediaSession() {
        main.removeCallbacks(pairingTimeout);
        if (wakeLock != null) {
            if (wakeLock.isHeld()) wakeLock.release();
            wakeLock.acquire(LIMIT_MS);
        }
        sharingStartedAt = System.currentTimeMillis();
        liveSinceElapsed = android.os.SystemClock.elapsedRealtime();
        main.postDelayed(timeout, LIMIT_MS);
    }

    private Notification notification(String text) {
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1,
                new Intent(this, AudioSessionService.class).setAction(STOP),
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                .setContentTitle(transmitter ? "VoiceLink • Microphone sharing" : "VoiceLink • Listening")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setContentIntent(open)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(sharingStartedAt > 0)
                .setWhen(sharingStartedAt > 0 ? sharingStartedAt : System.currentTimeMillis())
                .setUsesChronometer(sharingStartedAt > 0)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(new Notification.Action.Builder(null, "Stop", stop).build())
                .build();
    }

    private void update(String text) {
        if (!active) return;
        status = text;
        getSystemService(NotificationManager.class).notify(ID, notification(text));
    }

    private void fail(String text) { main.post(() -> { if (active) finish(text); }); }

    // A valid "ready" or "waiting" is received only after role-specific authentication.
    private void rememberAcceptedCredential() {
        if (pendingToken == null) return;
        if (rememberCredential && !new DeviceCredentials(this).save(pendingRole, pendingToken))
            credentialNotice = "Could not securely save setup. Enter the token next time.";
        pendingToken = null;
    }

    private final class Listener extends WebSocketListener {
        @Override public void onMessage(WebSocket ws, String text) {
            main.post(() -> {
                if (!active) return;
                if (transmitter && "ready".equals(text) && !mediaStarted) {
                    rememberAcceptedCredential();
                    mediaStarted = true;
                    beginMediaSession();
                    update("Live audio sharing • microphone active • up to 8 hours");
                    audioThread = new Thread(() -> capture(ws), "VoiceLinkCapture");
                    audioThread.start();
                } else if (!transmitter && "waiting".equals(text)) {
                    rememberAcceptedCredential();
                    update("Waiting for the transmitter to start.");
                } else if ("ended".equals(text)) {
                    finish("Session ended. Start a new session to connect again.");
                } else {
                    finish("Unexpected relay response.");
                }
            });
        }

        @Override public void onMessage(WebSocket ws, ByteString bytes) {
            if (!active) return;
            if (transmitter || bytes.size() != FRAME) {
                fail("Unexpected audio frame.");
                return;
            }
            byte[] frame = bytes.toByteArray();
            if (!audioQueue.offer(frame)) {
                audioQueue.poll();
                audioQueue.offer(frame);
            }
            main.post(() -> {
                if (!active || mediaStarted) return;
                mediaStarted = true;
                beginMediaSession();
                update("Playing live audio • up to 8 hours.");
                audioThread = new Thread(AudioSessionService.this::play, "VoiceLinkPlayback");
                audioThread.start();
            });
        }

        @Override public void onClosing(WebSocket ws, int code, String reason) {
            ws.close(1000, null);
            fail("Session ended. Start a new session to connect again.");
        }
        @Override public void onClosed(WebSocket ws, int code, String reason) {
            fail("Session ended. Start a new session to connect again.");
        }
        @Override public void onFailure(WebSocket ws, Throwable t, Response response) {
            String message = response != null && response.code() == 403
                    ? (transmitter ? "Pairing rejected. Start the receiver first, or forget and pair this device again."
                    : "Pairing rejected. Pair this device again if expired; ensure no other session is active.")
                    : "Connection lost or unavailable. Session stopped.";
            if (response != null) response.close();
            fail(message);
        }
    }

    private void capture(WebSocket ws) {
        AudioRecord local = null;
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IllegalStateException("Unsupported audio format");
            AudioFormat format = new AudioFormat.Builder().setSampleRate(RATE)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build();
            // Recheck at the point of capture: permission may change after pairing.
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                fail("Microphone permission is unavailable. Session stopped.");
                return;
            }
            local = new AudioRecord.Builder().setAudioSource(MediaRecorder.AudioSource.MIC)
                    .setAudioFormat(format).setBufferSizeInBytes(Math.max(minimum, FRAME * 4)).build();
            synchronized (mediaLock) {
                if (!active) return;
                if (local.getState() != AudioRecord.STATE_INITIALIZED) throw new IllegalStateException();
                record = local;
                record.startRecording();
                if (record.getRecordingState() != AudioRecord.RECORDSTATE_RECORDING) throw new IllegalStateException();
            }
            byte[] buf = new byte[FRAME];
            while (active) {
                int offset = 0;
                while (active && offset < FRAME) {
                    int n = local.read(buf, offset, FRAME - offset, AudioRecord.READ_BLOCKING);
                    if (n <= 0) throw new IllegalStateException("Capture interrupted");
                    offset += n;
                }
                if (!active) break;
                // Fail closed instead of building up a delayed audio recording.
                if (ws.queueSize() > FRAME * 10L || !ws.send(ByteString.of(buf, 0, FRAME)))
                    throw new IllegalStateException("Connection could not keep up");
            }
        } catch (SecurityException e) {
            fail("Microphone permission is unavailable. Session stopped.");
        } catch (RuntimeException e) {
            fail("Microphone or connection interrupted. Session stopped.");
        } finally {
            synchronized (mediaLock) {
                if (record == local) record = null;
                if (local != null) {
                    try { local.stop(); } catch (RuntimeException ignored) {}
                    local.release();
                }
            }
        }
    }

    private void play() {
        AudioTrack local = null;
        try {
            android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_AUDIO);
            int minimum = AudioTrack.getMinBufferSize(RATE, AudioFormat.CHANNEL_OUT_MONO,
                    AudioFormat.ENCODING_PCM_16BIT);
            if (minimum <= 0) throw new IllegalStateException();
            local = new AudioTrack.Builder()
                    .setAudioAttributes(new AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
                    .setBufferSizeInBytes(Math.max(minimum, FRAME * 4))
                    .setTransferMode(AudioTrack.MODE_STREAM).build();
            synchronized (mediaLock) {
                if (!active) return;
                if (local.getState() != AudioTrack.STATE_INITIALIZED) throw new IllegalStateException();
                track = local;
                local.play();
            }
            while (active) {
                byte[] frame = audioQueue.poll(250, TimeUnit.MILLISECONDS);
                if (frame == null) continue;
                int offset = 0;
                while (active && offset < frame.length) {
                    int n = local.write(frame, offset, frame.length - offset, AudioTrack.WRITE_BLOCKING);
                    if (n <= 0) throw new IllegalStateException();
                    offset += n;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            if (active) fail("Playback interrupted.");
        } catch (RuntimeException e) {
            fail("Audio playback interrupted. Session stopped.");
        } finally {
            synchronized (mediaLock) {
                if (track == local) track = null;
                if (local != null) {
                    try { local.stop(); } catch (RuntimeException ignored) {}
                    local.release();
                }
            }
        }
    }

    private void cleanup() {
        active = false;
        main.removeCallbacks(timeout);
        main.removeCallbacks(pairingTimeout);
        main.removeCallbacks(checkNotification);
        if (socket != null) { socket.cancel(); socket = null; }
        synchronized (mediaLock) {
            if (record != null) {
                try { record.stop(); } catch (RuntimeException ignored) {}
            }
            if (track != null) {
                try { track.pause(); track.flush(); } catch (RuntimeException ignored) {}
            }
        }
        if (audioThread != null) audioThread.interrupt();
        audioQueue.clear();
        if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
        if (client != null) {
            client.dispatcher().cancelAll();
            client.connectionPool().evictAll();
            client.dispatcher().executorService().shutdown();
        }
        if (foreground) { stopForeground(STOP_FOREGROUND_REMOVE); foreground = false; }
        pendingToken = null;
        liveSinceElapsed = 0;
        activeRole = null;
        running = false;
    }

    private void finish(String message) {
        status = message;
        cleanup();
        stopSelf();
    }

    @Override public void onDestroy() {
        if (active) status = "Session stopped.";
        cleanup();
        super.onDestroy();
    }
}
