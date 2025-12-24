package org.example.service;

import org.springframework.stereotype.Service;

import java.text.Normalizer;
import java.util.Locale;

@Service
public class PreprocessService {
    public static class PreprocessResult {
        public final String original;
        public final String normalized;
        public final String corrected; // for future spell-correction integration
        public PreprocessResult(String original, String normalized, String corrected) {
            this.original = original; this.normalized = normalized; this.corrected = corrected;
        }
    }

    public PreprocessResult preprocess(String text) {
        if (text == null) return new PreprocessResult(null, null, null);
        String trimmed = text.trim();
        String normalized = Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
                .replaceAll("\\s+", " ")
                .replaceAll("[\u200B-\u200D\uFEFF]", ""); // zero-width chars
        // Placeholder: in future, integrate SymSpell or custom dictionary for typos
        String corrected = normalized; // currently same as normalized
        return new PreprocessResult(text, normalized, corrected);
    }
}

