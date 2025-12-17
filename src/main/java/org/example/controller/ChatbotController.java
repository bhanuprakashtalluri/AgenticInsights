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

            Map<String, Object> parsed = nlp.parse(req.message());
            String intent = (String) parsed.getOrDefault("intent", "help");
            @SuppressWarnings("unchecked") Map<String, String> initialEntities = (Map<String, String>) parsed.getOrDefault("entities", Map.of());
            initialEntities.putIfAbsent("rawText", req.message());
            if (initialEntities.containsKey("recipient") && !initialEntities.containsKey("recipientName")) {
                initialEntities.put("recipientName", initialEntities.get("recipient"));
            }

            ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);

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
            String object = entities.getOrDefault("object", "recognitions");
            ChatResponse resp = handleIntent(intent, entities, auth, userEmail);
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
        // managerName: "under <name>" (simple greedy name capture)
        if (!e.containsKey("managerName")) {
            java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)\\bunder\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+){0,3})\\b").matcher(raw);
            if (m.find()) {
                String name = m.group(1).trim().replaceAll("\\s+", " ");
                if (!name.equalsIgnoreCase("me")) e.put("managerName", name);
            }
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

    private ChatResponse handleIntent(String intent, Map<String, String> e, Authentication auth, String userEmail) {
        // Employee CRUD routing if explicitly targeted
        String object = e.get("object");
        String action = e.get("action");
        if ("employees".equalsIgnoreCase(object)) {
            if ("create".equalsIgnoreCase(action)) return createEmployeeViaChat(e, auth);
            if ("update".equalsIgnoreCase(action) || "edit".equalsIgnoreCase(action) || "promote".equalsIgnoreCase(action) || "demote".equalsIgnoreCase(action)) return updateEmployeeViaChat(e, auth);
            if ("delete".equalsIgnoreCase(action) || "remove".equalsIgnoreCase(action)) return deleteEmployeeViaChat(e, auth);
        }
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
                // Decide whether to show employees or recognitions; enrich filters from raw text for robustness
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
            String role = auth.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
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
        String role = auth.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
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
        String role = auth.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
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

    private ChatResponse buildEmployeeShowReply(Map<String, String> e, Authentication auth) {
        StringBuilder sb = new StringBuilder("Showing employees");
        String scope = e.get("scope");
        if (scope != null) {
            if ("TEAM".equalsIgnoreCase(scope)) sb.append(" of your team");
            else if ("UNIT".equalsIgnoreCase(scope)) sb.append(" of your unit");
        }
        String managerName = e.get("managerName");
        if ("true".equalsIgnoreCase(e.get("managerSelf"))) {
            sb.append(" under you");
        } else if (managerName != null && !managerName.isBlank()) {
            sb.append(" under ").append(managerName);
        }
        String roleFilter = e.get("roleFilter");
        if (roleFilter != null) {
            sb.append(" (role: ").append(roleFilter).append(")");
        }
        if ("true".equalsIgnoreCase(e.get("everyone"))) {
            sb.append(" (everyone)");
        }
        List<Map<String, Object>> items = listEmployeesAsItems(auth, e);
        // Fallback: if items empty, relax filters progressively
        if (items.isEmpty()) {
            boolean relaxed = false;
            Map<String,String> relaxedE = new HashMap<>(e);
            if (relaxedE.remove("roleFilter") != null) {
                items = listEmployeesAsItems(auth, relaxedE);
                relaxed = !items.isEmpty();
            }
            if (!relaxed && (relaxedE.containsKey("managerName") || "true".equalsIgnoreCase(relaxedE.get("managerSelf")))) {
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
        String userRole = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        String userEmail = authentication.getName();
        org.example.model.Employee actor = employeeRepository.findByEmail(userEmail).orElse(null);
        java.util.List<org.example.model.Employee> employees;
        if (userRole.equals("ROLE_EMPLOYEE")) {
            employees = employeeRepository.findByEmail(userEmail).map(java.util.List::of).orElse(java.util.List.of());
        } else if (userRole.equals("ROLE_TEAMLEAD")) {
            Long myManagerId = employeeRepository.findByEmail(userEmail).map(org.example.model.Employee::getId).orElse(-1L);
            employees = employeeRepository.findAllByManagerId(myManagerId, org.springframework.data.domain.Pageable.unpaged()).getContent();
        } else if (userRole.equals("ROLE_MANAGER")) {
            Long myUnitId = employeeRepository.findByEmail(userEmail).map(org.example.model.Employee::getUnitId).orElse(-1L);
            employees = employeeRepository.findAllByUnitId(myUnitId, org.springframework.data.domain.Pageable.unpaged()).getContent();
        } else {
            employees = employeeRepository.findAll(org.springframework.data.domain.Pageable.unpaged()).getContent();
        }
        // Hierarchical defaults for 'under me'
        if ("true".equalsIgnoreCase(e.get("managerSelf")) && actor != null) {
            final Long myId = actor.getId();
            // Default roleFilter based on requester role
            if (!e.containsKey("roleFilter")) {
                if (userRole.equals("ROLE_MANAGER")) e.put("roleFilter", "teamlead");
                else if (userRole.equals("ROLE_TEAMLEAD")) e.put("roleFilter", "employee");
            }
            employees = employees.stream().filter(emp -> myId.equals(emp.getManagerId())).toList();
        }
        // If a managerName filter is provided (e.g., "under David Brown"), narrow by hierarchy
        String managerName = e.get("managerName");
        if (managerName != null && !managerName.isBlank()) {
            var candidates = employeeRepository
                .findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(managerName, managerName, org.springframework.data.domain.Pageable.unpaged())
                .getContent();
            org.example.model.Employee targetManager = null;
            if (!candidates.isEmpty()) {
                String mnLc = managerName.toLowerCase(java.util.Locale.ROOT).trim();
                for (var c : candidates) {
                    String full = (c.getFirstName() + " " + c.getLastName()).toLowerCase(java.util.Locale.ROOT).trim();
                    if (full.equals(mnLc)) { targetManager = c; break; }
                }
                if (targetManager == null) targetManager = candidates.get(0);
            }
            if (targetManager != null) {
                final Long mgrId = targetManager.getId();
                // Default roleFilter based on target's role
                if (!e.containsKey("roleFilter")) {
                    String tr = String.valueOf(targetManager.getRole()).toLowerCase(java.util.Locale.ROOT);
                    if (tr.contains("manager")) e.put("roleFilter", "teamlead");
                    else if (tr.contains("teamlead")) e.put("roleFilter", "employee");
                }
                employees = employees.stream().filter(emp -> mgrId.equals(emp.getManagerId())).toList();
            } else {
                employees = java.util.List.of();
            }
        }
        // Role filter
        String roleFilter = e.get("roleFilter");
        if (roleFilter != null && !roleFilter.isBlank()) {
            String rf = roleFilter.toLowerCase(java.util.Locale.ROOT);
            employees = employees.stream().filter(emp -> rf.equals(String.valueOf(emp.getRole()).toLowerCase(java.util.Locale.ROOT))).toList();
            // Special case: teamlead asking for "teamleads under me" should include self if they are a teamleads
            if (employees.isEmpty() && "true".equalsIgnoreCase(e.get("managerSelf")) && rf.equals("teamlead") && userRole.equals("ROLE_TEAMLEAD") && actor != null) {
                java.util.List<org.example.model.Employee> withSelf = new java.util.ArrayList<>(employees);
                withSelf.add(actor);
                employees = withSelf;
            }
        }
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
            String result = approvalService.approveById(id);
            return result;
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
            String result = approvalService.rejectById(id, reason);
            return result;
        } catch (NumberFormatException ex) {
            return "The provided id is not a valid number.";
        }
    }
}
