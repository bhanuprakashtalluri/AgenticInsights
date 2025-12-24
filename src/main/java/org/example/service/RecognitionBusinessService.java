package org.example.service;

import org.example.model.Recognition;

public class RecognitionBusinessService {

    public int calculateAwardPoints(String typeName, String level, Integer requestedPoints) {
        if (typeName == null) return 0;
        if (typeName.equalsIgnoreCase("ecard")) return 0;
        if (typeName.equalsIgnoreCase("ecard_with_points")) {
            if (requestedPoints != null && (requestedPoints == 5 || requestedPoints == 10)) return requestedPoints;
            return 5; // default
        }
        if (typeName.equalsIgnoreCase("award")) {
            if (level == null) return 0;
            return switch (level.toLowerCase()) {
                case "bronze" -> 20;
                case "silver" -> 25;
                case "gold" -> 30;
                default -> 0;
            };
        }
        return 0;
    }

    public void applyStatusTransition(Recognition r, String newStatus, String reason) {
        if (newStatus == null) return;
        r.setApprovalStatus(newStatus);
        if (!"REJECTED".equalsIgnoreCase(newStatus)) {
            r.setRejectionReason(null);
        } else {
            r.setRejectionReason(reason);
        }
    }
}

