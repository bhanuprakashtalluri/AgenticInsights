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
import java.util.Map;
import java.util.Optional;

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
                String low = recipientName.toLowerCase();
                // naive scan: choose first match containing name fragment
                recipient = employeeRepository.findAll().stream().filter(emp -> {
                    String nm = (emp.getFirstName() + " " + emp.getLastName()).toLowerCase();
                    return nm.contains(low);
                }).findFirst().orElse(null);
            }
        }
        if (recipient == null) return "Could not resolve recipient. Please specify recipient email or full name.";

        // Resolve type by name
        RecognitionType rtype = null;
        String typeName = e.get("type");
        if (typeName != null) {
            rtype = recognitionTypeRepository.findAll().stream().filter(t -> typeName.equalsIgnoreCase(t.getTypeName())).findFirst().orElse(null);
        }
        // Level
        String level = e.getOrDefault("level", "");
        // Points: optional, can be inferred from type or default
        Integer pts = null;
        try { pts = Integer.parseInt(e.getOrDefault("points", "0")); } catch (NumberFormatException ignored) {}
        String message = e.getOrDefault("message", "");

        Recognition rec = new Recognition();
        rec.setSenderId(sender.getId());
        rec.setRecipientId(recipient.getId());
        rec.setSender(sender);
        rec.setRecipient(recipient);
        rec.setRecognitionType(rtype);
        rec.setLevel(level);
        rec.setAwardPoints(pts);
        rec.setMessage(message);
        rec.setApprovalStatus("PENDING");
        rec.setSentAt(Instant.now());
        rec.setCreatedAt(Instant.now());

        recognitionRepository.save(rec);
        return "Created recognition for " + (recipient.getFirstName() + " " + recipient.getLastName()).trim() + (rtype != null ? (" of type " + rtype.getTypeName()) : "") + (level.isEmpty()?"":" at level " + level) + (pts != null? (" with " + pts + " points") : "") + (message.isEmpty()?"":" and message: " + message);
    }
}

