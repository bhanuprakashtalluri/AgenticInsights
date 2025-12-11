package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.NLPService;
import org.example.service.RecognitionQueryService;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {
    private final NLPService nlp;
    private final ChatHistoryService history;
    private final RecognitionQueryService queryService;
    private final CreateRecognitionService createService;

    public ChatbotController(NLPService nlp, ChatHistoryService history, RecognitionQueryService queryService, CreateRecognitionService createService) {
        this.nlp = nlp; this.history = history; this.queryService = queryService; this.createService = createService;
    }

    public record ChatRequest(String message) {}
    public record ChatResponse(String reply, List<Map<String, Object>> items, Map<String, String> filters) {}

    @PostMapping("/message")
    public ResponseEntity<ChatResponse> message(@RequestBody ChatRequest req, Authentication auth) {
        String userEmail = (auth != null ? auth.getName() : "anonymous");
        history.append(userEmail, "user", req.message());
        Map<String, Object> parsed = nlp.parse(req.message());
        String intent = (String) parsed.getOrDefault("intent", "help");
        @SuppressWarnings("unchecked") Map<String, String> entities = (Map<String, String>) parsed.getOrDefault("entities", Map.of());

        // Resolve self references
        if ("true".equals(entities.get("senderSelf"))) {
            entities.put("senderEmail", userEmail);
        }
        if ("true".equals(entities.get("recipientSelf"))) {
            entities.put("recipientEmail", userEmail);
        }

        ChatResponse resp = handleIntent(intent, entities, auth);
        history.append(userEmail, "bot", resp.reply());
        return ResponseEntity.ok(resp);
    }

    private ChatResponse handleIntent(String intent, Map<String, String> e, Authentication auth) {
        switch (intent) {
            case "show":
            case "search":
                return buildShowReply(e);
            case "approve":
                return new ChatResponse(approveReply(e, auth), List.of(), e);
            case "reject":
                return new ChatResponse(rejectReply(e, auth), List.of(), e);
            case "create":
                return new ChatResponse(createService.create(e, org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication()), List.of(), e);
            default:
                return new ChatResponse("Hi! Try queries like: 'Show all pending recognitions', 'Show all recognitions from David', 'Approve recognition 123 with message \"Great work\"'.", List.of(), e);
        }
    }

    private ChatResponse buildShowReply(Map<String, String> e) {
        StringBuilder sb = new StringBuilder("Showing recognitions");
        if (e.containsKey("status")) sb.append(" with status ").append(e.get("status"));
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
}
