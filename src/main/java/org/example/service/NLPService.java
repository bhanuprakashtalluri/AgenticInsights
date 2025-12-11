package org.example.service;

import opennlp.tools.tokenize.TokenizerME;
import opennlp.tools.tokenize.TokenizerModel;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class NLPService {
    private final TokenizerME tokenizer;

    public NLPService() {
        TokenizerME tk = null;
        try (InputStream modelIn = new ClassPathResource("en-token.bin").getInputStream()) {
            TokenizerModel model = new TokenizerModel(modelIn);
            tk = new TokenizerME(model);
        } catch (IOException e) {
            // Fallback: tokenizer will be null; we'll use simple split
        }
        this.tokenizer = tk;
    }

    public Map<String, Object> parse(String text) {
        Map<String, Object> result = new HashMap<>();
        if (text == null || text.trim().isEmpty()) {
            result.put("intent", "help");
            result.put("entities", Collections.emptyMap());
            return result;
        }
        String q = text.toLowerCase(Locale.ROOT).trim();
        String[] tokens = tokenizer != null ? tokenizer.tokenize(q) : q.split("\\s+");
        Set<String> tset = new HashSet<>(Arrays.asList(tokens));

        // Intent detection via tokens
        String intent = "help";
        if (containsAny(tset, List.of("show", "display", "list", "view", "see"))) intent = "show";
        else if (containsAny(tset, List.of("search", "find", "filter", "query"))) intent = "search";
        else if (containsAny(tset, List.of("create", "send", "give", "award"))) intent = "create";
        else if (containsAny(tset, List.of("approve", "accept", "ok", "authorize"))) intent = "approve";
        else if (containsAny(tset, List.of("reject", "decline", "deny"))) intent = "reject";

        Map<String, String> entities = new HashMap<>();

        // Status
        if (tset.contains("pending")) entities.put("status", "PENDING");
        else if (tset.contains("approved")) entities.put("status", "APPROVED");
        else if (tset.contains("rejected")) entities.put("status", "REJECTED");

        // Me/self phrases
        if (q.contains("by me") || q.contains("from me") || q.contains("sent by me")) {
            entities.put("senderSelf", "true");
        }
        if (q.contains("to me") || q.contains("of me") || q.contains("for me")) {
            entities.put("recipientSelf", "true");
        }

        // Sender/recipient by email
        Pattern emailPattern = Pattern.compile("([a-z0-9_.%+-]+@[a-z0-9.-]+\\.[a-z]{2,})");
        Matcher m = emailPattern.matcher(q);
        if (m.find()) {
          String email = m.group(1);
          if (q.contains("from ")) entities.put("senderEmail", email);
          if (q.contains("of ")) entities.put("recipientEmail", email);
        }

        // Sender/recipient by name (simple heuristic: words after 'from'/'of')
        Pattern fromPattern = Pattern.compile("from\\s+([a-zA-Z]+)");
        Matcher fm = fromPattern.matcher(q);
        if (fm.find()) {
            entities.put("senderName", fm.group(1));
        }
        Pattern ofPattern = Pattern.compile("of\\s+([a-zA-Z]+)");
        Matcher om = ofPattern.matcher(q);
        if (om.find()) {
            entities.put("recipientName", om.group(1));
        }

        // Recognition id
        Pattern idPattern = Pattern.compile("(id\\s*(\\d+))|(recognition\\s*(\\d+))");
        Matcher idm = idPattern.matcher(q);
        if (idm.find()) {
            String id = Optional.ofNullable(idm.group(2)).orElse(idm.group(4));
            if (id != null) entities.put("id", id);
        }

        // Message in quotes
        Pattern msgPattern = Pattern.compile("'([^']+)'|\"([^\"]+)\"");
        Matcher mm = msgPattern.matcher(text);
        if (mm.find()) {
            String msg = Optional.ofNullable(mm.group(1)).orElse(mm.group(2));
            if (msg != null) entities.put("message", msg);
        }

        // Team/Unit keywords
        if (q.contains("team")) entities.put("scope", "TEAM");
        if (q.contains("unit")) entities.put("scope", "UNIT");

        // Level keywords
        if (tset.contains("gold")) entities.put("level", "Gold");
        else if (tset.contains("silver")) entities.put("level", "Silver");
        else if (tset.contains("bronze")) entities.put("level", "Bronze");
        // Type keywords (simple)
        if (tset.contains("award")) entities.put("type", "Award");
        else if (tset.contains("kudos")) entities.put("type", "Kudos");
        else if (tset.contains("appreciation")) entities.put("type", "Appreciation");

        // Recipient name heuristic: first two tokens if not explicitly 'from/of'
        if (!entities.containsKey("recipientName")) {
            String[] toks = tokens;
            if (toks.length >= 2) {
                String candidate = (toks[0] + " " + toks[1]).trim();
                // avoid capturing verbs like 'show', 'approve'
                if (!containsAny(Set.of(toks[0]), List.of("show","search","approve","reject","create","send","award"))) {
                    entities.put("recipientName", candidate);
                }
            }
        }

        result.put("intent", intent);
        result.put("entities", entities);
        return result;
    }

    private boolean containsAny(Set<String> tokens, List<String> keys) {
        for (String k : keys) {
            if (tokens.contains(k)) return true;
        }
        return false;
    }
}
