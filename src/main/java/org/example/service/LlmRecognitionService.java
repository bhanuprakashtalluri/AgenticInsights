package org.example.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class LlmRecognitionService {
    private final ChatClient chatClient;
    private final NLPService nlpService;
    private final double followupTemperature;
    private final ObjectMapper objectMapper = new ObjectMapper();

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

    public LlmRecognitionService(ChatClient chatClient,
                                 NLPService nlpService,
                                 @Value("${springai.recognition.followup-temperature:0.2}") double followupTemperature) {
        this.chatClient = chatClient;
        this.nlpService = nlpService;
        this.followupTemperature = followupTemperature;
    }

    public LlmExtractionResult extract(String userInput, Map<String, String> knownEntities, String conversationSummary) {
        Map<String, Object> nlpParsed = nlpService.parse(userInput);
        @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());

        Map<String, String> merged = new HashMap<>();
        if (knownEntities != null) merged.putAll(knownEntities);
        merged.putAll(nlpEntities);

        String prompt = buildPrompt(userInput, merged, conversationSummary);
        String rawResponse = chatClient.call(prompt).getResult().getOutput().getContent();

        ExtractionPayload payload = parseStructuredResponse(rawResponse);
        merged.putAll(payload.fields);

        List<String> missingFields = payload.missing.isEmpty() ? computeMissingFields(merged) : payload.missing;
        boolean complete = missingFields.isEmpty();
        String followup = complete ? null : (payload.followupPrompt != null ? payload.followupPrompt : buildFollowupPrompt(missingFields));

        return new LlmExtractionResult(merged, missingFields, complete, followup);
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

    private ExtractionPayload parseStructuredResponse(String content) {
        if (content == null || content.isBlank()) {
            return new ExtractionPayload(Collections.emptyMap(), Collections.emptyList(), null);
        }
        try {
            JsonNode root = objectMapper.readTree(content);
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
            return new ExtractionPayload(Collections.emptyMap(), Collections.emptyList(), null);
        }
    }

    private List<String> computeMissingFields(Map<String, String> merged) {
        List<String> required = new ArrayList<>();
        required.add("type");
        String type = merged.getOrDefault("type", "");
        if ("award".equalsIgnoreCase(type)) required.add("level");
        required.add("category");
        required.add("points");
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

    private record ExtractionPayload(Map<String, String> fields, List<String> missing, String followupPrompt) {}
}
