package com.example.chagok.admin.controller;

import com.example.chagok.admin.repository.ParkSeatResponse;
import com.example.chagok.admin.service.WookService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RequiredArgsConstructor
@RestController
public class WookController {
    private final WookService wookService;

    @CrossOrigin(origins = "http://localhost:5173")
    @GetMapping(value = "/wook", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Integer> wook() {
        return ResponseEntity.ok()
            .cacheControl(CacheControl.noStore())
            .body(wookService.wook());
    }

    @CrossOrigin(origins = "http://localhost:5173")
    @PostMapping(value = "/parkseat", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ParkSeatResponse> uploadParkSeat(
            @RequestParam("file") MultipartFile file,
            @RequestParam("zone") String zone) {

        ParkSeatResponse result = wookService.sendParkSeat(file, zone);
        return ResponseEntity.ok(result);
    }
}