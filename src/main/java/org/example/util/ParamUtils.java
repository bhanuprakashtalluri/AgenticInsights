package org.example.util;

public final class ParamUtils {
    private ParamUtils() {}

    public static boolean isAll(Object param) {
        if (param == null) return false;
        if (param instanceof String) {
            String s = (String) param;
            return s.equalsIgnoreCase("all");
        }
        if (param instanceof Number) return false;
        return false;
    }

    public static String trimToNull(String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }

    public static Long parseLongOrNull(String s) {
        if (s == null) return null;
        try {
            return Long.parseLong(s.trim());
        } catch (Exception ex) {
            return null;
        }
    }

    public static Integer parseIntOrNull(String s) {
        if (s == null) return null;
        try {
            return Integer.parseInt(s.trim());
        } catch (Exception ex) {
            return null;
        }
    }
}
