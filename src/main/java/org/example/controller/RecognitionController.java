package org.example.controller;

import org.example.dto.RecognitionResponse;
import org.example.dto.RecognitionCreateRequest;
import org.example.model.Recognition;
import org.example.model.Employee;
import org.example.repository.EmployeeRepository;
import org.example.repository.RecognitionRepository;
import org.example.repository.RecognitionTypeRepository;
import org.example.service.RecognitionCsvExporter;
import org.example.service.RecognitionToonExporter;
import org.example.service.ChartService;
import org.example.service.FileStorageService;
import org.example.util.EntityMapper;
import org.example.dto.RecognitionChartDTO;
import org.example.util.RoleUtils;
import org.example.util.ParamUtils;
import org.example.service.RecognitionBusinessService;
import org.example.util.TimeSeriesAggregator;
import org.example.service.RecognitionQueryService;
import org.example.util.ApprovalUtils;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import jakarta.servlet.http.HttpServletRequest;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@RestController
@RequestMapping("/recognitions")
public class RecognitionController {
    private final RecognitionRepository recognitionRepository;
    private final RecognitionTypeRepository recognitionTypeRepository;
    private final EmployeeRepository employeeRepository;
    private final RecognitionCsvExporter csvExporter;
    private final RecognitionToonExporter toonExporter;
    private final ChartService chartService;
    private final FileStorageService fileStorageService;

    private final RecognitionBusinessService business = new RecognitionBusinessService();

    private static final String CSV_DIR = "artifacts/exports/csv/";
    private static final String JSON_DIR = "artifacts/exports/json/";
    private static String timestampedName(String base, String ext) {
        DateTimeFormatter fmt = DateTimeFormatter.ofPattern("dd-MM-yyyy-HH.mm");
        String ts = LocalDateTime.now().format(fmt);
        return base + "-" + ts + (ext != null ? "." + ext : "");
    }

    public RecognitionController(RecognitionRepository recognitionRepository,
                                 RecognitionTypeRepository recognitionTypeRepository,
                                 EmployeeRepository employeeRepository,
                                 RecognitionCsvExporter csvExporter,
                                 RecognitionToonExporter toonExporter,
                                 ChartService chartService,
                                 FileStorageService fileStorageService) {
        this.recognitionRepository = recognitionRepository;
        this.recognitionTypeRepository = recognitionTypeRepository;
        this.employeeRepository = employeeRepository;
        this.csvExporter = csvExporter;
        this.toonExporter = toonExporter;
        this.chartService = chartService;
        this.fileStorageService = fileStorageService;
    }

