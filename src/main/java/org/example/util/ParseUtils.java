package org.example.util;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class ParseUtils {
    private ParseUtils() {}

    public static Map<String, String> extractApprovalFields(String rawText) {
        Map<String, String> out = new HashMap<>();
        if (rawText == null) return out;
        Matcher mId = Pattern.compile("(?i)\\bid\\s*(\\d{1,10})").matcher(rawText);
        if (mId.find()) {
            out.put("id", mId.group(1));
        } else {
            Matcher bare = Pattern.compile("\\b(\\d{1,10})\\b").matcher(rawText);
            if (bare.find()) out.put("id", bare.group(1));
        }
        Matcher mReason = Pattern.compile("(?i)\\b(?:because|due to|reason\\s*:?)\\s+(.+)$").matcher(rawText);
        if (mReason.find()) out.put("reason", mReason.group(1).trim());
        return out;
    }

    public static String parseUnitId(String raw) {
        if (raw == null) return null;
        Matcher m = Pattern.compile("(?i)\\bunit\\s*(\\d+)\\b").matcher(raw);
        return m.find() ? m.group(1) : null;
    }

    public static String parseManagerName(String raw) {
        if (raw == null) return null;
        Matcher m = Pattern.compile("(?i)under\\s+([A-Za-z]+(?:\\s+[A-Za-z]+)?)").matcher(raw);
        return m.find() ? m.group(1).trim() : null;
    }
}

