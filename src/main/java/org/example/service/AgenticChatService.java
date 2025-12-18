package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;

/**
 * Orchestrates LLM "tools" (OpenAI function-calling) to execute CRUD operations
 * by calling existing application services. Guarded by springai.chatbot.agentic.enabled.
 */
@Service
public class AgenticChatService {
    private static final Logger log = LoggerFactory.getLogger(AgenticChatService.class);

    private final RecognitionQueryService queryService;
    private final CreateRecognitionService createService;
    private final RecognitionApprovalService approvalService;

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestClient restClient = RestClient.create();

    @Value("${springai.chatbot.agentic.enabled:false}")
    private boolean enabled;

    @Value("${spring.ai.openai.base-url:https://api.groq.com/openai}")
    private String openAiBaseUrl;

    @Value("${spring.ai.openai.api-key:}")
    private String openAiApiKey;

    @Value("${spring.ai.openai.chat.options.model:}")
    private String openAiModel;

    public AgenticChatService(RecognitionQueryService queryService,
                              CreateRecognitionService createService,
                              RecognitionApprovalService approvalService) {
        this.queryService = queryService;
        this.createService = createService;
        this.approvalService = approvalService;
    }

    public boolean isEnabled() { return enabled; }

    public static class AgentResult {
        public final String reply;
        public final List<Map<String, Object>> items;
        public final Map<String, String> filters;
        public final boolean handled;
        public AgentResult(String reply, List<Map<String, Object>> items, Map<String, String> filters, boolean handled) {
            this.reply = reply; this.items = items; this.filters = filters; this.handled = handled;
        }
    }