    // --- CRUD ---
    @PreAuthorize("isAuthenticated()")
    @PostMapping
    public ResponseEntity<?> create(@RequestBody RecognitionCreateRequest req) {
        try {
            Recognition r = new Recognition();
            if (req.recognitionTypeId != null) {
                recognitionTypeRepository.findById(req.recognitionTypeId).ifPresent(r::setRecognitionType);
            } else if (req.recognitionTypeUuid != null) {
                recognitionTypeRepository.findByUuid(req.recognitionTypeUuid).ifPresent(r::setRecognitionType);
            }
            if (req.recipientId != null) {
                employeeRepository.findById(req.recipientId).ifPresent(r::setRecipient);
            } else if (req.recipientUuid != null) {
                employeeRepository.findByUuid(req.recipientUuid).ifPresent(r::setRecipient);
            }
            if (req.senderId != null) {
                employeeRepository.findById(req.senderId).ifPresent(r::setSender);
            } else if (req.senderUuid != null) {
                employeeRepository.findByUuid(req.senderUuid).ifPresent(r::setSender);
            }
            r.setCategory(req.category);
            r.setLevel(req.level);
            r.setMessage(req.message);
            if (req.sentAt != null) r.setSentAt(Instant.parse(req.sentAt));
            String typeName = (r.getRecognitionType() != null) ? r.getRecognitionType().getTypeName() : null;
            r.setAwardPoints(business.calculateAwardPoints(typeName, r.getLevel(), req.awardPoints));
            r.setApprovalStatus("PENDING");
            Recognition saved = recognitionRepository.save(r);
            Recognition reloaded = recognitionRepository.findByIdWithRelations(saved.getId()).orElse(saved);
            return ResponseEntity.status(201).body(EntityMapper.toRecognitionResponse(reloaded));
        } catch (Exception e) {
            return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
        }
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public Page<RecognitionResponse> list(@RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size,
                               @RequestParam(required = false) Long senderId,
                               @RequestParam(required = false) Long recipientId,
                               Authentication authentication) {
        Pageable p = PageRequest.of(page, size);
        List<Recognition> all = recognitionRepository.findAllWithRelations(p).getContent();
        Page<Recognition> pageResult;
        String role = RoleUtils.getRole(authentication);
        String email = authentication.getName();
        if ("ROLE_EMPLOYEE".equals(role)) {
            Long employeeId = employeeRepository.findByEmail(email).map(Employee::getId).orElse(-1L);
            all = all.stream().filter(r -> (r.getSender() != null && r.getSender().getId().equals(employeeId)) || (r.getRecipient() != null && r.getRecipient().getId().equals(employeeId))).toList();
            pageResult = new org.springframework.data.domain.PageImpl<>(all, p, all.size());
        } else if ("ROLE_TEAMLEAD".equals(role)) {
            Long managerId = employeeRepository.findByEmail(email).map(Employee::getId).orElse(-1L);
            all = all.stream().filter(r -> r.getRecipient() != null && managerId.equals(r.getRecipient().getManagerId())).toList();
            pageResult = new org.springframework.data.domain.PageImpl<>(all, p, all.size());
        } else if ("ROLE_MANAGER".equals(role)) {
            Long unitId = employeeRepository.findByEmail(email).map(Employee::getUnitId).orElse(-1L);
            all = all.stream().filter(r -> r.getRecipient() != null && unitId.equals(r.getRecipient().getUnitId())).toList();
            pageResult = new org.springframework.data.domain.PageImpl<>(all, p, all.size());
        } else {
            pageResult = recognitionRepository.findAllWithRelations(p);
        }
        // Apply explicit filters if provided (after role-based scoping)
        List<Recognition> scoped = pageResult.getContent();
        scoped = RecognitionQueryService.filter(scoped, null, null, null, null, null, null, null, null, null);
        if (senderId != null || recipientId != null) {
            scoped = RecognitionQueryService.filter(scoped, recipientId, senderId, null, null, null, null, null, null, null);
        }
        Page<Recognition> finalPage = new org.springframework.data.domain.PageImpl<>(scoped, p, scoped.size());
        return finalPage.map(EntityMapper::toRecognitionResponse);
    }

    // Unified get by ID or UUID (as request parameters)
    @PreAuthorize("isAuthenticated()")
    @GetMapping("/single")
    public ResponseEntity<?> getByIdOrUuid(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, HttpServletRequest request) {
        Optional<Recognition> opt = Optional.empty();
        if (id != null) opt = recognitionRepository.findByIdWithRelations(id);
        else if (uuid != null) opt = recognitionRepository.findByUuidWithRelations(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Recognition r = opt.get();
        return ResponseEntity.ok(EntityMapper.toRecognitionResponse(r));
    }

    // Unified update by ID or UUID (as request parameters)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @PutMapping("/single")
    public ResponseEntity<?> update(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, @RequestBody Recognition req, HttpServletRequest request) {
        Optional<Recognition> opt = Optional.empty();
        if (id != null) opt = recognitionRepository.findByIdWithRelations(id);
        else if (uuid != null) opt = recognitionRepository.findByUuidWithRelations(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Recognition r = opt.get();
        if (req.getCategory() != null) r.setCategory(req.getCategory());
        if (req.getLevel() != null) r.setLevel(req.getLevel());
        if (req.getMessage() != null) r.setMessage(req.getMessage());
        if (req.getSentAt() != null) r.setSentAt(req.getSentAt());
        if (req.getRecognitionType() != null) r.setRecognitionType(req.getRecognitionType());
        String typeName = r.getRecognitionType() != null ? r.getRecognitionType().getTypeName() : null;
        r.setAwardPoints(business.calculateAwardPoints(typeName, r.getLevel(), req.getAwardPoints()));
        String newStatus = req.getApprovalStatus();
        business.applyStatusTransition(r, newStatus, req.getRejectionReason());
        recognitionRepository.save(r);
        return ResponseEntity.ok(EntityMapper.toRecognitionResponse(r));
    }

    // Unified delete by ID or UUID (as request parameters)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @DeleteMapping("/single")
    public ResponseEntity<?> delete(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, HttpServletRequest request) {
        Optional<Recognition> opt = Optional.empty();
        if (id != null) opt = recognitionRepository.findByIdWithRelations(id);
        else if (uuid != null) opt = recognitionRepository.findByUuidWithRelations(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Recognition r = opt.get();
        recognitionRepository.deleteById(r.getId());
        return ResponseEntity.noContent().build();
    }

    // Unified approve by ID or UUID (as request parameters)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @PatchMapping("/approve")
    public ResponseEntity<?> approve(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, @RequestBody(required = false) org.example.dto.ApprovalRequest body, @RequestParam(required = false) Long approverId, HttpServletRequest request) {
        Optional<Recognition> opt = Optional.empty();
        if (id != null) opt = recognitionRepository.findByIdWithRelations(id);
        else if (uuid != null) opt = recognitionRepository.findByUuidWithRelations(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Recognition r = opt.get();
        business.applyStatusTransition(r, "APPROVED", null);
        recognitionRepository.save(r);
        Recognition reloaded = recognitionRepository.findByIdWithRelations(r.getId()).orElse(r);
        return ResponseEntity.ok(EntityMapper.toRecognitionResponse(reloaded));
    }

    // Unified reject by ID or UUID (as request parameters)
    @PreAuthorize("hasAnyRole('ADMIN','MANAGER')")
    @PatchMapping("/reject")
    public ResponseEntity<?> reject(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, @RequestBody(required = false) org.example.dto.ApprovalRequest body, @RequestParam(required = false) String reason, @RequestParam(required = false) Long approverId, HttpServletRequest request) {
        Optional<Recognition> opt = Optional.empty();
        if (id != null) opt = recognitionRepository.findByIdWithRelations(id);
        else if (uuid != null) opt = recognitionRepository.findByUuidWithRelations(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Recognition r = opt.get();
        String usedReason = ApprovalUtils.extractReason(body, reason);
        if (usedReason == null || usedReason.isBlank()) {
            return ResponseEntity.badRequest().body(Map.of("error", "reason is required to reject a recognition"));
        }
        business.applyStatusTransition(r, "REJECTED", usedReason);
        recognitionRepository.save(r);
        Recognition reloaded = recognitionRepository.findByIdWithRelations(r.getId()).orElse(r);
        return ResponseEntity.ok(EntityMapper.toRecognitionResponse(reloaded));
    }

    // --- Search ---
    @GetMapping("/search")
    public Page<RecognitionResponse> search(@RequestParam(required = false) Long id,
                                        @RequestParam(required = false) UUID uuid,
                                        @RequestParam(required = false) String name,
                                        @RequestParam(required = false) Long unitId,
                                        @RequestParam(required = false) Long typeId,
                                        @RequestParam(required = false) Integer points,
                                        @RequestParam(required = false) String role,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(required = false) String category,
                                        @RequestParam(defaultValue = "0") int page,
                                        @RequestParam(defaultValue = "20") int size,
                                        HttpServletRequest request) {
        Pageable p = PageRequest.of(page, size);
        List<Recognition> filtered = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
        // Apply all supported filters via service
        filtered = RecognitionQueryService.filter(filtered, null, null, role, status, category, null, unitId, typeId, points);
        if (name != null && !name.isBlank()) {
            String nameNorm = name.toLowerCase();
            filtered = filtered.stream().filter(r -> r.getCategory() != null && r.getCategory().toLowerCase().contains(nameNorm)).toList();
        }
        final List<Recognition> finalFiltered = filtered;
        return finalFiltered.stream().skip((long) page * size).limit(size).map(EntityMapper::toRecognitionResponse).collect(Collectors.collectingAndThen(Collectors.toList(), l -> new org.springframework.data.domain.PageImpl<>(l, p, finalFiltered.size())));
    }

    // --- Export ---
    @GetMapping("/export.csv")
    public ResponseEntity<byte[]> exportCsv(@RequestParam(required = false) Long recipientId,
                                             @RequestParam(required = false) Long senderId,
                                             @RequestParam(required = false) String role,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String category,
                                             @RequestParam(required = false) Long managerId,
                                             @RequestParam(required = false) Long days) {
        List<Recognition> list;
        boolean applyWindow = (role != null) || (managerId != null) || (days != null) || (status != null) || (category != null);
        if (applyWindow) {
            long effectiveDays = (days == null || days <= 0) ? 30 : days;
            Instant to = Instant.now();
            Instant from = to.minus(effectiveDays, ChronoUnit.DAYS);
            list = recognitionRepository.findAllBetweenWithRelations(from, to);
        } else {
            list = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
        }
        list = RecognitionQueryService.filter(list, recipientId, senderId, role, status, category, managerId, null, null, null);
        if (list.isEmpty()) {
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=empty.csv")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body("".getBytes());
        }
        byte[] bytes;
        String fname = timestampedName("recognitions_export", "csv");
        try {
            bytes = csvExporter.export(list);
            Files.createDirectories(Paths.get(CSV_DIR));
            Files.write(Paths.get(CSV_DIR, fname), bytes);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(("CSV export failed: " + e.getMessage()).getBytes());
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fname)
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(bytes);
    }

    @GetMapping("/export.json")
    public ResponseEntity<List<RecognitionResponse>> exportJson(@RequestParam(required = false) Long recipientId,
                                                                 @RequestParam(required = false) Long senderId,
                                                                 @RequestParam(required = false) String role,
                                                                 @RequestParam(required = false) String status,
                                                                 @RequestParam(required = false) String category,
                                                                 @RequestParam(required = false) Long managerId,
                                                                 @RequestParam(required = false) Long days) {
        List<Recognition> list;
        boolean applyWindow = (role != null) || (managerId != null) || (days != null) || (status != null) || (category != null);
        if (applyWindow) {
            long effectiveDays = (days == null || days <= 0) ? 30 : days;
            Instant to = Instant.now();
            Instant from = to.minus(effectiveDays, ChronoUnit.DAYS);
            list = recognitionRepository.findAllBetweenWithRelations(from, to);
        } else {
            list = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
        }
        list = RecognitionQueryService.filter(list, recipientId, senderId, role, status, category, managerId, null, null, null);
        if (list.isEmpty()) {
            return ResponseEntity.ok(List.of());
        }
        List<RecognitionResponse> resp = list.stream().map(EntityMapper::toRecognitionResponse).collect(Collectors.toList());
        // Store JSON in json folder
        try {
            Files.createDirectories(Paths.get(JSON_DIR));
            String fname = timestampedName("recognitions_export", "json");
            String json = new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(resp);
            Files.write(Paths.get(JSON_DIR, fname), json.getBytes());
        } catch (Exception e) {
            // Log or ignore
        }
        return ResponseEntity.ok(resp);
    }

    @GetMapping("/export.toon")
    public ResponseEntity<byte[]> exportToon(@RequestParam(required = false) Long recipientId,
                                             @RequestParam(required = false) Long senderId,
                                             @RequestParam(required = false) String role,
                                             @RequestParam(required = false) String status,
                                             @RequestParam(required = false) String category,
                                             @RequestParam(required = false) Long managerId,
                                             @RequestParam(required = false) Long days) {
        List<Recognition> list;
        boolean applyWindow = (role != null) || (managerId != null) || (days != null) || (status != null) || (category != null);
        if (applyWindow) {
            long effectiveDays = (days == null || days <= 0) ? 30 : days;
            Instant to = Instant.now();
            Instant from = to.minus(effectiveDays, ChronoUnit.DAYS);
            list = recognitionRepository.findAllBetweenWithRelations(from, to);
        } else {
            list = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
        }
        list = RecognitionQueryService.filter(list, recipientId, senderId, role, status, category, managerId, null, null, null);
        if (list.isEmpty()) {
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=empty.toon")
                .contentType(MediaType.parseMediaType("application/octet-stream"))
                .body(new byte[0]);
        }
        byte[] bytes;
        String fname = timestampedName("recognitions_export", "toon");
        try {
            bytes = toonExporter.export(list);
            Files.createDirectories(Paths.get("artifacts/exports/toon/"));
            Files.write(Paths.get("artifacts/exports/toon/", fname), bytes);
        } catch (Exception e) {
            return ResponseEntity.status(500).body(("TOON export failed: " + e.getMessage()).getBytes());
        }
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + fname)
                .contentType(MediaType.parseMediaType("application/octet-stream"))
                .body(bytes);
    }

    // Unified export endpoint
    @GetMapping("/export")
    public ResponseEntity<?> export(@RequestParam String format,
                               @RequestParam(required = false) Long recipientId,
                               @RequestParam(required = false) Long senderId,
                               @RequestParam(required = false) String role,
                               @RequestParam(required = false) String status,
                               @RequestParam(required = false) String category,
                               @RequestParam(required = false) Long managerId,
                               @RequestParam(required = false) Long days,
                               HttpServletRequest request) {
    List<Recognition> filteredList;
    filteredList = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
    switch (format.toLowerCase()) {
        case "csv" -> {
            byte[] bytes;
            try {
                bytes = csvExporter.export(filteredList);
            } catch (Exception e) {
                return ResponseEntity.status(500).body(("CSV export failed: " + e.getMessage()).getBytes());
            }
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=recognitions_export.csv")
                .contentType(MediaType.parseMediaType("text/csv"))
                .body(bytes);
        }
        case "json" -> {
            List<RecognitionResponse> resp = filteredList.stream().map(EntityMapper::toRecognitionResponse).toList();
            return ResponseEntity.ok(resp);
        }
        case "toon" -> {
            byte[] bytes = toonExporter.export(filteredList);
            return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=recognitions_export.toon")
                .contentType(MediaType.parseMediaType("application/octet-stream"))
                .body(bytes);
        }
        default -> {
            return ResponseEntity.badRequest().body(Map.of("error", "Invalid format: " + format));
        }
    }
}

    // --- Graph ---
    @GetMapping(value = "/graph", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> graph(
            @RequestParam(required = false) Long id,
            @RequestParam(required = false) UUID uuid,
            @RequestParam(required = false) String name,
            @RequestParam(required = false) Long unitId,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) String sender,
            @RequestParam(required = false) String receiver,
            @RequestParam(required = false) String manager,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Integer points,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String type,
            @RequestParam(required = false, defaultValue = "days") String groupBy,
            @RequestParam(required = false, defaultValue = "10") Integer iterations,
            HttpServletRequest request) throws Exception {
        List<Recognition> allRecognitions = recognitionRepository.findAllWithRelations(Pageable.unpaged()).getContent();
        // Filter by params
        List<Recognition> filtered = allRecognitions.stream()
            .filter(r -> id == null || r.getRecipientId() != null && r.getRecipientId().equals(id))
            .filter(r -> unitId == null || unitId.toString().equalsIgnoreCase("all") || r.getRecipient() != null && unitId.equals(r.getRecipient().getUnitId()))
            .filter(r -> role == null || role.equalsIgnoreCase("all") || (r.getLevel() != null && r.getLevel().equalsIgnoreCase(role)))
            .filter(r -> points == null || points.toString().equalsIgnoreCase("all") || (r.getAwardPoints() != null && r.getAwardPoints().equals(points)))
            .filter(r -> status == null || status.equalsIgnoreCase("all") || (r.getApprovalStatus() != null && r.getApprovalStatus().equalsIgnoreCase(status)))
            .toList();
        Map<String,Integer> timeSeries = TimeSeriesAggregator.bucketize(filtered, groupBy, iterations);
        byte[] png = chartService.renderTimeSeriesChart(timeSeries, "Recognitions", groupBy, "count");
        String fname = "recognition_graph-" + java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("dd-MM-yyyy-HH.mm")) + ".png";
        fileStorageService.storeGraph(fname, png);
        return ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(png);
    }
}
