package org.example.service;

import org.example.model.Recognition;

import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

public final class RecognitionQueryService {
    private RecognitionQueryService() {}

    public static List<Recognition> filter(List<Recognition> src,
                                           Long recipientId,
                                           Long senderId,
                                           String role,
                                           String status,
                                           String category,
                                           Long managerId,
                                           Long unitId,
                                           Long typeId,
                                           Integer points) {
        if (src == null || src.isEmpty()) return List.of();
        List<Recognition> list = src;
        if (recipientId != null) list = list.stream().filter(r -> Objects.equals(r.getRecipientId(), recipientId)).toList();
        if (senderId != null) list = list.stream().filter(r -> Objects.equals(r.getSenderId(), senderId)).toList();
        if (role != null && !role.isBlank() && !role.equalsIgnoreCase("all")) {
            String roleNorm = role.trim().toLowerCase();
            list = list.stream().filter(r -> r.getRecipient() != null && r.getRecipient().getRole() != null && r.getRecipient().getRole().toLowerCase().contains(roleNorm)).toList();
        }
        if (status != null && !status.isBlank() && !status.equalsIgnoreCase("all")) {
            String s = status.trim().toUpperCase();
            list = list.stream().filter(r -> r.getApprovalStatus() != null && s.equals(r.getApprovalStatus().trim().toUpperCase())).toList();
        }
        if (category != null && !category.isBlank() && !category.equalsIgnoreCase("all")) {
            String c = category.trim().toLowerCase();
            list = list.stream().filter(r -> r.getCategory() != null && r.getCategory().toLowerCase().contains(c)).toList();
        }
        if (managerId != null) list = list.stream().filter(r -> r.getRecipient() != null && Objects.equals(r.getRecipient().getManagerId(), managerId)).toList();
        if (unitId != null) list = list.stream().filter(r -> r.getRecipient() != null && Objects.equals(r.getRecipient().getUnitId(), unitId)).toList();
        if (typeId != null) list = list.stream().filter(r -> r.getRecognitionType() != null && Objects.equals(r.getRecognitionType().getId(), typeId)).toList();
        if (points != null) list = list.stream().filter(r -> Objects.equals(r.getAwardPoints(), points)).toList();
        return list;
    }
}

