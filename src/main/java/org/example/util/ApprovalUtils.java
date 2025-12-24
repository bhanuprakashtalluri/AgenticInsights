package org.example.util;

public final class ApprovalUtils {
    private ApprovalUtils() {}

    public static String extractReason(org.example.dto.ApprovalRequest body, String reasonParam) {
        if (body != null && body.reason != null && !body.reason.isBlank()) return body.reason;
        if (reasonParam != null && !reasonParam.isBlank()) return reasonParam;
        return null;
    }
}

