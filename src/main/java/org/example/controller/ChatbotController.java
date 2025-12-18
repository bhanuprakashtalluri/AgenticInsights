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

    public ChatbotController(NLPService nlp, ChatHistoryService history, RecognitionQueryService queryService, CreateRecognitionService createService, org.example.service.LlmRecognitionService llmService, RecognitionApprovalService approvalService, org.example.repository.EmployeeRepository employeeRepository) {
        this.nlp = nlp; this.history = history; this.queryService = queryService; this.createService = createService; this.llmService = llmService; this.approvalService = approvalService; this.employeeRepository = employeeRepository;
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

            // --- Begin: Employee create multi-turn flow ---
            if (pending != null && "employee".equals(pending.entities.getOrDefault("pendingType", ""))) {
                // Resume pending employee creation
                Map<String, String> fields = new HashMap<>(pending.entities);
                fields.putIfAbsent("rawText", req.message());
                // Extract new info from user message
                org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), fields, null);
                fields.putAll(result.fields);
                fields.put("pendingType", "employee");
                // --- Enhancement: Parse name and auto-generate email ---
                // Fallback: extract name from rawText if firstName/lastName missing
                if ((fields.get("firstName") == null || fields.get("lastName") == null)) {
                    String name = fields.getOrDefault("name", "");
                    if (name.isBlank()) {
                        // Try to extract from rawText
                        String raw = fields.getOrDefault("rawText", "");
                        // Look for 'employee <name>' or 'create ... <name>'
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:employee|create|add)\\s+([A-Z][a-z]+\\s+[A-Z][a-z]+)").matcher(raw);
                        if (m.find()) {
                            name = m.group(1);
                        } else {
                            // fallback: first two capitalized words
                            m = java.util.regex.Pattern.compile("([A-Z][a-z]+\\s+[A-Z][a-z]+)").matcher(raw);
                            if (m.find()) name = m.group(1);
                        }
                    }
                    if (!name.isBlank()) {
                        String[] parts = name.trim().split("\\s+");
                        if (parts.length >= 2) {
                            fields.put("firstName", parts[0]);
                            fields.put("lastName", parts[parts.length - 1]);
                        }
                    }
                }
                if (fields.get("email") == null && fields.get("firstName") != null && fields.get("lastName") != null) {
                    String email = (fields.get("firstName") + "." + fields.get("lastName") + "@company.com").toLowerCase();
                    fields.put("email", email);
                }
                // --- Fallback extraction for unitId, managerName/managerId, joiningDate ---
                // Extract unitId from phrases like 'unit 101'
                if (fields.get("unitId") == null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("unit\\s*(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(fields.getOrDefault("rawText", ""));
                    if (m.find()) fields.put("unitId", m.group(1));
                }
                // Extract manager name from 'under <name>'
                if (fields.get("managerId") == null && fields.get("managerName") == null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("under\\s+([A-Z][a-z]+\\s+[A-Z][a-z]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(fields.getOrDefault("rawText", ""));
                    if (m.find()) fields.put("managerName", m.group(1));
                }
                // If managerName is present but not managerId, try to resolve managerId by name
                if (fields.get("managerId") == null && fields.get("managerName") != null) {
                    String managerName = fields.get("managerName");
                    String[] parts = managerName.trim().split("\\s+");
                    if (parts.length >= 2) {
                        Optional<org.example.model.Employee> mgr = employeeRepository.findByFirstNameAndLastName(parts[0], parts[1]);
                        mgr.ifPresent(employee -> fields.put("managerId", String.valueOf(employee.getId())));
                    }
                }
                // Extract joiningDate from date-like phrases (dd/MM/yyyy or dd/MM/yyyy, HH:mm:ss)
                if (fields.get("joiningDate") == null) {
                    java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2}/\\d{2}/\\d{4}(?:, \\d{2}:\\d{2}:\\d{2})?)").matcher(fields.getOrDefault("rawText", ""));
                    if (m.find()) fields.put("joiningDate", m.group(1));
                }
                // Check for required fields
                List<String> missing = new ArrayList<>();
                if (fields.get("firstName") == null) missing.add("first name");
                if (fields.get("lastName") == null) missing.add("last name");
                if (fields.get("email") == null) missing.add("email");
                // Optionally: role, unitId, managerId
                if (missing.isEmpty()) {
                    // All required fields present, create employee
                    history.setPendingCreate(userEmail, null);
                    ChatResponse resp = createEmployeeViaChat(fields, auth);
                    history.append(userEmail, "bot", resp.reply());
                    return ResponseEntity.ok(resp);
                } else {
                    // Still missing fields, prompt user
                    ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                    pc.entities.putAll(fields);
                    pc.entities.put("pendingType", "employee");
                    pc.awaiting = String.join(",", missing);
                    history.setPendingCreate(userEmail, pc);
                    String prompt = "Please provide the following to create the employee: " + String.join(", ", missing) + ".";
                    history.append(userEmail, "bot", prompt);
                    return ResponseEntity.ok(new ChatResponse(prompt, List.of(), fields));
                }
            }
            // --- End: Employee create multi-turn flow ---

            // If user explicitly issues approve/reject while a create is pending, cancel the pending flow and handle approval.
            if (pending != null && ("approve".equalsIgnoreCase(intent) || "reject".equalsIgnoreCase(intent))) {
                history.setPendingCreate(userEmail, null);
                ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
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
                // --- Begin: Employee create multi-turn flow (initiate) ---
                if ("employees".equalsIgnoreCase(entities.get("object")) || "employee".equalsIgnoreCase(entities.get("object"))) {
                    // --- Enhancement: Parse name and auto-generate email ---
                    // Fallback: extract name from rawText if firstName/lastName missing
                    if ((entities.get("firstName") == null || entities.get("lastName") == null)) {
                        String name = entities.getOrDefault("name", "");
                        if (name.isBlank()) {
                            // Try to extract from rawText
                            String raw = entities.getOrDefault("rawText", "");
                            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?:employee|create|add)\\s+([A-Z][a-z]+\\s+[A-Z][a-z]+)").matcher(raw);
                            if (m.find()) {
                                name = m.group(1);
                            } else {
                                // fallback: first two capitalized words
                                m = java.util.regex.Pattern.compile("([A-Z][a-z]+\\s+[A-Z][a-z]+)").matcher(raw);
                                if (m.find()) name = m.group(1);
                            }
                        }
                        if (!name.isBlank()) {
                          String[] parts = name.trim().split("\\s+");
                          if (parts.length >= 2) {
                            entities.put("firstName", parts[0]);
                            entities.put("lastName", parts[parts.length - 1]);
                          }
                        }
                    }
                    if (entities.get("email") == null && entities.get("firstName") != null && entities.get("lastName") != null) {
                        String email = (entities.get("firstName") + "." + entities.get("lastName") + "@company.com").toLowerCase();
                        entities.put("email", email);
                    }
                    // --- Fallback extraction for unitId, managerName/managerId, joiningDate ---
                    // Extract unitId from phrases like 'unit 101'
                    if (entities.get("unitId") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("unit\\s*(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("unitId", m.group(1));
                    }
                    // Extract manager name from 'under <name>'
                    if (entities.get("managerId") == null && entities.get("managerName") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("under\\s+([A-Z][a-z]+\\s+[A-Z][a-z]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("managerName", m.group(1));
                    }
                    // If managerName is present but not managerId, try to resolve managerId by name
                    if (entities.get("managerId") == null && entities.get("managerName") != null) {
                        String managerName = entities.get("managerName");
                        String[] parts = managerName.trim().split("\\s+");
                        if (parts.length >= 2) {
                            Optional<org.example.model.Employee> mgr = employeeRepository.findByFirstNameAndLastName(parts[0], parts[1]);
                            mgr.ifPresent(employee -> entities.put("managerId", String.valueOf(employee.getId())));
                        }
                    }
                    // Extract joiningDate from date-like phrases (dd/MM/yyyy or dd/MM/yyyy, HH:mm:ss)
                    if (entities.get("joiningDate") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2}/\\d{2}/\\d{4}(?:, \\d{2}:\\d{2}:\\d{2})?)").matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("joiningDate", m.group(1));
                    }
                    // Check for required fields
                    List<String> missing = new ArrayList<>();
                    if (entities.get("firstName") == null) missing.add("first name");
                    if (entities.get("lastName") == null) missing.add("last name");
                    if (entities.get("email") == null) missing.add("email");
                    if (missing.isEmpty()) {
                        // All required fields present, create employee
                        ChatResponse resp = createEmployeeViaChat(entities, auth);
                        history.append(userEmail, "bot", resp.reply());
                        return ResponseEntity.ok(resp);
                    } else {
                        // Start pending employee create
                        ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                        pc.entities.putAll(entities);
                        pc.entities.put("pendingType", "employee");
                        pc.awaiting = String.join(",", missing);
                        history.setPendingCreate(userEmail, pc);
                        String prompt = "Please provide the following to create the employee: " + String.join(", ", missing) + ".";
                        history.append(userEmail, "bot", prompt);
                        return ResponseEntity.ok(new ChatResponse(prompt, List.of(), entities));
                    }
                }
                // --- End: Employee create multi-turn flow (initiate) ---
                // --- Begin: Recognition create multi-turn flow (initiate) ---
                if ("recognition".equalsIgnoreCase(entities.get("object"))) {
                    // Check for required fields
                    List<String> missing = new ArrayList<>();
                    if (entities.get("recipient") == null) missing.add("recipient");
                    if (entities.get("message") == null) missing.add("message");
                    if (missing.isEmpty()) {
                        // All required fields present, create recognition
                        ChatResponse resp = createRecognitionViaChat(entities, auth);
                        history.append(userEmail, "bot", resp.reply());
                        return ResponseEntity.ok(resp);
                    } else {
                        // Start pending recognition create
                        ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                        pc.entities.putAll(entities);
                        pc.entities.put("pendingType", "recognition");
                        pc.awaiting = String.join(",", missing);
                        history.setPendingCreate(userEmail, pc);
                        String prompt = "Please provide the following to create the recognition: " + String.join(", ", missing) + ".";
                        history.append(userEmail, "bot", prompt);
                        return ResponseEntity.ok(new ChatResponse(prompt, List.of(), entities));
                    }
                }
                // --- End: Recognition create multi-turn flow (initiate) ---
                // For other cases, defer to intent handling
                ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
                history.append(userEmail, "bot", resp.reply());
                return ResponseEntity.ok(resp);
            }
            // Default: handle unrecognized intent with help prompt
            String helpPrompt = "I'm sorry, I didn't quite understand that. You can ask me to create an employee or recognition, or ask about history. For example: 'Create employee John Doe', 'Recognize Jane Doe', or 'Show me my history'.";
            return ResponseEntity.ok(new ChatResponse(helpPrompt, List.of(), initialEntities));
        } catch (Exception e) {
            String msg = "Error processing request: " + e.getMessage();
            log.error(msg, e);
            return ResponseEntity.internalServerError().body(new ChatResponse(msg, List.of(), Collections.emptyMap()));
        }
    }

    private ChatResponse createEmployeeViaChat(Map<String, String> entities, Authentication auth) {
        try {
            // Extract and log all relevant fields
            String firstName = entities.get("firstName");
            String lastName = entities.get("lastName");
            String email = entities.get("email");
            String roleStr = entities.get("role");
            Long unitId = null;
            Long managerId = null;
            if (entities.get("unitId") != null && !entities.get("unitId").isBlank()) {
                try { unitId = Long.parseLong(entities.get("unitId")); } catch (Exception ex) { log.warn("Invalid unitId: {}", entities.get("unitId")); }
            }
            if (entities.get("managerId") != null && !entities.get("managerId").isBlank()) {
                try { managerId = Long.parseLong(entities.get("managerId")); } catch (Exception ex) { log.warn("Invalid managerId: {}", entities.get("managerId")); }
            }
            // Parse joiningDate if present (format: dd/MM/yyyy or dd/MM/yyyy, HH:mm:ss)
            java.time.LocalDate joiningDate = null;
            if (entities.get("joiningDate") != null && !entities.get("joiningDate").isBlank()) {
                String jd = entities.get("joiningDate");
                try {
                    if (jd.matches("\\d{2}/\\d{2}/\\d{4}, \\d{2}:\\d{2}:\\d{2}")) {
                        joiningDate = java.time.LocalDateTime.parse(jd, java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm:ss")).toLocalDate();
                    } else if (jd.matches("\\d{2}/\\d{2}/\\d{4}")) {
                        joiningDate = java.time.LocalDate.parse(jd, java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy"));
                    }
                } catch (Exception ex) { log.warn("Invalid joiningDate: {}", jd); }
            }
            java.time.Instant createdAt = java.time.Instant.now();
            if (joiningDate == null) joiningDate = java.time.LocalDate.now();
            String role = auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("");
            org.example.model.Employee actor = employeeRepository.findByEmail(auth.getName()).orElse(null);
            if ("ROLE_TEAMLEAD".equals(role)) {
                if (actor == null) return new ChatResponse("You are not allowed to create employees.", List.of(), entities);
                if (managerId == null) managerId = actor.getId();
                if (unitId == null) unitId = actor.getUnitId();
                if (!actor.getId().equals(managerId) || (actor.getUnitId()!=null && unitId!=null && !actor.getUnitId().equals(unitId)))
                    return new ChatResponse("Teamleads can only create employees in their own team and unit.", List.of(), entities);
                if (roleStr != null && (roleStr.equalsIgnoreCase("manager") || roleStr.equalsIgnoreCase("admin")))
                    return new ChatResponse("Teamleads cannot create manager/admin users.", List.of(), entities);
            } else if ("ROLE_MANAGER".equals(role)) {
                if (actor == null) return new ChatResponse("You are not allowed to create employees.", List.of(), entities);
                if (unitId == null) unitId = actor.getUnitId();
                if (actor.getUnitId()!=null && unitId!=null && !actor.getUnitId().equals(unitId))
                    return new ChatResponse("Managers can only create employees within their unit.", List.of(), entities);
                if (roleStr != null && roleStr.equalsIgnoreCase("admin"))
                    return new ChatResponse("Managers cannot create admin users.", List.of(), entities);
            }
            org.example.model.Employee emp = new org.example.model.Employee();
            emp.setFirstName(firstName);
            emp.setLastName(lastName);
            emp.setEmail(email);
            emp.setRole(roleStr == null ? "employee" : roleStr);
            emp.setUnitId(unitId);
            emp.setManagerId(managerId);
            emp.setJoiningDate(joiningDate); // always set, default to now if not provided
            emp.setCreatedAt(createdAt); // requires model support
            log.info("[Chatbot] Creating employee: firstName={}, lastName={}, email={}, role={}, unitId={}, managerId={}, joiningDate={}, createdAt={}", firstName, lastName, email, roleStr, unitId, managerId, joiningDate, createdAt);
            org.example.model.Employee saved = employeeRepository.save(emp);
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("id", saved.getId());
            item.put("firstName", saved.getFirstName());
            item.put("lastName", saved.getLastName());
            item.put("email", saved.getEmail());
            item.put("role", saved.getRole());
            item.put("unitId", saved.getUnitId());
            item.put("managerId", saved.getManagerId());
            item.put("joiningDate", saved.getJoiningDate() != null ? saved.getJoiningDate().toString() : null);
            item.put("createdAt", saved.getCreatedAt() != null ? saved.getCreatedAt().toString() : null);
            return new ChatResponse("Employee created.", List.of(item), entities);
        } catch (Exception ex) {
            log.error("[Chatbot] Failed to create employee", ex);
            return new ChatResponse("Failed to create employee: " + ex.getMessage(), List.of(), entities);
        }
    }

    private ChatResponse createRecognitionViaChat(Map<String, String> entities, Authentication auth) {
        // Simplified recognition creation logic for chat
        StringBuilder reply = new StringBuilder("Creating recognition with the following details:");
        entities.forEach((k, v) -> reply.append("\n").append(k).append(": ").append(v));
        return new ChatResponse(reply.toString(), List.of(), entities);
    }

    private ChatResponse handleIntent(String intent, Map<String, String> entities, Authentication auth, String userEmail) {
        // Simplified intent handling logic
        return new ChatResponse("Handling intent: " + intent, List.of(), entities);
    }
}
