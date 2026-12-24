package com.voicelink.poc;

import android.os.SystemClock;
import org.json.JSONObject;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;

/** Explicit, owner-approved enrollment. No microphone or audio permissions are used. */
final class PairingClient implements Runnable {
    interface Events {
        void code(String code);
        void approved(String role, String credential);
        void failed(String message);
    }
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    static final String APPROVAL_PAGE = "https://voicelink-poc-relay.onrender.com/pairing";
    private static final String BASE = APPROVAL_PAGE + "/";
    private final String role;
    private final Events events;
    private volatile boolean cancelled;
    private volatile Call current;
    private final OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS)
            .callTimeout(35, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false).build();

    PairingClient(String role, Events events) {
        this.role = role;
        this.events = events;
    }

    private JSONObject post(String path, JSONObject json) throws Exception {
        if (cancelled) throw new IOException("Cancelled");
        Call call = client.newCall(new Request.Builder().url(BASE + path)
                .post(RequestBody.create(json.toString(), JSON)).build());
        current = call;
        if (cancelled) call.cancel();
        try (Response result = call.execute()) {
            if (!result.isSuccessful() || result.body() == null) {
                if (result.code() == 404) throw new IOException("Pairing expired or the relay is not ready. Try again.");
                throw new IOException("Pairing unavailable. Try again.");
            }
            if (result.body().contentLength() > 4096) throw new IOException("Unexpected relay response.");
            return new JSONObject(result.body().string());
        } finally {
            current = null;
        }
    }

    void cancel() {
        cancelled = true;
        Call call = current;
        if (call != null) call.cancel();
    }

    @Override public void run() {
        try {
            JSONObject issued = post("request", new JSONObject().put("role", role));
            String code = issued.getString("code");
            String secret = issued.getString("secret");
            if (!code.matches("[23456789ABCDEFGHJKLMNPQRSTUVWXYZ]{8}") || !SessionConfig.validToken(secret))
                throw new IOException("Unexpected relay response.");
            long deadline = SystemClock.elapsedRealtime() + Math.min(300, issued.getInt("expires_in")) * 1000L;
            if (cancelled) return;
            events.code(code);
            JSONObject payload = new JSONObject().put("code", code).put("secret", secret);
            while (!cancelled && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(2500);
                if (cancelled) return;
                JSONObject result = post("poll", payload);
                if ("approved".equals(result.getString("status"))) {
                    String approvedRole = result.getString("role");
                    String credential = result.getString("credential");
                    if (!role.equals(approvedRole) || !SessionConfig.validToken(credential) || !credential.startsWith("v3_"))
                        throw new IOException("Unexpected relay credential.");
                    if (!cancelled) events.approved(role, credential);
                    return;
                }
                if (!"pending".equals(result.getString("status"))) throw new IOException("Unexpected relay response.");
            }
            if (!cancelled) events.failed("Pairing expired. Tap Pair this device to try again.");
        } catch (Exception e) {
            if (!cancelled) events.failed("Pairing could not finish. Check your connection and try again.");
        } finally {
            client.dispatcher().executorService().shutdown();
            client.connectionPool().evictAll();
        }
    }
}
