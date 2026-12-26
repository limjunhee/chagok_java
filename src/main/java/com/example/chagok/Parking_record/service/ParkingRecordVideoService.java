package com.example.chagok.Parking_record.service;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.UUID;
import java.util.stream.Stream;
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

import jakarta.servlet.http.HttpServletResponse;

import com.example.chagok.Parking_record.model.dto.PlateSaveResult;

import tools.jackson.databind.JsonNode;

@Service
public class ParkingRecordVideoService {
    private final RestClient plateApi;
    private final HttpClient streamClient; // 스트리밍(한 줄씩 받기)용
    private final String baseUrl;

    public ParkingRecordVideoService(@Value("${app.plate-api.base-url}") String baseUrl) {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        // 스트리밍은 HTTP/1.1로 고정 (HTTP/2 업그레이드 시도 때문에 한 줄씩 늦게 오는 것 방지)
        this.streamClient = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(3))
                .build();
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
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

    // 실시간 인식: 번호판 서버(/plate/video/stream)가 차 한 대를 확정할 때마다 보내는 한 줄(NDJSON)을
    // 받는 대로 바로 관제 화면에 전달 (DB 저장은 화면에서 차마다 /api/plate/{방향}/save로 따로 요청)
    // 한 줄 예: {"종류":"차량","순서":1,"번호판":"12가3456","상태":"OK","표수":3,"읽은장수":3,"처음초":0.2,"마지막초":1.4}
    public void streamRecognize(MultipartFile file, HttpServletResponse response) {
        if (file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "영상 파일이 비어 있습니다.");
        }

        String boundary = "----chagok" + UUID.randomUUID().toString().replace("-", "");
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/plate/video/stream"))
                .timeout(Duration.ofMinutes(3))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(HttpRequest.BodyPublishers.ofByteArray(multipartBody(boundary, file)))
                .build();

        HttpResponse<Stream<String>> upstream;
        try {
            upstream = streamClient.send(request, HttpResponse.BodyHandlers.ofLines());
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "번호판 인식 서버에 연결할 수 없습니다.", exception);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "번호판 인식이 중단됐습니다.", exception);
        }

        try (Stream<String> lines = upstream.body()) {
            int status = upstream.statusCode();
            if (status != 200) {
                if (status == 400 || status == 422) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "번호판 인식 서버에서 영상 파일을 읽을 수 없습니다.");
                }
                if (status == 503) {
                    throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "번호판 인식 모델을 사용할 수 없습니다.");
                }
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "번호판 인식 서버가 오류를 반환했습니다.");
            }

            response.setStatus(HttpServletResponse.SC_OK);
            response.setContentType("application/x-ndjson");
            response.setCharacterEncoding("UTF-8");
            response.setHeader("Cache-Control", "no-cache, no-transform");
            response.setHeader("X-Accel-Buffering", "no"); // 중간 프록시가 모아서 보내지 않게
            OutputStream out = response.getOutputStream();
            response.flushBuffer(); // 헤더를 먼저 보내서 화면이 바로 기다리기 시작

            Iterator<String> it = lines.iterator();
            while (it.hasNext()) {
                String line = it.next();
                if (line.isBlank()) {
                    continue;
                }
                out.write((line + "\n").getBytes(StandardCharsets.UTF_8));
                response.flushBuffer(); // 한 대 확정될 때마다 바로 전달
            }
        } catch (IOException | UncheckedIOException disconnected) {
            // 화면이 닫히거나 번호판 서버 연결이 끊기면 전달을 멈춤
        }
    }

    // 영상 파일 하나를 multipart/form-data 본문으로 만들기 (필드 이름: file)
    private static byte[] multipartBody(String boundary, MultipartFile file) {
        try {
            var body = new ByteArrayOutputStream();
            body.write(("--" + boundary + "\r\n"
                    + "Content-Disposition: form-data; name=\"file\"; filename=\"video.mp4\"\r\n"
                    + "Content-Type: video/mp4\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            body.write(file.getBytes());
            body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
            return body.toByteArray();
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "영상 파일을 읽을 수 없습니다.", exception);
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
