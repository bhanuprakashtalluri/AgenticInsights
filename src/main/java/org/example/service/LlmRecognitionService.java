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

    // New: feature flag to control hybrid (NLP + heuristics) vs LLM-first behavior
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
        Map<String, String> merged = new HashMap<>();
        if (knownEntities != null) merged.putAll(knownEntities);
        if (userInput != null && !userInput.isBlank()) merged.putIfAbsent("rawText", userInput);
        if (hybridMode) {
            Map<String, Object> nlpParsed = nlpService.parse(userInput);
            @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());
            merged.putAll(nlpEntities);
            applyHeuristics(userInput, merged);
        }
        String prompt = buildPrompt(userInput, merged, conversationSummary);
        log.info("[LLM] Calling Groq LLM with prompt: {}", prompt.length() > 300 ? prompt.substring(0, 300) + "..." : prompt);
        String rawResponse = callGroqDirect(prompt);
        if (rawResponse == null || rawResponse.isBlank()) {
            log.warn("[LLM] Groq direct call returned no content; using fallback rules");
            List<String> stillMissing = computeMissingFields(merged);
            return new LlmExtractionResult(merged, stillMissing, stillMissing.isEmpty(), stillMissing.isEmpty() ? null : buildFollowupPrompt(stillMissing));
        }
        log.info("[LLM] Groq LLM raw response: {}", rawResponse.length() > 400 ? rawResponse.substring(0, 400) + "..." : rawResponse);
        ExtractionPayload payload = parseStructuredResponse(rawResponse);
        merged.putAll(payload.fields);
        List<String> missingFields = payload.missing;
        boolean complete = missingFields.isEmpty();
        String followup = complete ? null : (payload.followupPrompt != null ? payload.followupPrompt : buildFollowupPrompt(missingFields));
        log.info("[LLM] Extraction result: fields={}, missing={}, complete={}, followupPrompt={}", merged, missingFields, complete, followup);
        return new LlmExtractionResult(merged, missingFields, complete, followup);
    }

    /**
     * Extracts high-level query intent/object and filters from free text using a lightweight LLM prompt
     * with optional NLP fallback. Returns a flat map of entities (object, action, status, managerName, managerSelf,
     * roleFilter, everyone, scope, senderSelf, recipientSelf, senderEmail, recipientEmail, senderName, recipientName, id, rawText).
     */
    public Map<String, String> extractQueryEntities(String userInput, Map<String, String> knownEntities) {
        Map<String, String> merged = new HashMap<>();
        if (knownEntities != null) merged.putAll(knownEntities);
        // Always include raw text for downstream enrichment logic
        if (userInput != null && !userInput.isBlank()) merged.putIfAbsent("rawText", userInput);

        if (hybridMode) {
            Map<String, Object> nlpParsed = nlpService.parse(userInput);
            @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());
            merged.putAll(nlpEntities);
        }

        String prompt = buildQueryPrompt(userInput, merged);
        String raw = callGroqDirect(prompt);
        if (raw == null || raw.isBlank()) {
            return merged; // fallback to what we have (knownEntities and possibly NLP)
        }
        // Reuse the structured response parser; we only care about the 'fields' object
        ExtractionPayload payload = parseStructuredResponse(raw);
        if (payload.fields() != null && !payload.fields().isEmpty()) {
            merged.putAll(payload.fields());
        }
        // Normalize common booleans/text
        normalizeQueryEntities(merged);
        return merged;
    }

    private void applyHeuristics(String text, Map<String, String> e) {
        if (text == null) return;
        String lower = text.toLowerCase(Locale.ROOT);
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
        String object = merged.getOrDefault("object", "");
        String type = merged.getOrDefault("type", "");
        String intent = merged.getOrDefault("intent", "");
        StringBuilder prompt = new StringBuilder();
        prompt.append("You are an assistant for an employee recognition system.\n");
        prompt.append("Extract all required fields from the user's message and return strict JSON in this format:\n");
        prompt.append("{\n  \"fields\": { ... },\n  \"missing\": [ ... ],\n  \"followup_prompt\": \"...\"\n}\n");
        boolean isRecognition = object.equalsIgnoreCase("recognitions") || type.equalsIgnoreCase("award") || type.equalsIgnoreCase("ecard") || type.equalsIgnoreCase("kudos") || userInput.toLowerCase().contains("recognition") || userInput.toLowerCase().contains("award") || userInput.toLowerCase().contains("ecard") || userInput.toLowerCase().contains("kudos");
        if (isRecognition) {
            prompt.append("Recognition CRUD rules:\n");
            prompt.append("- For create recognition: require type, category, recipient, message. If type=award, require level (points is derived from level). If type=ecard or kudos, require points (do NOT require level).\n");
            prompt.append("- For update recognition: require id, and any fields to update (type, level, category, recipient, message, points).\n");
            prompt.append("- For delete recognition: require id.\n");
            prompt.append("- For list/search recognitions: extract filters such as type, category, recipient, status, date, level, points, sender, etc.\n");
            prompt.append("- For bulk actions: allow multiple ids or filter-based deletes/updates.\n");
            prompt.append("- Always extract the intent (create, update, delete, show, search) and object (recognitions).\n");
            prompt.append("- Only ask for missing fields required for the specific operation.\n");
            prompt.append("- If all required fields are present, set missing to [] and followup_prompt to null.\n");
            prompt.append("- Do not ask for irrelevant fields.\n");
        } else {
            // fallback: include both if ambiguous
            prompt.append("Recognition CRUD rules:\n");
            prompt.append("- For create recognition: require type, category, recipient, message. If type=award, require level (points is derived from level). If type=ecard or kudos, require points (do NOT require level).\n");
            prompt.append("- For update recognition: require id, and any fields to update (type, level, category, recipient, message, points).\n");
            prompt.append("- For delete recognition: require id.\n");
            prompt.append("- For list/search recognitions: extract filters such as type, category, recipient, status, date, level, points, sender, etc.\n");
            prompt.append("- For bulk actions: allow multiple ids or filter-based deletes/updates.\n");
            prompt.append("- Always extract the intent (create, update, delete, show, search) and object (recognitions).\n");
            prompt.append("- Only ask for missing fields required for the specific operation.\n");
            prompt.append("- If all required fields are present, set missing to [] and followup_prompt to null.\n");
            prompt.append("- Do not ask for irrelevant fields.\n");
        }
        prompt.append("General rules:\n");
        prompt.append("- Return only strict JSON as specified.\n");
        if (conversationSummary != null && !conversationSummary.isBlank()) {
            prompt.append("Context so far: ").append(conversationSummary).append("\n");
        }
        prompt.append("Known fields: ").append(merged).append("\n");
        prompt.append("User request: ").append(userInput);
        return prompt.toString();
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

            log.info("[LLM] Sending POST to Groq: url={}, model={}", url, openAiModel);
            String response = restClient.post()
                    .uri(url)
                    .contentType(MediaType.APPLICATION_JSON)
                    .accept(MediaType.APPLICATION_JSON)
                    .header("Authorization", "Bearer " + openAiApiKey)
                    .body(req)
                    .retrieve()
                    .body(String.class);
            log.info("[LLM] Groq HTTP response: {}", response == null ? "<null>" : (response.length() > 400 ? response.substring(0, 400) + "..." : response));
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
            log.warn("[LLM] Groq direct call failed: {}", e.getMessage());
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

    // Minimize backend rules: rely on LLM for missing fields, but keep minimal validation for safety
    private List<String> computeMissingFields(Map<String, String> merged) {
        // Only check for obviously missing type, recipient, or message as a last resort
        List<String> required = new ArrayList<>();
        required.add("type");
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
                if (l.contains("employee")) e.put("object", "employees");
                else if (l.contains("recognition") || l.contains("award") || l.contains("ecard")) e.put("object", "recognitions");
            }
        }
    }

    private String buildQueryPrompt(String userInput, Map<String, String> merged) {
        return "You are a helpful assistant that extracts intent, object, and filters for search/list/approval tasks in an employee recognition system.\n" +
                "Return ONLY strict JSON with this shape:\n" +
                "{\n  \"fields\": {\n    \"intent\": \"show|search|approve|reject|create|update|delete\",\n    \"object\": \"employees|recognitions\",\n    \"status\": \"PENDING|APPROVED|REJECTED\",\n    \"everyone\": \"true|false\",\n    \"managerName\": \"Full Name\",\n    \"managerSelf\": \"true|false\",\n    \"roleFilter\": \"teamlead|manager\",\n    \"scope\": \"TEAM|UNIT\",\n    \"senderSelf\": \"true|false\",\n    \"recipientSelf\": \"true|false\",\n    \"senderEmail\": \"string\",\n    \"recipientEmail\": \"string\",\n    \"senderName\": \"string\",\n    \"recipientName\": \"string\",\n    \"id\": \"numeric id if present\"\n  },\n  \"missing\": [],\n  \"followup_prompt\": null\n}\n" +
                "Guidance: infer object 'employees' when user mentions employees/team leads/managers.\n" +
                "Infer manager filter from phrases like 'under <name>' or 'under me'.\n" +
                "Infer roleFilter from 'teamleads' or 'managers'.\n" +
                "Known fields (seeded): " + merged + "\n" +
                "User request: " + userInput;
    }

    private record ExtractionPayload(Map<String, String> fields, List<String> missing, String followupPrompt) {}
}
