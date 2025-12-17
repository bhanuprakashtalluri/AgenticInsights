package org.example.service;

import org.example.model.Employee;
import org.example.model.Recognition;
import org.example.repository.EmployeeRepository;
import org.example.repository.RecognitionRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;

import java.util.*;
import java.util.stream.Collectors;

@Service
public class RecognitionQueryService {
    private final RecognitionRepository recognitionRepository;
    private final EmployeeRepository employeeRepository;

    public RecognitionQueryService(RecognitionRepository recognitionRepository, EmployeeRepository employeeRepository) {
        this.recognitionRepository = recognitionRepository;
        this.employeeRepository = employeeRepository;
    }

    public List<Map<String, Object>> search(Map<String, String> e, Authentication auth) {
        String email = auth != null ? auth.getName() : null;
        Optional<Employee> meOpt = email != null ? employeeRepository.findByEmail(email) : Optional.empty();
        Employee me = meOpt.orElse(null);
        String role = me != null ? me.getRole() : null;

        // Fetch a large page to emulate "return all" behavior; later can stream or use no paging if safe
        Page<Recognition> page = recognitionRepository.findAllWithRelations(PageRequest.of(0, 10000));
        List<Recognition> all = page.getContent();

        // Scope override provided by NLP (e.g., TEAM or UNIT); if absent, fallback to role-based default
        String scope = e != null ? e.get("scope") : null;

        // Role-/scope-based filtering
        List<Recognition> scoped = all.stream().filter(r -> {
            if (me == null || role == null) return false;
            String roleLc = role.toLowerCase(Locale.ROOT);
            // If explicit scope requested, honor it first
            if (scope != null) {
                String sc = scope.toUpperCase(Locale.ROOT);
                if ("TEAM".equals(sc)) {
                    // TEAM scope:
                    // - For manager/teamlead: recognitions where sender/recipient is a direct report (managerId == me.id)
                    // - For employee: recognitions where sender/recipient has the same managerId as me (i.e., my peers and me)
                    Long myId = me.getId();
                    Long myMgrId = me.getManagerId();
                    Employee s = r.getSender();
                    Employee rc = r.getRecipient();
                    if ("manager".equals(roleLc) || "teamlead".equals(roleLc)) {
                        return (s != null && Objects.equals(s.getManagerId(), myId)) || (rc != null && Objects.equals(rc.getManagerId(), myId));
                    } else if ("employee".equals(roleLc)) {
                        if (myMgrId == null) return false;
                        return (s != null && Objects.equals(s.getManagerId(), myMgrId)) || (rc != null && Objects.equals(rc.getManagerId(), myMgrId));
                    } else if ("admin".equals(roleLc)) {
                        // Admin + TEAM scope is ambiguous without a reference manager; fallback to all
                        return true;
                    }
                    return false;
                } else if ("UNIT".equals(sc)) {
                    // UNIT scope: recognitions where either side is in my unit
                    Long unitId = me.getUnitId();
                    Employee s = r.getSender();
                    Employee rc = r.getRecipient();
                    return (s != null && Objects.equals(s.getUnitId(), unitId)) || (rc != null && Objects.equals(rc.getUnitId(), unitId));
                }
                // Unknown scope -> ignore and fallback to role-based
            }

            // No explicit scope -> existing role-based defaults
            switch (roleLc) {
                case "employee":
                    return Objects.equals(r.getSenderId(), me.getId()) || Objects.equals(r.getRecipientId(), me.getId());
                case "teamlead":
                    // Teamlead: only team recognitions -> approximation via managerId
                    Employee sender = r.getSender();
                    Employee recipient = r.getRecipient();
                    Long myId = me.getId();
                    return (sender != null && Objects.equals(sender.getManagerId(), myId)) || (recipient != null && Objects.equals(recipient.getManagerId(), myId));
                case "manager":
                    // Manager: only unit recognitions by default
                    Long unitId = me.getUnitId();
                    Employee s = r.getSender();
                    Employee rc = r.getRecipient();
                    return (s != null && Objects.equals(s.getUnitId(), unitId)) || (rc != null && Objects.equals(rc.getUnitId(), unitId));
                case "admin":
                    return true;
                default:
                    return false;
            }
        }).collect(Collectors.toList());

        // Entity-based filters
        List<Recognition> filtered = scoped.stream().filter(r -> {
            // Status
            String status = e.get("status");
            if (status != null && (r.getApprovalStatus() == null || !r.getApprovalStatus().equalsIgnoreCase(status))) return false;
            // Self flags
            if ("true".equals(e.get("senderSelf")) && (me == null || !Objects.equals(r.getSenderId(), me.getId()))) return false;
            if ("true".equals(e.get("recipientSelf")) && (me == null || !Objects.equals(r.getRecipientId(), me.getId()))) return false;
            // Sender/recipient email
            String senderEmail = e.get("senderEmail");
            if (senderEmail != null) {
                Employee s = r.getSender();
                if (s == null || !senderEmail.equalsIgnoreCase(s.getEmail())) return false;
            }
            String recipientEmail = e.get("recipientEmail");
            if (recipientEmail != null) {
                Employee rc = r.getRecipient();
                if (rc == null || !recipientEmail.equalsIgnoreCase(rc.getEmail())) return false;
            }
            // Simple name checks
            String senderName = e.get("senderName");
            if (senderName != null) {
                Employee s = r.getSender();
                String name = (s != null) ? (s.getFirstName() + " " + s.getLastName()).trim() : "";
                if (!name.toLowerCase(Locale.ROOT).contains(senderName.toLowerCase(Locale.ROOT))) return false;
            }
            String recipientName = e.get("recipientName");
            if (recipientName != null) {
                Employee rc = r.getRecipient();
                String name = (rc != null) ? (rc.getFirstName() + " " + rc.getLastName()).trim() : "";
                if (!name.toLowerCase(Locale.ROOT).contains(recipientName.toLowerCase(Locale.ROOT))) return false;
            }
            return true;
        }).collect(Collectors.toList());

        // Map to flat items
        return filtered.stream().map(this::toItem).collect(Collectors.toList());
    }

    private Map<String, Object> toItem(Recognition r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", r.getId());
        m.put("uuid", r.getUuid());
        m.put("recognitionTypeName", r.getRecognitionType() != null ? r.getRecognitionType().getTypeName() : null);
        m.put("category", r.getCategory());
        m.put("level", r.getLevel());
        m.put("awardPoints", r.getAwardPoints());
        m.put("senderName", r.getSender() != null ? (r.getSender().getFirstName() + " " + r.getSender().getLastName()).trim() : null);
        m.put("recipientName", r.getRecipient() != null ? (r.getRecipient().getFirstName() + " " + r.getRecipient().getLastName()).trim() : null);
        m.put("message", r.getMessage());
        m.put("sentAt", r.getSentAt() != null ? r.getSentAt().toEpochMilli() : null);
        m.put("approvalStatus", r.getApprovalStatus());
        return m;
    }
}
