package app.stillframe.android;

import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class FrameoInvite {
    static final int MAX_LENGTH = 2048;
    private static final Pattern LINK = Pattern.compile("https?://[^\\s\\p{Z}<>\\[\\]()\"']+", Pattern.CASE_INSENSITIVE);
    private static final Pattern LABELLED_CODE = Pattern.compile(
            "\\b(?:friend|pairing|frameo) code(?:\\s+is)?\\s*[:=]?\\s*([0-9][0-9\\p{Zs}-]*)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern FRAMEO = Pattern.compile("\\bFrameo\\b", Pattern.CASE_INSENSITIVE);

    private FrameoInvite() {}

    static String readFriendCode(CharSequence shared) {
        if (shared == null || shared.length() > MAX_LENGTH) return null;
        String text = shared.toString().trim();
        String code = number(text);
        if (code != null) return code;

        Set<String> found = new HashSet<>();
        Matcher links = LINK.matcher(text);
        while (links.find()) {
            String link = links.group().replaceFirst("[.,;!?]+$", "");
            add(found, FrameoQr.readFriendCode(link));
        }
        Matcher labelled = LABELLED_CODE.matcher(text);
        while (labelled.find()) add(found, number(labelled.group(1)));
        if (FRAMEO.matcher(text).find()) {
            for (String line : text.split("\\R")) add(found, number(line));
        }
        return found.size() == 1 ? found.iterator().next() : null;
    }

    private static String number(String value) {
        String digits = value.replaceAll("[\\p{Zs}\\t-]", "");
        return FrameoQr.isFriendCode(digits) ? digits : null;
    }

    private static void add(Set<String> found, String code) {
        if (code != null) found.add(code);
    }
}
