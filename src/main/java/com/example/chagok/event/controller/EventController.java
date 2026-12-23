package com.example.chagok.event.controller;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import com.example.chagok.config.jwt.LoginUser;
import com.example.chagok.event.model.dto.EventResponse;
import com.example.chagok.event.model.dto.QueueResponse;
import com.example.chagok.event.service.EventService;

@RestController
@RequestMapping("/api/event")
public class EventController {
    private final EventService service;

    public EventController(EventService service) {
        this.service = service;
    }

    @GetMapping
    public EventResponse getEvent(@AuthenticationPrincipal LoginUser user) {
        return service.getEvent(user);
    }

    @PostMapping("/queue")
    public ResponseEntity<QueueResponse> join(@AuthenticationPrincipal LoginUser user) {
        var result = service.join(user);
        return ResponseEntity.status(result.newlyQueued() ? HttpStatus.ACCEPTED : HttpStatus.OK)
                .body(result.status());
    }

    @DeleteMapping("/queue")
    public QueueResponse cancel(@AuthenticationPrincipal LoginUser user) {
        return service.cancel(user);
    }

    @GetMapping("/status")
    public QueueResponse getStatus(@AuthenticationPrincipal LoginUser user) {
        return service.getStatus(user);
    }

    @GetMapping(value = "/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<SseEmitter> subscribe(@AuthenticationPrincipal LoginUser user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("X-Accel-Buffering", "no").body(service.subscribe(user));
    }
}
