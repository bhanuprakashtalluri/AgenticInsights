package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.NLPService;
import org.example.service.RecognitionQueryService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {
    private final NLPService nlp;
    private final ChatHistoryService history;
    private final RecognitionQueryService queryService;
    private final CreateRecognitionService createService;
    private final org.example.service.LlmRecognitionService llmService;

    public ChatbotController(NLPService nlp, ChatHistoryService history, RecognitionQueryService queryService, CreateRecognitionService createService, org.example.service.LlmRecognitionService llmService) {
        this.nlp = nlp; this.history = history; this.queryService = queryService; this.createService = createService; this.llmService = llmService;
    }

    public record ChatRequest(String message) {}
    public record ChatResponse(String reply, List<Map<String, Object>> items, Map<String, String> filters) {}

    @PostMapping("/message")
    public ResponseEntity<ChatResponse> message(@RequestBody ChatRequest req, Authentication auth) {
        String userEmail = (auth != null ? auth.getName() : "anonymous");
        history.append(userEmail, "user", req.message());

        // NLP parse the initial message to extract all possible entities
        Map<String, Object> parsed = nlp.parse(req.message());
        String intent = (String) parsed.getOrDefault("intent", "help");
        @SuppressWarnings("unchecked") Map<String, String> initialEntities = (Map<String, String>) parsed.getOrDefault("entities", Map.of());

        // Handle pending multi-turn create
        ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);
        if (pending != null) {
            org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), pending.entities, null);
            pending.entities.clear();
            pending.entities.putAll(result.fields);
            if (result.complete) {
                history.setPendingCreate(userEmail, null);
                String reply = createService.create(result.fields, auth);
                history.append(userEmail, "bot", reply);
                return ResponseEntity.ok(new ChatResponse(reply, List.of(), result.fields));
            }
            pending.awaiting = String.join(",", result.missing);
            history.setPendingCreate(userEmail, pending);
            history.append(userEmail, "bot", result.followupPrompt);
            return ResponseEntity.ok(new ChatResponse(result.followupPrompt, List.of(), result.fields));
        }

        if ("create".equals(intent)) {
            Map<String, String> entities = new HashMap<>(initialEntities);
            org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), entities, null);
            if (result.complete) {
                String reply = createService.create(result.fields, auth);
                history.append(userEmail, "bot", reply);
                return ResponseEntity.ok(new ChatResponse(reply, List.of(), result.fields));
            }
            ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
            pc.entities.putAll(result.fields);
            pc.awaiting = String.join(",", result.missing);
            history.setPendingCreate(userEmail, pc);
            history.append(userEmail, "bot", result.followupPrompt);
            return ResponseEntity.ok(new ChatResponse(result.followupPrompt, List.of(), result.fields));
        }

        ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
        history.append(userEmail, "bot", resp.reply());
        return ResponseEntity.ok(resp);
    }

    private ChatResponse handleIntent(String intent, Map<String, String> e, Authentication auth, String userEmail) {
        switch (intent) {
            case "show":
            case "search":
                return buildShowReply(e);
            case "approve":
                return new ChatResponse(approveReply(e, auth), List.of(), e);
            case "reject":
                return new ChatResponse(rejectReply(e, auth), List.of(), e);
            case "create":
                return new ChatResponse("Let's gather the details to create your recognition. Please describe it.", List.of(), e);
            default:
                return new ChatResponse("Hi! Try queries like: 'Show all pending recognitions', 'Show all recognitions from David', 'Approve recognition 123 with message \"Great work\"'.", List.of(), e);
        }
    }

    // Returns the first required field that is missing or empty, or null if all are present and non-empty
    private String firstNullOrEmptyField(Map<String, String> e) {
        List<String> requiredFields = getRequiredFieldsForType(e.get("type"));
        for (String field : requiredFields) {
            String val = e.get(field);
            if (val == null || val.trim().isEmpty()) {
                return field;
            }
        }
        return null;
    }

    // Returns the next required field that is missing or empty, or null if all are present and non-empty
    private String nextMissing(Map<String, String> entities) {
        List<String> requiredFields = getRequiredFieldsForType(entities.get("type"));
        for (String field : requiredFields) {
            String val = entities.get(field);
            if (val == null || val.trim().isEmpty()) {
                return field;
            }
        }
        return null;
    }

    // Returns the list of required fields based on the recognition type
    private List<String> getRequiredFieldsForType(String type) {
        List<String> ordered = new ArrayList<>();
        ordered.add("type");
        if (type == null) {
            return ordered;
        }
        String t = type.trim().toLowerCase(Locale.ROOT);
        if (t.equals("award")) {
            ordered.add("level");
        }
        ordered.add("category");
        ordered.add("points");
        ordered.add("recipient");
        return ordered;
    }

    private record Missing(boolean needType, boolean needLevel, boolean needCategory) {
        boolean hasMissing() { return needType || needLevel || needCategory; }
        String firstMissing() { return needType?"type": needLevel?"level": needCategory?"category": null; }
    }

    private Missing missingAttributes(Map<String, String> e) {
        // CreateRecognitionService now resolves from DB based on rawText. We probe minimally here by keywords
        String raw = e.getOrDefault("rawText", "").toLowerCase(Locale.ROOT);
        boolean hasType = raw.contains("award") || raw.contains("kudos") || raw.contains("ecard");
        boolean hasLevel = raw.contains("gold") || raw.contains("silver") || raw.contains("bronze");
        boolean hasCategory = false; // we let DB decide; initially treat as missing to ask followup
        return new Missing(!hasType, !hasLevel, !hasCategory);
    }

    private String promptFor(String field) {
        return switch (field) {
            case "type" -> "What type is this? (e.g., Award, Kudos, eCard)";
            case "level" -> "Which level? (e.g., Gold, Silver, Bronze)";
            case "category" -> "What category should we record? (e.g., Innovation, Leadership)";
            case "recipient" -> "Who should receive this recognition? Please specify recipient email or full name.";
            case "points" -> "How many points should this recognition have?";
            case "message" -> "What message would you like to include?";
            default -> "Please provide: " + field;
        };
    }

    private boolean needsRecipientClarification(String reply) {
        if (reply == null) return false;
        String lower = reply.toLowerCase(Locale.ROOT);
        return lower.contains("could not resolve recipient")
                || lower.contains("multiple recipients")
                || (lower.contains("recipient") && lower.contains("specify"));
    }

    private ChatResponse buildShowReply(Map<String, String> e) {
        StringBuilder sb = new StringBuilder("Showing recognitions");
        if (e.containsKey("status")) sb.append(" with status ").append(e.get("status"));
        if ("true".equals(e.get("senderSelf"))) sb.append(" from you");
        if ("true".equals(e.get("recipientSelf"))) sb.append(" for you");
        if (e.containsKey("senderEmail")) sb.append(" from ").append(e.get("senderEmail"));
        if (e.containsKey("recipientEmail")) sb.append(" of ").append(e.get("recipientEmail"));
        if (e.containsKey("senderName")) sb.append(" from ").append(e.get("senderName"));
        if (e.containsKey("recipientName")) sb.append(" of ").append(e.get("recipientName"));
        sb.append(". Results will include full details.");
        List<Map<String, Object>> items = queryService.search(e, org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication());
        return new ChatResponse(sb.toString(), items, e);
    }

    private String approveReply(Map<String, String> e, Authentication auth) {
        if (!e.containsKey("id")) return "Please specify recognition id to approve, e.g., 'Approve recognition 123'.";
        String id = e.get("id");
        String msg = e.getOrDefault("message", "");
        return "Attempting approval of recognition " + id + (msg.isEmpty()?"":" with message: " + msg);
    }

    private String rejectReply(Map<String, String> e, Authentication auth) {
        if (!e.containsKey("id")) return "Please specify recognition id to reject, e.g., 'Reject recognition 123'.";
        String id = e.get("id");
        String msg = e.getOrDefault("message", "");
        return "Attempting rejection of recognition " + id + (msg.isEmpty()?"":" with message: " + msg);
    }

    private void maybePopulateMessage(Map<String, String> entities, Map<String, String> parsedEntities, String rawText) {
        if (entities.containsKey("message") && entities.get("message") != null && !entities.get("message").trim().isEmpty()) {
            return;
        }
        if (parsedEntities != null) {
            String parsedMsg = parsedEntities.get("message");
            if (parsedMsg != null && !parsedMsg.trim().isEmpty()) {
                entities.put("message", parsedMsg.trim());
                return;
            }
        }
        String extracted = extractMessageFromText(rawText);
        if (extracted != null && !extracted.isEmpty()) {
            entities.put("message", extracted);
        }
    }

    private String extractMessageFromText(String text) {
        if (text == null) return null;
        Pattern pattern = Pattern.compile("(?i)(?:with message|message|msg|saying|say)\\s*[:=]?\\s*(\u201C[^\u201D]+\u201D|\"[^\"]+\"|[^\"]+)$");
        Matcher matcher = pattern.matcher(text.trim());
        if (!matcher.find()) {
            return null;
        }
        String candidate = matcher.group(1).trim();
        candidate = candidate.replaceAll("^[\"\u201C\u201D\']+|[\"\u201C\u201D\']+$", "").trim();
        return candidate;
    }
}
