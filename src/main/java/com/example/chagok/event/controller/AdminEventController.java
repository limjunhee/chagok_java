package com.example.chagok.event.controller;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.EventStartRequest;
import com.example.chagok.event.service.EventService;

@RestController
@RequestMapping("/api/admin/event")
public class AdminEventController {
    private final EventService service;

    public AdminEventController(EventService service) {
        this.service = service;
    }

    @PostMapping("/start")
    public EventResponse start(@AuthenticationPrincipal LoginUser user,
            @RequestBody(required = false) EventStartRequest request) {
        return service.start(user, request);
    }

    @PostMapping("/end")
    public EventResponse end(@AuthenticationPrincipal LoginUser user) {
        return service.end(user);
    }

    @GetMapping
    public EventResponse getEvent(@AuthenticationPrincipal LoginUser user) {
        return service.getAdminEvent(user);
    }
}
