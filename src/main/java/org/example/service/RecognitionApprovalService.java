package org.example.service;

import org.example.model.Recognition;
import org.example.repository.RecognitionRepository;
import org.springframework.stereotype.Service;

import java.util.Optional;

@Service
public class RecognitionApprovalService {
    private final RecognitionRepository recognitionRepository;

    public RecognitionApprovalService(RecognitionRepository recognitionRepository) {
        this.recognitionRepository = recognitionRepository;
    }

    public String approveById(Long id) {
        if (id == null) return "Invalid recognition id.";
        Optional<Recognition> opt = recognitionRepository.findByIdWithRelations(id);
        if (opt.isEmpty()) return "Recognition " + id + " not found.";
        Recognition r = opt.get();
        r.setApprovalStatus("APPROVED");
        r.setRejectionReason(null);
        recognitionRepository.save(r);
        return "Approved recognition " + id + ".";
    }

    public String rejectById(Long id, String reason) {
        if (id == null) return "Invalid recognition id.";
        Optional<Recognition> opt = recognitionRepository.findByIdWithRelations(id);
        if (opt.isEmpty()) return "Recognition " + id + " not found.";
        if (reason == null || reason.isBlank()) return "A reason is required to reject a recognition.";
        Recognition r = opt.get();
        r.setApprovalStatus("REJECTED");
        r.setRejectionReason(reason);
        recognitionRepository.save(r);
        return "Rejected recognition " + id + " with reason: " + reason + ".";
    }
}

