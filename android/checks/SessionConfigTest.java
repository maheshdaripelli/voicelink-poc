package com.voicelink.poc;

public class SessionConfigTest {
    private static void reject(String url, String role) {
        try {
            SessionConfig.endpoint(url, role);
            throw new AssertionError("Accepted invalid endpoint: " + url);
        } catch (IllegalArgumentException expected) {}
    }
    public static void main(String[] args) {
        if (!SessionConfig.endpoint(SessionConfig.DEFAULT_RELAY, SessionConfig.TX)
                .equals("wss://voicelink-poc-relay.onrender.com/ws/transmit"))
            throw new AssertionError("Wrong built-in transmitter endpoint");
        if (!SessionConfig.endpoint(SessionConfig.DEFAULT_RELAY, SessionConfig.RX)
                .equals("wss://voicelink-poc-relay.onrender.com/ws/receive"))
            throw new AssertionError("Wrong built-in receiver endpoint");
        if (!SessionConfig.endpoint("wss://voice.example.com/", "transmit")
                .equals("wss://voice.example.com/ws/transmit"))
            throw new AssertionError("Unexpected endpoint");
        if (!SessionConfig.endpoint("wss://voice.example.com:443", "receive")
                .equals("wss://voice.example.com:443/ws/receive"))
            throw new AssertionError("Unexpected receiver endpoint");
        reject("ws://voice.example.com", "receive");
        reject("http://voice.example.com", "receive");
        reject("wss://name:pass@voice.example.com", "receive");
        reject("wss://voice.example.com/other", "receive");
        reject("wss://voice.example.com?secret=abc", "receive");
        reject("wss://voice.example.com", "remote-start");
        if (SessionConfig.validToken("short") || !SessionConfig.validToken("x".repeat(40)))
            throw new AssertionError("Unexpected token validation");
        System.out.println("SessionConfig checks passed.");
    }
}
