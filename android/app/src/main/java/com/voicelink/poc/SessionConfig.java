package com.voicelink.poc;

import java.net.URI;

final class SessionConfig {
    static final String DEFAULT_RELAY = "wss://voicelink-poc-relay.onrender.com";
    static final String TX = "transmit";
    static final String RX = "receive";

    static String endpoint(String base, String role) {
        if (!TX.equals(role) && !RX.equals(role))
            throw new IllegalArgumentException("Select a role.");
        URI uri;
        try { uri = URI.create(base.trim()); }
        catch (RuntimeException e) { throw new IllegalArgumentException("Enter a valid wss:// relay address."); }
        if (!"wss".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null ||
                uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null ||
                !(uri.getPath().isEmpty() || "/".equals(uri.getPath()))) {
            throw new IllegalArgumentException("Use a secure relay address, e.g. wss://voice.example.com");
        }
        return "wss://" + uri.getRawAuthority() + "/ws/" + role;
    }

    static boolean validToken(String token) {
        return token != null && token.matches("[A-Za-z0-9_-]{32,128}");
    }
}
