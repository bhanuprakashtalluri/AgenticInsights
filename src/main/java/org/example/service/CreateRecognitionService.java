package org.example.service;

import org.example.model.Employee;
import org.example.model.Recognition;
import org.example.model.RecognitionType;
import org.example.repository.EmployeeRepository;
import org.example.repository.RecognitionRepository;
import org.example.repository.RecognitionTypeRepository;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.*;

@Service
public class CreateRecognitionService {
    private final RecognitionRepository recognitionRepository;
    private final EmployeeRepository employeeRepository;
    private final RecognitionTypeRepository recognitionTypeRepository;

    public CreateRecognitionService(RecognitionRepository rr, EmployeeRepository er, RecognitionTypeRepository rtr) {
        this.recognitionRepository = rr;
        this.employeeRepository = er;
        this.recognitionTypeRepository = rtr;
    }

    public String create(Map<String, String> e, Authentication auth) {
        if (auth == null) return "You must be logged in to create a recognition.";
        Optional<Employee> senderOpt = employeeRepository.findByEmail(auth.getName());
        if (senderOpt.isEmpty()) return "Unknown sender user.";
        Employee sender = senderOpt.get();

        // Resolve recipient by name or email
        Employee recipient = null;
        String recipientEmail = e.get("recipientEmail");
        if (recipientEmail != null) {
            recipient = employeeRepository.findByEmail(recipientEmail).orElse(null);
        } else {
            String recipientName = e.get("recipientName");
            if (recipientName != null) {
                String norm = recipientName.trim().replaceAll("\\s+", " ");
                String low = norm.toLowerCase();
                List<Employee> all = employeeRepository.findAll();
                // Try exact full name match first
                Optional<Employee> exact = all.stream().filter(emp -> {
                    String nm = (emp.getFirstName() + " " + emp.getLastName()).trim().toLowerCase();
                    return nm.equals(low);
                }).findFirst();
                if (exact.isPresent()) {
                    recipient = exact.get();
                } else {
                    // Try unique contains match on full name
                    List<Employee> contains = all.stream().filter(emp -> {
                        String nm = (emp.getFirstName() + " " + emp.getLastName()).trim().toLowerCase();
                        return nm.contains(low);
                    }).toList();
                    if (contains.size() == 1) {
                        recipient = contains.get(0);
                    } else if (contains.isEmpty()) {
                        // Try split first/last heuristics
                        String[] parts = norm.split(" ");
                        if (parts.length >= 2) {
                            String f = parts[0].toLowerCase();
                            String l = parts[parts.length - 1].toLowerCase();
                            List<Employee> both = all.stream().filter(emp -> {
                                String fn = Optional.ofNullable(emp.getFirstName()).orElse("").toLowerCase();
                                String ln = Optional.ofNullable(emp.getLastName()).orElse("").toLowerCase();
                                return fn.startsWith(f) && ln.startsWith(l);
                            }).toList();
                            if (both.size() == 1) recipient = both.get(0);
                        } else {
                            // Only first or last name provided; choose unique match
                            List<Employee> byFirst = all.stream().filter(emp -> Optional.ofNullable(emp.getFirstName()).orElse("").toLowerCase().startsWith(low)).toList();
                            List<Employee> byLast = all.stream().filter(emp -> Optional.ofNullable(emp.getLastName()).orElse("").toLowerCase().startsWith(low)).toList();
                            if (byFirst.size() == 1) recipient = byFirst.get(0);
                            else if (byLast.size() == 1) recipient = byLast.get(0);
                        }
                    } else {
                        // multiple matches -> ambiguous
                        return "Multiple recipients match '" + norm + "'. Please specify full name or email.";
                    }
                }
            }
        }
        if (recipient == null) return "Could not resolve recipient. Please specify recipient email or full name.";

        // Prefer entities provided by LLM/NLP for type, level, category
        String providedType = Optional.ofNullable(e.get("type")).orElse("").trim();
        String providedLevel = Optional.ofNullable(e.get("level")).orElse("").trim();
        String providedCategory = Optional.ofNullable(e.get("category")).orElse("").trim();

        // DB-only resolution for type, level, category based on raw user text
        String rawText = Optional.ofNullable(e.get("rawText")).orElse("");
        String textLower = rawText.toLowerCase(Locale.ROOT);

        // RecognitionType resolution: use provided type first
        RecognitionType rtype = null;
        if (!providedType.isBlank()) {
            List<RecognitionType> matches = recognitionTypeRepository.findByTypeNameContainingIgnoreCase(providedType);
            if (!matches.isEmpty()) rtype = matches.get(0);
        }
        if (rtype == null) {
            // Fallback: search by raw text contains
            rtype = recognitionTypeRepository.findAll().stream()
                    .filter(t -> t.getTypeName() != null && !t.getTypeName().isBlank() && textLower.contains(t.getTypeName().toLowerCase(Locale.ROOT)))
                    .findFirst().orElse(null);
        }

        // Level: prefer provided value; else try DB known levels in text
        String level = providedLevel;
        if (level.isBlank()) {
            try {
                List<String> levels = recognitionRepository.findDistinctLevelsLower();
                Optional<String> matched = levels.stream().filter(lv -> !lv.isBlank() && textLower.contains(lv)).findFirst();
                if (matched.isPresent()) level = titleCase(matched.get());
            } catch (Exception ignored) {}
        }

        // Category: prefer provided value; else choose best contained DB category
        String category = providedCategory.isBlank() ? null : providedCategory;
        if (category == null) {
            try {
                List<String> cats = recognitionRepository.findDistinctCategoriesLower();
                String best = null; int bestLen = -1;
                for (String c : cats) {
                    if (c == null || c.isBlank()) continue;
                    int idx = textLower.indexOf(c);
                    if (idx >= 0 && c.length() > bestLen) { best = c; bestLen = c.length(); }
                }
                if (best != null) category = titleCase(best);
            } catch (Exception ignored) {}
        }

        String message = e.getOrDefault("message", "");

        // Points: only infer defaults if Award and level present
        Integer pts = null;
        try { pts = Integer.parseInt(e.getOrDefault("points", "")); } catch (NumberFormatException ignored) {}
        boolean isAward = (rtype != null && rtype.getTypeName() != null && rtype.getTypeName().equalsIgnoreCase("award"))
                || providedType.equalsIgnoreCase("award");
        if ((pts == null || pts == 0) && isAward && level != null && !level.isBlank()) {
            if ("Gold".equalsIgnoreCase(level)) pts = 30;
            else if ("Silver".equalsIgnoreCase(level)) pts = 25;
            else if ("Bronze".equalsIgnoreCase(level)) pts = 20;
        }

        Recognition rec = new Recognition();
        rec.setSenderId(sender.getId());
        rec.setRecipientId(recipient.getId());
        rec.setSender(sender);
        rec.setRecipient(recipient);
        rec.setRecognitionType(rtype);
        rec.setCategory(category);
        rec.setLevel(level);
        rec.setAwardPoints(pts);
        rec.setMessage(message);
        rec.setApprovalStatus("PENDING");
        // sentAt: use NLP-provided timestamp if present
        String sentAtIso = e.get("sentAt");
        try {
            rec.setSentAt(sentAtIso != null ? Instant.parse(sentAtIso) : Instant.now());
        } catch (Exception ex) {
            rec.setSentAt(Instant.now());
        }
        rec.setCreatedAt(Instant.now());

        recognitionRepository.save(rec);
        String safeMessage = (message == null ? "" : message);
        return "Created recognition for " + (recipient.getFirstName() + " " + recipient.getLastName()).trim()
                + (rtype != null ? (" of type " + rtype.getTypeName()) : "")
                + (level != null && !level.isBlank()? " at level " + level:"")
                + (pts != null? (" with " + pts + " points") : "")
                + (category != null && !category.isBlank()? (" in category " + category) : "")
                + (safeMessage.isEmpty() ? "" : " and message: " + safeMessage);
    }

    private String titleCase(String s) {
        if (s == null || s.isBlank()) return s;
        StringBuilder out = new StringBuilder();
        for (String part : s.split(" ")) {
            if (part.isBlank()) continue;
            out.append(part.substring(0,1).toUpperCase(Locale.ROOT));
            if (part.length() > 1) out.append(part.substring(1));
            out.append(' ');
        }
        return out.toString().trim();
    }
}
