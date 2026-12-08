package com.airecharge.controller;

import com.airecharge.service.VisitService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/visit")
@RequiredArgsConstructor
public class VisitController {

    private final VisitService visitService;

    @PostMapping("/track")
    public ResponseEntity<Void> track(HttpServletRequest request) {
        visitService.track(request.getRemoteAddr());
        return ResponseEntity.noContent().build();
    }
}
