package org.example.controller;

import org.example.dto.EmployeeCreateRequest;
import org.example.dto.EmployeeResponse;
import org.example.dto.EmployeeUpdateRequest;
import org.example.model.Employee;
import org.example.repository.EmployeeRepository;
import org.example.util.EntityMapper;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.security.core.Authentication;

@RestController
@RequestMapping("/employees")
public class EmployeeController {

    private final EmployeeRepository employeeRepository;

    public EmployeeController(EmployeeRepository employeeRepository) {
        this.employeeRepository = employeeRepository;
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER','TEAMLEAD')")
    @PostMapping
    public ResponseEntity<EmployeeResponse> create(@RequestBody EmployeeCreateRequest req, Authentication authentication) {
        Employee actor = employeeRepository.findByEmail(authentication.getName()).orElse(null);
        String role = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        // Enforce scope defaults and checks
        if ("ROLE_TEAMLEAD".equals(role)) {
            if (actor == null) return ResponseEntity.status(403).build();
            // Teamlead can only create within their team and unit
            Long myId = actor.getId();
            Long myUnit = actor.getUnitId();
            if (req.managerId == null) req.managerId = myId;
            if (req.unitId == null) req.unitId = myUnit;
            if (!myId.equals(req.managerId) || (myUnit != null && req.unitId != null && !myUnit.equals(req.unitId))) {
                return ResponseEntity.status(403).body(null);
            }
            // Teamlead cannot create MANAGER or ADMIN accounts
            if (req.role != null && req.role.equalsIgnoreCase("manager")) return ResponseEntity.status(403).build();
            if (req.role != null && req.role.equalsIgnoreCase("admin")) return ResponseEntity.status(403).build();
        } else if ("ROLE_MANAGER".equals(role)) {
            if (actor == null) return ResponseEntity.status(403).build();
            Long myUnit = actor.getUnitId();
            if (req.unitId == null) req.unitId = myUnit;
            if (myUnit != null && req.unitId != null && !myUnit.equals(req.unitId)) {
                return ResponseEntity.status(403).build();
            }
            // Manager cannot create ADMIN
            if (req.role != null && req.role.equalsIgnoreCase("admin")) return ResponseEntity.status(403).build();
        }
        Employee e = new Employee();
        e.setFirstName(req.firstName);
        e.setLastName(req.lastName);
        e.setUnitId(req.unitId);
        e.setManagerId(req.managerId);
        e.setEmail(req.email);
        if (req.joiningDate != null) e.setJoiningDate(java.time.LocalDate.parse(req.joiningDate));
        e.setRole(req.role == null ? "employee" : req.role);
        Employee saved = employeeRepository.save(e);
        return ResponseEntity.status(201).body(EntityMapper.toEmployeeResponse(saved));
    }

    // Helper method for 'all' check
    private boolean isAll(Object param) {
        if (param == null) return false;
        if (param instanceof String s) return s.equalsIgnoreCase("all");
        return false;
    }

    @PreAuthorize("isAuthenticated()")
    @GetMapping
    public Page<EmployeeResponse> list(@RequestParam(defaultValue = "0") int page,
                               @RequestParam(defaultValue = "20") int size,
                               @RequestParam(required = false) String role,
                               @RequestParam(required = false) Long managerId,
                               @RequestParam(required = false) Long unitId,
                               Authentication authentication) {
        Pageable p = PageRequest.of(page, size);
        Page<Employee> pageResult;
        String userRole = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        String userEmail = authentication.getName();
        if (userRole.equals("ROLE_EMPLOYEE")) {
            Optional<Employee> empOpt = employeeRepository.findByEmail(userEmail);
            List<Employee> empList = empOpt.map(List::of).orElse(List.of());
            pageResult = new org.springframework.data.domain.PageImpl<>(empList, p, empList.size());
        } else if (userRole.equals("ROLE_TEAMLEAD")) {
            Long myManagerId = employeeRepository.findByEmail(userEmail).map(Employee::getId).orElse(-1L);
            pageResult = employeeRepository.findAllByManagerId(myManagerId, p);
        } else if (userRole.equals("ROLE_MANAGER")) {
            Long myUnitId = employeeRepository.findByEmail(userEmail).map(Employee::getUnitId).orElse(-1L);
            pageResult = employeeRepository.findAllByUnitId(myUnitId, p);
        } else {
            // Admin or fallback
            pageResult = employeeRepository.findAll(p);
        }
        return pageResult.map(EntityMapper::toEmployeeResponse);
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER','TEAMLEAD','EMPLOYEE')")
    @GetMapping("/single")
    public ResponseEntity<EmployeeResponse> getByIdOrUuid(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, Authentication authentication) {
        Optional<Employee> e = Optional.empty();
        if (id != null) e = employeeRepository.findById(id);
        else if (uuid != null) e = employeeRepository.findByUuid(uuid);
        if (e.isEmpty()) return ResponseEntity.notFound().build();
        String authRole = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        String email = authentication.getName();
        Employee target = e.get();
        if ("ROLE_EMPLOYEE".equals(authRole)) {
            if (!target.getEmail().equals(email)) return ResponseEntity.status(403).build();
        } else if ("ROLE_TEAMLEAD".equals(authRole)) {
            Long myId = employeeRepository.findByEmail(email).map(Employee::getId).orElse(-1L);
            if (target.getManagerId() == null || !target.getManagerId().equals(myId)) return ResponseEntity.status(403).build();
        } else if ("ROLE_MANAGER".equals(authRole)) {
            Long myUnitId = employeeRepository.findByEmail(email).map(Employee::getUnitId).orElse(-1L);
            if (target.getUnitId() == null || !target.getUnitId().equals(myUnitId)) return ResponseEntity.status(403).build();
        }
        return ResponseEntity.ok(EntityMapper.toEmployeeResponse(target));
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER','TEAMLEAD')")
    @PutMapping("/single")
    public ResponseEntity<EmployeeResponse> update(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, @RequestBody EmployeeUpdateRequest req, Authentication authentication) {
        Optional<Employee> opt = Optional.empty();
        if (id != null) opt = employeeRepository.findById(id);
        else if (uuid != null) opt = employeeRepository.findByUuid(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Employee actor = employeeRepository.findByEmail(authentication.getName()).orElse(null);
        String role = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        Employee e = opt.get();
        // Scope checks
        if ("ROLE_TEAMLEAD".equals(role)) {
            if (actor == null || e.getManagerId() == null || !e.getManagerId().equals(actor.getId())) return ResponseEntity.status(403).build();
            // Teamlead cannot move employee to another manager/unit
            if (req.managerId != null && !req.managerId.equals(actor.getId())) return ResponseEntity.status(403).build();
            if (req.unitId != null && actor.getUnitId() != null && !req.unitId.equals(actor.getUnitId())) return ResponseEntity.status(403).build();
            // Teamlead cannot set role to MANAGER or ADMIN
            if (req.role != null && (req.role.equalsIgnoreCase("manager") || req.role.equalsIgnoreCase("admin"))) return ResponseEntity.status(403).build();
        } else if ("ROLE_MANAGER".equals(role)) {
            if (actor == null || e.getUnitId() == null || !e.getUnitId().equals(actor.getUnitId())) return ResponseEntity.status(403).build();
            // Manager cannot promote to ADMIN
            if (req.role != null && req.role.equalsIgnoreCase("admin")) return ResponseEntity.status(403).build();
            // Prevent moving employee to a different unit than manager's
            if (req.unitId != null && actor.getUnitId() != null && !req.unitId.equals(actor.getUnitId())) return ResponseEntity.status(403).build();
        }
        // Apply updates
        if (req.firstName != null) e.setFirstName(req.firstName);
        if (req.lastName != null) e.setLastName(req.lastName);
        if (req.unitId != null) e.setUnitId(req.unitId);
        if (req.managerId != null) e.setManagerId(req.managerId);
        if (req.email != null) e.setEmail(req.email);
        if (req.joiningDate != null) e.setJoiningDate(java.time.LocalDate.parse(req.joiningDate));
        if (req.role != null) e.setRole(req.role);
        Employee saved = employeeRepository.save(e);
        return ResponseEntity.ok(EntityMapper.toEmployeeResponse(saved));
    }

    @PreAuthorize("hasAnyRole('ADMIN','MANAGER','TEAMLEAD')")
    @DeleteMapping("/single")
    public ResponseEntity<?> delete(@RequestParam(required = false) Long id, @RequestParam(required = false) UUID uuid, Authentication authentication) {
        Optional<Employee> opt = Optional.empty();
        if (id != null) opt = employeeRepository.findById(id);
        else if (uuid != null) opt = employeeRepository.findByUuid(uuid);
        if (opt.isEmpty()) return ResponseEntity.notFound().build();
        Employee target = opt.get();
        Employee actor = employeeRepository.findByEmail(authentication.getName()).orElse(null);
        String role = authentication.getAuthorities().stream().findFirst().map(a -> a.getAuthority()).orElse("");
        if ("ROLE_TEAMLEAD".equals(role)) {
            if (actor == null || target.getManagerId() == null || !target.getManagerId().equals(actor.getId())) return ResponseEntity.status(403).build();
        } else if ("ROLE_MANAGER".equals(role)) {
            if (actor == null || target.getUnitId() == null || !target.getUnitId().equals(actor.getUnitId())) return ResponseEntity.status(403).build();
        }
        employeeRepository.deleteById(target.getId());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/search")
    public Page<EmployeeResponse> search(@RequestParam(required = false) Long id,
                                         @RequestParam(required = false) UUID uuid,
                                         @RequestParam(required = false) String name,
                                         @RequestParam(required = false) Long unitId,
                                         @RequestParam(required = false) String role,
                                         @RequestParam(required = false) Long managerId,
                                         @RequestParam(defaultValue = "0") int page,
                                         @RequestParam(defaultValue = "20") int size) {
        Pageable p = PageRequest.of(page, size);
        if (id != null) {
            return employeeRepository.findById(id)
                    .map(e -> new org.springframework.data.domain.PageImpl<>(List.of(EntityMapper.toEmployeeResponse(e)), p, 1))
                    .orElseGet(() -> new org.springframework.data.domain.PageImpl<>(List.of(), p, 0));
        } else if (uuid != null) {
            return employeeRepository.findByUuid(uuid)
                    .map(e -> new org.springframework.data.domain.PageImpl<>(List.of(EntityMapper.toEmployeeResponse(e)), p, 1))
                    .orElseGet(() -> new org.springframework.data.domain.PageImpl<>(List.of(), p, 0));
        }
        Page<Employee> pageResult;
        if (name != null && !isAll(name) && !name.isBlank()) {
            pageResult = employeeRepository.findByFirstNameContainingIgnoreCaseOrLastNameContainingIgnoreCase(name, name, p);
        } else if (unitId != null && !isAll(unitId)) {
            pageResult = employeeRepository.findAllByUnitId(unitId, p);
        } else if (role != null && !isAll(role)) {
            pageResult = employeeRepository.findAllByRole(role, p);
        } else if (managerId != null && !isAll(managerId)) {
            pageResult = employeeRepository.findAllByManagerId(managerId, p);
        } else {
            pageResult = employeeRepository.findAll(p);
        }
        return pageResult.map(EntityMapper::toEmployeeResponse);
    }
}