    public Optional<AgentResult> tryRoute(String userInput, Authentication auth) {
        if (!enabled) return Optional.empty();
        try {
            String url = buildChatUrl();
            Map<String, Object> body = new HashMap<>();
            body.put("model", openAiModel);
            body.put("temperature", 0.1);
            body.put("messages", List.of(
                    Map.of("role", "system", "content", systemPrompt()),
                    Map.of("role", "user", "content", userInput)
            ));
            body.put("tools", tools());
            body.put("tool_choice", "auto");

            String response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + openAiApiKey)
                    .body(body)
                    .retrieve()
                    .body(String.class);

            if (response == null || response.isBlank()) return Optional.empty();
            JsonNode root = objectMapper.readTree(response);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) return Optional.empty();
            JsonNode msg = choices.get(0).path("message");
            JsonNode toolCalls = msg.path("tool_calls");
            if (!toolCalls.isArray() || toolCalls.isEmpty()) {
                // No tool call; not handled here
                return Optional.empty();
            }
            // Execute first tool call only (keep it simple to start)
            JsonNode call = toolCalls.get(0);
            String name = call.path("function").path("name").asText("");
            String argsRaw = call.path("function").path("arguments").asText("{}");
            Map<String, Object> args = objectMapper.readValue(argsRaw, Map.class);
            return Optional.of(executeTool(name, args, auth));
        } catch (Exception ex) {
            log.warn("Agentic routing failed: {}", ex.getMessage());
            return Optional.of(new AgentResult("I couldn't complete that action right now.", List.of(), Map.of(), true));
        }
    }

    private AgentResult executeTool(String name, Map<String, Object> args, Authentication auth) {
        switch (name) {
            case "search_recognitions":
                Map<String, String> filters = toStringMap(args);
                List<Map<String, Object>> items = queryService.search(filters, auth);
                String r1 = "Found " + items.size() + " recognitions.";
                return new AgentResult(r1, items, filters, true);
            case "create_recognition":
                Map<String, String> fields = toStringMap(args);
                String reply = createService.create(fields, auth);
                return new AgentResult(reply, List.of(), fields, true);
            case "approve_recognition":
                Long aid = asLong(args.get("id"));
                if (aid == null) return new AgentResult("Please provide a valid id to approve.", List.of(), Map.of(), true);
                String ok = approvalService.approveById(aid);
                return new AgentResult(ok, List.of(), Map.of("id", String.valueOf(aid)), true);
            case "reject_recognition":
                Long rid = asLong(args.get("id"));
                String reason = Optional.ofNullable(args.get("reason")).map(Object::toString).orElse("Rejected via agent");
                if (rid == null) return new AgentResult("Please provide a valid id to reject.", List.of(), Map.of(), true);
                String rej = approvalService.rejectById(rid, reason);
                return new AgentResult(rej, List.of(), Map.of("id", String.valueOf(rid)), true);
            default:
                return new AgentResult("Unsupported tool: " + name, List.of(), Map.of(), true);
        }
    }

    private Map<String, String> toStringMap(Map<String, Object> args) {
        Map<String, String> out = new LinkedHashMap<>();
        if (args != null) {
            for (Map.Entry<String, Object> e : args.entrySet()) {
                if (e.getValue() != null) out.put(e.getKey(), String.valueOf(e.getValue()));
            }
        }
        return out;
    }

    private Long asLong(Object v) { try { return v == null ? null : Long.parseLong(String.valueOf(v)); } catch (Exception ex) { return null; } }

    private List<Map<String, Object>> tools() {
        List<Map<String, Object>> ts = new ArrayList<>();
        ts.add(function("search_recognitions", "Search recognitions with filters.", Map.of(
                "type", Map.of("type", "string", "description", "award|ecard|kudos"),
                "level", Map.of("type", "string", "description", "Gold|Silver|Bronze for awards"),
                "status", Map.of("type", "string", "description", "PENDING|APPROVED|REJECTED"),
                "senderEmail", Map.of("type", "string"),
                "recipientEmail", Map.of("type", "string"),
                "senderName", Map.of("type", "string"),
                "recipientName", Map.of("type", "string"),
                "scope", Map.of("type", "string", "description", "TEAM|UNIT"),
                "managerSelf", Map.of("type", "string", "description", "true|false"),
                "everyone", Map.of("type", "string", "description", "true|false")
        )));
        ts.add(function("create_recognition", "Create a recognition. Provide as many fields as available.", Map.of(
                "type", Map.of("type", "string"),
                "level", Map.of("type", "string"),
                "category", Map.of("type", "string"),
                "points", Map.of("type", "string"),
                "recipient", Map.of("type", "string"),
                "recipientName", Map.of("type", "string"),
                "recipientEmail", Map.of("type", "string"),
                "message", Map.of("type", "string")
        )));
        ts.add(function("approve_recognition", "Approve a recognition by id.", Map.of(
                "id", Map.of("type", "integer", "description", "Recognition id")
        )));
        ts.add(function("reject_recognition", "Reject a recognition by id with an optional reason.", Map.of(
                "id", Map.of("type", "integer", "description", "Recognition id"),
                "reason", Map.of("type", "string", "description", "Reason for rejection")
        )));
        return ts;
    }

    private Map<String, Object> function(String name, String description, Map<String, Object> properties) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", properties);
        Map<String, Object> fn = new LinkedHashMap<>();
        fn.put("type", "function");
        Map<String, Object> fun = new LinkedHashMap<>();
        fun.put("name", name);
        fun.put("description", description);
        fun.put("parameters", schema);
        fn.put("function", fun);
        return fn;
    }

    private String systemPrompt() {
        return "You are an assistant for an employee recognition system. " +
                "Use the available tools to perform the user's request. " +
                "Prefer using tools rather than answering with text. " +
                "If creating a recognition, include message, recipient, and type/level/category if provided.";
    }

    private String buildChatUrl() {
        String base = openAiBaseUrl == null ? "https://api.groq.com/openai" : openAiBaseUrl.trim();
        while (base.endsWith("/")) base = base.substring(0, base.length()-1);
        if (base.equalsIgnoreCase("https://api.groq.com") || base.equalsIgnoreCase("http://api.groq.com")) base = base + "/openai";
        if (base.endsWith("/openai/v1") || base.endsWith("/v1")) return base + "/chat/completions";
        else if (base.endsWith("/openai")) return base + "/v1/chat/completions";
        else return base + "/openai/v1/chat/completions";
    }
}

