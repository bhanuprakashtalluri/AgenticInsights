package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.NLPService;
import org.example.service.RecognitionApprovalService;
import org.example.service.RecognitionQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {
    private static final Logger log = LoggerFactory.getLogger(ChatbotController.class);

    private final NLPService nlp;
    private final ChatHistoryService history;
    private final RecognitionQueryService queryService;
    private final CreateRecognitionService createService;
    private final org.example.service.LlmRecognitionService llmService;
    private final RecognitionApprovalService approvalService;

    public ChatbotController(NLPService nlp, ChatHistoryService history, RecognitionQueryService queryService, CreateRecognitionService createService, org.example.service.LlmRecognitionService llmService, RecognitionApprovalService approvalService) {
        this.nlp = nlp; this.history = history; this.queryService = queryService; this.createService = createService; this.llmService = llmService; this.approvalService = approvalService;
    }

    public record ChatRequest(String message) {}
    public record ChatResponse(String reply, List<Map<String, Object>> items, Map<String, String> filters) {}

    @GetMapping("/history")
    public ResponseEntity<List<ChatHistoryService.Message>> history(Authentication auth) {
        String userEmail = (auth != null ? auth.getName() : "anonymous");
        return ResponseEntity.ok(history.history(userEmail));
    }

    @PostMapping("/message")
    public ResponseEntity<ChatResponse> message(@RequestBody ChatRequest req, Authentication auth) {
        try {
            String userEmail = (auth != null ? auth.getName() : "anonymous");
            history.append(userEmail, "user", req.message());

            Map<String, Object> parsed = nlp.parse(req.message());
            String intent = (String) parsed.getOrDefault("intent", "help");
            @SuppressWarnings("unchecked") Map<String, String> initialEntities = (Map<String, String>) parsed.getOrDefault("entities", Map.of());
            initialEntities.putIfAbsent("rawText", req.message());
            if (initialEntities.containsKey("recipient") && !initialEntities.containsKey("recipientName")) {
                initialEntities.put("recipientName", initialEntities.get("recipient"));
            }

            ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);

            // If user explicitly issues approve/reject while a create is pending, cancel the pending flow and handle approval.
            if (pending != null && ("approve".equalsIgnoreCase(intent) || "reject".equalsIgnoreCase(intent))) {
                history.setPendingCreate(userEmail, null);
                ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
                history.append(userEmail, "bot", resp.reply());
                return ResponseEntity.ok(resp);
            }

            if (pending != null) {
                try {
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), pending.entities, null);
                    // normalize recipient
                    if (result.fields.containsKey("recipient") && !result.fields.containsKey("recipientName")) {
                        result.fields.put("recipientName", result.fields.get("recipient"));
                    }
                    result.fields.putIfAbsent("rawText", req.message());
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
                } catch (Exception ex) {
                    String msg = "I had trouble contacting the AI service. Please try again in a moment.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), pending.entities));
                }
            }

            if ("create".equals(intent)) {
                Map<String, String> entities = new HashMap<>(initialEntities);
                try {
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), entities, null);
                    if (result.fields.containsKey("recipient") && !result.fields.containsKey("recipientName")) {
                        result.fields.put("recipientName", result.fields.get("recipient"));
                    }
                    result.fields.putIfAbsent("rawText", req.message());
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
                } catch (Exception ex) {
                    String msg = "I had trouble contacting the AI service. Please try again in a moment.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
            }

            ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
            history.append(userEmail, "bot", resp.reply());
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            log.warn("/api/chatbot/message failed: {}", e.getMessage());
            // Ensure we always return 200 with a friendly message so the UI doesn't fall back to a generic error
            return ResponseEntity.ok(new ChatResponse("Sorry, I couldn't process that right now. Please try again.", List.of(), Map.of()));
        }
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
        // Points are derived for awards
        if (!t.equals("award")) {
            ordered.add("points");
        }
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
        // Include human-friendly scope description
        String scope = e.get("scope");
        if (scope != null) {
            if ("TEAM".equalsIgnoreCase(scope)) sb.append(" of your team");
            else if ("UNIT".equalsIgnoreCase(scope)) sb.append(" of your unit");
        }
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
        if (!e.containsKey("id")) {
            // fallback: any number in rawText
            String raw = e.getOrDefault("rawText", "");
            Matcher m = Pattern.compile("\\b(\\d{1,10})\\b").matcher(raw);
            if (m.find()) e.put("id", m.group(1));
        }
        if (!e.containsKey("id")) return "Please specify recognition id to approve, e.g., 'Approve recognition 123'.";
        try {
            Long id = Long.parseLong(e.get("id"));
            String result = approvalService.approveById(id);
            return result;
        } catch (NumberFormatException ex) {
            return "The provided id is not a valid number.";
        }
    }

    private String rejectReply(Map<String, String> e, Authentication auth) {
        if (!e.containsKey("id")) {
            String raw = e.getOrDefault("rawText", "");
            Matcher m = Pattern.compile("\\b(\\d{1,10})\\b").matcher(raw);
            if (m.find()) e.put("id", m.group(1));
        }
        if (!e.containsKey("id")) return "Please specify recognition id to reject, e.g., 'Reject recognition 123'.";
        String reason = e.getOrDefault("message", "").trim();
        if (reason.isEmpty()) reason = "Rejected via chatbot";
        try {
            Long id = Long.parseLong(e.get("id"));
            String result = approvalService.rejectById(id, reason);
            return result;
        } catch (NumberFormatException ex) {
            return "The provided id is not a valid number.";
        }
    }
}
