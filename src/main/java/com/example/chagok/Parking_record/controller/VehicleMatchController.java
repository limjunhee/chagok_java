package com.example.chagok.Parking_record.controller;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.service.VehicleMatchService;
import com.example.chagok.config.error.ApiErrorResponse;

@RestController
@RequestMapping("/api/vehicle-match")
public class VehicleMatchController {
    private final VehicleMatchService vehicleMatchService;

    public VehicleMatchController(VehicleMatchService vehicleMatchService) {
        this.vehicleMatchService = vehicleMatchService;
    }

    @PostMapping(path = "/analyze", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<?> analyze(
            @RequestParam("plateVideo") MultipartFile plateVideo,
            @RequestParam("parkingVideo") MultipartFile parkingVideo) {
        return vehicleMatchService.analyze(plateVideo, parkingVideo);
    }

    @PostMapping(path = "/analyze/stream", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<ApiErrorResponse> analyzeStream(
            @RequestParam("plateVideo") MultipartFile plateVideo,
            @RequestParam("parkingVideo") MultipartFile parkingVideo,
            HttpServletRequest request,
            HttpServletResponse response) {
        try {
            vehicleMatchService.analyzeStream(plateVideo, parkingVideo, response);
            return null;
        } catch (ResponseStatusException failure) {
            HttpStatus status = HttpStatus.valueOf(failure.getStatusCode().value());
            return ResponseEntity.status(status).contentType(MediaType.APPLICATION_JSON).body(
                    new ApiErrorResponse(status.value(), status.name(), failure.getReason(), request.getRequestURI()));
        }
    }

    @PostMapping(path = "/{sessionId}/scan", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> scan(
            @PathVariable("sessionId") String sessionId,
            @RequestParam("file") MultipartFile file,
            @RequestParam(name = "step", defaultValue = "1") int step) {
        return vehicleMatchService.scan(sessionId, file, step);
    }

    @PostMapping(path = "/{sessionId}/parking", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ResponseEntity<byte[]> matchParking(
            @PathVariable("sessionId") String sessionId,
            @RequestParam("file") MultipartFile file) {
        return vehicleMatchService.matchParking(sessionId, file);
    }
}
