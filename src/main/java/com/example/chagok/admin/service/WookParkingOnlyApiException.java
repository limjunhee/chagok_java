package com.example.chagok.admin.service;

import org.springframework.http.HttpStatus;

import lombok.Getter;

@Getter
public class WookParkingOnlyApiException extends RuntimeException {

    private final HttpStatus status;
    private final String code;

    public WookParkingOnlyApiException(HttpStatus status, String code, String message) {
        super(message);
        this.status = status;
        this.code = code;
    }

    public static WookParkingOnlyApiException badRequest(String code, String message) {
        return new WookParkingOnlyApiException(HttpStatus.BAD_REQUEST, code, message);
    }

    public static WookParkingOnlyApiException notFound(String code, String message) {
        return new WookParkingOnlyApiException(HttpStatus.NOT_FOUND, code, message);
    }

    public static WookParkingOnlyApiException forbidden(String code, String message) {
        return new WookParkingOnlyApiException(HttpStatus.FORBIDDEN, code, message);
    }

    public static WookParkingOnlyApiException conflict(String code, String message) {
        return new WookParkingOnlyApiException(HttpStatus.CONFLICT, code, message);
    }

    public static WookParkingOnlyApiException seatOccupied(String seatNo) {
        return conflict("SEAT_OCCUPIED", "주차면 " + seatNo + "은(는) 이미 점유 중입니다.");
    }

    public static WookParkingOnlyApiException vehicleAlreadyParked(String plateNumber) {
        return conflict("VEHICLE_ALREADY_PARKED", "차량(" + plateNumber + ")에 미출차 주차 기록이 있어 저장할 수 없습니다.");
    }
}
