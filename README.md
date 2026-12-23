<div align="center">

# 차곡 · CHAGOK

**객체 탐지 기반 주차장 통합 관리 서비스**

<img src="https://img.shields.io/badge/Java-21-437291?style=flat-square" alt="Java 21">
<img src="https://img.shields.io/badge/Spring_Boot-4.2.0-6DB33F?style=flat-square&amp;logo=springboot&amp;logoColor=white" alt="Spring Boot 4.2.0">
<img src="https://img.shields.io/badge/PostgreSQL-4169E1?style=flat-square&amp;logo=postgresql&amp;logoColor=white" alt="PostgreSQL">

[구현 화면](#구현-화면) · [주요 기능](#주요-기능) · [서비스 아키텍처](#서비스-아키텍처) · [관련 저장소](#관련-저장소) · [로컬 실행](#로컬-실행)

</div>

## 프로젝트 소개

**차곡(CHAGOK)**은 영상에서 차량·번호판·주차면 정보를 찾아 입출차 기록과 주차 현황을 연결하는 서비스입니다. 관리자는 웹에서 지점별 점유 상태와 확인 필요 기록을 살펴보고, 고객은 앱에서 빈자리와 등록 차량의 주차 위치를 확인합니다.

이 저장소는 **Spring Boot 백엔드**입니다. 회원·관리자 인증, 차량과 주차면 관리, 입출차 기록, 결제와 관리자 알림을 담당합니다.

## 구현 화면

| 관리자 웹 | 고객 앱 |
| :---: | :---: |
| <br><br><!-- <img width="953" height="470" alt="image" src="https://github.com/user-attachments/assets/239e4580-7985-43c4-bb6b-624b5fd5dd7b" />
 --><br><br> | <br><br><!-- <img width="545" height="269" alt="image" src="https://github.com/user-attachments/assets/d8b613b7-92da-4159-8298-b458b4c9a32b" />
 --><br><br> |
| 지점·층별 점유 현황 · 입출차 관제 | 주차 지도 · 내 차 찾기 |

## 관련 저장소

| 저장소 | 역할 |
| --- | --- |
| **chagok_java** | 주차 업무·인증·관리자 알림 백엔드 |
| [chagok_react](https://github.com/ericj706/chagok_react) | 관리자 웹 · React, Vite, Axios |
| [chagok_flutter](https://github.com/ericj706/chagok_flutter) | 고객 앱 · Flutter, Dart |
| [chagok_python](https://github.com/ericj706/chagok_python) | 영상 분석 API · FastAPI, OpenCV, YOLO, ONNX Runtime |
| [chagok_deploy](https://github.com/ericj706/chagok_deploy) | 통합 연동 검사와 배포 구성 |

## 주요 기능

| 기능 | 백엔드에서 처리하는 내용 |
| --- | --- |
| 인증·접근 제어 | 회원가입, 회원·관리자 JWT 인증, 회원 본인·등록 차량·관리자 담당 지점 단위의 접근 검사 |
| 시설·점유 현황 | 지점·층·구역·주차면 관리, 인식된 주차면 일괄 등록, 층별 점유·빈자리 집계 |
| 영상 분석·입출차 | FastAPI에 영상 분석 요청, 번호판과 차량 정보 연결, 입차 기록 생성 및 출차 처리 |
| 확인 필요 기록·알림 | 관리자 담당 지점의 `NEEDS_CHECK` 목록, 상태 변경 시각, SSE 구독 및 알림 읽음 처리 |
| 주차 요금·통계 | 주차 요금 조회, 결제 준비·승인·실패 기록, 주간 운영 통계 조회 |

## 서비스 아키텍처

[![관리자 웹과 고객 앱이 Spring Boot에 연결되고 Spring Boot가 PostgreSQL과 FastAPI를 사용하는 차곡 시스템 구성도](docs/images/chagok-architecture.png)](docs/images/chagok-architecture.png)

- **업무 처리** · 관리자 웹과 고객 앱은 JWT가 적용된 REST API를 호출합니다. Spring Boot는 주차장·차량·입출차 데이터를 PostgreSQL에서 조회하고 저장합니다.
- **영상 분석** · Spring Boot가 `RestClient`로 분석을 요청하면 FastAPI가 OpenCV와 ONNX Runtime으로 영상을 처리해 차량·번호판·주차면 분석 결과를 반환합니다.
- **실시간 알림** · Spring Boot가 담당 지점 관리자의 웹 화면에 SSE로 알림을 보냅니다.

## 기술적 고민과 해결

- **미확인 주차면의 빈자리 오집계** · 점유 상태를 `OCCUPIED`, `EMPTY`, `UNKNOWN`으로 저장하고, 대시보드에서 각 상태를 별도로 집계합니다. [DashboardService](src/main/java/com/example/chagok/dashboard/service/DashboardService.java)
- **알림과 저장 시점의 차이** · 알림을 DB에 저장한 뒤 커밋이 완료되면 SSE를 전송합니다. 이전 알림과 읽음 상태는 알림 목록 API에서 확인할 수 있습니다. [NotificationService](src/main/java/com/example/chagok/notification/service/NotificationService.java)
- **확인 필요 기록의 시각 추적** · 기록 생성 및 상태가 실제로 바뀔 때 변경 시각을 기록합니다. 과거 데이터에 보완 시각을 사용한 경우에는 응답에 추정 여부를 표시합니다. [위반 주차 연동 문서](docs/violation-records.md)

## 기술 스택

| 영역 | 사용 기술 |
| --- | --- |
| 백엔드 | Java 21, Spring Boot 4.2.0, Spring MVC, Gradle |
| 인증·저장 | Spring Security, JWT, BCrypt, Spring Data JPA, Hibernate, PostgreSQL |
| 통신·알림 | RestClient, SSE, Spring Scheduler |
| 영상 분석 | Python, FastAPI, OpenCV, YOLO, OCR, ONNX Runtime |
| 클라이언트 | React 19, Vite, Axios, Flutter, Dart |
| 빌드·운영 | GitHub Actions, Docker |

GitHub Actions에서 Java 21로 Gradle 테스트와 실행 JAR 빌드를 수행합니다. [Java CI](.github/workflows/java-ci.yml)

## 개발 현황

| 상태 | 범위 |
| --- | --- |
| 연동 확인 | 회원가입·JWT 로그인, React·Flutter 인증, 주차 현황 조회, 번호판 인식 결과의 입출차 저장 |
| 통합 검증 중 | 주차면·차량·주차 기록 상태 동기화, 업무 이벤트별 알림, 영상 시연 |
| 확장 목표 | 차량 유형·회원 등급별 주차면 안내, AWS RDS 공용 DB 구성 |

관리자 웹의 확인 필요 목록 연동 범위와 시연용 화면을 정리했습니다. [위반 주차 연동 문서](docs/violation-records.md)

## 로컬 실행

<details>
<summary><b>PostgreSQL 설정부터 Spring Boot 실행까지</b></summary>

1. JDK 21과 PostgreSQL을 준비합니다. DB 이름은 `chagok`이며, 접속 정보를 로컬 환경에 맞춥니다. [application.properties](src/main/resources/application.properties)
2. 저장소 루트에 `.env`를 UTF-8(BOM 없음)으로 만들고 아래 값을 따옴표 없이 설정합니다. 비밀키는 32바이트 이상의 난수를 Base64로 인코딩해 사용합니다.

```properties
JWT_SECRET=Base64로_인코딩한_32바이트_이상의_비밀키
JWT_EXPIRATION_MS=3600000
```

PowerShell에서 비밀키를 생성할 수 있습니다.

```powershell
$jwtBytes = New-Object byte[] 32
$jwtRng = [Security.Cryptography.RandomNumberGenerator]::Create()
$jwtRng.GetBytes($jwtBytes)
$jwtRng.Dispose()
[Convert]::ToBase64String($jwtBytes)
```

3. Spring Boot를 실행합니다. 기본 포트는 `8080`입니다.

```bash
./gradlew bootRun
```

```powershell
.\gradlew.bat bootRun
```

- 영상 분석을 사용하려면 모델을 준비하고 FastAPI 서버를 실행합니다. `PLATE_API_BASE_URL`의 기본값은 `http://127.0.0.1:8000`입니다.
- `ddl-auto=update` 설정으로 테이블이 생성되면, 샘플 데이터가 필요한 경우 빈 개발용 DB에 샘플 SQL을 한 번 실행합니다. [chagok_sample.sql](src/main/resources/sql/chagok_sample.sql)

</details>
