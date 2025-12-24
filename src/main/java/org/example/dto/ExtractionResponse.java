package org.example.dto;

import java.util.List;
import java.util.Map;

public class ExtractionResponse {
    private Map<String, String> fields; // extracted key-value pairs
    private List<String> intents;       // detected intents (ranked)
    private List<Map<String, Object>> entities; // typed entities with optional spans
    private double confidence;          // overall confidence [0..1]
    private String layerUsed;           // LLM | NLP | RULES | RAW
    private String fallbackStage;       // details of fallback path taken
    private long processingTimeMs;      // end-to-end duration

    public Map<String, String> getFields() { return fields; }
    public void setFields(Map<String, String> fields) { this.fields = fields; }

    public List<String> getIntents() { return intents; }
    public void setIntents(List<String> intents) { this.intents = intents; }

    public List<Map<String, Object>> getEntities() { return entities; }
    public void setEntities(List<Map<String, Object>> entities) { this.entities = entities; }

    public double getConfidence() { return confidence; }
    public void setConfidence(double confidence) { this.confidence = confidence; }

    public String getLayerUsed() { return layerUsed; }
    public void setLayerUsed(String layerUsed) { this.layerUsed = layerUsed; }

    public String getFallbackStage() { return fallbackStage; }
    public void setFallbackStage(String fallbackStage) { this.fallbackStage = fallbackStage; }

    public long getProcessingTimeMs() { return processingTimeMs; }
    public void setProcessingTimeMs(long processingTimeMs) { this.processingTimeMs = processingTimeMs; }
}

