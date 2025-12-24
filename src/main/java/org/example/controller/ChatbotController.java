package org.example.controller;

import org.example.service.ChatHistoryService;
import org.example.service.CreateRecognitionService;
import org.example.service.LlmRecognitionService;
import org.example.service.UserService;
import org.example.service.EmployeeResolutionService;
import org.example.service.ExtractionPipeline;
import org.example.service.PendingFlowService;
import org.example.repository.EmployeeRepository;
import org.example.model.RecognitionType;
import org.example.repository.RecognitionTypeRepository;
import org.example.repository.UserRepository;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.web.bind.annotation.*;
import org.example.service.RecognitionQueryService;

import com.fasterxml.jackson.databind.ObjectMapper;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;

@RestController
@RequestMapping("/api/chatbot")
public class ChatbotController {

    private final ChatHistoryService history;
    private final CreateRecognitionService createService;
    private final LlmRecognitionService llmService;
    private final EmployeeRepository employeeRepository;
    private final RecognitionTypeRepository recognitionTypeRepository;
    private final UserRepository userRepository;
    private final UserService userService;
    private final EmployeeResolutionService employeeResolutionService;
    private final ExtractionPipeline extractionPipeline;
    private final PendingFlowService pendingFlowService;
    private final org.example.service.AccessControlService access = new org.example.service.AccessControlService();
    private final RecognitionQueryService recognitionQueryService;

    private static final ObjectMapper mapper = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger(ChatbotController.class);

