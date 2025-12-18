package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.NLPService;
import org.example.service.RecognitionApprovalService;
import org.example.service.RecognitionQueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.*;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {
    private static final Logger log = LoggerFactory.getLogger(ChatbotController.class);

    private final NLPService nlp;
    private final ChatHistoryService history;
    private final RecognitionQueryService queryService;
    private final CreateRecognitionService createService;
    private final org.example.service.LlmRecognitionService llmService;
    private final RecognitionApprovalService approvalService;
    private final org.example.repository.EmployeeRepository employeeRepository;
    private final org.example.service.AgenticChatService agentic;
    private final org.example.repository.RecognitionRepository recognitionRepository;
    private final org.example.repository.RecognitionTypeRepository recognitionTypeRepository;

    public ChatbotController(NLPService nlp, ChatHistoryService history, RecognitionQueryService queryService, CreateRecognitionService createService, org.example.service.LlmRecognitionService llmService, RecognitionApprovalService approvalService, org.example.repository.EmployeeRepository employeeRepository, org.example.service.AgenticChatService agentic, org.example.repository.RecognitionRepository recognitionRepository, org.example.repository.RecognitionTypeRepository recognitionTypeRepository) {
        this.nlp = nlp; this.history = history; this.queryService = queryService; this.createService = createService; this.llmService = llmService; this.approvalService = approvalService; this.employeeRepository = employeeRepository; this.agentic = agentic;
        this.recognitionRepository = recognitionRepository;
        this.recognitionTypeRepository = recognitionTypeRepository;
    }

    public record ChatRequest(String message) {}
    public record ChatResponse(String reply, List<Map<String, Object>> items, Map<String, String> filters) {}

    @GetMapping("/history")
    public ResponseEntity<List<ChatHistoryService.Message>> history(Authentication auth) {
        String userEmail = (auth != null ? auth.getName() : "anonymous");
        return ResponseEntity.ok(history.history(userEmail));
    }

    @PostMapping("/message")
    public ResponseEntity<ChatResponse> message(@RequestBody ChatRequest req, Authentication auth) {
        try {
            String userEmail = (auth != null ? auth.getName() : "anonymous");
            history.append(userEmail, "user", req.message());

            // Agentic mode: allow LLM to call tools and directly perform CRUD/search
            if (agentic != null && agentic.isEnabled()) {
                var ar = agentic.tryRoute(req.message(), auth);
                if (ar.isPresent() && ar.get().handled) {
                    var r = ar.get();
                    history.append(userEmail, "bot", r.reply);
                    return ResponseEntity.ok(new ChatResponse(r.reply, r.items, r.filters));
                }
            }

            // LLM-first: derive intent/object/entities using the LLM service; seed with rawText
            Map<String, String> llmSeed = new HashMap<>();
            llmSeed.put("rawText", req.message());
            Map<String, String> initialEntities = llmService.extractQueryEntities(req.message(), llmSeed);
            String intent = Optional.ofNullable(initialEntities.get("intent")).orElse("help");
            // Normalize common aliases
            initialEntities.putIfAbsent("rawText", req.message());
            if (initialEntities.containsKey("recipient") && !initialEntities.containsKey("recipientName")) {
                initialEntities.put("recipientName", initialEntities.get("recipient"));
            }

            ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);

            // If user explicitly issues approve/reject while a create is pending, cancel the pending flow and handle approval.
            if (pending != null && ("approve".equalsIgnoreCase(intent) || "reject".equalsIgnoreCase(intent))) {
                history.setPendingCreate(userEmail, null);
                ChatResponse resp = handleIntent(intent, initialEntities, auth);
                history.append(userEmail, "bot", resp.reply());
                return ResponseEntity.ok(resp);
            }

            if (pending != null) {
                try {
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), pending.entities, null);
                    // normalize recipient
                    if (result.fields.containsKey("recipient") && !result.fields.containsKey("recipientName")) {
                        result.fields.put("recipientName", result.fields.get("recipient"));
                    }
                    result.fields.putIfAbsent("rawText", req.message());
                    pending.entities.clear();
                    pending.entities.putAll(result.fields);
                    if (result.complete) {
                        history.setPendingCreate(userEmail, null);
                        String reply = createService.create(result.fields, auth);
                        history.append(userEmail, "bot", reply);
                        return ResponseEntity.ok(new ChatResponse(reply, List.of(), result.fields));
                    }
                    pending.awaiting = String.join(",", result.missing);
                    history.setPendingCreate(userEmail, pending);
                    history.append(userEmail, "bot", result.followupPrompt);
                    return ResponseEntity.ok(new ChatResponse(result.followupPrompt, List.of(), result.fields));
                } catch (Exception ex) {
                    String msg = "I had trouble contacting the AI service. Please try again in a moment.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), pending.entities));
                }
            }

            if ("create".equals(intent)) {
                Map<String, String> entities = new HashMap<>(initialEntities);
                try {
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), entities, null);
                    if (result.fields.containsKey("recipient") && !result.fields.containsKey("recipientName")) {
                        result.fields.put("recipientName", result.fields.get("recipient"));
                    }
                    result.fields.putIfAbsent("rawText", req.message());
                    if (result.complete) {
                        String reply = createService.create(result.fields, auth);
                        history.append(userEmail, "bot", reply);
                        return ResponseEntity.ok(new ChatResponse(reply, List.of(), result.fields));
                    }
                    ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                    pc.entities.putAll(result.fields);
                    pc.awaiting = String.join(",", result.missing);
                    history.setPendingCreate(userEmail, pc);
                    history.append(userEmail, "bot", result.followupPrompt);
                    return ResponseEntity.ok(new ChatResponse(result.followupPrompt, List.of(), result.fields));
                } catch (Exception ex) {
                    String msg = "I had trouble contacting the AI service. Please try again in a moment.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), Map.of()));
                }
            }

            Map<String, String> entities = new HashMap<>(initialEntities);
            ChatResponse resp = handleIntent(intent, entities, auth);
            history.append(userEmail, "bot", resp.reply());
            return ResponseEntity.ok(resp);
        } catch (Exception e) {
            log.warn("/api/chatbot/message failed: {}", e.getMessage());
            // Ensure we always return 200 with a friendly message so the UI doesn't fall back to a generic error
            return ResponseEntity.ok(new ChatResponse("Sorry, I couldn't process that right now. Please try again.", List.of(), Map.of()));
        }
    }

    private void enrichEmployeeFilters(Map<String,String> e) {
        String raw = Optional.ofNullable(e.get("rawText")).orElse("");
        String lc = raw.toLowerCase(java.util.Locale.ROOT);
        // Ensure object is employees if the text clearly targets employees
        if (!"employees".equalsIgnoreCase(e.get("object"))) {
            if (lc.matches(".*\\b(employees|team\\s*lead|teamlead|manager|managers)\\b.*")) {
                e.put("object", "employees");
            }
        }
        // managerSelf: "under me"
        if (!"true".equalsIgnoreCase(e.get("managerSelf")) && lc.matches(".*\\bunder\\s+me\\b.*")) {
            e.put("managerSelf", "true");
        }
        // managerName: always extract if 'under <name>' is present, regardless of role keyword
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)\\bunder\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b").matcher(raw);
        if (m.find()) {
            String name = m.group(1).trim().replaceAll("\\s+", " ");
            if (!name.equalsIgnoreCase("me")) e.put("managerName", name);
        }
        // roleFilter: teamlead(s) or manager(s)
        if (!e.containsKey("roleFilter")) {
            if (lc.matches(".*\\b(team\\s*leads?|teamleads?)\\b.*")) e.put("roleFilter", "teamlead");
            else if (lc.matches(".*\\b(managers?)\\b.*")) e.put("roleFilter", "manager");
        }
        // everyone hint
        if (!"true".equalsIgnoreCase(e.get("everyone"))) {
            if (lc.contains("all employees") || lc.contains("all the employees") || lc.contains("everyone")) {
                e.put("everyone", "true");
            }
        }
    }

    private ChatResponse handleIntent(String intent, Map<String, String> e, Authentication auth) {
        String object = e.get("object");
        String action = e.get("action");
        // Employee CRUD
        if ("employees".equalsIgnoreCase(object)) {
            if ("create".equalsIgnoreCase(action)) return createEmployeeViaChat(e, auth);
            if ("update".equalsIgnoreCase(action) || "edit".equalsIgnoreCase(action) || "promote".equalsIgnoreCase(action) || "demote".equalsIgnoreCase(action)) return updateEmployeeViaChat(e, auth);
            if ("delete".equalsIgnoreCase(action) || "remove".equalsIgnoreCase(action)) return deleteEmployeeViaChat(e, auth);
        }
        // Recognition CRUD and workflow
        if ("recognitions".equalsIgnoreCase(object)) {
            switch (intent) {
                case "create":
                    // Use LLM extraction and createService
                    try {
                        org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(e.getOrDefault("rawText", ""), e, null);
                        if (result.complete) {
                            String reply = createService.create(result.fields, auth);
                            return new ChatResponse(reply, List.of(), result.fields);
                        } else {
                            return new ChatResponse(result.followupPrompt, List.of(), result.fields);
                        }
                    } catch (Exception ex) {
                        return new ChatResponse("Failed to create recognition: " + ex.getMessage(), List.of(), e);
                    }
                case "update":
                    return updateRecognitionViaChat(e, auth);
                case "delete":
                    return deleteRecognitionViaChat(e, auth);
                case "show":
                case "search":
                    // LLM-assisted parsing for object/filters
                    try {
                        Map<String, String> llm = llmService.extractQueryEntities(e.getOrDefault("rawText", ""), e);
                        if (llm != null && !llm.isEmpty()) {
                            e.putAll(llm);
                        }
                    } catch (Exception ignore) { }
                    return buildShowReply(e);
                case "approve":
                    return new ChatResponse(approveReply(e, auth), List.of(), e);
                case "reject":
                    return new ChatResponse(rejectReply(e, auth), List.of(), e);
                default:
                    return new ChatResponse("Hi! Try queries like: 'Show all pending recognitions', 'Create a recognition for John', 'Update recognition 123', 'Delete recognition 123', 'Approve recognition 123'.", List.of(), e);
            }
        }
        // Fallback for ambiguous or help queries
        switch (intent) {
            case "show":
            case "search":
                // LLM-assisted parsing for object/filters
                try {
                    Map<String, String> llm = llmService.extractQueryEntities(e.getOrDefault("rawText", ""), e);
                    if (llm != null && !llm.isEmpty()) {
                        e.putAll(llm);
                    }
                } catch (Exception ignore) { }
                if ("employees".equalsIgnoreCase(e.get("object")) || Optional.ofNullable(e.get("rawText")).orElse("").toLowerCase(java.util.Locale.ROOT).matches(".*\\b(employees|team\\s*lead|teamlead|manager|managers)\\b.*")) {
                    if (!"employees".equalsIgnoreCase(e.get("object"))) e.put("object", "employees");
                    enrichEmployeeFilters(e);
                    return buildEmployeeShowReply(e, auth);
                }
                return buildShowReply(e);
            case "approve":
                return new ChatResponse(approveReply(e, auth), List.of(), e);
            case "reject":
                return new ChatResponse(rejectReply(e, auth), List.of(), e);
            case "create":
                return new ChatResponse("Let's gather the details to create your recognition. Please describe it.", List.of(), e);
            default:
                return new ChatResponse("Hi! Try queries like: 'Show all pending recognitions', 'List all the employees', 'Promote employee 12 to Teamlead', 'Delete employee 34'.", List.of(), e);
        }
    }


    // Minimal employee create from chat (expects: firstName, lastName, email, role?)
    private ChatResponse createEmployeeViaChat(Map<String,String> e, Authentication auth) {
        try {
            org.example.dto.EmployeeCreateRequest req = new org.example.dto.EmployeeCreateRequest();
            req.firstName = e.get("firstName");
            req.lastName = e.get("lastName");
            req.email = e.get("email");
            if (e.get("role") != null) req.role = e.get("role");
            if (e.get("unitId") != null) req.unitId = Long.parseLong(e.get("unitId"));
            if (e.get("managerId") != null) req.managerId = Long.parseLong(e.get("managerId"));
            // Delegate to controller constraints by using repository directly with auth checks similar to EmployeeController
            // Here we mirror the same checks
            String role = auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("");
            org.example.model.Employee actor = employeeRepository.findByEmail(auth.getName()).orElse(null);
            if ("ROLE_TEAMLEAD".equals(role)) {
                if (actor == null) return new ChatResponse("You are not allowed to create employees.", List.of(), e);
                if (req.managerId == null) req.managerId = actor.getId();
                if (req.unitId == null) req.unitId = actor.getUnitId();
                if (!actor.getId().equals(req.managerId) || (actor.getUnitId()!=null && req.unitId!=null && !actor.getUnitId().equals(req.unitId)))
                    return new ChatResponse("Teamleads can only create employees in their own team and unit.", List.of(), e);
                if (req.role != null && (req.role.equalsIgnoreCase("manager") || req.role.equalsIgnoreCase("admin")))
                    return new ChatResponse("Teamleads cannot create manager/admin users.", List.of(), e);
            } else if ("ROLE_MANAGER".equals(role)) {
                if (actor == null) return new ChatResponse("You are not allowed to create employees.", List.of(), e);
                if (req.unitId == null) req.unitId = actor.getUnitId();
                if (actor.getUnitId()!=null && req.unitId!=null && !actor.getUnitId().equals(req.unitId))
                    return new ChatResponse("Managers can only create employees within their unit.", List.of(), e);
                if (req.role != null && req.role.equalsIgnoreCase("admin"))
                    return new ChatResponse("Managers cannot create admin users.", List.of(), e);
            }
            org.example.model.Employee emp = new org.example.model.Employee();
            emp.setFirstName(req.firstName);
            emp.setLastName(req.lastName);
            emp.setEmail(req.email);
            emp.setRole(req.role == null ? "employee" : req.role);
            emp.setUnitId(req.unitId);
            emp.setManagerId(req.managerId);
            org.example.model.Employee saved = employeeRepository.save(emp);
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("id", saved.getId()); item.put("firstName", saved.getFirstName()); item.put("lastName", saved.getLastName()); item.put("email", saved.getEmail()); item.put("role", saved.getRole());
            return new ChatResponse("Employee created.", List.of(item), e);
        } catch (Exception ex) {
            return new ChatResponse("Failed to create employee: " + ex.getMessage(), List.of(), e);
        }
    }

    private ChatResponse updateEmployeeViaChat(Map<String,String> e, Authentication auth) {
        String idStr = e.getOrDefault("id", extractFirstNumber(e.getOrDefault("rawText","")));
        if (idStr == null) return new ChatResponse("Please specify which employee (by id).", List.of(), e);
        Optional<org.example.model.Employee> opt = employeeRepository.findById(Long.parseLong(idStr));
        if (opt.isEmpty()) return new ChatResponse("Employee not found.", List.of(), e);
        org.example.model.Employee actor = employeeRepository.findByEmail(auth.getName()).orElse(null);
        String role = auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("");
        org.example.model.Employee target = opt.get();
        if ("ROLE_TEAMLEAD".equals(role)) {
            if (actor == null || target.getManagerId() == null || !target.getManagerId().equals(actor.getId()))
                return new ChatResponse("You can only edit your team's employees.", List.of(), e);
        } else if ("ROLE_MANAGER".equals(role)) {
            if (actor == null || target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId()))
                return new ChatResponse("You can only edit employees in your unit.", List.of(), e);
        }
        // Apply simple promotions/demotions if provided
        if (e.containsKey("role")) target.setRole(e.get("role"));
        if (e.containsKey("firstName")) target.setFirstName(e.get("firstName"));
        if (e.containsKey("lastName")) target.setLastName(e.get("lastName"));
        if (e.containsKey("email")) target.setEmail(e.get("email"));
        if (e.containsKey("managerId")) target.setManagerId(Long.parseLong(e.get("managerId")));
        if (e.containsKey("unitId")) target.setUnitId(Long.parseLong(e.get("unitId")));
        employeeRepository.save(target);
        return new ChatResponse("Employee updated.", List.of(Map.of("id", target.getId(), "role", target.getRole())), e);
    }

    private ChatResponse deleteEmployeeViaChat(Map<String,String> e, Authentication auth) {
        String idStr = e.getOrDefault("id", extractFirstNumber(e.getOrDefault("rawText","")));
        if (idStr == null) return new ChatResponse("Please specify which employee to delete (by id).", List.of(), e);
        Optional<org.example.model.Employee> opt = employeeRepository.findById(Long.parseLong(idStr));
        if (opt.isEmpty()) return new ChatResponse("Employee not found.", List.of(), e);
        org.example.model.Employee actor = employeeRepository.findByEmail(auth.getName()).orElse(null);
        String role = auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("");
        org.example.model.Employee target = opt.get();
        if ("ROLE_TEAMLEAD".equals(role)) {
            if (actor == null || target.getManagerId() == null || !target.getManagerId().equals(actor.getId()))
                return new ChatResponse("You can only delete your team's employees.", List.of(), e);
        } else if ("ROLE_MANAGER".equals(role)) {
            if (actor == null || target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId()))
                return new ChatResponse("You can only delete employees in your unit.", List.of(), e);
        }
        employeeRepository.deleteById(target.getId());
        return new ChatResponse("Employee deleted.", List.of(Map.of("id", target.getId())), e);
    }

    @Transactional
    ChatResponse updateRecognitionViaChat(Map<String, String> e, Authentication auth) {
        log.info("[Chatbot] Incoming update map: {}", e);
        // Always try to extract id from both fields and rawText
        String idStr = e.get("id");
        if (idStr == null || idStr.isBlank()) {
            idStr = extractFirstNumber(e.getOrDefault("rawText", ""));
            if (idStr != null) e.put("id", idStr);
        }
        if (idStr == null || idStr.isBlank()) return new ChatResponse("Please specify which recognition to update (by id).", List.of(), e);
        Optional<org.example.model.Recognition> opt = recognitionRepository.findByIdWithRelations(Long.parseLong(idStr));
        if (opt.isEmpty()) return new ChatResponse("Recognition not found.", List.of(), e);
        org.example.model.Recognition r = opt.get();
        log.info("[Chatbot] Before update: {}", r);
        if (e.containsKey("category")) r.setCategory(e.get("category"));
        if (e.containsKey("level")) r.setLevel(e.get("level"));
        // Robust message extraction
        String newMessage = e.get("message");
        if (newMessage == null || newMessage.isBlank()) newMessage = e.get("newMessage");
        if (newMessage == null || newMessage.isBlank()) newMessage = e.get("text");
        if ((newMessage == null || newMessage.isBlank()) && e.containsKey("rawText")) {
            String rawText = e.get("rawText");
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:message to|as|to|:)\\s*\\\"([^\"]+)\\\"|(?:message to|as|to|:)\\s*([^,]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(rawText);
            if (m.find()) {
                newMessage = m.group(1) != null ? m.group(1) : m.group(2);
            }
        }
        if (newMessage != null && !newMessage.isBlank()) r.setMessage(newMessage.trim());
        if (e.containsKey("sentAt")) try { r.setSentAt(java.time.Instant.parse(e.get("sentAt"))); } catch (Exception ignore) {}
        if (e.containsKey("recognitionType")) {
            String typeName = e.get("recognitionType");
            List<org.example.model.RecognitionType> types = recognitionTypeRepository.findByTypeNameContainingIgnoreCase(typeName);
            if (!types.isEmpty()) r.setRecognitionType(types.get(0));
        }
        // Points logic
        String typeName = r.getRecognitionType() != null ? r.getRecognitionType().getTypeName() : null;
        String level = r.getLevel();
        if (typeName != null) {
            if (typeName.equalsIgnoreCase("ecard")) {
                r.setAwardPoints(0);
            } else if (typeName.equalsIgnoreCase("ecard_with_points")) {
                Integer pts = null;
                try { pts = Integer.parseInt(e.getOrDefault("points", e.getOrDefault("awardPoints", ""))); } catch (Exception ignore) {}
                if (pts != null && (pts == 5 || pts == 10)) {
                    r.setAwardPoints(pts);
                } else {
                    r.setAwardPoints(5); // default to 5 if not valid
                }
            } else if (typeName.equalsIgnoreCase("award")) {
                if (level != null) {
                    switch (level.toLowerCase()) {
                        case "bronze" -> r.setAwardPoints(20);
                        case "silver" -> r.setAwardPoints(25);
                        case "gold" -> r.setAwardPoints(30);
                        default -> r.setAwardPoints(0);
                    }
                } else {
                    r.setAwardPoints(0);
                }
            }
        }
        // Status and rejection reason logic
        if (e.containsKey("approvalStatus")) {
            String newStatus = e.get("approvalStatus");
            r.setApprovalStatus(newStatus);
            if (!"REJECTED".equalsIgnoreCase(newStatus)) {
                r.setRejectionReason(null);
            } else {
                r.setRejectionReason(e.getOrDefault("rejectionReason", null));
            }
        }
        recognitionRepository.save(r);
        recognitionRepository.flush();
        log.info("[Chatbot] After update: {}", r);
        // Reload with relations and map to response
        org.example.model.Recognition reloaded = recognitionRepository.findByIdWithRelations(r.getId()).orElse(r);
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", reloaded.getId());
        item.put("uuid", reloaded.getUuid());
        item.put("category", reloaded.getCategory());
        item.put("level", reloaded.getLevel());
        item.put("message", reloaded.getMessage());
        item.put("awardPoints", reloaded.getAwardPoints());
        item.put("approvalStatus", reloaded.getApprovalStatus());
        item.put("rejectionReason", reloaded.getRejectionReason());
        item.put("sentAt", reloaded.getSentAt());
        item.put("createdAt", reloaded.getCreatedAt());
        item.put("recognitionType", reloaded.getRecognitionType() != null ? reloaded.getRecognitionType().getTypeName() : null);
        item.put("recipient", reloaded.getRecipient() != null ? reloaded.getRecipient().getFirstName() + " " + reloaded.getRecipient().getLastName() : null);
        item.put("recipientId", reloaded.getRecipientId());
        item.put("sender", reloaded.getSender() != null ? reloaded.getSender().getFirstName() + " " + reloaded.getSender().getLastName() : null);
        item.put("senderId", reloaded.getSenderId());
        return new ChatResponse("Recognition updated.", List.of(item), e);
    }

    private ChatResponse deleteRecognitionViaChat(Map<String, String> e, Authentication auth) {
        // Always try to extract id from both fields and rawText
        String idStr = e.get("id");
        if (idStr == null || idStr.isBlank()) {
            idStr = extractFirstNumber(e.getOrDefault("rawText", ""));
            if (idStr != null) e.put("id", idStr);
        }
        if (idStr == null || idStr.isBlank()) return new ChatResponse("Please specify which recognition to delete (by id).", List.of(), e);
        Optional<org.example.model.Recognition> opt = recognitionRepository.findByIdWithRelations(Long.parseLong(idStr));
        if (opt.isEmpty()) return new ChatResponse("Recognition not found.", List.of(), e);
        org.example.model.Recognition r = opt.get();
        recognitionRepository.deleteById(r.getId());
        return new ChatResponse("Recognition deleted.", List.of(Map.of("id", r.getId())), e);
    }

    private String extractFirstNumber(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\b(\\d{1,10})\\b").matcher(text);
        return m.find() ? m.group(1) : null;
    }

    private ChatResponse buildShowReply(Map<String, String> e) {
        StringBuilder sb = new StringBuilder("Showing recognitions");
        if (e.containsKey("status")) sb.append(" with status ").append(e.get("status"));
        String scope = e.get("scope");
        if (scope != null) {
            if ("TEAM".equalsIgnoreCase(scope)) sb.append(" of your team");
            else if ("UNIT".equalsIgnoreCase(scope)) sb.append(" of your unit");
        }
        if ("true".equals(e.get("senderSelf"))) sb.append(" from you");
        if ("true".equals(e.get("recipientSelf"))) sb.append(" for you");
        if (e.containsKey("senderEmail")) sb.append(" from ").append(e.get("senderEmail"));
        if (e.containsKey("recipientEmail")) sb.append(" of ").append(e.get("recipientEmail"));
        if (e.containsKey("senderName")) sb.append(" from ").append(e.get("senderName"));
        if (e.containsKey("recipientName")) sb.append(" of ").append(e.get("recipientName"));
        sb.append(". Results will include full details.");
        List<Map<String, Object>> items = queryService.search(e, org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication());
        return new ChatResponse(sb.toString(), items, e);
    }

    private String resolveRole(Authentication auth) {
        if (auth == null || auth.getAuthorities() == null) return "";
        java.util.Set<String> roles = new java.util.HashSet<>();
        auth.getAuthorities().forEach(a -> roles.add(a.getAuthority()));
        if (roles.contains("ROLE_ADMIN")) return "ROLE_ADMIN";
        if (roles.contains("ROLE_MANAGER")) return "ROLE_MANAGER";
        if (roles.contains("ROLE_TEAMLEAD")) return "ROLE_TEAMLEAD";
        if (roles.contains("ROLE_EMPLOYEE")) return "ROLE_EMPLOYEE";
        return roles.stream().findFirst().orElse("");
    }

    private Optional<org.example.model.Employee> resolveActor(Authentication auth) {
        if (auth == null) return Optional.empty();
        String email = auth.getName();
        if (email == null || email.isBlank()) return Optional.empty();
        // Try direct lookup
        Optional<org.example.model.Employee> direct = employeeRepository.findByEmail(email);
        if (direct.isPresent()) return direct;
        // Case-insensitive scan fallback (small dataset)
        var all = employeeRepository.findAll(org.springframework.data.domain.Pageable.unpaged()).getContent();
        for (var e : all) {
            if (e.getEmail() != null && e.getEmail().equalsIgnoreCase(email)) return Optional.of(e);
        }
        // Name inference from email (e.g., first.last@company)
        try {
            String local = email.contains("@") ? email.substring(0, email.indexOf('@')) : email;
            String[] parts = local.split("[._]");
            if (parts.length >= 2) {
                String fn = parts[0];
                String ln = parts[1];
                String first = fn.substring(0,1).toUpperCase()+fn.substring(1);
                String last = ln.substring(0,1).toUpperCase()+ln.substring(1);
                var cands = employeeRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(first, last, org.springframework.data.domain.Pageable.unpaged()).getContent();
                for (var c : cands) {
                    if (c.getFirstName().equalsIgnoreCase(first) && c.getLastName().equalsIgnoreCase(last)) return Optional.of(c);
                }
                if (!cands.isEmpty()) return Optional.of(cands.get(0));
            }
        } catch (Exception ignored) { }
        return Optional.empty();
    }

    private Optional<org.example.model.Employee> findEmployeeByName(String rawName) {
        if (rawName == null || rawName.isBlank()) return Optional.empty();
        String name = rawName.trim().replaceAll("\\s+", " ");
        String lc = name.toLowerCase(java.util.Locale.ROOT);
        var all = employeeRepository.findAll(org.springframework.data.domain.Pageable.unpaged()).getContent();
        // Exact full-name match
        for (var e : all) {
            String full = (Optional.ofNullable(e.getFirstName()).orElse("") + " " + Optional.ofNullable(e.getLastName()).orElse("")).trim().toLowerCase(java.util.Locale.ROOT);
            if (full.equals(lc)) return Optional.of(e);
        }
        // Tokenized contains match (first or last)
        String[] parts = lc.split(" ");
        for (var e : all) {
            String fn = Optional.ofNullable(e.getFirstName()).orElse("").toLowerCase(java.util.Locale.ROOT);
            String ln = Optional.ofNullable(e.getLastName()).orElse("").toLowerCase(java.util.Locale.ROOT);
            boolean ok = false;
            for (String p : parts) {
                if (p.isBlank()) continue;
                if (fn.contains(p) || ln.contains(p)) { ok = true; break; }
            }
            if (ok) return Optional.of(e);
        }
        return Optional.empty();
    }

    private ChatResponse buildEmployeeShowReply(Map<String, String> e, Authentication auth) {
        StringBuilder sb = new StringBuilder("Showing employees");
        String scope = e.get("scope");
        if (scope != null) {
            if ("TEAM".equalsIgnoreCase(scope)) sb.append(" of your team");
            else if ("UNIT".equalsIgnoreCase(scope)) sb.append(" of your unit");
        }
        String managerName = e.get("managerName");
        boolean self = "true".equalsIgnoreCase(e.get("managerSelf"));
        if (self) {
            String role = resolveRole(auth);
            if ("ROLE_MANAGER".equals(role)) sb.append(" of your unit");
            else if ("ROLE_TEAMLEAD".equals(role)) sb.append(" of your team");
            sb.append(" under you");
        } else if (managerName != null && !managerName.isBlank()) {
            sb.append(" under ").append(managerName);
        }
        String roleFilter = e.get("roleFilter");
        if (roleFilter != null) sb.append(" (role: ").append(roleFilter).append(")");
        if ("true".equalsIgnoreCase(e.get("everyone"))) sb.append(" (everyone)");
        List<Map<String, Object>> items = listEmployeesAsItems(auth, e);
        if (items.isEmpty() && !self && (managerName == null || managerName.isBlank())) {
            boolean relaxed = false;
            Map<String,String> relaxedE = new HashMap<>(e);
            if (relaxedE.remove("roleFilter") != null) {
                items = listEmployeesAsItems(auth, relaxedE);
                relaxed = !items.isEmpty();
            }
            if (!relaxed) {
                relaxedE.remove("managerName");
                relaxedE.remove("managerSelf");
                items = listEmployeesAsItems(auth, relaxedE);
                relaxed = !items.isEmpty();
            }
            if (relaxed) sb.append(" (fallback)");
        }
        sb.append(". Results will include full details.");
        return new ChatResponse(sb.toString(), items, e);
    }

    private List<Map<String, Object>> listEmployeesAsItems(Authentication authentication, Map<String,String> e) {
        if (authentication == null) return List.of();
        String userRole = resolveRole(authentication);
        // Normalize role string (remove curly braces, spaces, etc.)
        userRole = userRole.replaceAll("[{}\\s]", "");
        org.example.model.Employee actor = resolveActor(authentication).orElse(null);
        log.info("[Chatbot] User role: {}", userRole);
        log.info("[Chatbot] Resolved actor: {}", actor);
        java.util.List<org.example.model.Employee> employees;
        employees = employeeRepository.findAll(org.springframework.data.domain.Pageable.unpaged()).getContent();
        log.info("[Chatbot] All employees count: {}", employees.size());

        // 'Under me' logic: restrict to direct reports, then apply roleFilter if present
        if ("true".equalsIgnoreCase(e.get("managerSelf")) && actor != null) {
            if (userRole.contains("ROLE_MANAGER")) {
                Long myUnitId = actor.getUnitId();
                log.info("[Chatbot] Manager unitId: {}", myUnitId);
                if (myUnitId != null) {
                    employees = employees.stream().filter(emp -> {
                        boolean match = myUnitId.equals(emp.getUnitId()) && !emp.getId().equals(actor.getId()) &&
                            (emp.getRole() != null && (emp.getRole().equalsIgnoreCase("employee") || emp.getRole().equalsIgnoreCase("teamlead")));
                        log.info("[Chatbot] Employee {}: unitId={}, role={}, match={}", emp.getId(), emp.getUnitId(), emp.getRole(), match);
                        return match;
                    }).toList();
                } else {
                    employees = List.of();
                }
            } else if (userRole.contains("ROLE_TEAMLEAD")) {
                Long myId = actor.getId();
                log.info("[Chatbot] Teamlead id: {}", myId);
                employees = employees.stream().filter(emp -> {
                    boolean match = myId.equals(emp.getManagerId()) && emp.getRole() != null && emp.getRole().equalsIgnoreCase("employee");
                    log.info("[Chatbot] Employee {}: managerId={}, role={}, match={}", emp.getId(), emp.getManagerId(), emp.getRole(), match);
                    return match;
                }).toList();
            } else {
                employees = List.of();
            }
            log.info("[Chatbot] After 'under me' filter, count: {}", employees.size());
            // Now apply roleFilter if present
            String roleFilter = e.get("roleFilter");
            if (roleFilter != null && !roleFilter.isBlank()) {
                String rf = roleFilter.toLowerCase(java.util.Locale.ROOT);
                employees = employees.stream().filter(emp -> emp.getRole() != null && rf.equals(emp.getRole().toLowerCase(java.util.Locale.ROOT))).toList();
                log.info("[Chatbot] After roleFilter '{}' filter, count: {}", rf, employees.size());
            }
        } else {
            // Role filter for managers/teamleads
            String roleFilter = e.get("roleFilter");
            if (roleFilter != null && !roleFilter.isBlank()) {
                String rf = roleFilter.toLowerCase(java.util.Locale.ROOT);
                employees = employees.stream().filter(emp -> emp.getRole() != null && rf.equals(emp.getRole().toLowerCase(java.util.Locale.ROOT))).toList();
                log.info("[Chatbot] After roleFilter '{}' filter, count: {}", rf, employees.size());
            }
            // 'Under <manager/teamlead>' logic
            String managerName = e.get("managerName");
            if (managerName != null && !managerName.isBlank()) {
                org.example.model.Employee targetManager = findEmployeeByName(managerName).orElse(null);
                if (targetManager == null) {
                    var candidates = employeeRepository
                        .findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(managerName, managerName, org.springframework.data.domain.Pageable.unpaged())
                        .getContent();
                    if (!candidates.isEmpty()) targetManager = candidates.get(0);
                }
                if (targetManager != null) {
                    final Long mgrId = targetManager.getId();
                    employees = employees.stream().filter(emp -> mgrId.equals(emp.getManagerId())).toList();
                } else {
                    employees = java.util.List.of();
                }
                log.info("[Chatbot] After managerName '{}' filter, count: {}", managerName, employees.size());
            }
            // Remove self from results if present
            if (actor != null) {
                employees = employees.stream().filter(emp -> !emp.getId().equals(actor.getId())).toList();
            }
        }
        log.info("[Chatbot] Final filtered employees count: {}", employees.size());
        List<Map<String, Object>> items = new ArrayList<>();
        for (org.example.model.Employee emp : employees) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", emp.getId());
            m.put("uuid", emp.getUuid());
            m.put("firstName", emp.getFirstName());
            m.put("lastName", emp.getLastName());
            m.put("email", emp.getEmail());
            m.put("role", emp.getRole());
            m.put("unitId", emp.getUnitId());
            m.put("managerId", emp.getManagerId());
            m.put("joiningDate", emp.getJoiningDate() != null ? emp.getJoiningDate().toString() : null);
            items.add(m);
        }
        log.info("[Chatbot] Returning {} employees.", items.size());
        return items;
    }

    private String approveReply(Map<String, String> e, Authentication auth) {
        if (!e.containsKey("id")) {
            String raw = e.getOrDefault("rawText", "");
            Matcher m = Pattern.compile("\\b(\\d{1,10})\\b").matcher(raw);
            if (m.find()) e.put("id", m.group(1));
        }
        if (!e.containsKey("id")) return "Please specify recognition id to approve, e.g., 'Approve recognition 123'.";
        try {
            Long id = Long.parseLong(e.get("id"));
            return approvalService.approveById(id);
        } catch (NumberFormatException ex) {
            return "The provided id is not a valid number.";
        }
    }

    private String rejectReply(Map<String, String> e, Authentication auth) {
        if (!e.containsKey("id")) {
            String raw = e.getOrDefault("rawText", "");
            Matcher m = Pattern.compile("\\b(\\d{1,10})\\b").matcher(raw);
            if (m.find()) e.put("id", m.group(1));
        }
        if (!e.containsKey("id")) return "Please specify recognition id to reject, e.g., 'Reject recognition 123'.";
        String reason = e.getOrDefault("message", "").trim();
        if (reason.isEmpty()) reason = "Rejected via chatbot";
        try {
            Long id = Long.parseLong(e.get("id"));
            return approvalService.rejectById(id, reason);
        } catch (NumberFormatException ex) {
            return "The provided id is not a valid number.";
        }
    }
}
