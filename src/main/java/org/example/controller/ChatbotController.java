package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.LlmRecognitionService;
import org.example.service.UserService;
import org.example.repository.EmployeeRepository;
import org.example.model.RecognitionType;
import org.example.repository.RecognitionTypeRepository;
import org.example.repository.UserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;

import java.util.*;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {
    private static final Logger log = LoggerFactory.getLogger(ChatbotController.class);

    private final ChatHistoryService history;
    private final CreateRecognitionService createService;
    private final LlmRecognitionService llmService;
    private final EmployeeRepository employeeRepository;
    private final RecognitionTypeRepository recognitionTypeRepository;
    private final UserRepository userRepository;
    private final UserService userService;

    public ChatbotController(ChatHistoryService history, CreateRecognitionService createService, LlmRecognitionService llmService, EmployeeRepository employeeRepository, RecognitionTypeRepository recognitionTypeRepository, UserRepository userRepository, UserService userService) {
        this.history = history;
        this.createService = createService;
        this.llmService = llmService;
        this.employeeRepository = employeeRepository;
        this.recognitionTypeRepository = recognitionTypeRepository;
        this.userRepository = userRepository;
        this.userService = userService;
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
            log.info("[Chatbot] Incoming /message request: {}", req.message());
            String userEmail = (auth != null ? auth.getName() : "anonymous");
            history.append(userEmail, "user", req.message());

            // LLM-first: derive intent/object/entities using the LLM service; seed with rawText
            Map<String, String> llmSeed = new HashMap<>();
            llmSeed.put("rawText", req.message());
            Map<String, String> initialEntities = llmService.extractQueryEntities(req.message(), llmSeed);
            log.info("[Chatbot] LLM extracted entities: {}", initialEntities);
            String intent = Optional.ofNullable(initialEntities.get("intent")).orElse("help");
            log.info("[Chatbot] Detected intent: {}", intent);
            // Normalize common aliases
            initialEntities.putIfAbsent("rawText", req.message());
            if (initialEntities.containsKey("recipient") && !initialEntities.containsKey("recipientName")) {
                initialEntities.put("recipientName", initialEntities.get("recipient"));
            }

            ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);

            // --- Begin: Employee update intent (e.g., change manager) ---
            if ("update".equalsIgnoreCase(intent)
                && ("employee".equalsIgnoreCase(initialEntities.get("object"))
                    || "employees".equalsIgnoreCase(initialEntities.get("object")))) {
                log.info("[Chatbot] Employee update intent handling for rawText='{}'", initialEntities.get("rawText"));
                Map<String,String> entities = new HashMap<>(initialEntities);
                String raw = Optional.ofNullable(entities.get("rawText")).orElse("");
                // Pattern: "change the manager of John Doe from David Brown to Carol Wiliams"
                java.util.regex.Matcher changeMgr = java.util.regex.Pattern.compile(
                    "change the manager of\\s+([a-zA-Z. ]+?)\\s+from\\s+([a-zA-Z. ]+?)\\s+to\\s+([a-zA-Z. ]+)",
                    java.util.regex.Pattern.CASE_INSENSITIVE
                ).matcher(raw);
                if (changeMgr.find()) {
                    String employeeName = changeMgr.group(1).trim().replaceAll("\\s+", " ");
                    String oldManagerName = changeMgr.group(2).trim().replaceAll("\\s+", " ");
                    String newManagerName = changeMgr.group(3).trim().replaceAll("\\s+", " ");
                    log.info("[Chatbot] Parsed manager-change phrase -> employee='{}', oldManager='{}', newManager='{}'",
                             employeeName, oldManagerName, newManagerName);
                    // Resolve employee
                    Optional<org.example.model.Employee> empOpt = Optional.empty();
                    String[] empParts = employeeName.split(" ");
                    if (empParts.length >= 2) {
                        empOpt = employeeRepository.findByFirstNameAndLastName(empParts[0], empParts[empParts.length - 1]);
                        log.info("[Chatbot] Lookup employee '{} {}': {}",
                                 empParts[0], empParts[empParts.length - 1], empOpt.isPresent() ? "FOUND" : "NOT FOUND");
                        // Fallback: infer email first.last@company.com if not found
                        if (empOpt.isEmpty()) {
                            String inferredEmail = (empParts[0] + "." + empParts[empParts.length - 1] + "@company.com").toLowerCase();
                            empOpt = employeeRepository.findByEmail(inferredEmail);
                            log.info("[Chatbot] Fallback lookup employee by email '{}': {}",
                                     inferredEmail, empOpt.isPresent() ? "FOUND" : "NOT FOUND");
                        }
                    }
                    // Resolve new manager
                    Optional<org.example.model.Employee> mgrOpt = Optional.empty();
                    String[] mgrParts = newManagerName.split(" ");
                    if (mgrParts.length >= 2) {
                        mgrOpt = employeeRepository.findByFirstNameAndLastName(mgrParts[0], mgrParts[mgrParts.length - 1]);
                        log.info("[Chatbot] Lookup new manager '{} {}': {}", mgrParts[0], mgrParts[mgrParts.length - 1], mgrOpt.isPresent() ? "FOUND" : "NOT FOUND");
                        if (mgrOpt.isEmpty()) {
                            String inferredMgrEmail = (mgrParts[0] + "." + mgrParts[mgrParts.length - 1] + "@company.com").toLowerCase();
                            mgrOpt = employeeRepository.findByEmail(inferredMgrEmail);
                            log.info("[Chatbot] Fallback lookup new manager by email '{}': {}", inferredMgrEmail, mgrOpt.isPresent() ? "FOUND" : "NOT FOUND");
                        }
                        // Additional fallback: try alternate spellings (e.g., Williams for Wiliams)
                        if (mgrOpt.isEmpty() && mgrParts[mgrParts.length - 1].endsWith("s")) {
                            String altLastName = mgrParts[mgrParts.length - 1].replace("s", "");
                            mgrOpt = employeeRepository.findByFirstNameAndLastName(mgrParts[0], altLastName);
                            log.info("[Chatbot] Fallback lookup new manager by alt last name '{} {}': {}", mgrParts[0], altLastName, mgrOpt.isPresent() ? "FOUND" : "NOT FOUND");
                            if (mgrOpt.isEmpty()) {
                                String altEmail = (mgrParts[0] + "." + altLastName + "@company.com").toLowerCase();
                                mgrOpt = employeeRepository.findByEmail(altEmail);
                                log.info("[Chatbot] Fallback lookup new manager by alt email '{}': {}", altEmail, mgrOpt.isPresent() ? "FOUND" : "NOT FOUND");
                            }
                        }
                        // Fallback: try to find by role if still not found
                        if (mgrOpt.isEmpty()) {
                            List<org.example.model.Employee> allEmployees = employeeRepository.findAll();
                            for (org.example.model.Employee candidate : allEmployees) {
                                String role = candidate.getRole();
                                if (("manager".equalsIgnoreCase(role) || "teamlead".equalsIgnoreCase(role)) && candidate.getFirstName().equalsIgnoreCase(mgrParts[0]) && candidate.getLastName().toLowerCase().contains(mgrParts[mgrParts.length - 1].toLowerCase())) {
                                    mgrOpt = Optional.of(candidate);
                                    log.info("[Chatbot] Fallback lookup new manager by role and partial last name: {} {}", candidate.getFirstName(), candidate.getLastName());
                                    break;
                                }
                            }
                        }
                        // Fuzzy match fallback for minor typos
                        if (mgrOpt.isEmpty()) {
                            String targetFirst = mgrParts[0].toLowerCase();
                            String targetLast = mgrParts[mgrParts.length - 1].toLowerCase();
                            List<org.example.model.Employee> allEmployees = employeeRepository.findAll();
                            for (org.example.model.Employee candidate : allEmployees) {
                                String role = candidate.getRole();
                                if (("manager".equalsIgnoreCase(role) || "teamlead".equalsIgnoreCase(role))) {
                                    String candFirst = candidate.getFirstName().toLowerCase();
                                    String candLast = candidate.getLastName().toLowerCase();
                                    // Fuzzy: substring containment or Levenshtein distance <= 2
                                    if ((candFirst.contains(targetFirst) || targetFirst.contains(candFirst)) && (candLast.contains(targetLast) || targetLast.contains(candLast) || levenshteinDistance(candLast, targetLast) <= 2)) {
                                        mgrOpt = Optional.of(candidate);
                                        log.info("[Chatbot] Fuzzy fallback lookup new manager: {} {}", candidate.getFirstName(), candidate.getLastName());
                                        break;
                                    }
                                }
                            }
                        }
                    }
                    if (empOpt.isEmpty()) {
                        String msg = "I couldn't find an employee named '" + employeeName + "'. Please check the name or specify the employee id/email.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                    if (mgrOpt.isEmpty()) {
                        String msg = "I couldn't find a manager named '" + newManagerName + "'. Please check the name or specify the manager id.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                    org.example.model.Employee emp = empOpt.get();
                    org.example.model.Employee mgr = mgrOpt.get();
                    entities.put("id", String.valueOf(emp.getId()));
                    if (emp.getEmail() != null) entities.put("email", emp.getEmail());
                    entities.put("managerId", String.valueOf(mgr.getId()));
                    log.info("[Chatbot] Resolved manager change: employeeId={}, newManagerId={}", emp.getId(), mgr.getId());
                    ChatResponse resp = updateEmployeeViaChat(entities, auth);
                    history.append(userEmail, "bot", resp.reply());
                    return ResponseEntity.ok(resp);
                } else {
                    log.info("[Chatbot] Employee update intent detected but no manager-change pattern matched; falling back to generic handling");
                }
            }
            // --- End: Employee update intent ---

            // --- Begin: Employee create multi-turn flow ---
            if (pending != null && "employee".equals(pending.entities.getOrDefault("pendingType", ""))) {
                // Resume pending employee creation
                Map<String, String> fields = new HashMap<>(pending.entities);
                // Always use latest follow-up text for inference
                fields.put("rawText", req.message());
                // Extract new info from user message (pin intent/object to avoid drift)
                String pinnedIntent = fields.get("intent");
                String pinnedObject = fields.get("object");
                org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), fields, null);
                fields.putAll(result.fields);
                if (pinnedIntent != null) fields.put("intent", pinnedIntent);
                if (pinnedObject != null) fields.put("object", pinnedObject);
                fields.put("pendingType", "employee");
                // --- Enhancement: Parse name (lowercase/comma supported) and auto-generate email ---
                if (fields.get("firstName") == null || fields.get("lastName") == null) {
                    String raw = Optional.ofNullable(fields.get("rawText")).orElse("").trim();
                    // Pattern A: "first name is X, last name is Y"
                    java.util.regex.Matcher mA = java.util.regex.Pattern.compile("(?i)first\s*name\s*(?:is|:)\s*([a-zA-Z]+).*last\s*name\s*(?:is|:)\s*([a-zA-Z]+)").matcher(raw);
                    if (mA.find()) {
                        fields.put("firstName", mA.group(1));
                        fields.put("lastName", mA.group(2));
                    } else {
                        // Pattern B: "X, Y" (comma-separated)
                        java.util.regex.Matcher mB = java.util.regex.Pattern.compile("(?i)^\s*([a-zA-Z]+)\s*,\s*([a-zA-Z]+)\s*$").matcher(raw);
                        if (mB.find()) {
                            fields.put("firstName", mB.group(1));
                            fields.put("lastName", mB.group(2));
                        } else {
                            // Pattern C: two words
                            java.util.regex.Matcher mC = java.util.regex.Pattern.compile("(?i)^\s*([a-zA-Z]+)\s+([a-zA-Z]+)\s*$").matcher(raw);
                            if (mC.find()) {
                                fields.put("firstName", mC.group(1));
                                fields.put("lastName", mC.group(2));
                            }
                        }
                    }
                }
                if (fields.get("email") == null && fields.get("firstName") != null && fields.get("lastName") != null) {
                    String baseLocal = (fields.get("firstName") + "." + fields.get("lastName")).toLowerCase().replaceAll("\\s+", "");
                    String domain = "@company.com";
                    String candidate = baseLocal + domain;
                    int suffix = 2;
                    while (employeeRepository.findByEmail(candidate).isPresent() || userRepository.existsByUsername(candidate)) {
                        candidate = baseLocal + suffix + domain;
                        suffix++;
                    }
                    fields.put("email", candidate);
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
                        Optional<org.example.model.Employee> mgr = employeeRepository.findByFirstNameAndLastName(parts[0], parts[parts.length - 1]);
                        if (mgr.isEmpty()) {
                            String inferredEmail = (parts[0] + "." + parts[parts.length - 1] + "@company.com").toLowerCase();
                            mgr = employeeRepository.findByEmail(inferredEmail);
                        }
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

            // --- Begin: Recognition Type update multi-turn flow (resume) ---
            if (pending != null && "recognition_type_update".equals(pending.entities.getOrDefault("pendingType", ""))) {
                Map<String, String> fields = new HashMap<>(pending.entities);
                // Use latest follow-up text for inference
                fields.put("rawText", req.message());
                try {
                    // Pin original intent/object from pending, so follow-up LLM extraction can't flip them
                    String pinnedIntent = fields.get("intent");
                    String pinnedObject = fields.get("object");
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), fields, null);
                    fields.putAll(result.fields);
                    if (pinnedIntent != null) fields.put("intent", pinnedIntent);
                    if (pinnedObject != null) fields.put("object", pinnedObject);
                    String idStr = fields.getOrDefault("id", null);
                    java.util.UUID uuid = null; Long id = null;
                    if (idStr != null && !idStr.isBlank()) {
                        try { id = Long.parseLong(idStr); } catch (Exception ignore) {}
                        try { uuid = java.util.UUID.fromString(idStr); } catch (Exception ignore) {}
                    }
                    String newName = fields.getOrDefault("typeName", null);
                    // Fallback: infer typeName directly from the follow-up if LLM didn’t extract it
                    if (newName == null || newName.isBlank()) {
                        String raw = Optional.ofNullable(fields.get("rawText")).orElse(req.message()).trim();
                        // Try a few friendly patterns like: "name is X", "rename to X", "type name X"
                        java.util.regex.Matcher m1 = java.util.regex.Pattern.compile("(?i)^(?:name(?:\\s+is)?|type\\s*name|rename(?:\\s+to)?|to)\\s*[:\\-]?\\s*(.+)$").matcher(raw);
                        if (m1.find()) {
                            newName = m1.group(1).trim();
                        } else {
                            // As a pragmatic fallback: if it’s a short phrase/word, treat the whole message as the new name
                            if (!raw.isBlank() && raw.length() <= 60) {
                                newName = raw;
                            }
                        }
                        if (newName != null && !newName.isBlank()) {
                            fields.put("typeName", newName);
                        }
                    }
                    // Permission check
                    String role = (auth != null && auth.getAuthorities() != null)
                        ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                        : "";
                    if (!(role.toUpperCase().contains("MANAGER") || role.toUpperCase().contains("ADMIN"))) {
                        history.setPendingCreate(userEmail, null);
                        String msg = "Only managers can perform this operation on recognition types.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), fields));
                    }
                    Optional<RecognitionType> opt = Optional.empty();
                    if (id != null) opt = recognitionTypeRepository.findById(id);
                    else if (uuid != null) opt = recognitionTypeRepository.findByUuid(uuid);
                    if (opt.isEmpty()) {
                        history.setPendingCreate(userEmail, null);
                        String msg = "Recognition type not found for update.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), fields));
                    }
                    if (newName == null || newName.isBlank()) {
                        ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                        pc.entities.putAll(fields);
                        pc.entities.put("pendingType", "recognition_type_update");
                        pc.entities.put("id", idStr);
                        pc.awaiting = "typeName";
                        history.setPendingCreate(userEmail, pc);
                        String prompt = "Please provide the new name for the recognition type.";
                        history.append(userEmail, "bot", prompt);
                        return ResponseEntity.ok(new ChatResponse(prompt, List.of(), fields));
                    }
                    RecognitionType t = opt.get();
                    t.setTypeName(newName);
                    RecognitionType saved = recognitionTypeRepository.save(t);
                    history.setPendingCreate(userEmail, null);
                    String msg = "Recognition type updated: " + saved.getTypeName();
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(Map.of("id", saved.getId(), "typeName", saved.getTypeName())), fields));
                } catch (Exception ex) {
                    String msg = "I had trouble contacting the AI service. Please try again in a moment.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), pending.entities));
                }
            }
            // --- End: Recognition Type update multi-turn flow (resume) ---

            if (pending != null) {
                try {
                    // Pin original intent/object from pending to keep flow consistent
                    String pinnedIntent = pending.entities.get("intent");
                    String pinnedObject = pending.entities.get("object");
                    // Use latest follow-up text
                    pending.entities.put("rawText", req.message());
                    org.example.service.LlmRecognitionService.LlmExtractionResult result = llmService.extract(req.message(), pending.entities, null);
                    // normalize recipient
                    if (result.fields.containsKey("recipient") && !result.fields.containsKey("recipientName")) {
                        result.fields.put("recipientName", result.fields.get("recipient"));
                    }
                    result.fields.putIfAbsent("rawText", req.message());
                    pending.entities.clear();
                    pending.entities.putAll(result.fields);
                    if (pinnedIntent != null) pending.entities.put("intent", pinnedIntent);
                    if (pinnedObject != null) pending.entities.put("object", pinnedObject);
                    if (result.complete) {
                        history.setPendingCreate(userEmail, null);
                        String reply = createService.create(result.fields, auth);
                        history.append(userEmail, "bot", reply);
                        return ResponseEntity.ok(new ChatResponse(reply, List.of(), result.fields));
                    }
                    pending.awaiting = String.join(",", result.missing);
                    history.setPendingCreate(userEmail, pending);
                    history.append(userEmail, "bot", result.followupPrompt);
                    return ResponseEntity.ok(new ChatResponse(result.followupPrompt, List.of(), pending.entities));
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
                    // Ask the LLM to extract fields first; pin intent/object to avoid drift
                    try {
                        Map<String,String> seeded = new HashMap<>(entities);
                        seeded.put("object", "employees");
                        seeded.put("intent", "create");
                        seeded.putIfAbsent("rawText", req.message());
                        org.example.service.LlmRecognitionService.LlmExtractionResult llm = llmService.extract(req.message(), seeded, null);
                        entities.putAll(llm.fields);
                        entities.put("object", "employees");
                        entities.put("intent", "create");
                        entities.putIfAbsent("rawText", req.message());
                    } catch (Exception ex) {
                        log.warn("[Chatbot] LLM extract failed during initial employee create; continuing with fallbacks: {}", ex.getMessage());
                    }
                    // --- Enhancement: Parse name and auto-generate email (lowercase/comma supported) ---
                    if ((entities.get("firstName") == null || entities.get("lastName") == null)) {
                        String name = entities.getOrDefault("name", "");
                        String raw = entities.getOrDefault("rawText", "");
                        // Prefer name after 'employee '
                        String nameSeg = null;
                        int empIdx = raw.toLowerCase().lastIndexOf("employee ");
                        if (empIdx >= 0) {
                            nameSeg = raw.substring(empIdx + "employee ".length());
                            int cut = nameSeg.toLowerCase().indexOf(" under ");
                            if (cut >= 0) nameSeg = nameSeg.substring(0, cut);
                            nameSeg = nameSeg.trim();
                        }
                        boolean setFromSeg = false;
                        if (name.isBlank() && nameSeg != null && !nameSeg.isBlank()) {
                            if (nameSeg.contains(",")) {
                                String[] parts = nameSeg.split(",");
                                if (parts.length >= 2) {
                                    String fn = parts[0].trim();
                                    String ln = parts[1].trim();
                                    if (!fn.isBlank() && !ln.isBlank() && fn.length() > 1) {
                                        entities.put("firstName", fn);
                                        entities.put("lastName", ln);
                                        setFromSeg = true;
                                    }
                                }
                            }
                            if (!setFromSeg) {
                                Set<String> stops = Set.of("a","an","the","new");
                                String[] toks = nameSeg.split("\\s+");
                                List<String> picked = new ArrayList<>();
                                for (String t : toks) {
                                    if (t.isBlank()) continue;
                                    String tl = t.toLowerCase();
                                    if (stops.contains(tl)) continue;
                                    picked.add(t);
                                    if (picked.size() == 2) break;
                                }
                                if (picked.size() == 2 && picked.get(0).length() > 1) {
                                    entities.put("firstName", picked.get(0));
                                    entities.put("lastName", picked.get(1));
                                    setFromSeg = true;
                                }
                            }
                        }
                        if (!setFromSeg && (entities.get("firstName") == null || entities.get("lastName") == null)) {
                            if (name.isBlank()) {
                                java.util.regex.Matcher mEmp = java.util.regex.Pattern.compile("(?i)(?:employee|create|add)\\s+([a-zA-Z]+(?:\\s*,\\s*|\\s+)[a-zA-Z]+)").matcher(raw);
                                if (mEmp.find()) name = mEmp.group(1);
                                if (name.isBlank()) {
                                    java.util.regex.Matcher mB = java.util.regex.Pattern.compile("(?i)^\\s*([a-zA-Z]+)\\s*,\\s*([a-zA-Z]+)\\s*$").matcher(raw);
                                    if (mB.find()) name = mB.group(1) + "," + mB.group(2);
                                }
                                if (name.isBlank()) {
                                    java.util.regex.Matcher mC = java.util.regex.Pattern.compile("(?i)^\\s*([a-zA-Z]+)\\s+([a-zA-Z]+)\\s*$").matcher(raw);
                                    if (mC.find()) name = mC.group(1) + " " + mC.group(2);
                                }
                            }
                            if (!name.isBlank()) {
                                if (name.contains(",")) {
                                    String[] parts = name.split(",");
                                    if (parts.length >= 2) {
                                        entities.put("firstName", parts[0].trim());
                                        entities.put("lastName", parts[1].trim());
                                    }
                                } else {
                                    String[] parts = name.trim().split("\\s+");
                                    if (parts.length >= 2) {
                                        entities.put("firstName", parts[0]);
                                        entities.put("lastName", parts[parts.length - 1]);
                                    }
                                }
                            }
                        }
                    }
                    if (entities.get("email") == null && entities.get("firstName") != null && entities.get("lastName") != null) {
                        String baseLocal = (entities.get("firstName") + "." + entities.get("lastName")).toLowerCase().replaceAll("\\s+", "");
                        String domain = "@company.com";
                        String candidate = baseLocal + domain;
                        int suffix = 2;
                        while (employeeRepository.findByEmail(candidate).isPresent() || userRepository.existsByUsername(candidate)) {
                            candidate = baseLocal + suffix + domain;
                            suffix++;
                        }
                        entities.put("email", candidate);
                    }
                    // Extract manager name from 'under <name>' (allow lowercase and single token)
                    if (entities.get("managerId") == null && entities.get("managerName") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(?i)under\\s+([a-zA-Z]+(?:\\s+[a-zA-Z]+)?)").matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("managerName", m.group(1).trim());
                    }
                    // Resolve managerId from managerName
                    if (entities.get("managerId") == null && entities.get("managerName") != null) {
                        String managerName = entities.get("managerName");
                        String[] parts = managerName.trim().split("\\s+");
                        Optional<org.example.model.Employee> mgr = Optional.empty();
                        if (parts.length >= 2) {
                            mgr = employeeRepository.findByFirstNameAndLastName(parts[0], parts[parts.length - 1]);
                            if (mgr.isEmpty()) {
                                String inferredEmail = (parts[0] + "." + parts[parts.length - 1] + "@company.com").toLowerCase();
                                mgr = employeeRepository.findByEmail(inferredEmail);
                            }
                        } else if (parts.length == 1) {
                            String first = parts[0];
                            for (org.example.model.Employee cand : employeeRepository.findAll()) {
                                if (cand.getFirstName() != null && cand.getFirstName().equalsIgnoreCase(first)) {
                                    String role = Optional.ofNullable(cand.getRole()).orElse("").toLowerCase();
                                    if (role.contains("manager") || role.contains("teamlead")) { mgr = Optional.of(cand); break; }
                                }
                            }
                        }
                        mgr.ifPresent(employee -> entities.put("managerId", String.valueOf(employee.getId())));
                    }
                    // --- Fallback extraction for unitId, joiningDate remains unchanged ---
                    // Extract unitId from phrases like 'unit 101'
                    if (entities.get("unitId") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("unit\\s*(\\d+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("unitId", m.group(1));
                    }
                    // Extract joiningDate from date-like phrases (dd/MM/yyyy or dd/MM/yyyy, HH:mm:ss)
                    if (entities.get("joiningDate") == null) {
                        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{2}/\\d{2}/\\d{4}(?:, \\d{2}:\\d{2}:\\d{2})?)").matcher(entities.getOrDefault("rawText", ""));
                        if (m.find()) entities.put("joiningDate", m.group(1));
                    }
                    // Check for required fields (email is auto if names present)
                    List<String> missing = new ArrayList<>();
                    if (entities.get("firstName") == null) missing.add("first name");
                    if (entities.get("lastName") == null) missing.add("last name");
                    if (entities.get("email") == null && entities.get("firstName") != null && entities.get("lastName") != null) {
                        // Should have been auto-generated; safeguard
                        String baseLocal = (entities.get("firstName") + "." + entities.get("lastName")).toLowerCase().replaceAll("\\s+", "");
                        String domain = "@company.com";
                        String candidate = baseLocal + domain;
                        int suffix = 2;
                        while (employeeRepository.findByEmail(candidate).isPresent() || userRepository.existsByUsername(candidate)) {
                            candidate = baseLocal + suffix + domain;
                            suffix++;
                        }
                        entities.put("email", candidate);
                    }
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
                // --- Begin: Recognition Type create multi-turn flow (initiate) ---
                if ("recognition_types".equalsIgnoreCase(entities.get("object")) || "recognition_type".equalsIgnoreCase(entities.get("object"))) {
                    String typeName = entities.getOrDefault("typeName", null);
                    String role = (auth != null && auth.getAuthorities() != null)
                        ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                        : "";
                    if (!(role.toUpperCase().contains("MANAGER") || role.toUpperCase().contains("ADMIN"))) {
                        String msg = "Only managers can perform this operation on recognition types.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                    if (typeName == null || typeName.isBlank()) {
                        String msg = "Please provide the type name to create a recognition type.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                    RecognitionType t = new RecognitionType();
                    t.setTypeName(typeName);
                    t.setCreatedAt(java.time.Instant.now());
                    // Set createdBy to the current user's employee id
                    org.example.model.Employee creator = auth != null ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
                    if (creator != null) {
                        t.setCreatedBy(creator.getId());
                    }
                    RecognitionType saved = recognitionTypeRepository.save(t);
                    // reuse existing 'creator' variable from above to build label
                    String createdByLabel = creator != null ? (Optional.ofNullable(creator.getFirstName()).orElse(creator.getEmail()!=null?creator.getEmail():"user") + (creator.getLastName()!=null?" "+creator.getLastName():"")) : (auth!=null?auth.getName():"unknown");
                    String msg = "Recognition type created: " + saved.getTypeName() + " (by " + createdByLabel + ")";
                    history.append(userEmail, "bot", msg);
                    Map<String,Object> item = new LinkedHashMap<>();
                    item.put("id", saved.getId());
                    item.put("typeName", saved.getTypeName());
                    item.put("createdBy", saved.getCreatedBy());
                    item.put("createdAt", saved.getCreatedAt()!=null?saved.getCreatedAt().toString():null);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(item), entities));
                }
                // --- End: Recognition Type create multi-turn flow (initiate) ---
                // --- Begin: Recognition Type update/delete multi-turn flow (initiate) ---
                if ("recognition_types".equalsIgnoreCase(entities.get("object")) || "recognition_type".equalsIgnoreCase(entities.get("object"))) {
                    String credIntent = entities.getOrDefault("intent", "");
                    if ("update".equalsIgnoreCase(credIntent)) {
                        String idStr = entities.getOrDefault("id", null);
                        String typeName = entities.getOrDefault("typeName", null);
                        java.util.UUID uuid = null;
                        Long id = null;
                        if (idStr != null && !idStr.isBlank()) {
                            try { id = Long.parseLong(idStr); } catch (Exception ignore) {}
                            try { uuid = java.util.UUID.fromString(idStr); } catch (Exception ignore) {}
                        }
                        String role = (auth != null && auth.getAuthorities() != null)
                            ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                            : "";
                        if (!(role.toUpperCase().contains("MANAGER") || role.toUpperCase().contains("ADMIN"))) {
                            String msg = "Only managers can perform this operation on recognition types.";
                            history.append(userEmail, "bot", msg);
                            return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                        }
                        Optional<RecognitionType> opt = Optional.empty();
                        if (id != null) opt = recognitionTypeRepository.findById(id);
                        else if (uuid != null) opt = recognitionTypeRepository.findByUuid(uuid);
                        if (opt.isEmpty()) {
                            String msg = "Recognition type not found for update.";
                            history.append(userEmail, "bot", msg);
                            return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                        }
                        // If missing new name, start follow-up
                        if (typeName == null || typeName.isBlank()) {
                            ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                            pc.entities.putAll(initialEntities);
                            pc.entities.put("pendingType", "recognition_type_update");
                            pc.entities.put("id", idStr);
                            pc.awaiting = "typeName";
                            history.setPendingCreate(userEmail, pc);
                            String prompt = "Please provide the new name for the recognition type.";
                            history.append(userEmail, "bot", prompt);
                            return ResponseEntity.ok(new ChatResponse(prompt, List.of(), pc.entities));
                        }
                        RecognitionType t = opt.get();
                        t.setTypeName(typeName);
                        recognitionTypeRepository.save(t);
                        String msg = "Recognition type updated: " + t.getTypeName();
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(Map.of("id", t.getId(), "typeName", t.getTypeName())), initialEntities));
                    } else if ("delete".equalsIgnoreCase(credIntent)) {
                        String idStr = entities.getOrDefault("id", null);
                        java.util.UUID uuid = null;
                        Long id = null;
                        if (idStr != null && !idStr.isBlank()) {
                            try { id = Long.parseLong(idStr); } catch (Exception ignore) {}
                            try { uuid = java.util.UUID.fromString(idStr); } catch (Exception ignore) {}
                        }
                        String role = (auth != null && auth.getAuthorities() != null)
                            ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                            : "";
                        if (!(role.toUpperCase().contains("MANAGER") || role.toUpperCase().contains("ADMIN"))) {
                            String msg = "Only managers can perform this operation on recognition types.";
                            history.append(userEmail, "bot", msg);
                            return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                        }
                        Optional<RecognitionType> opt = Optional.empty();
                        if (id != null) opt = recognitionTypeRepository.findById(id);
                        else if (uuid != null) opt = recognitionTypeRepository.findByUuid(uuid);
                        if (opt.isEmpty()) {
                            String msg = "Recognition type not found for delete.";
                            history.append(userEmail, "bot", msg);
                            return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                        }
                        recognitionTypeRepository.deleteById(opt.get().getId());
                        String msg = "Recognition type deleted.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                }
                // --- End: Recognition Type update/delete multi-turn flow (initiate) ---
                // For other cases, defer to intent handling
                ChatResponse resp = handleIntent(intent, initialEntities, auth, userEmail);
                history.append(userEmail, "bot", resp.reply());
                return ResponseEntity.ok(resp);
            }
            // --- Begin: Employee delete intent ---
            if ("delete".equalsIgnoreCase(intent)
                && ("employee".equalsIgnoreCase(initialEntities.get("object"))
                    || "employees".equalsIgnoreCase(initialEntities.get("object")))) {
                log.info("[Chatbot] Employee delete intent handling for rawText='{}'", initialEntities.get("rawText"));
                Map<String,String> entities = new HashMap<>(initialEntities);
                String raw = Optional.ofNullable(entities.get("rawText")).orElse("");
                java.util.regex.Matcher m = java.util.regex.Pattern.compile("delete\\s+employee\\s+([a-zA-Z. ]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
                String employeeName;
                if (m.find()) {
                    employeeName = m.group(1).trim().replaceAll("\\s+", " ");
                } else {
                    employeeName = entities.get("recipientName");
                }
                if (employeeName == null || employeeName.isBlank()) {
                    String msg = "Please specify the employee to delete (e.g., 'delete employee John Doe').";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                Optional<org.example.model.Employee> empOpt = Optional.empty();
                String[] parts = employeeName.split(" ");
                if (parts.length >= 2) {
                    empOpt = employeeRepository.findByFirstNameAndLastName(parts[0], parts[parts.length - 1]);
                    log.info("[Chatbot] Lookup employee '{} {}': {}", parts[0], parts[parts.length - 1], empOpt.isPresent() ? "FOUND" : "NOT FOUND");
                    if (empOpt.isEmpty()) {
                        String inferredEmail = (parts[0] + "." + parts[parts.length - 1] + "@company.com").toLowerCase();
                        empOpt = employeeRepository.findByEmail(inferredEmail);
                        log.info("[Chatbot] Fallback lookup employee by email '{}': {}", inferredEmail, empOpt.isPresent() ? "FOUND" : "NOT FOUND");
                    }
                }
                if (empOpt.isEmpty()) {
                    String msg = "I couldn't find an employee named '" + employeeName + "'. Please check the name or specify the employee id/email.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                org.example.model.Employee emp = empOpt.get();
                entities.put("id", String.valueOf(emp.getId()));
                if (emp.getEmail() != null) entities.put("email", emp.getEmail());
                log.info("[Chatbot] Resolved employee for delete: employeeId={}", emp.getId());
                ChatResponse resp = deleteEmployeeViaChat(entities, auth);
                history.append(userEmail, "bot", resp.reply());
                return ResponseEntity.ok(resp);
            }
            // --- End: Employee delete intent ---

            // --- Begin: Employee promote/demote intent ---
            if (("promote".equalsIgnoreCase(intent) || "demote".equalsIgnoreCase(intent))
                && ("employee".equalsIgnoreCase(initialEntities.get("object"))
                    || "employees".equalsIgnoreCase(initialEntities.get("object")))) {
                String action = intent.toLowerCase();
                log.info("[Chatbot] Employee {} intent handling for rawText='{}'", action, initialEntities.get("rawText"));
                Map<String,String> entities = new HashMap<>(initialEntities);
                String raw = Optional.ofNullable(entities.get("rawText")).orElse("");
                // Accept both 'demote vera baker' and 'demote employee vera baker'
                java.util.regex.Matcher pm = java.util.regex.Pattern.compile(action+"(?: employee)? ([a-zA-Z. ]+)", java.util.regex.Pattern.CASE_INSENSITIVE).matcher(raw);
                String employeeName = pm.find() ? pm.group(1).trim().replaceAll("\\s+", " ") : entities.get("recipientName");
                if (employeeName == null || employeeName.isBlank()) {
                    String msg = "Please specify the employee to " + action + " (e.g., '"+action+" employee John Doe').";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                Optional<org.example.model.Employee> empOpt = Optional.empty();
                String[] parts = employeeName.split(" ");
                if (parts.length >= 2) {
                    empOpt = employeeRepository.findByFirstNameAndLastName(parts[0], parts[parts.length - 1]);
                    if (empOpt.isEmpty()) {
                        String inferredEmail = (parts[0] + "." + parts[parts.length - 1] + "@company.com").toLowerCase();
                        empOpt = employeeRepository.findByEmail(inferredEmail);
                    }
                }
                if (empOpt.isEmpty()) {
                    String msg = "I couldn't find an employee named '" + employeeName + "'. Please check the name or specify the employee id/email.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                org.example.model.Employee target = empOpt.get();
                org.example.model.Employee actor = auth != null ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
                String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                    : "";
                if (actor == null) {
                    String msg = "You are not allowed to update this employee.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                boolean isTeamleadOfTarget = (target.getManagerId() != null && target.getManagerId().equals(actor.getId()));
                boolean isManagerOfUnit = (actor.getUnitId() != null && actor.getUnitId().equals(target.getUnitId()));
                List<String> ladder = List.of("employee","teamlead","manager","admin");
                String currentRole = Optional.ofNullable(target.getRole()).orElse("employee").toLowerCase();
                int idx = ladder.indexOf(currentRole);
                int newIdx = "promote".equals(action) ? Math.min(idx+1, ladder.size()-1) : Math.max(idx-1, 0);
                String newRole = ladder.get(newIdx);
                if (role.toUpperCase().contains("TEAMLEAD")) {
                    if (!isTeamleadOfTarget || !( ("promote".equals(action) && currentRole.equals("employee") && newRole.equals("teamlead")) || ("demote".equals(action) && currentRole.equals("teamlead") && newRole.equals("employee")) )) {
                        String msg = "Teamleads can only promote employees to teamlead or demote teamleads to employee.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                } else if (role.toUpperCase().contains("MANAGER")) {
                    if (!isManagerOfUnit || ("promote".equals(action) && newRole.equals("admin"))) {
                        String msg = !isManagerOfUnit ? "Managers can only modify roles within their unit." : "Managers cannot promote to admin.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                    }
                } else if (role.toUpperCase().contains("ADMIN")) {
                    // ADMIN: no-op for now
                } else {
                    String msg = "You are not allowed to update this employee.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                if (newRole.equals(currentRole)) {
                    String msg = ("promote".equals(action) ? "Already at highest level." : "Already at lowest level.");
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                log.info("[Chatbot] Before role change: id={}, role={}", target.getId(), target.getRole());
                target.setRole(newRole);
                org.example.model.Employee saved = employeeRepository.save(target);
                log.info("[Chatbot] After role change: id={}, role={}, changedBy={}", saved.getId(), saved.getRole(), actor.getId());
                Map<String,Object> item = new LinkedHashMap<>();
                item.put("id", saved.getId());
                item.put("firstName", saved.getFirstName());
                item.put("lastName", saved.getLastName());
                item.put("email", saved.getEmail());
                item.put("role", saved.getRole());
                item.put("unitId", saved.getUnitId());
                item.put("managerId", saved.getManagerId());
                String msg = ("promote".equals(action) ? "Employee promoted." : "Employee demoted.");
                history.append(userEmail, "bot", msg);
                return ResponseEntity.ok(new ChatResponse(msg, List.of(item), entities));
            }
            // --- End: Employee promote/demote intent ---

            // --- Begin: Recognition Type CRED intent ---
            if (("recognition_types".equalsIgnoreCase(initialEntities.get("object")) || "recognition_type".equalsIgnoreCase(initialEntities.get("object")))) {
                String credIntent = Optional.ofNullable(initialEntities.get("intent")).orElse("");
                String typeName = initialEntities.getOrDefault("typeName", null);
                String idStr = initialEntities.getOrDefault("id", null);
                java.util.UUID uuid = null;
                Long id = null;
                if (idStr != null && !idStr.isBlank()) {
                    try { id = Long.parseLong(idStr); } catch (Exception ignore) {}
                    try { uuid = java.util.UUID.fromString(idStr); } catch (Exception ignore) {}
                }
                // --- ENFORCE MANAGER/ADMIN ONLY ---
                String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(org.springframework.security.core.GrantedAuthority::getAuthority).orElse("")
                    : "";
                if (!(role.toUpperCase().contains("MANAGER") || role.toUpperCase().contains("ADMIN"))) {
                    String msg = "Only managers can perform this operation on recognition types.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                }
                if ("create".equalsIgnoreCase(credIntent)) {
                    if (typeName == null || typeName.isBlank()) {
                        String msg = "Please provide the type name to create a recognition type.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                    }
                    RecognitionType t = new RecognitionType();
                    t.setTypeName(typeName);
                    t.setCreatedAt(java.time.Instant.now());
                    // Set createdBy to the current user's employee id
                    org.example.model.Employee creator = auth != null ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
                    if (creator != null) {
                        t.setCreatedBy(creator.getId());
                    }
                    RecognitionType saved = recognitionTypeRepository.save(t);
                    String createdByLabel = creator != null ? (Optional.ofNullable(creator.getFirstName()).orElse(creator.getEmail()!=null?creator.getEmail():"user") + (creator.getLastName()!=null?" "+creator.getLastName():"")) : (auth!=null?auth.getName():"unknown");
                    String msg = "Recognition type created: " + saved.getTypeName() + " (by " + createdByLabel + ")";
                    history.append(userEmail, "bot", msg);
                    Map<String,Object> item = new LinkedHashMap<>();
                    item.put("id", saved.getId());
                    item.put("typeName", saved.getTypeName());
                    item.put("createdBy", saved.getCreatedBy());
                    item.put("createdAt", saved.getCreatedAt()!=null?saved.getCreatedAt().toString():null);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(item), initialEntities));
                } else if ("update".equalsIgnoreCase(credIntent)) {
                    Optional<RecognitionType> opt = Optional.empty();
                    if (id != null) opt = recognitionTypeRepository.findById(id);
                    else if (uuid != null) opt = recognitionTypeRepository.findByUuid(uuid);
                    if (opt.isEmpty()) {
                        String msg = "Recognition type not found for update.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                    }
                    // If missing new name, start follow-up
                    if (typeName == null || typeName.isBlank()) {
                        ChatHistoryService.PendingCreate pc = new ChatHistoryService.PendingCreate();
                        pc.entities.putAll(initialEntities);
                        pc.entities.put("pendingType", "recognition_type_update");
                        pc.entities.put("id", idStr);
                        pc.awaiting = "typeName";
                        history.setPendingCreate(userEmail, pc);
                        String prompt = "Please provide the new name for the recognition type.";
                        history.append(userEmail, "bot", prompt);
                        return ResponseEntity.ok(new ChatResponse(prompt, List.of(), pc.entities));
                    }
                    RecognitionType t = opt.get();
                    t.setTypeName(typeName);
                    recognitionTypeRepository.save(t);
                    String msg = "Recognition type updated: " + t.getTypeName();
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(Map.of("id", t.getId(), "typeName", t.getTypeName())), initialEntities));
                } else if ("delete".equalsIgnoreCase(credIntent)) {
                    Optional<RecognitionType> opt = Optional.empty();
                    if (id != null) opt = recognitionTypeRepository.findById(id);
                    else if (uuid != null) opt = recognitionTypeRepository.findByUuid(uuid);
                    // Fallback: allow delete by typeName if id/uuid missing
                    if (opt.isEmpty() && typeName != null && !typeName.isBlank()) {
                        List<RecognitionType> matches = recognitionTypeRepository.findByTypeNameContainingIgnoreCase(typeName);
                        if (!matches.isEmpty()) {
                            // Prefer exact ignore-case match if available
                            Optional<RecognitionType> exact = matches.stream()
                                .filter(rt -> rt.getTypeName() != null && rt.getTypeName().equalsIgnoreCase(typeName))
                                .findFirst();
                            if (exact.isPresent()) {
                                opt = exact;
                            } else if (matches.size() == 1) {
                                opt = Optional.of(matches.get(0));
                            } else {
                                StringBuilder msg = new StringBuilder("Multiple recognition types matched '" + typeName + "'. Please specify the id to delete.\n");
                                for (RecognitionType t : matches) {
                                    msg.append("#").append(t.getId()).append(" • ")
                                       .append(t.getTypeName() != null ? t.getTypeName() : "-")
                                       .append("\n");
                                }
                                history.append(userEmail, "bot", msg.toString());
                                // Build items as List<Map<String,Object>>
                                List<Map<String, Object>> items = new ArrayList<>();
                                for (RecognitionType t : matches) {
                                    Map<String, Object> item = new LinkedHashMap<>();
                                    item.put("id", t.getId());
                                    item.put("typeName", t.getTypeName());
                                    items.add(item);
                                }
                                return ResponseEntity.ok(new ChatResponse(msg.toString(), items, initialEntities));
                            }
                        }
                    }
                    if (opt.isEmpty()) {
                        String msg = "Recognition type not found for delete.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                    }
                    recognitionTypeRepository.deleteById(opt.get().getId());
                    String msg = "Recognition type deleted.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                } else if ("list".equalsIgnoreCase(credIntent) || "show".equalsIgnoreCase(credIntent)) {
                    List<RecognitionType> types = recognitionTypeRepository.findAll();
                    if (types.isEmpty()) {
                        String msg = "No recognition types found.";
                        history.append(userEmail, "bot", msg);
                        return ResponseEntity.ok(new ChatResponse(msg, List.of(), initialEntities));
                    }
                    StringBuilder msg = new StringBuilder("Recognition types (" + types.size() + "):\n");
                    List<Map<String, Object>> items = new ArrayList<>();
                    for (RecognitionType t : types) {
                        msg.append("#").append(t.getId()).append(" • ").append(t.getTypeName() != null ? t.getTypeName() : "-").append("\n");
                        items.add(Map.of("id", t.getId(), "typeName", t.getTypeName()));
                    }
                    history.append(userEmail, "bot", msg.toString());
                    return ResponseEntity.ok(new ChatResponse(msg.toString(), items, initialEntities));
                }
            }
            // --- End: Recognition Type CRED intent ---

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
            // Infer unitId from manager if not provided
            if (unitId == null && managerId != null) {
                org.example.model.Employee manager = employeeRepository.findById(managerId).orElse(null);
                if (manager != null && manager.getUnitId() != null) {
                    unitId = manager.getUnitId();
                }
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
            String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(GrantedAuthority::getAuthority).orElse("")
                    : "";
            org.example.model.Employee actor = auth != null
                    ? employeeRepository.findByEmail(auth.getName()).orElse(null)
                    : null;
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
            } else if ("ROLE_ADMIN".equals(role)) {
                // ADMIN: no-op for now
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
            // Create corresponding user if missing
            try {
                if (!userRepository.existsByUsername(saved.getEmail())) {
                    log.info("[Chatbot] Provisioning user for new employee: id={}, email={}, role={}", saved.getId(), saved.getEmail(), saved.getRole());
                    org.example.model.User u = new org.example.model.User();
                    u.setUsername(saved.getEmail());
                    String rolePlain = Optional.ofNullable(saved.getRole()).orElse("employee").toLowerCase();
                    u.setRoles(new String[]{rolePlain.toUpperCase()});
                    String defaultPassword = switch (rolePlain) {
                        case "admin" -> "Admin@123";
                        case "manager" -> "Manager@123";
                        case "teamlead" -> "Teamlead@123";
                        case "employee" -> "Employee@123";
                        default -> "User@123";
                    };
                    u.setPassword(defaultPassword);
                    org.example.model.User savedUser = userService.save(u); // bcrypt hashing inside
                    log.info("[Chatbot] User provisioned: id={}, username={} (roles={})", savedUser.getId(), savedUser.getUsername(), java.util.Arrays.toString(savedUser.getRoles()));
                } else {
                    log.info("[Chatbot] Skipping user provision: username already exists: {}", saved.getEmail());
                }
            } catch (Exception ex) {
                log.error("[Chatbot] Failed to provision user for employee {} with email {}: {}", saved.getId(), saved.getEmail(), ex.getMessage(), ex);
            }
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

    private ChatResponse createRecognitionViaChat(Map<String, String> entities) {
        // Simplified recognition creation logic for chat
        StringBuilder reply = new StringBuilder("Creating recognition with the following details:");
        entities.forEach((k, v) -> reply.append("\n").append(k).append(": ").append(v));
        return new ChatResponse(reply.toString(), List.of(), entities);
    }

    private ChatResponse handleIntent(String intent, Map<String, String> entities, Authentication auth, String userEmail) {
        // Simplified intent handling logic with additional parameters
        StringBuilder reply = new StringBuilder("Handling intent: ").append(intent);
        reply.append("\nUser Email: ").append(userEmail);
        if (auth != null) {
            reply.append("\nAuthenticated User: ").append(auth.getName());
        }
        entities.forEach((k, v) -> reply.append("\n").append(k).append(": ").append(v));
        return new ChatResponse(reply.toString(), List.of(), entities);
    }

    private ChatResponse updateEmployeeViaChat(Map<String, String> entities, Authentication auth) {
        try {
            // Identify employee by id, uuid, or email
            Long id = null;
            UUID uuid = null;
            String email = entities.get("email");
            if (entities.get("id") != null && !entities.get("id").isBlank()) {
                try { id = Long.parseLong(entities.get("id")); } catch (Exception ex) { log.warn("Invalid id: {}", entities.get("id")); }
            }
            if (entities.get("uuid") != null && !entities.get("uuid").isBlank()) {
                try { uuid = UUID.fromString(entities.get("uuid")); } catch (Exception ex) { log.warn("Invalid uuid: {}", entities.get("uuid")); }
            }
            Optional<org.example.model.Employee> opt = Optional.empty();
            if (id != null) opt = employeeRepository.findById(id);
            else if (uuid != null) opt = employeeRepository.findByUuid(uuid);
            else if (email != null && !email.isBlank()) opt = employeeRepository.findByEmail(email);
            if (opt.isEmpty()) {
                log.info("[Chatbot] Update failed: employee not found for update. Entities: {}", entities);
                return new ChatResponse("Employee not found for update.", List.of(), entities);
            }
            org.example.model.Employee e = opt.get();
            org.example.model.Employee actor = auth != null ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
            // Enforce: only manager of employee's unit OR employee's own teamlead (current manager) may update
            if (actor == null) {
                log.info("[Chatbot] Update denied: no actor record for {} when updating employee {}",
                    (auth != null && auth.getName() != null ? auth.getName() : "Unknown"), e.getId());
                return new ChatResponse("You are not allowed to update this employee.", List.of(), entities);
            }
            Long actorId = actor.getId();
            Long actorUnitId = actor.getUnitId();
            Long employeeManagerId = e.getManagerId();
            Long employeeUnitId = e.getUnitId();

            boolean isEmployeeTeamlead = (employeeManagerId != null && employeeManagerId.equals(actorId));
            boolean isManagerOfUnit = actorUnitId.equals(employeeUnitId);

            // Only allow if actor is employee's teamlead or manager of employee's unit
            if (!isEmployeeTeamlead && !isManagerOfUnit) {
                log.info("[Chatbot] Update denied: actor {} (unit {}) is neither teamlead (managerId={}) nor manager of unit {} for employee {}", actorId, actorUnitId, employeeManagerId, employeeUnitId, e.getId());
                return new ChatResponse("You are not allowed to update this employee.", List.of(), entities);
            }

            String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(GrantedAuthority::getAuthority).orElse("")
                    : "";

            if (role.toUpperCase().contains("TEAMLEAD")) {
                if (entities.get("managerId") != null && !entities.get("managerId").equals(String.valueOf(actorId))) {
                    log.info("[Chatbot] Update denied: teamlead {} tried to move employee {} to another manager", actorId, e.getId());
                    return new ChatResponse("Teamleads cannot move employees to another manager.", List.of(), entities);
                }
                if (entities.get("unitId") != null && !entities.get("unitId").equals(String.valueOf(actorUnitId))) {
                    log.info("[Chatbot] Update denied: teamlead {} tried to move employee {} to another unit", actorId, e.getId());
                    return new ChatResponse("Teamleads cannot move employees to another unit.", List.of(), entities);
                }
                if (entities.get("role") != null && (entities.get("role").equalsIgnoreCase("manager") || entities.get("role").equalsIgnoreCase("admin"))) {
                    log.info("[Chatbot] Update denied: teamlead {} tried to promote employee {} to manager/admin", actorId, e.getId());
                    return new ChatResponse("Teamleads cannot promote to manager/admin.", List.of(), entities);
                }
            } else if (role.toUpperCase().contains("MANAGER")) {
                if (!isManagerOfUnit) {
                    log.info("[Chatbot] Update denied: manager {} is not manager of employee {}'s unit", actorId, e.getId());
                    return new ChatResponse("Managers can only update employees within their unit.", List.of(), entities);
                }
                if (entities.get("role") != null && entities.get("role").equalsIgnoreCase("admin")) {
                    log.info("[Chatbot] Update denied: manager {} tried to promote employee {} to admin", actorId, e.getId());
                    return new ChatResponse("Managers cannot promote to admin.", List.of(), entities);
                }
                if (entities.get("unitId") != null && !entities.get("unitId").equals(String.valueOf(actorUnitId))) {
                    log.info("[Chatbot] Update denied: manager {} tried to move employee {} to another unit", actorId, e.getId());
                    return new ChatResponse("Managers cannot move employees to another unit.", List.of(), entities);
                }
            } else if (role.toUpperCase().contains("ADMIN")) {
                // ADMIN: no-op for now
            } else {
                log.info("[Chatbot] Update denied: role {} is not permitted to update employee {}", role, e.getId());
                return new ChatResponse("You are not allowed to update this employee.", List.of(), entities);
            }

            // Track original values for name/email change logic
            String oldFirst = e.getFirstName();
            String oldLast = e.getLastName();
            String oldEmail = e.getEmail();

            // Log before state
            log.info("[Chatbot] Before update: {}", e);
            // Apply updates to fields
            if (entities.get("firstName") != null) e.setFirstName(entities.get("firstName"));
            if (entities.get("lastName") != null) e.setLastName(entities.get("lastName"));
            if (entities.get("unitId") != null) e.setUnitId(Long.parseLong(entities.get("unitId")));
            if (entities.get("managerId") != null) e.setManagerId(Long.parseLong(entities.get("managerId")));
            if (entities.get("email") != null) e.setEmail(entities.get("email"));
            if (entities.get("joiningDate") != null) e.setJoiningDate(java.time.LocalDate.parse(entities.get("joiningDate")));
            if (entities.get("role") != null) e.setRole(entities.get("role"));

            // Auto-update email if name changed and email wasn't explicitly provided
            boolean nameChanged = !Objects.equals(oldFirst, e.getFirstName()) || !Objects.equals(oldLast, e.getLastName());
            boolean emailProvided = entities.get("email") != null && !entities.get("email").isBlank();
            if (nameChanged && !emailProvided) {
                String baseLocal = (Optional.ofNullable(e.getFirstName()).orElse("") + "." + Optional.ofNullable(e.getLastName()).orElse("")).toLowerCase().replaceAll("\\s+", "");
                String domain = "@company.com";
                String candidate = baseLocal + domain;
                int suffix = 2;
                while (employeeRepository.findByEmail(candidate).isPresent() || userRepository.existsByUsername(candidate)) {
                    candidate = baseLocal + suffix + domain;
                    suffix++;
                }
                e.setEmail(candidate);
            }
            // If explicit email provided and it's different, ensure uniqueness across employees
            if (emailProvided) {
                String proposed = entities.get("email");
                if (!Objects.equals(proposed, oldEmail)) {
                    Optional<org.example.model.Employee> existing = employeeRepository.findByEmail(proposed);
                    if (existing.isPresent() && !existing.get().getId().equals(e.getId())) {
                        return new ChatResponse("Email already in use. Please provide a different email.", List.of(), entities);
                    }
                }
            }

            org.example.model.Employee saved = employeeRepository.save(e);

            // If email changed due to name update, propagate to user.username with collision handling
            if (!Objects.equals(oldEmail, saved.getEmail())) {
                userRepository.findByUsername(oldEmail).ifPresent(user -> {
                    String baseLocal = saved.getEmail().substring(0, saved.getEmail().indexOf('@'));
                    String domain = saved.getEmail().substring(saved.getEmail().indexOf('@'));
                    String candidate = baseLocal + domain;
                    // If some other user already has this username, add numeric suffixes
                    if (userRepository.existsByUsername(candidate)) {
                        // If the existing username is this same user (unlikely since we searched by oldEmail), skip this branch
                        int suffix = 2;
                        while (userRepository.existsByUsername(baseLocal + suffix + domain)) {
                            suffix++;
                        }
                        candidate = baseLocal + suffix + domain;
                    }
                    user.setUsername(candidate);
                    try {
                        userRepository.save(user);
                    } catch (Exception ex) {
                        log.warn("[Chatbot] Failed to update linked user username from {} to {}: {}", oldEmail, candidate, ex.getMessage());
                    }
                });
            }

            // // Log after state
            log.info("[Chatbot] After update: {}", saved);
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
            log.info("[Chatbot] Employee updated: id={}, managerId={}, updatedBy={}", saved.getId(), saved.getManagerId(), actorId);
            return new ChatResponse("Employee updated.", List.of(item), entities);
        } catch (Exception ex) {
            log.error("[Chatbot] Failed to update employee", ex);
            return new ChatResponse("Failed to update employee: " + ex.getMessage(), List.of(), entities);
        }
    }


    private ChatResponse deleteEmployeeViaChat(Map<String, String> entities, Authentication auth) {
        try {
            // Identify employee by id, uuid, or email
            Long id = null;
            UUID uuid = null;
            String email = entities.get("email");
            if (entities.get("id") != null && !entities.get("id").isBlank()) {
                try { id = Long.parseLong(entities.get("id")); } catch (Exception ex) { log.warn("Invalid id: {}", entities.get("id")); }
            }
            if (entities.get("uuid") != null && !entities.get("uuid").isBlank()) {
                try { uuid = UUID.fromString(entities.get("uuid")); } catch (Exception ex) { log.warn("Invalid uuid: {}", entities.get("uuid")); }
            }
            Optional<org.example.model.Employee> opt = Optional.empty();
            if (id != null) opt = employeeRepository.findById(id);
            else if (uuid != null) opt = employeeRepository.findByUuid(uuid);
            else if (email != null && !email.isBlank()) opt = employeeRepository.findByEmail(email);
            if (opt.isEmpty()) {
                log.info("[Chatbot] Delete failed: employee not found for delete. Entities: {}", entities);
                return new ChatResponse("Employee not found for delete.", List.of(), entities);
            }
            org.example.model.Employee target = opt.get();
            org.example.model.Employee actor = employeeRepository.findByEmail(auth.getName()).orElse(null);
            String role = auth.getAuthorities().stream().findFirst().map(GrantedAuthority::getAuthority).orElse("");
            if (role.toUpperCase().contains("TEAMLEAD")) {
                if (actor == null || target.getManagerId() == null || !target.getManagerId().equals(actor.getId())) {
                    log.info("[Chatbot] Delete denied: teamlead {} tried to delete employee {}", actor != null ? actor.getId() : null, target.getId());
                    return new ChatResponse("You are not allowed to delete this employee.", List.of(), entities);
                }
            } else if (role.toUpperCase().contains("MANAGER")) {
                if (actor == null || target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId())) {
                    log.info("[Chatbot] Delete denied: manager {} tried to delete employee {}", actor != null ? actor.getId() : null, target.getId());
                    return new ChatResponse("You are not allowed to delete this employee.", List.of(), entities);
                }
            }
            log.info("[Chatbot] Deleting employee: id={}, firstName={}, lastName={}, email={}, deletedBy={}", target.getId(), target.getFirstName(), target.getLastName(), target.getEmail(), actor != null ? actor.getId() : null);
            employeeRepository.deleteById(target.getId());
            log.info("[Chatbot] Employee deleted: id={}, deletedBy={}", target.getId(), actor != null ? actor.getId() : null);
            return new ChatResponse("Employee deleted.", List.of(), entities);
        } catch (Exception ex) {
            log.error("[Chatbot] Failed to delete employee", ex);
            return new ChatResponse("Failed to delete employee: " + ex.getMessage(), List.of(), entities);
        }
    }

    // Utility: Levenshtein distance for fuzzy matching
    private static int levenshteinDistance(String a, String b) {
        int[] costs = new int[b.length() + 1];
        for (int j = 0; j < costs.length; j++)
            costs[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            costs[0] = i;
            int nw = i - 1;
            for (int j = 1; j <= b.length(); j++) {
                int cj = Math.min(1 + Math.min(costs[j], costs[j - 1]), a.charAt(i - 1) == b.charAt(j - 1) ? nw : nw + 1);
                nw = costs[j];
                costs[j] = cj;
            }
        }
        return costs[b.length()];
    }
}
