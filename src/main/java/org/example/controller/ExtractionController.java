package org.example.controller;

import org.example.dto.ExtractionRequest;
import org.example.dto.ExtractionResponse;
import org.example.service.LayeredPipelineService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/extract")
public class ExtractionController {

    private final LayeredPipelineService pipeline;

    public ExtractionController(LayeredPipelineService pipeline) {
        this.pipeline = pipeline;
    }

    @PostMapping
    public ResponseEntity<ExtractionResponse> extract(@RequestBody ExtractionRequest request) {
        if (request == null || request.getText() == null || request.getText().trim().isEmpty()) {
            return ResponseEntity.badRequest().build();
        }
        ExtractionResponse resp = pipeline.process(request.getText());
        return ResponseEntity.ok(resp);
    }
}

