package org.example.service;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class ExtractionPipeline {
    private final LlmRecognitionService llmService;

    public ExtractionPipeline(LlmRecognitionService llmService) {
        this.llmService = llmService;
    }

    public Map<String, String> detectIntentAndObject(String message) {
        Map<String, String> seed = new HashMap<>();
        seed.put("rawText", message);
        Map<String, String> entities = llmService.extractQueryEntities(message, seed);
        entities.putIfAbsent("rawText", message);
        String intent = Optional.ofNullable(entities.get("intent")).orElse("help");
        entities.put("intent", intent);
        String obj = Optional.ofNullable(entities.get("object")).orElse("");
        String normalizedObject = switch (obj.toLowerCase()) {
            case "employee", "employees" -> "employees";
            case "recognition", "recognitions" -> "recognitions";
            case "recognition_type", "recognition_types" -> "recognition_types";
            default -> obj;
        };
        if (!normalizedObject.isBlank()) entities.put("object", normalizedObject);
        return entities;
    }

    public Map<String, String> extractDeterministicData(Map<String, String> entities) {
        String raw = Optional.ofNullable(entities.get("rawText")).orElse("");
        Matcher triplet = Pattern.compile("(?i)\\b(\\d{1,4})\\s*,\\s*([a-zA-Z. ']{2,})\\s*,\\s*(.+)").matcher(raw);
        if (triplet.find()) {
            entities.putIfAbsent("points", triplet.group(1).trim());
            entities.putIfAbsent("recipientName", triplet.group(2).trim().replaceAll("\\s+", " "));
            entities.putIfAbsent("message", triplet.group(3).trim());
        }
        Matcher toName = Pattern.compile("(?i)\\bto\\s+([a-zA-Z. ']{2,})\\b").matcher(raw);
        if (toName.find()) entities.putIfAbsent("recipientName", toName.group(1).trim().replaceAll("\\s+", " "));
        Matcher forMsg = Pattern.compile("(?i)\\bfor\\s+([^,.]+?)(?:$|[.])").matcher(raw);
        String lastFor = null; while (forMsg.find()) lastFor = forMsg.group(1).trim();
        if (lastFor != null && !lastFor.isBlank()) entities.putIfAbsent("message", lastFor);
        Matcher idP = Pattern.compile("(?i)\\bid\\s*(\\d{1,10})").matcher(raw);
        if (idP.find()) entities.putIfAbsent("id", idP.group(1));
        String lc = raw.toLowerCase();
        if (lc.contains("pending")) entities.putIfAbsent("status", "PENDING");
        if (lc.contains("approved")) entities.putIfAbsent("status", "APPROVED");
        if (lc.contains("rejected")) entities.putIfAbsent("status", "REJECTED");
        if (lc.contains("my team") || lc.contains("our team") || lc.contains(" the team")) entities.putIfAbsent("scope", "TEAM");
        if (lc.contains("unit ")) entities.putIfAbsent("scope", "UNIT");
        Matcher names = Pattern.compile("(?i)first\\s*name\\s*(?:is|:)\\s*([a-zA-Z]+).*last\\s*name\\s*(?:is|:)\\s*([a-zA-Z]+)").matcher(raw);
        if (names.find()) {
            entities.putIfAbsent("firstName", names.group(1).trim());
            entities.putIfAbsent("lastName", names.group(2).trim());
        }
        Matcher under = Pattern.compile("(?i)under\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+)?)").matcher(raw);
        if (under.find()) entities.putIfAbsent("managerName", under.group(1).trim());
        Matcher unit = Pattern.compile("(?i)\\bunit\\s*(\\d+)\\b").matcher(raw);
        if (unit.find()) entities.putIfAbsent("unitId", unit.group(1));
        Matcher jd = Pattern.compile("(\\d{2}/\\d{2}/\\d{4}(?:, \\d{2}:\\d{2}:\\d{2})?)").matcher(raw);
        if (jd.find()) entities.putIfAbsent("joiningDate", jd.group(1));
        if (entities.containsKey("recipient") && !entities.containsKey("recipientName")) {
            entities.put("recipientName", entities.get("recipient"));
        }
        return entities;
    }

    public void normalizeEntities(Map<String, String> entities) {
        String type = Optional.ofNullable(entities.get("type")).orElse("");
        String normType = switch (type.toLowerCase()) {
            case "award", "awards" -> "award";
            case "ecard", "ecards" -> "ecard";
            case "kudos" -> "kudos";
            default -> type;
        };
        if (!normType.isBlank()) entities.put("type", normType);
        String level = entities.getOrDefault("level", "");
        if (!level.isBlank()) entities.put("level", level.substring(0,1).toUpperCase() + level.substring(1).toLowerCase());
        if (entities.containsKey("recipientName") && !entities.containsKey("recipient")) {
            entities.put("recipient", entities.get("recipientName"));
        }
    }
}

