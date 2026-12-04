package app.stillframe.android;

import java.net.URI;

final class FrameoQr {
    private FrameoQr() {}

    static String readFriendCode(String payload) {
        if (payload == null || payload.length() > 2048) return null;
        URI link;
        try {
            link = URI.create(payload.trim());
        } catch (IllegalArgumentException error) {
            return null;
        }
        if (!"https".equalsIgnoreCase(link.getScheme())
                || !"app.frameo.net".equalsIgnoreCase(link.getRawAuthority())
                || !"/pair".equals(link.getRawPath())
                || link.getRawFragment() == null) {
            return null;
        }

        // Frameo's pairing QR stores the friend code in the URL fragment.
        String code = null;
        for (String entry : link.getRawFragment().split("&")) {
            if (!entry.startsWith("code=")) continue;
            if (code != null) return null;
            code = entry.substring("code=".length());
            if (!isFriendCode(code)) return null;
        }
        return code;
    }

    static boolean isFriendCode(String value) {
        return value != null && value.matches("[0-9]{7,31}");
    }
}
