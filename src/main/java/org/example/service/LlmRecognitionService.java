package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.openai.OpenAiChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class LlmRecognitionService {
    private static final Logger log = LoggerFactory.getLogger(LlmRecognitionService.class);

    private final OpenAiChatClient chatClient;
    private final NLPService nlpService;
    private final double followupTemperature;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Value("${spring.ai.openai.base-url}")
    private String openAiBaseUrl;

    @Value("${spring.ai.openai.api-key}")
    private String openAiApiKey;

    @Value("${spring.ai.openai.chat.options.model}")
    private String openAiModel;

    @Value("${springai.chatbot.hybrid:false}")
    private boolean hybridMode;

    private final RestClient restClient = RestClient.create();

    public static class LlmExtractionResult {
        public final Map<String, String> fields;
        public final List<String> missing;
        public final boolean complete;
        public final String followupPrompt;
        public LlmExtractionResult(Map<String, String> fields, List<String> missing, boolean complete, String followupPrompt) {
            this.fields = fields;
            this.missing = missing;
            this.complete = complete;
            this.followupPrompt = followupPrompt;
        }
    }

    public LlmRecognitionService(OpenAiChatClient chatClient,
                                 NLPService nlpService,
                                 @Value("${springai.recognition.followup-temperature:0.2}") double followupTemperature) {
        this.chatClient = chatClient;
        this.nlpService = nlpService;
        this.followupTemperature = followupTemperature;
    }

    public LlmExtractionResult extract(String userInput, Map<String, String> knownEntities, String conversationSummary) {
        log.info("[LLM] extract: input='{}' known={}", userInput, safe(knownEntities));
        Map<String, String> merged = new HashMap<>();
        if (knownEntities != null) merged.putAll(knownEntities);
        // Preserve raw text for downstream services
        if (userInput != null && !userInput.isBlank()) merged.putIfAbsent("rawText", userInput);

        // Optionally merge NLP parse + heuristics if hybrid mode is enabled
        if (hybridMode) {
            Map<String, Object> nlpParsed = nlpService.parse(userInput);
            @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());
            log.info("[LLM] hybrid pre-merge NLP entities: {}", nlpEntities);
            merged.putAll(nlpEntities);
            // Heuristic population for common patterns before calling the LLM
            applyHeuristics(userInput, merged);
            log.info("[LLM] hybrid heuristics applied: {}", merged);
        }

        List<String> missingNow = computeMissingFields(merged);
        if (missingNow.isEmpty()) {
            log.info("[LLM] extract: all fields present, skipping LLM call: {}", merged);
            return new LlmExtractionResult(merged, List.of(), true, null);
        }

        String prompt = buildPrompt(userInput, merged, conversationSummary);
        log.info("[LLM] call prompt (model={}, temp={}): {}", openAiModel, followupTemperature, prompt);
        String rawResponse = callGroqDirect(prompt);
        log.info("[LLM] raw response: {}", trim(rawResponse));

        // IMPORTANT: Do not fallback to Spring AI OpenAiChatClient here to avoid strict Usage mapping issues with Groq
        if (rawResponse == null || rawResponse.isBlank()) {
            log.warn("[LLM] empty response, falling back with current merged fields");
            List<String> stillMissing = computeMissingFields(merged);
            return new LlmExtractionResult(merged, stillMissing, stillMissing.isEmpty(), stillMissing.isEmpty() ? null : buildFollowupPrompt(stillMissing));
        }

        ExtractionPayload payload = parseStructuredResponse(rawResponse);
        log.info("[LLM] parsed payload: fields={}, missing={}, followup={}", payload.fields(), payload.missing(), payload.followupPrompt());
        merged.putAll(payload.fields);

        List<String> missingFields = payload.missing.isEmpty() ? computeMissingFields(merged) : payload.missing;
        boolean complete = missingFields.isEmpty();
        String followup = complete ? null : (payload.followupPrompt != null ? payload.followupPrompt : buildFollowupPrompt(missingFields));
        log.info("[LLM] extract: merged={} complete={} followup={} ", merged, complete, followup);

        return new LlmExtractionResult(merged, missingFields, complete, followup);
    }

    /**
     * Extracts high-level query intent/object and filters from free text using a lightweight LLM prompt
     * with optional NLP fallback. Returns a flat map of entities (object, action, status, managerName, managerSelf,
     * roleFilter, everyone, scope, senderSelf, recipientSelf, senderEmail, recipientEmail, senderName, recipientName, id, rawText).
     */
    public Map<String, String> extractQueryEntities(String userInput, Map<String, String> knownEntities) {
        log.info("[LLM] extractQueryEntities: input='{}' known={}", userInput, safe(knownEntities));
        Map<String, String> merged = new HashMap<>();
        if (knownEntities != null) merged.putAll(knownEntities);
        // Always include raw text for downstream enrichment logic
        if (userInput != null && !userInput.isBlank()) merged.putIfAbsent("rawText", userInput);

        if (hybridMode) {
            Map<String, Object> nlpParsed = nlpService.parse(userInput);
            @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());
            log.info("[LLM] hybrid NLP entities: {}", nlpEntities);
            merged.putAll(nlpEntities);
        }

        String prompt = buildQueryPrompt(userInput, merged);
        log.info("[LLM] query prompt (model={}, temp={}): {}", openAiModel, followupTemperature, prompt);
        String raw = callGroqDirect(prompt);
        log.info("[LLM] query raw response: {}", trim(raw));
        if (raw == null || raw.isBlank()) {
            return merged; // fallback to what we have (knownEntities and possibly NLP)
        }
        ExtractionPayload payload = parseStructuredResponse(raw);
        log.info("[LLM] query parsed payload: fields={} missing={} followup={}", payload.fields(), payload.missing(), payload.followupPrompt());
        if (payload.fields() != null && !payload.fields().isEmpty()) {
            merged.putAll(payload.fields());
        }
        // Normalize common booleans/text
        normalizeQueryEntities(merged);
        log.info("[LLM] extractQueryEntities: output={}", merged);
        return merged;
    }

    private static String trim(String s) { if (s == null) return null; return (s.length() > 600 ? s.substring(0,600) + "..." : s); }
    private static Map<String, String> safe(Map<String, String> m) { return (m == null) ? Map.of() : new HashMap<>(m); }

    private void applyHeuristics(String text, Map<String, String> e) {
        if (text == null) return;
        String lower = text.toLowerCase(Locale.ROOT);
        // Heuristic: intent detection for promote/demote and CRED for recognition types
        if (!e.containsKey("intent")) {
            if (lower.contains("promote")) e.put("intent", "promote");
            else if (lower.contains("demote")) e.put("intent", "demote");
            else if (lower.contains("create")) e.put("intent", "create");
            else if (lower.contains("update") || lower.contains("edit") || lower.contains("modify")) e.put("intent", "update");
            else if (lower.contains("delete") || lower.contains("remove")) e.put("intent", "delete");
            else if (lower.contains("list") || lower.contains("show") || lower.contains("all")) e.put("intent", "list");
        }
        // Heuristic: object detection for recognition types
        if (!e.containsKey("object")) {
            if (lower.contains("recognition type") || lower.contains("recognition types")) e.put("object", "recognition_types");
            else if (lower.contains("employee")) e.put("object", "employees");
            else if (lower.contains("recognition")) e.put("object", "recognitions");
        }
        // Preserve raw text for downstream services (CreateRecognitionService uses rawText)
        e.putIfAbsent("rawText", text);
        // Type detection
        if (!hasText(e.get("type"))) {
            if (lower.contains("ecard") || lower.contains("e-card")) e.put("type", "ecard");
            else if (lower.contains("kudos")) e.put("type", "kudos");
            else if (lower.contains("award")) e.put("type", "award");
        }
        // Award level detection
        if (!hasText(e.get("level"))) {
            if (lower.contains("gold")) e.put("level", "Gold");
            else if (lower.contains("silver")) e.put("level", "Silver");
            else if (lower.contains("bronze")) e.put("level", "Bronze");
        }
        // Category detection: handle common patterns and normalize
        if (!hasText(e.get("category"))) {
            // under category X / in category X / category: X
            List<Pattern> catPatterns = List.of(
                    Pattern.compile("(?i)\\b(?:under|in)\\s+category\\s+([a-z][a-z '\\-]+)"),
                    Pattern.compile("(?i)\\bcategory\\s*[:=]?\\s*([a-z][a-z '\\-]+)"),
                    Pattern.compile("(?i)\\bfor\\s+([a-z][a-z '\\-]+)")
            );
            String catVal = null;
            for (Pattern cp : catPatterns) {
                Matcher m = cp.matcher(lower);
                if (m.find()) { catVal = m.group(1).trim(); break; }
            }
            // Fallback: look for well-known single keywords if not matched above
            if (catVal == null) {
                if (lower.contains("hardwork") || lower.contains("hard work")) catVal = "hard work";
                else if (lower.contains("team player")) catVal = "team play";
                else if (lower.contains("teamplay") || lower.contains("team play")) catVal = "team play";
                else if (lower.contains("leadership")) catVal = "leadership";
                else if (lower.contains("innovation")) catVal = "innovation";
            }
            if (catVal != null && !catVal.isBlank()) {
                // normalize common multi-word categories
                String normalized;
                if (catVal.contains("team")) normalized = "Team Play";
                else if (catVal.contains("lead")) normalized = "Leadership";
                else if (catVal.contains("innov")) normalized = "Innovation";
                else if (catVal.contains("hard")) normalized = "Hard Work";
                else normalized = toTitleCase(catVal);
                e.put("category", normalized);
            }
        }
        // Simple triplet format: "10, ivy anderson, good job" (fix character class bug)
        if (!hasText(e.get("points")) || !hasText(e.get("recipient")) || !hasText(e.get("message"))) {
            // fixed: second character class should be [A-Za-z], not [A-ZaZ]
            Pattern p = Pattern.compile("^\\s*(\\d{1,4})\\s*[,;\\-]\\s*([A-Za-z][A-ZaZ .'-]+?)\\s*[,;\\-]\\s*(.+)$");
            Matcher m = p.matcher(text.trim());
            if (m.find()) {
                if (!hasText(e.get("points"))) e.put("points", m.group(1).trim());
                if (!hasText(e.get("recipient"))) e.put("recipient", m.group(2).trim());
                if (!hasText(e.get("message"))) e.put("message", m.group(3).trim());
            }
        }
        // Points extraction fallback (skip for awards with known level; points derived later)
        String t = e.getOrDefault("type", "");
        if (!"award".equalsIgnoreCase(t) && !hasText(e.get("points"))) {
            Matcher mp = Pattern.compile("\\b(\\d{1,4})\\b").matcher(text);
            if (mp.find()) {
                e.put("points", mp.group(1));
            }
        }
        // Recipient extraction fallback: "to <name>"
        if (!hasText(e.get("recipient"))) {
            Matcher mr = Pattern.compile("(?i)\\bto\\s+([A-Za-z][A-ZaZ .'-]+)").matcher(text);
            if (mr.find()) {
                e.put("recipient", mr.group(1).trim());
            }
        }
        // Message extraction fallback: after "for" ...
        if (!hasText(e.get("message"))) {
            Matcher mm = Pattern.compile("(?i)\\bfor\\s+(.+)$").matcher(text.trim());
            if (mm.find()) {
                String msg = mm.group(1).trim();
                if (!msg.isEmpty()) e.put("message", msg);
            }
        }
        // Map recipient -> recipientName for CreateRecognitionService
        if (hasText(e.get("recipient")) && !hasText(e.get("recipientName"))) {
            e.put("recipientName", e.get("recipient"));
        }
    }

    private boolean hasText(String s) { return s != null && !s.trim().isEmpty(); }

    private String toTitleCase(String s) {
        if (s == null || s.isBlank()) return s;
        StringBuilder out = new StringBuilder();
        for (String part : s.split("\\s+")) {
            if (part.isBlank()) continue;
            out.append(Character.toUpperCase(part.charAt(0)));
            if (part.length() > 1) out.append(part.substring(1));
            out.append(' ');
        }
        return out.toString().trim();
    }

    private String buildPrompt(String userInput, Map<String, String> merged, String conversationSummary) {
        return "You are a helpful assistant that gathers data to create employee recognitions.\n" +
                "Extract the recognition fields from the user message and return JSON like:\n" +
                "{\n  \"fields\": { \"type\": \"Award\", ... },\n  \"missing\": [\"points\", ...],\n  \"followup_prompt\": \"Sentence asking for all missing info at once\"\n}." +
                "Include 'level' only when type=award.\n" +
                "Ask for all missing data in one concise sentence.\n" +
                (conversationSummary != null && !conversationSummary.isBlank() ? "Context so far: " + conversationSummary + "\n" : "") +
                "Known fields: " + merged + "\n" +
                "User request: " + userInput;
    }

    private String callGroqDirect(String prompt) {
        try {
            // Normalize base URL
            String base = (openAiBaseUrl != null && !openAiBaseUrl.isBlank()) ? openAiBaseUrl.trim() : "https://api.groq.com/openai";
            // strip trailing slashes
            while (base.endsWith("/")) base = base.substring(0, base.length()-1);
            // If base is https://api.groq.com, append /openai
            if (base.equalsIgnoreCase("https://api.groq.com") || base.equalsIgnoreCase("http://api.groq.com")) {
                base = base + "/openai";
            }
            // If base already ends with /openai/v1 or /v1, don't add another /v1
            String url;
            if (base.endsWith("/openai/v1") || base.endsWith("/v1")) {
                url = base + "/chat/completions";
            } else if (base.endsWith("/openai")) {
                url = base + "/v1/chat/completions";
            } else {
                url = base + "/openai/v1/chat/completions";
            }

            Map<String, Object> req = new HashMap<>();
            req.put("model", openAiModel);
            req.put("temperature", followupTemperature);
            List<Map<String, String>> messages = new ArrayList<>();
            messages.add(Map.of("role", "user", "content", prompt));
            req.put("messages", messages);

            String response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + openAiApiKey)
                    .body(req)
                    .retrieve()
                    .body(String.class);

            if (response == null || response.isBlank()) return null;
            JsonNode root = objectMapper.readTree(response);
            JsonNode choices = root.path("choices");
            if (choices.isArray() && !choices.isEmpty()) {
                JsonNode msg = choices.get(0).path("message");
                if (msg.hasNonNull("content")) {
                    return msg.get("content").asText();
                }
            }
            // Fallback content
            return response;
        } catch (Exception e) {
            log.warn("Groq direct call failed: {}", e.getMessage());
            return null;
        }
    }

    private ExtractionPayload parseStructuredResponse(String content) {
        if (content == null || content.isBlank()) {
            return new ExtractionPayload(Collections.emptyMap(), Collections.emptyList(), null);
        }
        try {
            // If model responded with fenced code block, try to extract inner JSON
            String trimmed = content.trim();
            if (trimmed.startsWith("```)")) { // just in case of malformed fences
                int first = trimmed.indexOf('{');
                int last = trimmed.lastIndexOf('}');
                if (first >= 0 && last > first) trimmed = trimmed.substring(first, last + 1);
            }
            // Try parse as JSON; if it fails, return empty fields (heuristics already applied)
            JsonNode root = objectMapper.readTree(trimmed);
            Map<String, String> fields = new HashMap<>();
            JsonNode fieldsNode = root.path("fields");
            if (fieldsNode.isObject()) {
                fieldsNode.fields().forEachRemaining(entry -> {
                    JsonNode value = entry.getValue();
                    if (value != null && !value.isNull()) {
                        String text = value.asText().trim();
                        if (!text.isEmpty()) fields.put(entry.getKey(), text);
                    }
                });
            }
            List<String> missing = new ArrayList<>();
            JsonNode missingNode = root.path("missing");
            if (missingNode.isArray()) {
                missingNode.forEach(node -> {
                    String text = node.asText().trim();
                    if (!text.isEmpty()) missing.add(text);
                });
            }
            String followup = null;
            JsonNode followNode = root.get("followup_prompt");
            if (followNode != null && !followNode.isNull()) {
                String text = followNode.asText().trim();
                if (!text.isEmpty()) followup = text;
            }
            return new ExtractionPayload(fields, missing, followup);
        } catch (Exception ex) {
            // Not JSON; return empty payload so heuristics + computeMissing drive the follow-up
            return new ExtractionPayload(Collections.emptyMap(), Collections.emptyList(), null);
        }
    }

    private List<String> computeMissingFields(Map<String, String> merged) {
        List<String> required = new ArrayList<>();
        required.add("type");
        String type = merged.getOrDefault("type", "");
        if ("award".equalsIgnoreCase(type)) required.add("level");
        required.add("category");
        // For awards, points are derived from level; don't force user to provide
        if (!"award".equalsIgnoreCase(type)) {
            required.add("points");
        }
        required.add("recipient");
        required.add("message");
        List<String> missing = new ArrayList<>();
        for (String field : required) {
            String value = merged.get(field);
            if (value == null || value.trim().isEmpty()) missing.add(field);
        }
        return missing;
    }

    private String buildFollowupPrompt(List<String> missingFields) {
        return "I still need the following information to create the recognition: " +
                String.join(", ", missingFields) + ". Please provide them together.";
    }

    private void normalizeQueryEntities(Map<String, String> e) {
        if (e == null) return;
        // normalize booleans
        for (String k : List.of("everyone", "managerSelf", "senderSelf", "recipientSelf")) {
            if (e.containsKey(k)) {
                String v = e.get(k);
                if (v != null) {
                    String lv = v.trim().toLowerCase(Locale.ROOT);
                    if (lv.equals("true") || lv.equals("yes")) e.put(k, "true");
                    else if (lv.equals("false") || lv.equals("no")) e.put(k, "false");
                }
            }
        }
        // role aliases
        if (e.containsKey("roleFilter")) {
            String rf = e.get("roleFilter");
            if (rf != null) {
                String l = rf.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
                if (l.startsWith("teamlead")) e.put("roleFilter", "teamlead");
                else if (l.startsWith("manager")) e.put("roleFilter", "manager");
            }
        }
        // scope aliases
        if (e.containsKey("scope")) {
            String s = e.get("scope");
            if (s != null) {
                String l = s.toLowerCase(Locale.ROOT);
                if (l.contains("team")) e.put("scope", "TEAM");
                else if (l.contains("unit")) e.put("scope", "UNIT");
            }
        }
        // object normalization
        if (e.containsKey("object")) {
            String o = e.get("object");
            if (o != null) {
                String l = o.toLowerCase(Locale.ROOT);
                if (l.contains("recognition_types")) e.put("object", "recognition_types");
                else if (l.contains("employee")) e.put("object", "employees");
                else if (l.contains("recognition") || l.contains("award") || l.contains("ecard")) e.put("object", "recognitions");
            }
        }
    }

    private String buildQueryPrompt(String userInput, Map<String, String> merged) {
        return "You are a helpful assistant that extracts intent, object, and filters for search/list/approval tasks in an employee recognition system.\n" +
                "Return ONLY strict JSON with this shape:\n" +
                "{\n  \"fields\": {\n    \"intent\": \"show|search|approve|reject|create|update|delete|promote|demote|list\",\n    \"object\": \"employees|recognitions|recognition_types\",\n    \"status\": \"PENDING|APPROVED|REJECTED\",\n    \"everyone\": \"true|false\",\n    \"managerName\": \"Full Name\",\n    \"managerSelf\": \"true|false\",\n    \"roleFilter\": \"teamlead|manager\",\n    \"scope\": \"TEAM|UNIT\",\n    \"senderSelf\": \"true|false\",\n    \"recipientSelf\": \"true|false\",\n    \"senderEmail\": \"string\",\n    \"recipientEmail\": \"string\",\n    \"senderName\": \"string\",\n    \"recipientName\": \"string\",\n    \"id\": \"numeric id if present\",\n    \"typeName\": \"string\"\n  },\n  \"missing\": [],\n  \"followup_prompt\": null\n}\n" +
                "Guidance: infer object 'recognition_types' when user mentions recognition types.\n" +
                "Known fields (seeded): " + merged + "\n" +
                "User request: " + userInput;
    }

    private record ExtractionPayload(Map<String, String> fields, List<String> missing, String followupPrompt) {}
}