    public ChatbotController(ChatHistoryService history, CreateRecognitionService createService, LlmRecognitionService llmService, EmployeeRepository employeeRepository, RecognitionTypeRepository recognitionTypeRepository, UserRepository userRepository, UserService userService, RecognitionQueryService recognitionQueryService) {
        this.history = history;
        this.createService = createService;
        this.llmService = llmService;
        this.employeeRepository = employeeRepository;
        this.recognitionTypeRepository = recognitionTypeRepository;
        this.userRepository = userRepository;
        this.userService = userService;
        this.employeeResolutionService = new EmployeeResolutionService(employeeRepository);
        this.extractionPipeline = new ExtractionPipeline(llmService);
        this.pendingFlowService = new PendingFlowService(llmService);
        this.recognitionQueryService = recognitionQueryService;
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
            // 1. Log incoming user query
            log.info("USER_QUERY: {}", mapper.writeValueAsString(Map.of("user", userEmail, "query", req.message())));
            history.append(userEmail, "user", req.message());

            // 2. Extraction pipeline: intent/object detection
            Map<String, String> initialEntities = extractionPipeline.detectIntentAndObject(req.message());
            initialEntities = extractionPipeline.extractDeterministicData(initialEntities);
            extractionPipeline.normalizeEntities(initialEntities);
            // 3. Log extraction step result
            log.info("EXTRACTION_STEP: {}", mapper.writeValueAsString(Map.of(
                "step", "intent_object_detection",
                "entities", initialEntities,
                "confidence", initialEntities.getOrDefault("confidence", "unknown")
            )));
            // 4. LLM status: was LLM called?
            boolean llmCalled = false;
            // Only log detected intent and errors
            String intent = Optional.ofNullable(initialEntities.get("intent")).orElse("help");
            initialEntities.putIfAbsent("rawText", req.message());

            log.info("Detected Intent: {} | Object: {}", initialEntities.get("intent"), initialEntities.get("object"));

            ChatHistoryService.PendingCreate pending = history.getPendingCreate(userEmail);

            // --- Begin: Employee update intent (e.g., change manager) ---
            if ("update".equalsIgnoreCase(intent)
                && ("employee".equalsIgnoreCase(initialEntities.get("object"))
                    || "employees".equalsIgnoreCase(initialEntities.get("object")))) {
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
                    // Resolve employee
                    Optional<org.example.model.Employee> empOpt = Optional.empty();
                    String[] empParts = employeeName.split(" ");
                    if (empParts.length >= 2) {
                        empOpt = employeeRepository.findByFirstNameAndLastName(empParts[0], empParts[empParts.length - 1]);
                        // Fallback: infer email first.last@company.com if not found
                        if (empOpt.isEmpty()) {
                            String inferredEmail = (empParts[0] + "." + empParts[empParts.length - 1] + "@company.com").toLowerCase();
                            empOpt = employeeRepository.findByEmail(inferredEmail);
                        }
                    }
                    // Resolve new manager
                    Optional<org.example.model.Employee> mgrOpt = Optional.empty();
                    String[] mgrParts = newManagerName.split(" ");
                    if (mgrParts.length >= 2) {
                        mgrOpt = employeeRepository.findByFirstNameAndLastName(mgrParts[0], mgrParts[mgrParts.length - 1]);
                        if (mgrOpt.isEmpty()) {
                            String inferredMgrEmail = (mgrParts[0] + "." + mgrParts[mgrParts.length - 1] + "@company.com").toLowerCase();
                            mgrOpt = employeeRepository.findByEmail(inferredMgrEmail);
                        }
                        // Additional fallback: try alternate spellings (e.g., Williams for Wiliams)
                        if (mgrOpt.isEmpty() && mgrParts[mgrParts.length - 1].endsWith("s")) {
                            String altLastName = mgrParts[mgrParts.length - 1].replace("s", "");
                            mgrOpt = employeeRepository.findByFirstNameAndLastName(mgrParts[0], altLastName);
                            if (mgrOpt.isEmpty()) {
                                String altEmail = (mgrParts[0] + "." + altLastName + "@company.com").toLowerCase();
                                mgrOpt = employeeRepository.findByEmail(altEmail);
                            }
                        }
                        // Fallback: try to find by role if still not found
                        if (mgrOpt.isEmpty()) {
                            List<org.example.model.Employee> allEmployees = employeeRepository.findAll();
                            for (org.example.model.Employee candidate : allEmployees) {
                                String role = candidate.getRole();
                                if (("manager".equalsIgnoreCase(role) || "teamlead".equalsIgnoreCase(role)) && candidate.getFirstName().equalsIgnoreCase(mgrParts[0]) && candidate.getLastName().toLowerCase().contains(mgrParts[mgrParts.length - 1].toLowerCase())) {
                                    mgrOpt = Optional.of(candidate);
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
                    ChatResponse resp = updateEmployeeViaChat(entities, auth);
                    history.append(userEmail, "bot", resp.reply());
                    return ResponseEntity.ok(resp);
                } else {
                    log.info("[Chatbot] Employee update intent detected but no manager-change pattern matched; falling back to generic handling");
                }
            }
            // --- End: Employee update intent ---

            // --- Begin: Employee create multi-turn flow ---
            log.info("[Chatbot] Entry: Employee create multi-turn flow");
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
                    java.util.regex.Matcher mA = java.util.regex.Pattern.compile("(?i)first\\s*name\\s*(?:is|:)\\s*([a-zA-Z]+).*last\\s*name\\s*(?:is|:)\\s*([a-zA-Z]+)").matcher(raw);
                    if (mA.find()) {
                        fields.put("firstName", mA.group(1));
                        fields.put("lastName", mA.group(2));
                    } else {
                        // Pattern B: "X, Y" (comma-separated)
                        java.util.regex.Matcher mB = java.util.regex.Pattern.compile("(?i)^\\s*([a-zA-Z]+)\\s*,\\s*([a-zA-Z]+)\\s*$").matcher(raw);
                        if (mB.find()) {
                            fields.put("firstName", mB.group(1));
                            fields.put("lastName", mB.group(2));
                        } else {
                            // Pattern C: two words
                            java.util.regex.Matcher mC = java.util.regex.Pattern.compile("(?i)^\\s*([a-zA-Z]+)\\s+([a-zA-Z]+)\\s*$").matcher(raw);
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

            // --- Begin: List/Show employees ---
            log.info("[Chatbot] Entry: List/Show employees");
            if (("list".equalsIgnoreCase(intent) || "show".equalsIgnoreCase(intent))
                && ("employee".equalsIgnoreCase(initialEntities.get("object")) || "employees".equalsIgnoreCase(initialEntities.get("object")))) {
                log.info("[Chatbot] Handling list/show employees with entities {}", initialEntities);
                boolean everyone = "true".equalsIgnoreCase(initialEntities.getOrDefault("everyone", "false"));
                boolean managerSelf = "true".equalsIgnoreCase(initialEntities.getOrDefault("managerSelf", "false"));
                String roleFilter = Optional.ofNullable(initialEntities.get("roleFilter")).orElse("");
                org.example.model.Employee actor = auth != null ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
                List<org.example.model.Employee> all = employeeRepository.findAll();
                java.util.stream.Stream<org.example.model.Employee> stream = all.stream();
                if (!everyone) {
                    if (managerSelf && actor != null) {
                        stream = stream.filter(e -> Objects.equals(e.getManagerId(), actor.getId()));
                    }
                }
                if (roleFilter != null && !roleFilter.isBlank()) {
                    String rf = roleFilter.toLowerCase();
                    stream = stream.filter(e -> Optional.ofNullable(e.getRole()).orElse("").toLowerCase().contains(rf));
                }
                List<Map<String, Object>> items = stream.map(e -> {
                    Map<String,Object> m = new LinkedHashMap<>();
                    m.put("id", e.getId());
                    m.put("firstName", e.getFirstName());
                    m.put("lastName", e.getLastName());
                    m.put("email", e.getEmail());
                    m.put("role", e.getRole());
                    m.put("unitId", e.getUnitId());
                    m.put("managerId", e.getManagerId());
                    m.put("joiningDate", e.getJoiningDate()!=null?e.getJoiningDate().toString():null);
                    m.put("createdAt", e.getCreatedAt()!=null?e.getCreatedAt().toString():null);
                    return m;
                }).toList();
                String msg = items.isEmpty() ? "No employees found." : ("Employees (" + items.size() + "):");
                history.append(userEmail, "bot", msg);
                return ResponseEntity.ok(new ChatResponse(msg, items, initialEntities));
            }
            // --- End: List/Show employees ---

            // --- Begin: List/Show recognitions ---
            log.info("[Chatbot] Entry: List/Show recognitions");
            if (("list".equalsIgnoreCase(intent) || "show".equalsIgnoreCase(intent))
                && ("recognition".equalsIgnoreCase(initialEntities.get("object")) || "recognitions".equalsIgnoreCase(initialEntities.get("object")))) {
                log.info("[Chatbot] Handling list/show recognitions with entities {}", initialEntities);
                Map<String,String> filters = new HashMap<>();
                for (String k : List.of("status","category","senderEmail","recipientEmail","senderName","recipientName","type","level")) {
                    String v = initialEntities.get(k);
                    if (v != null && !v.isBlank()) filters.put(k, v);
                }
                List<Map<String,Object>> items = recognitionQueryService.search(filters, auth);
                String msg = items.isEmpty() ? "No recognitions found." : ("Recognitions (" + items.size() + "):");
                history.append(userEmail, "bot", msg);
                return ResponseEntity.ok(new ChatResponse(msg, items, initialEntities));
            }
            // --- End: List/Show recognitions ---

            // --- Begin: Recognition Type update multi-turn flow (resume) ---
            log.info("[Chatbot] Entry: Recognition Type update multi-turn flow");
            if (pending != null && "recognition_type_update".equals(pending.entities.getOrDefault("pendingType", ""))) {
                Map<String, String> fields = pendingFlowService.resumeWithPinned(pending, req.message());
                extractionPipeline.normalizeEntities(fields);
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
                Map<String, String> fields = pendingFlowService.resumeWithPinned(pending, req.message());
                extractionPipeline.normalizeEntities(fields);
                try {
                    if (fields.getOrDefault("complete", "false").equals("true")) {
                        history.setPendingCreate(userEmail, null);
                        String reply = createService.create(fields, auth);
                        history.append(userEmail, "bot", reply);
                        return ResponseEntity.ok(new ChatResponse(reply, List.of(), fields));
                    }
                    // build follow-up
                    String awaiting = pending.awaiting;
                    String follow = (awaiting != null && !awaiting.isBlank()) ? ("Please provide: " + awaiting) : "Please provide remaining details.";
                    history.setPendingCreate(userEmail, pending);
                    history.append(userEmail, "bot", follow);
                    return ResponseEntity.ok(new ChatResponse(follow, List.of(), pending.entities));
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
                String employeeName = entities.getOrDefault("recipientName", null);
                Optional<org.example.model.Employee> empOpt = employeeResolutionService.resolveEmployee(employeeName, null, null);
                if (empOpt.isEmpty()) {
                    String msg = "I couldn't find an employee named '" + employeeName + "'. Please check the name or specify the employee id/email.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                org.example.model.Employee emp = empOpt.get();
                entities.put("id", String.valueOf(emp.getId()));
                if (emp.getEmail() != null) entities.put("email", emp.getEmail());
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
                String employeeName = entities.getOrDefault("recipientName", null);
                Optional<org.example.model.Employee> empOpt = employeeResolutionService.resolveEmployee(employeeName, null, null);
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
                // Compute new role from ladder
                java.util.List<String> ladder = java.util.List.of("employee","teamlead","manager","admin");
                String currentRole = java.util.Optional.ofNullable(target.getRole()).orElse("employee").toLowerCase();
                int idx = ladder.indexOf(currentRole);
                int newIdx = "promote".equals(action) ? Math.min(idx+1, ladder.size()-1) : Math.max(idx-1, 0);
                String newRole = ladder.get(newIdx);
                if (newRole.equals(currentRole)) {
                    String msg = ("promote".equals(action) ? "Already at highest level." : "Already at lowest level.");
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                // Centralized ACL
                if (!access.canChangeRole(role, actor, target, newRole)) {
                    String msg = "You are not allowed to change this employee's role.";
                    history.append(userEmail, "bot", msg);
                    return ResponseEntity.ok(new ChatResponse(msg, List.of(), entities));
                }
                target.setRole(newRole);
                org.example.model.Employee saved = employeeRepository.save(target);
                Map<String,Object> item = new java.util.LinkedHashMap<>();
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
            log.info("[Chatbot] Entry: Default/Help path");
            String helpPrompt = "I'm sorry, I didn't quite understand that. You can ask me to create an employee or recognition, or ask about history. For example: 'Create employee John Doe', 'Recognize Jane Doe', or 'Show me my history'.";
            return ResponseEntity.ok(new ChatResponse(helpPrompt, List.of(), initialEntities));
        } catch (Exception e) {
            String msg = "Error processing request: " + e.getMessage();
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
                try { unitId = Long.parseLong(entities.get("unitId")); } catch (Exception ex) { }
            }
            if (entities.get("managerId") != null && !entities.get("managerId").isBlank()) {
                try { managerId = Long.parseLong(entities.get("managerId")); } catch (Exception ex) { }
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
                } catch (Exception ex) { }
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
            org.example.model.Employee saved = employeeRepository.save(emp);
            // Create corresponding user if missing
            try {
                if (!userRepository.existsByUsername(saved.getEmail())) {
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
                try { id = Long.parseLong(entities.get("id")); } catch (Exception ex) { }
            }
            if (entities.get("uuid") != null && !entities.get("uuid").isBlank()) {
                try { uuid = UUID.fromString(entities.get("uuid")); } catch (Exception ex) { }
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
            String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(GrantedAuthority::getAuthority).orElse("")
                    : "";
            if (actor == null) {
                return new ChatResponse("You are not allowed to update this employee.", List.of(), entities);
            }
            Long newManagerId = entities.get("managerId") != null ? Long.parseLong(entities.get("managerId")) : null;
            Long newUnitId = entities.get("unitId") != null ? Long.parseLong(entities.get("unitId")) : null;
            String newRole = entities.get("role");
            if (!access.canUpdateEmployee(role, actor, e, newManagerId, newUnitId, newRole)) {
                return new ChatResponse("You are not allowed to update this employee.", List.of(), entities);
            }
            // Update fields
            if (entities.get("firstName") != null) e.setFirstName(entities.get("firstName"));
            if (entities.get("lastName") != null) e.setLastName(entities.get("lastName"));
            if (entities.get("email") != null) e.setEmail(entities.get("email"));
            if (entities.get("role") != null) e.setRole(entities.get("role"));
            if (entities.get("unitId") != null) e.setUnitId(Long.parseLong(entities.get("unitId")));
            if (entities.get("managerId") != null) e.setManagerId(Long.parseLong(entities.get("managerId")));
            // Parse joiningDate if present (format: dd/MM/yyyy or dd/MM/yyyy, HH:mm:ss)
            if (entities.get("joiningDate") != null && !entities.get("joiningDate").isBlank()) {
                String jd = entities.get("joiningDate");
                try {
                    if (jd.matches("\\d{2}/\\d{2}/\\d{4}, \\d{2}:\\d{2}:\\d{2}")) {
                        e.setJoiningDate(java.time.LocalDateTime.parse(jd, java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy, HH:mm:ss")).toLocalDate());
                    } else if (jd.matches("\\d{2}/\\d{2}/\\d{4}")) {
                        e.setJoiningDate(java.time.LocalDate.parse(jd, java.time.format.DateTimeFormatter.ofPattern("dd/MM/yyyy")));
                    }
                } catch (Exception ex) { }
            }
            org.example.model.Employee saved = employeeRepository.save(e);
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
            return new ChatResponse("Employee updated.", List.of(item), entities);
        } catch (Exception ex) {
            return new ChatResponse("Failed to update employee: " + ex.getMessage(), List.of(), entities);
        }
    }

    private ChatResponse deleteEmployeeViaChat(Map<String, String> entities, Authentication auth) {
        try {
            Long id = null; UUID uuid = null; String email = entities.get("email");
            if (entities.get("id") != null && !entities.get("id").isBlank()) {
                try { id = Long.parseLong(entities.get("id")); } catch (Exception ignore) {}
            }
            if (entities.get("uuid") != null && !entities.get("uuid").isBlank()) {
                try { uuid = UUID.fromString(entities.get("uuid")); } catch (Exception ignore) {}
            }
            Optional<org.example.model.Employee> opt = Optional.empty();
            if (id != null) opt = employeeRepository.findById(id);
            else if (uuid != null) opt = employeeRepository.findByUuid(uuid);
            else if (email != null && !email.isBlank()) opt = employeeRepository.findByEmail(email);
            if (opt.isEmpty()) {
                return new ChatResponse("Employee not found for delete.", List.of(), entities);
            }
            org.example.model.Employee target = opt.get();
            org.example.model.Employee actor = (auth != null) ? employeeRepository.findByEmail(auth.getName()).orElse(null) : null;
            String role = (auth != null && auth.getAuthorities() != null)
                    ? auth.getAuthorities().stream().findFirst().map(GrantedAuthority::getAuthority).orElse("")
                    : "";
            if (!access.canDeleteEmployee(role, actor, target)) {
                return new ChatResponse("You are not allowed to delete this employee.", List.of(), entities);
            }
            employeeRepository.deleteById(target.getId());
            return new ChatResponse("Employee deleted.", List.of(Map.of("id", target.getId())), entities);
        } catch (Exception ex) {
            return new ChatResponse("Failed to delete employee: " + ex.getMessage(), List.of(), entities);
        }
    }

    // Utility: Levenshtein distance for fuzzy matching in local controller
    private static int levenshteinDistance(String a, String b) {
        if (a == null) a = "";
        if (b == null) b = "";
        int[] costs = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) costs[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            int prev = costs[0];
            costs[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int temp = costs[j];
                int cost = (a.charAt(i - 1) == b.charAt(j - 1)) ? prev : (prev + 1);
                cost = Math.min(cost, Math.min(costs[j] + 1, costs[j - 1] + 1));
                costs[j] = cost;
                prev = temp;
            }
        }
        return costs[b.length()];
    }

    private boolean shouldCallLlm(Map<String, String> entities) {
        // Implement logic to decide if LLM should be called based on entities or intent/object
        // For now, always call LLM if intent/object is missing or confidence is low
        String intent = entities.getOrDefault("intent", "");
        String object = entities.getOrDefault("object", "");
        String confidence = entities.getOrDefault("confidence", "high");
        return intent.isBlank() || object.isBlank() || "low".equalsIgnoreCase(confidence);
    }
}

