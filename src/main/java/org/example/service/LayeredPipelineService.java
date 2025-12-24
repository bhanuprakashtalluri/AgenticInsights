package org.example.service;

import org.example.dto.ExtractionResponse;
import org.springframework.stereotype.Service;

import java.util.*;

@Service
public class LayeredPipelineService {
    private final PreprocessService preprocessService;
    private final LlmRecognitionService llmService;
    private final NLPService nlpService;

    public LayeredPipelineService(PreprocessService preprocessService, LlmRecognitionService llmService, NLPService nlpService) {
        this.preprocessService = preprocessService;
        this.llmService = llmService;
        this.nlpService = nlpService;
    }

    public ExtractionResponse process(String rawText) {
        long start = System.currentTimeMillis();
        ExtractionResponse resp = new ExtractionResponse();
        Map<String, String> fields = new HashMap<>();
        List<String> intents = new ArrayList<>();
        List<Map<String, Object>> entities = new ArrayList<>();

        // Layer 0: Preprocess
        PreprocessService.PreprocessResult prep = preprocessService.preprocess(rawText);
        String corrected = prep.corrected != null ? prep.corrected : rawText;

        // Layer 1: LLM
        Map<String, String> seed = new HashMap<>();
        seed.put("rawText", corrected);
        Map<String, String> llmEntities = llmService.extractQueryEntities(corrected, seed);
        fields.putAll(llmEntities);
        double llmConfidence = estimateConfidenceFromFields(llmEntities);
        if (llmConfidence >= 0.8) {
            finalizeResponse(resp, fields, intents, entities, llmConfidence, "LLM", start);
            return resp;
        }

        // Layer 2: NLP
        Map<String, Object> nlpParsed = nlpService.parse(corrected);
        @SuppressWarnings("unchecked") Map<String, String> nlpEntities = (Map<String, String>) nlpParsed.getOrDefault("entities", Map.of());
        mergePreferFilled(fields, nlpEntities);
        double nlpConfidence = Math.max(llmConfidence, estimateConfidenceFromFields(nlpEntities));
        if (nlpConfidence >= 0.8) {
            finalizeResponse(resp, fields, intents, entities, nlpConfidence, "NLP", start);
            return resp;
        }

        // Layer 3: Rules/Keywords — reuse heuristics in LlmRecognitionService.applyHeuristics via extractQueryEntities already merged.
        // For a clearer separation, we could add dedicated regex passes here.
        double rulesConfidence = Math.max(nlpConfidence, heuristicBoost(fields));
        if (rulesConfidence >= 0.8) {
            finalizeResponse(resp, fields, intents, entities, rulesConfidence, "RULES", start);
            return resp;
        }

        // Layer 4: Raw-text heuristics — minimal fallback: keep extracted hints and return low confidence
        double rawConfidence = Math.max(rulesConfidence, 0.5);
        finalizeResponse(resp, fields, intents, entities, rawConfidence, "RAW", start);
        return resp;
    }

    private void mergePreferFilled(Map<String, String> base, Map<String, String> add) {
        for (Map.Entry<String, String> e : add.entrySet()) {
            String k = e.getKey(); String v = e.getValue();
            if (v == null || v.isBlank()) continue;
            base.putIfAbsent(k, v);
        }
    }

    private double estimateConfidenceFromFields(Map<String, String> m) {
        if (m == null || m.isEmpty()) return 0.2;
        int score = 0; int possible = 0;
        possible += 4;
        if (hasText(m.get("intent"))) score++;
        if (hasText(m.get("object"))) score++;
        if (hasText(m.get("recipient")) || hasText(m.get("recipientName"))) score++;
        if (hasText(m.get("message"))) score++;
        return Math.min(1.0, 0.3 + 0.15 * score);
    }

    private double heuristicBoost(Map<String, String> m) {
        // Simple boosts if deterministic patterns present
        double b = estimateConfidenceFromFields(m);
        if (m.containsKey("id")) b += 0.1;
        if (m.containsKey("status")) b += 0.05;
        if (m.containsKey("points")) b += 0.05;
        return Math.min(1.0, b);
    }

    private boolean hasText(String s) { return s != null && !s.trim().isEmpty(); }

    private void finalizeResponse(ExtractionResponse resp,
                                  Map<String, String> fields,
                                  List<String> intents,
                                  List<Map<String, Object>> entities,
                                  double confidence,
                                  String layer,
                                  long start) {
        // Intents ranked: primary + possible alternates if available
        String primaryIntent = fields.getOrDefault("intent", "help");
        intents.add(primaryIntent);
        // Entities: convert flat fields to a simple list representation for now
        for (Map.Entry<String, String> e : fields.entrySet()) {
            Map<String, Object> ent = new HashMap<>();
            ent.put("type", e.getKey());
            ent.put("value", e.getValue());
            entities.add(ent);
        }
        resp.setFields(new HashMap<>(fields));
        resp.setIntents(intents);
        resp.setEntities(entities);
        resp.setConfidence(confidence);
        resp.setLayerUsed(layer);
        resp.setProcessingTimeMs(System.currentTimeMillis() - start);
        resp.setFallbackStage(null);
    }
}

