package org.example.dto;

public class ExtractionRequest {
    private String text;
    private String locale; // optional, e.g., en_US

    public ExtractionRequest() {}
    public ExtractionRequest(String text) { this.text = text; }

    public String getText() { return text; }
    public void setText(String text) { this.text = text; }

    public String getLocale() { return locale; }
    public void setLocale(String locale) { this.locale = locale; }
}

