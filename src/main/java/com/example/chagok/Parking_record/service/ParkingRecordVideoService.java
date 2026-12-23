package com.example.chagok.Parking_record.service;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import com.example.chagok.Parking_record.model.dto.PlateSaveResult;

import tools.jackson.databind.JsonNode;

@Service
public class ParkingRecordVideoService {
    private final RestClient plateApi;

    public ParkingRecordVideoService(@Value("${app.plate-api.base-url}") String baseUrl) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        var requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMinutes(2));
        plateApi = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(requestFactory)
                .build();
    }

    public VideoResult recognize(MultipartFile file, Direction direction) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "영상 파일이 비어 있습니다.");
        }

        MultiValueMap<String, Object> multipart = new LinkedMultiValueMap<>();
        multipart.add("file", file.getResource());

        try {
            JsonNode recognition = plateApi.post()
                    .uri("/plate/video")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(multipart)
                    .retrieve()
                    .body(JsonNode.class);
            if (recognition == null || !recognition.path("차량목록").isArray()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "번호판 인식 응답 형식이 올바르지 않습니다.");
            }
            return new VideoResult(direction, recognition, List.of());
        } catch (RestClientResponseException exception) {
            int status = exception.getStatusCode().value();
            if (status == 400 || status == 422) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "번호판 인식 서버에서 영상 파일을 읽을 수 없습니다.", exception);
            }
            if (status == 503) {
                throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "번호판 인식 모델을 사용할 수 없습니다.", exception);
            }
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "번호판 인식 서버가 오류를 반환했습니다.", exception);
        } catch (ResourceAccessException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "번호판 인식 서버에 연결할 수 없거나 응답 시간이 초과됐습니다.", exception);
        } catch (RestClientException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "번호판 인식 응답을 처리할 수 없습니다.", exception);
        }
    }

    public enum Direction {
        IN, OUT
    }

    // 전: public record VideoResult(Direction direction, JsonNode recognition) {}
    public record VideoResult(Direction direction, JsonNode recognition, List<PlateSaveResult> saved) {
        public VideoResult withSaved(List<PlateSaveResult> saved) {
            return new VideoResult(direction, recognition, saved);
        }
    }
}
