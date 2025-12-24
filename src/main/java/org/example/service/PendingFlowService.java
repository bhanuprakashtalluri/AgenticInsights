package org.example.service;

import org.example.service.ChatHistoryService;

import java.util.HashMap;
import java.util.Map;

public class PendingFlowService {
    private final LlmRecognitionService llmService;

    public PendingFlowService(LlmRecognitionService llmService) {
        this.llmService = llmService;
    }

    public Map<String, String> resumeWithPinned(ChatHistoryService.PendingCreate pending, String followupText) {
        Map<String, String> fields = new HashMap<>(pending.entities);
        String pinnedIntent = fields.get("intent");
        String pinnedObject = fields.get("object");
        fields.put("rawText", followupText);
        LlmRecognitionService.LlmExtractionResult result = llmService.extract(followupText, fields, null);
        fields.putAll(result.fields);
        if (pinnedIntent != null) fields.put("intent", pinnedIntent);
        if (pinnedObject != null) fields.put("object", pinnedObject);
        // Note: normalization is caller responsibility (via ExtractionPipeline)
        preservePendingFlow(pending, fields);
        pending.awaiting = String.join(",", result.missing);
        return fields;
    }

    public void preservePendingFlow(ChatHistoryService.PendingCreate pending, Map<String, String> latestFields) {
        String pinnedIntent = pending.entities.get("intent");
        String pinnedObject = pending.entities.get("object");
        pending.entities.clear();
        pending.entities.putAll(latestFields);
        if (pinnedIntent != null) pending.entities.put("intent", pinnedIntent);
        if (pinnedObject != null) pending.entities.put("object", pinnedObject);
    }
}

