package com.example.chagok.admin.service;

import com.example.chagok.admin.repository.ParkSeatResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WookService {
    private static final String PYTHON_BASE_URL = "http://127.0.0.1:8000";

    private final RestClient restClient = RestClient.create(PYTHON_BASE_URL);

    public Integer wook() {
        try {
            return restClient.get()
                .uri("/check")
                .retrieve()
                .body(Integer.class);
        } catch (RestClientException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "Python 서버에서 숫자를 가져오지 못했습니다.", e
            );
        }
    }

    public ParkSeatResponse sendParkSeat(MultipartFile file, String zone) {
        try {
            MultiValueMap<String, Object> formData = new LinkedMultiValueMap<>();
            formData.add("file", file.getResource());
            formData.add("zone", zone);

            return restClient.post()
                    .uri("/parkseat")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(formData)
                    .retrieve()
                    .body(ParkSeatResponse.class);
        } catch (RestClientException e) {
            throw new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "Python 서버로 이미지를 전송하지 못했습니다.", e
            );
        }
    }
}