<a name="top"></a>
<div align="center">

<h1>차곡 · CHAGOK</h1>
<h3>AI 영상 인식 기반 주차장 통합 관리 플랫폼</h3>
<p>관리자는 번호판 판독이 불확실한 입차 건을 확인하고, 방문객은 앱에서 빈자리와 내 차 위치를 찾습니다.</p>
<a href="https://github.com/user-attachments/assets/a5844ea0-3854-4d57-930f-d07f9d96cff4">
  <img src="https://github.com/user-attachments/assets/a5844ea0-3854-4d57-930f-d07f9d96cff4"
       alt="차곡 CHAGOK 대표 이미지"
       width="100%">
</a>

<a href="https://github.com/limjunhee/chagok_java"><img alt="Backend Spring" src="https://img.shields.io/badge/Backend-Spring-29233F?style=flat-square"></a>
<a href="https://github.com/jaeui777/main_project_react"><img alt="Admin React" src="https://img.shields.io/badge/Admin-React-2464CF?style=flat-square"></a>
<a href="https://github.com/ericj706/chagok_flutter"><img alt="Mobile Flutter" src="https://img.shields.io/badge/Mobile-Flutter-D76819?style=flat-square"></a>
<a href="https://github.com/jaeui777/main_project_python"><img alt="AI Python" src="https://img.shields.io/badge/AI-Python-52418E?style=flat-square"></a>
<a href="https://github.com/ericj706/chagok_deploy"><img alt="Deploy AWS" src="https://img.shields.io/badge/Deploy-AWS-494C61?style=flat-square"></a>

<p><img alt="Team 5" src="https://img.shields.io/badge/Team-5-37314D?style=flat-square"> <img alt="Plan 2026.11.26%20~%2012.28" src="https://img.shields.io/badge/Plan-2026.11.26__12.28-37314D?style=flat-square"> <img alt="Status Integration" src="https://img.shields.io/badge/Status-Integration-2860B6?style=flat-square"></p>
<img src="https://skillicons.dev/icons?i=java,spring,postgres,python,fastapi,opencv,react,flutter,aws,githubactions&amp;perline=10" alt="Java, Spring, PostgreSQL, Python, FastAPI, OpenCV, React, Flutter, AWS, GitHub Actions">

</div>

> [!NOTE]
> 이 저장소는 **Spring Boot 백엔드**입니다. 팀 전체의 구현 범위는 2026년 12월 23일 기준이며 12월 28일은 예정 종료일입니다. [팀원별 코드](#team) · [실행 방법](#setup)

<details open>
<summary><b>📌 목차</b></summary>

1. [한눈에 보기](#overview)
2. [서비스 화면](#screens)
3. [주요 기능](#features)
4. [시스템 아키텍처](#architecture)
5. [입차부터 출차까지](#journey)
6. [핵심 기술 구현](#engineering)
7. [트러블슈팅](#fixes)
8. [데이터베이스](#data)
9. [기술 스택](#stack)
10. [저장소와 API](#repositories)
11. [로컬 실행](#setup)
12. [협업과 일정](#workflow)
13. [팀 구성과 대표 코드](#team)
14. [한계와 다음 단계](#next)
15. [팀 회고](#review)

</details>

<a name="overview"></a>

## 👀 한눈에 보기

<table>
<tr align="center">
<td width="33%"><h3>ONNX 모델 3종</h3>사진 한 장에서 주차면, 차량 윤곽, 차량 방향을 분석</td>
<td width="34%"><h3>회원 4개 · 관리자 15개</h3>역할별로 챗봇에 연결한 도구 수</td>
<td width="33%"><h3>Spring 업무 경로 82개</h3>HTTP 메서드와 경로 조합으로 집계</td>
</tr>
</table>

백화점 주차장에서 운전자는 빈자리를 찾느라 여러 층을 돌고, 쇼핑을 마치면 차를 어디에 세웠는지 다시 찾아야 합니다. 관리자는 그동안 들어온 차량 중 번호판 판독이 불확실한 건을 골라 처리해야 합니다.

| 사용자 | 차곡에서 확인하는 정보 |
|---|---|
| 관리자 웹 | 층별 점유 현황, 판독이 불확실한 입차 기록, 정산 내역과 주간 통계 |
| 회원 앱 | 빈 주차면, 등록 차량에 연결된 위치, 현재 요금과 사전 정산 내역 |

<details>
<summary>집계 기준</summary>

사진 모델 수는 번호판 OCR과 영상 추적, 문서 임베딩을 제외합니다. 관리자 도구는 일반 도구 14개와 규정 검색 1개입니다. Spring 매핑 97개에서 진단 5개, 접근 차단 2개, 시연 이벤트 8개를 제외했습니다.

</details>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="screens"></a>

## 📸 서비스 화면

### 관리자 웹과 영상 분석

<table>
<tr>
<td width="50%" align="center" valign="top">
<!--
<a href="docs/images/plate-result.webp"><img src="docs/images/plate-result.webp" alt="CctvPage 영상 처리 결과와 저장 상태" width="100%"></a><br>
-->
<b>번호판 판독과 입차 기록</b><br>번호를 읽은 결과와 저장 여부를 함께 확인합니다.
</td>
<td width="50%" align="center" valign="top">
<!--
<a href="docs/images/parking-candidates.webp"><img src="docs/images/parking-candidates.webp" alt="분석 이미지와 JSON 요약" width="100%"></a><br>
-->
<b>주차선 침범 후보</b><br>차량 외곽이 두 면에 걸치거나 선 밖으로 벗어난 경우를 표시합니다.
</td>
</tr>
<tr>
<td width="50%" align="center" valign="top">
<!--
<a href="docs/images/notifications.webp"><img src="docs/images/notifications.webp" alt="확인 필요 목록·알림 종·읽음" width="100%"></a><br>
-->
<b>확인 필요 알림</b><br>담당 지점에서 확인할 입차 기록을 열고 읽음 처리합니다.
</td>
<td width="50%" align="center" valign="top">
<!--
<a href="docs/images/weekly-report.webp"><img src="docs/images/weekly-report.webp" alt="집계 비교와 근거 조항" width="100%"></a><br>
-->
<b>주간 운영 보고서</b><br>전주 같은 기간과 운영 수치를 비교합니다.
</td>
</tr>
</table>

### 회원 앱

<table>
<tr>
<td width="33%" align="center" valign="top">
<!--
<a href="docs/images/find-car.webp"><img src="docs/images/find-car.webp" alt="앱 차량 선택과 면 강조" width="220"></a><br>
-->
<b>내 차 찾기</b><br>등록 차량을 선택하면 연결된 주차면을 강조합니다.
</td>
<td width="33%" align="center" valign="top">
<!--
<a href="docs/images/member-chat.webp"><img src="docs/images/member-chat.webp" alt="회원 질문과 보관함" width="220"></a><br>
-->
<b>회원 규정 검색</b><br>주차 규정을 묻고 이전 대화를 다시 엽니다.
</td>
<td width="33%" align="center" valign="top">
<!--
<a href="docs/images/parking-fee.webp"><img src="docs/images/parking-fee.webp" alt="모의 요금·사전 정산 결과" width="220"></a><br>
-->
<b>사전 정산</b><br>출차 전에 납부할 금액을 확인합니다. 기본 설정은 모의 결제입니다.
</td>
</tr>
</table>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="features"></a>

## ✨ 주요 기능

```mermaid
flowchart TB
  C[차곡] --> A[관리자 웹]
  C --> B[회원 앱]
  C --> D[AI 분석]
  A --> E[입출차 관제와 확인 목록]
  A --> F[정산과 주간 보고서]
  B --> G[주차 지도와 내 차 찾기]
  B --> H[요금 조회와 사전 정산]
  D --> I[번호판 판독과 차량 추적]
  D --> K[주차면 분석과 규정 검색]
  style A fill:#214ea8,color:#fff
  style B fill:#ae480b,color:#fff
  style D fill:#403262,color:#fff
```

| 업무 | 처리 방식 |
|---|---|
| 주차면 등록 | 사진에서 찾은 면에 번호를 부여하고, 중복 번호를 거른 뒤 새 면을 미확인 상태로 등록합니다. |
| 입출차 관제 | 여러 프레임에서 읽은 번호를 대조하고, 판독이 불확실한 입차 건을 별도로 표시합니다. |
| 차량 위치 안내 | 회원이 선택한 등록 차량의 `seatId`에 해당하는 칸을 앱 지도에서 강조합니다. |
| 정산 | 지점별 요금 정책을 적용하고, 사전 정산 후 더 머문 경우 출차 시 차액을 계산합니다. |
| 운영 지원 | 챗봇에서 규정과 현황을 조회하고, 주간 보고서에서 전주 같은 기간과 비교합니다. |

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="architecture"></a>

## 🧱 시스템 아키텍처

<div align="center">
  <a href="https://github.com/user-attachments/assets/5500fd37-c4bc-4cbc-9a8f-2ec1271559ad">
    <img src="https://github.com/user-attachments/assets/5500fd37-c4bc-4cbc-9a8f-2ec1271559ad"
         alt="차곡 시스템 아키텍처"
         width="100%">
  </a>
</div>

<br>

| 구성 요소 | 주요 역할 |
|---|---|
| **React · AWS S3** | 관리자 대시보드, 실시간 주차 관제 및 운영 관리 |
| **Flutter** | 빈자리 조회, 내 차 찾기, 주차 요금 및 푸시 알림 |
| **Spring Boot · AWS EC2** | JWT 인증, 권한 제어, 입출차 기록 및 주차 업무 처리 |
| **Python · FastAPI** | 차량·번호판·주차면 인식, AI 챗봇 및 주간 보고서 생성 |
| **AWS RDS · PostgreSQL** | 회원, 차량, 주차 기록 및 서비스 데이터 관리 |
| **pgvector** | 내부 규정 임베딩 벡터 저장 및 유사도 검색 |
| **AWS S3** | 파일 업로드 및 스토리지 관리 |
| **Firebase Cloud Messaging** | 모바일 기기 푸시 알림 전송 |
| **Gemini** | RAG 기반 챗봇 답변 및 주간 보고서 생성 지원 |

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="journey"></a>

## 🚗 입차부터 출차까지

```mermaid
flowchart TD
  A[입차 영상] --> B[번호판 추적과 문자 투표]
  B --> C{번호 판독 결과}
  C -->|번호 없음| D[기록 생성 안 함]
  C -->|번호 있음| E{같은 지점에 열린 기록이 있는가}
  E -->|예| F[중복 입차 생략]
  E -->|아니요| G{투표 기준 충족}
  G -->|예| H[입차 기록 생성]
  G -->|아니요| I[확인 필요 기록 생성]
  I --> J[저장 확정 후 관리자 알림]
  K[출차 영상] --> L[번호로 열린 기록 조회]
  L -->|일치| M[기납부액 반영 후 출차 시각 갱신]
```

**번호판이 흐리면 어떻게 처리할까요?** 형식에 맞는 판독 결과만 투표에 참여합니다. 최다 득표수가 3표 이상이고 판독 수의 30% 이상이어야 `OK`입니다. 예를 들어 20번 판독했다면 최소 6표가 필요합니다. 번호가 있어도 기준에 못 미치면 입차 기록을 `NEEDS_CHECK`로 남깁니다.

> [!IMPORTANT]
> `NEEDS_CHECK`는 관리자가 살펴볼 기록입니다. 사진 한 장에서 주차선을 넘은 차량을 찾아도 정차 시간은 알 수 없어 위반 후보로만 표시합니다.

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="engineering"></a>

## ⚙️ 핵심 기술 구현

### 1. 사진 속 차량을 어느 주차면에 배정할까?

주차면은 YOLO26m Detect가 찾습니다. 차량은 YOLO26s Seg가 찾은 윤곽과 YOLO26s OBB가 찾은 회전 박스를 비교합니다. 한 모델에서 차량 일부만 잡혀도 작은 도형이 큰 도형 안에 얼마나 들어가는지 함께 봅니다.

| 기준 | 계산 | 같은 차량으로 볼 후보 |
|---|---|---|
| IoU | 교집합 면적 ÷ 합집합 면적 | 0.50 이상 |
| IoS | 교집합 면적 ÷ 두 도형 중 작은 면적 | 0.70 이상 |

둘 중 하나를 충족한 쌍을 IoU, IoS가 높은 순서로 일대일 연결합니다. 짝이 없는 회전 박스도 남깁니다. 이후 차량 면적 중 각 주차면 안에 들어간 비율을 계산합니다.

<details>
<summary><b>사진 판정 순서와 계산 예시</b></summary>

위에서부터 처음 충족하는 규칙을 적용합니다.

| 순서 | 조건 | 판정 |
|---|---|---|
| 1 | 주차면이 없거나 차량 면적이 유효하지 않음 | `UNKNOWN` |
| 2 | 차량 면적의 25% 이상을 포함하는 면이 둘 이상 | `2SLOT` |
| 3 | 차량 면적의 10% 이상을 포함하는 면이 없음 | `NOPARK` |
| 4 | 가장 많이 겹친 면 밖에 차량 면적의 30% 이상이 남음 | `OVERLINE` |
| 5 | 나머지 | `NORMAL` |

예를 들어 차량 면적의 65%가 A면에, 30%가 B면에 들어갔다면 두 면 모두 25%를 넘습니다. A면 밖의 비율도 35%지만 두 면 걸침 조건을 먼저 적용해 `2SLOT` 후보가 됩니다. 앞쪽과 옆쪽의 허용치는 따로 두지 않습니다.

</details>

### 2. 영상에서 차량 한 대를 놓치면 다음 번호가 밀리지 않을까?

두 영상에서 차량이 같은 순서로 등장한다고 가정합니다. 첫 차의 번호를 읽지 못했을 때 두 번째 번호가 첫 차에 붙지 않도록 실패한 자리도 대기열에 남깁니다. 가림 뒤 추적 ID가 바뀌면 위치와 주차면으로 후보를 좁히고, 여러 대가 남으면 번호 배정을 보류합니다.

사진은 차체 전체를 비교하지만 영상은 원근을 고려해 탐지 박스 하단 25%를 바닥 영역으로 사용합니다. ByteTrack으로 추적하며 일반 영상의 정차 기준은 3초, 두 영상 매칭은 2초입니다.

### 3. 규정 질문과 업무 변경을 어떻게 구분할까?

| 구분 | 회원 | 관리자 |
|---|---|---|
| 조회·계산 | 규정, 주차 현황, 요금 계산, 내 차 위치 | 규정, 지점, 잔여면, 차량·주차 기록, 결제 총액, 주간·기간 보고서 |
| 화면 이동 | 전용 도구 없음 | 관리 페이지 이동 |
| 변경 제안 | 주차 업무 변경 도구 없음 | 구역 생성·비활성화, 회원 등급·영업시간 변경, 차량 등록 해제, 대화 초기화 |

회원이 본인 대화방을 삭제하는 기능은 별도 API입니다. 관리자가 챗봇으로 차량 등록 해제를 요청하면 FastAPI가 제안 카드를 만들고 Spring이 승인 시점에 관리자, 만료 시각, 처리 여부와 대상을 확인합니다. 카드는 **10분간 유효**하며 한 번만 사용할 수 있습니다.

<!--
<a href="docs/images/admin-confirm.webp"><img src="docs/images/admin-confirm.webp" alt="차량 등록 해제 전 관리자 확인 카드" width="100%"></a>
-->

<details>
<summary>규정 검색과 승인 처리 과정</summary>

| 단계 | 적용 방식 |
|---|---|
| 문서 분할 | 일반 텍스트는 150자씩 25자를 겹쳐 분할합니다. PDF는 조항과 표의 행을 구분하고 제목과 본문을 128토큰 안에 묶습니다. |
| 임베딩 | ONNX 출력에서 패딩을 제외한 토큰 벡터의 평균을 구하고 768차원 벡터를 저장합니다. |
| 검색 | 공개 범위를 먼저 제한하고 pgvector 코사인 유사도 상위 6건을 찾습니다. 관리자 규정 검색에만 0.35 하한을 둡니다. |
| 요금 예외 | 계산 순서를 설명하는 제38조가 빠졌다면 따로 보충하므로 결과가 6건을 넘을 수 있습니다. |
| 대화 | LangGraph가 도구 결과를 모델에 돌려주고 PostgresSaver가 대화 상태를 저장합니다. |

```mermaid
sequenceDiagram
  participant R as React
  participant J as Spring
  participant P as FastAPI
  participant B as 업무 서비스
  R->>J: 변경 요청
  J->>P: 관리자 질문
  P-->>J: 제안과 카드
  J-->>R: actionId와 확인 카드
  alt 취소
    R->>J: cancel
    J-->>R: 대기 제거
  else 승인
    R->>J: confirm
    J->>J: 관리자와 만료 및 1회 소비 검사
    alt 유효한 업무 변경
      J->>B: 대상 재검사 및 변경
      B-->>J: 처리 결과
      J->>P: 처리 메모
    else 대화 초기화
      J->>P: 이력 삭제
    else 만료 또는 재사용
      J-->>R: 거부
    end
  end
```

</details>

### 4. 저장된 알림과 화면 갱신은 어떻게 다를까?

확인이 필요한 입차 건은 담당 관리자별 알림을 저장하고 트랜잭션 커밋 후 SSE로 전달합니다. 브라우저가 연결을 놓쳐도 알림 목록에서 다시 볼 수 있습니다. 단순 화면 갱신 신호는 저장하지 않으며, 웹은 점유 현황을 10초마다, 확인 목록을 5초마다 다시 조회합니다.

### 5. 사전 정산 후 더 주차하면 얼마를 낼까?

회차 무료 시간 안에 나가면 요금은 0원입니다. 그 시간을 넘기면 회원 등급별 무료 시간만 차감하고, 남은 시간을 과금 단위로 올림한 뒤 일 상한을 적용합니다. 출차할 때는 다시 계산한 총액에서 이미 낸 금액을 뺍니다.

승인 요청이 겹치면 주문 상태를 `READY`에서 `PROCESSING`으로 바꾼 요청만 결제사에 승인을 요청합니다. 응답이 불확실한 건은 복구 작업이 결제사 상태와 대조합니다.

### 6. 마지막 쿠폰을 두 명이 동시에 요청하면?

선착순 대기열에서 다음 요청을 꺼낼 때 발급 수와 처리 중인 예약 수를 더해 총수량과 비교합니다. 이 검사와 예약을 같은 잠금 안에서 처리합니다. 메모리 기반이므로 서버 재시작과 여러 서버 간 재고 보장은 별도 과제입니다.

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="fixes"></a>

## 🛠️ 트러블슈팅

| 문제 | 원인 | 변경한 내용 |
|---|---|---|
| 알림 구독 후 다른 화면에서 DB 연결 대기 | 장시간 열리는 SSE 구독이 트랜잭션을 사용하는 로그인 검사를 호출 | 구독 시 JWT 인증 주체와 관리자 역할을 직접 확인하고 저장 목록 조회 시 관리자 정보를 확인 |
| 로그인 후 사진 업로드만 인증 실패 | 쿠키 인증으로 바뀐 뒤 개별 요청이 `credentials`를 헤더 안에 전달 | `fetch` 최상위 옵션으로 이동하고 브라우저 테스트에서 쿠키 전달 검사 |
| 개별 주차 기록 조회 범위 누락 | ID로 찾은 기록을 바로 응답으로 변환 | 관리자는 담당 지점, 회원은 등록 차량 관계를 확인한 뒤 반환 |
| 챗봇이 무료 시간을 두 번 차감할 가능성 | 검색 상위 결과에서 계산 순서 조항 누락 | 제38조를 추가 검색하고 회차 기준을 넘긴 경우 등급별 무료 시간만 차감 |

<details>
<summary>주간 보고서에서 근거 없는 숫자를 거르는 방법</summary>

모델이 현황 문단을 작성할 때 수치가 빠지거나 지시문이 섞이는 사례가 있었습니다. Spring은 보고서의 숫자를 원본 집계와 대조하고 두 번의 시도 후에도 검증에 실패하면 집계 결과로 대체합니다. 별도 개선 브랜치에서는 현황과 핵심 수치를 코드로 작성하고 조치 제안만 모델에 맡겼습니다. 해당 변경의 배포 여부는 확인 중입니다.

</details>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="data"></a>

## 🗄️ 데이터베이스

PostgreSQL을 기반으로 회원·차량·주차장·입출차·결제 데이터를 관리하며,
pgvector를 활용하여 AI 챗봇의 내부 규정 검색을 지원합니다.

### ![Uploading ERD.png…]()

<div align="center">
  <a href="https://github.com/user-attachments/assets/493228ff-60bf-4368-8d66-571c40673ded">
    <img src="https://github.com/user-attachments/assets/493228ff-60bf-4368-8d66-571c40673ded"
         alt="차곡 데이터베이스 ERD"
         width="100%">
  </a>
</div>

<br>

### 주요 테이블 구성

| 도메인 | 테이블 | 주요 역할 |
|---|---|---|
| 👤 회원 및 관리자 | `member` `admin` | 회원 정보 및 관리자 계정 관리 |
| 🏢 주차장 시설 | `branch` `parking_floor` `parking_zone` `parking_seat` | 지점·층·구역·주차면 계층 구조 및 점유 상태 관리 |
| 🚗 차량 관리 | `vehicle` `register` | 차량 정보 및 회원별 차량 등록 이력 관리 |
| 📋 입출차 관리 | `parking_record` | 차량 입출차 시각, 주차 위치 및 처리 상태 관리 |
| 💳 요금 및 결제 | `fee_policy` `payment` | 지점별 요금 정책 및 결제 내역 관리 |
| 🔔 알림 관리 | `notification` `push_installation` | 관리자 알림 및 모바일 푸시 기기 관리 |

### 데이터베이스 설계 특징

- **주차장 계층 구조** — 지점 → 층 → 구역 → 주차면으로 구성하여 지점별 시설과 점유 현황을 관리합니다.
- **회원·차량 관계 분리** — `register` 중간 테이블을 통해 회원과 차량의 다대다 관계 및 등록 상태를 관리합니다.
- **주차 기록 분리** — 차량의 현재 주차 위치와 방문별 입출차 기록을 구분하여 관리합니다.
- **요금 정책 분리** — 지점별 무료 시간, 단위 요금, 일 최대 요금을 별도 정책으로 관리합니다.

<details>
<summary><b>🤖 AI 챗봇 및 벡터 데이터베이스</b></summary>

<br>

| 테이블 | 주요 역할 |
|---|---|
| `rag_chunks` | 내부 운영 규정 원문 조각 및 임베딩 벡터 저장 |
| `report_rules` | AI 주간 보고서 생성에 필요한 근거 문서 저장 |
| `checkpoints` | LangGraph 대화 및 실행 상태 저장 |
| `checkpoint_blobs` | 체크포인트의 채널별 데이터 저장 |
| `checkpoint_writes` | 그래프 실행 과정의 중간 쓰기 데이터 저장 |
| `checkpoint_migrations` | 체크포인트 테이블의 스키마 변경 이력 관리 |

pgvector를 활용한 코사인 유사도 검색으로 질문과 관련된
내부 규정을 검색하며, LangGraph의 PostgresSaver를 통해
대화 상태를 저장하고 복원합니다.

</details>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="stack"></a>
## 🧰 기술 스택

| 분야 | 사용 기술 | 적용 범위 |
|---|---|---|
| 백엔드 | ![Java 21](https://img.shields.io/badge/Java_21-37314D?style=flat-square) ![Spring Boot 4.2.0](https://img.shields.io/badge/Spring_Boot_4.2.0-37314D?style=flat-square) ![JPA](https://img.shields.io/badge/JPA-37314D?style=flat-square) | 업무 검증과 트랜잭션 |
| 인증 | ![Spring Security](https://img.shields.io/badge/Spring_Security-37314D?style=flat-square) ![BCrypt](https://img.shields.io/badge/BCrypt-37314D?style=flat-square) ![JWT](https://img.shields.io/badge/JWT-37314D?style=flat-square) | 관리자 쿠키와 회원 토큰 검증 |
| 관리자 웹 | ![React 19](https://img.shields.io/badge/React_19-2253A1?style=flat-square) ![Vite](https://img.shields.io/badge/Vite-2253A1?style=flat-square) ![Axios](https://img.shields.io/badge/Axios-2253A1?style=flat-square) | 현황 조회와 SSE 연결 관리 |
| 회원 앱 | ![Flutter](https://img.shields.io/badge/Flutter-AB490F?style=flat-square) ![Dart](https://img.shields.io/badge/Dart-AB490F?style=flat-square) | 차량 위치·요금·이벤트 상태 표시 |
| 영상 | ![FastAPI](https://img.shields.io/badge/FastAPI-514584?style=flat-square) ![YOLO26](https://img.shields.io/badge/YOLO26-514584?style=flat-square) ![OpenCV](https://img.shields.io/badge/OpenCV-514584?style=flat-square) ![ONNX Runtime](https://img.shields.io/badge/ONNX_Runtime-514584?style=flat-square) | 사진 분석과 CPU 추론, 영상 추적 |
| 챗봇 | ![Gemini](https://img.shields.io/badge/Gemini-514584?style=flat-square) ![LangGraph](https://img.shields.io/badge/LangGraph-514584?style=flat-square) ![pgvector](https://img.shields.io/badge/pgvector-514584?style=flat-square) | 규정 검색과 역할별 도구 호출 |
| 저장 | ![PostgreSQL](https://img.shields.io/badge/PostgreSQL-38536F?style=flat-square) ![PostgresSaver](https://img.shields.io/badge/PostgresSaver-38536F?style=flat-square) | 업무 기록과 대화 상태 보관 |
| 운영 | ![GitHub Actions](https://img.shields.io/badge/GitHub_Actions-444D5C?style=flat-square) ![Docker](https://img.shields.io/badge/Docker-444D5C?style=flat-square) ![AWS](https://img.shields.io/badge/AWS-444D5C?style=flat-square) | 자동 검사와 AWS 배포 |

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="repositories"></a>

## 📂 저장소와 API

| 저장소 | 주요 진입점과 역할 |
|---|---|
| [chagok_java](https://github.com/limjunhee/chagok_java) | `src/main/java/com/example/chagok` · 인증, 업무 API, AI 중계 |
| [main_project_react](https://github.com/jaeui777/main_project_react) | `src` · 관리자 화면과 알림 구독 |
| [chagok_flutter](https://github.com/ericj706/chagok_flutter) | `lib/ui` · 회원 화면, `lib/state` · 앱 상태 |
| [main_project_python](https://github.com/jaeui777/main_project_python) | `AppStart.py` · FastAPI 실행, `Service` · 분석과 챗봇 |
| [chagok_deploy](https://github.com/ericj706/chagok_deploy) | `scripts/aws_deploy.py` · 배포 자동화, `infra` · 검사 환경 |

<details>
<summary>대표 Spring API와 컨트롤러 코드</summary>

| 메서드 | 경로 | 처리 내용 | 인증 필터 |
|---|---|---|---|
| POST | `/api/plate/entry` | [입차 영상 저장 처리](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/Parking_record/controller/ParkingRecordController.java#L77) | 관리자 |
| POST | `/api/plate/exit` | [출차 영상 정산](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/Parking_record/controller/ParkingRecordController.java#L84) | 관리자 |
| POST | `/parking/seats/recognized` | [인식 면 등록](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/parking_seat/controller/SeatController.java#L39) | 로그인 |
| GET | `/get_dashboard` | [지점 집계](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/dashboard/controller/DashboardController.java#L24) | 로그인 |
| GET | `/subscribe_notification` | [SSE 구독](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/notification/controller/NotificationController.java#L29) | 로그인 |
| POST | `/chatbot/user` | [질문](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/chatbot/controller/MemberChatbotController.java#L32) | 회원 |
| POST | `/chatbot/admin/confirm` | [작업 승인](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/chatbot/controller/ChatbotController.java#L56) | 관리자 |

서비스 계층에서 담당 지점이나 차량 등록 관계를 추가로 검사하는 경로가 있습니다.

</details>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="setup"></a>

## ▶️ 로컬 실행

> [!WARNING]
> 개발용 PostgreSQL을 별도로 준비하고 Spring의 DB 연결 대상을 먼저 확인하세요. 시작 시 테이블 구조를 갱신합니다. 모델 가중치는 별도로 준비해야 하며 결제 서버의 기본값은 모의 모드입니다.

JDK 21과 PostgreSQL을 준비합니다. 각 명령은 해당 저장소 루트에서 실행합니다. 아래 절차는 설정 파일 기준이며 전체 서비스를 같은 버전으로 기동하는 검증은 남아 있습니다.

<details open>
<summary><b>Spring Boot · 8080</b></summary>

1. 빈 개발 DB를 만들고 프로세스 환경변수로 `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`를 지정합니다.
2. 루트의 로컬 `.env`에 `JWT_SECRET`과 `JWT_EXPIRATION_MS`를 설정합니다. 비밀키는 32바이트 이상 난수의 Base64 값으로 준비합니다. 만료 시간 예시는 `3600000`입니다. 비밀값은 저장소에서 제외합니다.
3. 영상과 챗봇을 사용할 때 `PLATE_API_BASE_URL`, `CHATBOT_API_BASE_URL`을 FastAPI 주소에 맞추고 두 서버에 동일한 `CHATBOT_INTERNAL_KEY`를 지정합니다.

**Windows PowerShell**

```powershell
.\gradlew.bat bootRun
```

**macOS / Linux**

```bash
./gradlew bootRun
```

초기 테이블이 만들어진 뒤 샘플이 필요하면 빈 개발 DB에만 `src/main/resources/sql/chagok_sample.sql`을 한 번 적용합니다. 테스트와 빌드는 Windows에서 `.\gradlew.bat test bootJar`, macOS와 Linux에서 `./gradlew test bootJar`로 실행합니다.

</details>

<details>
<summary><b>FastAPI · 8000</b></summary>

Python 3.12를 사용합니다. 사진은 `model/` 아래에 `slot.onnx`, `car_seg.onnx`, `car_obb.onnx`를 둡니다. 영상에는 `yolo26l-seg.onnx`, 번호판에는 `plate/plate_yolo.onnx`, `plate/plate_ocr.onnx`와 문자표가 필요합니다.

챗봇은 `SPRING_API_BASE_URL`, `CHATBOT_INTERNAL_KEY`, `CHATBOT_DB_*`, `DATABASE_URL`, `GEMINI_API_KEY`를 설정하고 pgvector, `rag_chunks` 스키마, 임베딩 모델과 토크나이저를 준비합니다. 규정 데이터 교체는 기동 절차에서 제외합니다.

```powershell
py -3.12 -m venv .venv
.\.venv\Scripts\python.exe -m pip install -r requirements.txt
.\.venv\Scripts\python.exe AppStart.py
```

```bash
python3.12 -m venv .venv
.venv/bin/python -m pip install -r requirements.txt
.venv/bin/python AppStart.py
```

</details>

<details>
<summary><b>React · 5173 / Flutter 회원 앱</b></summary>

웹은 Node.js 24 기준으로 `VITE_API_URL`과 영상 관련 API 주소를 Spring에 맞춥니다.

```bash
npm ci
npm run dev
```

앱은 Flutter 3.50.1 기준입니다. `API_BASE_URL`에 기기에서 접근할 수 있는 Spring 주소를 지정하고 `BRANCH_IDS`를 개발 지점에 맞춥니다.

```powershell
flutter pub get --enforce-lockfile
flutter run --dart-define="API_BASE_URL=$env:API_BASE_URL"
```

```bash
flutter pub get --enforce-lockfile
flutter run --dart-define="API_BASE_URL=$API_BASE_URL"
```

</details>

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="workflow"></a>

## 🌿 협업과 일정

팀원별 브랜치에서 개발한 뒤 `main`에 병합했습니다. 웹과 앱에는 PR을 통한 병합 기록이 있고 직접 병합도 병행했습니다. GitHub Actions로 저장소별 검사와 통합 검사를 구성했습니다.

<details>
<summary>팀 개발 계획표</summary>

```mermaid
gantt
  title 차곡 팀 일정안
  dateFormat YYYY-MM-DD
  axisFormat %m/%d
  section 기획과 기반
  사전 기획 :a, 2026-11-24, 2026-11-28
  영상과 판별 :b, 2026-11-27, 2026-12-11
  인증과 데이터 :c, 2026-11-30, 2026-12-09
  웹과 앱 연동 :d, 2026-12-03, 2026-12-07
  section 고도화
  배포 환경 :e, 2026-12-07, 2026-12-14
  AWS 자동화 :f, 2026-12-14, 2026-12-23
  OCR 개선 :g, 2026-12-17, 1d
  AI 서비스 :h, 2026-12-17, 2026-12-24
  결제와 쿠폰 :i, 2026-12-18, 2026-12-23
  section 검증
  시연 및 배포 검증 :j, 2026-12-23, 2026-12-26
```

</details>

[12월 22일 AWS 배포 실행 기록](https://github.com/ericj706/chagok_deploy/actions/runs/51030973866)이 있습니다. 아래에 연결한 개발 브랜치 전체가 이 배포에 포함됐는지는 확인 중입니다.

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="team"></a>

## 👥 팀 구성과 대표 코드

| 팀원 | 담당 영역 | 주요 구현 | 대표 코드 |
|---|---|---|---|
| 구현승 | 번호판·정산 | OCR 투표, 승인·환불과 앱 결제 | [번호판 OCR](https://github.com/jaeui777/main_project_python/blob/8749247d782a2fc4ac268883dbbf48a950c848b7/Service/plate_recognizer.py) · [결제 승인](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/payment/service/PaymentService.java) · [정산 화면](https://github.com/ericj706/chagok_flutter/blob/bf2c6c76ee9e8a3b3a07cc8cc8c53b1958c84d50/lib/ui/payment_screens.dart) |
| 서현욱 | 주차 추적·연동 | ByteTrack, 번호판 매칭 스트림, 기기 푸시 | [차량 추적](https://github.com/jaeui777/main_project_python/blob/8749247d782a2fc4ac268883dbbf48a950c848b7/Service/parking_video_service.py) · [매칭 중계](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/Parking_record/service/VehicleMatchService.java) · [푸시 수신](https://github.com/ericj706/chagok_flutter/blob/bf2c6c76ee9e8a3b3a07cc8cc8c53b1958c84d50/lib/data/push_messaging.dart) |
| 안훈석 | 사진 AI·챗봇 | 차량 모델 결합, 규정 검색, 승인 카드, 회원 대화방 | [차량 결합](https://github.com/jaeui777/main_project_python/blob/8749247d782a2fc4ac268883dbbf48a950c848b7/Service/hoonseok_service.py) · [규정 검색](https://github.com/jaeui777/main_project_python/blob/8749247d782a2fc4ac268883dbbf48a950c848b7/Service/chatbot_service.py) · [변경 실행](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/chatbot/service/ChatbotActionService.java) · [회원 채팅](https://github.com/ericj706/chagok_flutter/blob/bf2c6c76ee9e8a3b3a07cc8cc8c53b1958c84d50/lib/ui/parking_chat.dart) |
| 임준희 | 관리자 업무·보고서 | 지점 집계, SSE 자원 정리, 보고서 숫자 검증 | [SSE 구독](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/notification/service/NotificationService.java) · [웹 알림](https://github.com/jaeui777/main_project_react/blob/f0992472bb579f384db4444df80af3df9d348dda/src/components/notification/NotificationProvider.jsx) · [보고서 검증](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/report/service/WeeklyReportService.java) |
| 최정우 | 인증·앱·이벤트·배포 | JWT 연동, 앱 상태, 쿠폰 예약, AWS 배포 | [쿠폰 예약](https://github.com/limjunhee/chagok_java/blob/8297e2db9da47664954db2ccb1f529509168ab7a/src/main/java/com/example/chagok/event/repository/InMemoryEventRepository.java) · [이벤트 상태](https://github.com/ericj706/chagok_flutter/blob/bf2c6c76ee9e8a3b3a07cc8cc8c53b1958c84d50/lib/state/event_controller.dart) · [앱 제어](https://github.com/ericj706/chagok_flutter/blob/bf2c6c76ee9e8a3b3a07cc8cc8c53b1958c84d50/lib/state/app_controller.dart) · [AWS 배포](https://github.com/ericj706/chagok_deploy/blob/main/scripts/aws_deploy.py) |

코드 링크는 협업한 파일을 포함합니다. 분석 시점의 커밋을 기준으로 연결했으며 일부 Python 변경은 기본 브랜치보다 앞서 있습니다.

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="next"></a>

## 🚧 한계와 다음 단계

| 검증 과제 | 다음 확인 방법 |
|---|---|
| 차량 위치와 점유 상태 | 입차, 정차, 자리 이동, 출차를 순서대로 재생하고 주차 기록·차량 위치·주차면 상태가 함께 바뀌는지 대조 |
| 영상 판정 | 운영 지침과 영상별 정차 시간 차이를 검토하고 가림과 순서 역전이 있는 영상으로 오배정 측정 |
| 결제와 검색 | 실결제 승인·시간 초과 복구를 별도 시험하고 챗봇 요금 답변을 지점별 정책 계산과 비교 |
| 통합 검사 | 영상 가중치를 준비하고 Python·Flutter 실패 사례와 통합 검사 중 앱 소스 취득 실패를 동일 버전 조합으로 재검사 |

<p align="right"><a href="#top">⬆ 맨 위로</a></p>

<a name="review"></a>

## 🔄 팀 회고

팀은 직접 병합이 잦았고 자동 검사를 개발 후반에 도입한 점을 개선 과제로 꼽았습니다. 다음 표의 유지·시도 항목은 다음 개발 주기를 위한 제안입니다.

| Keep · 유지할 점 | Problem · 아쉬운 점 | Try · 다음 시도 |
|---|---|---|
| 저장소별 자동 검사와 공통 연동 검사 병행 | 직접 병합 과정에서 화면과 서버 변경을 함께 검토하기 어려움 | 작은 PR마다 요청 예시와 응답 검사를 함께 검토 |
| 실제 영상과 계산 로직을 나누어 확인 | 모델 파일이 없으면 추적 시험이 중단됨 | 모델이 필요 없는 규칙 시험과 실제 가중치 시험을 분리 |

<p align="right"><a href="#top">⬆ 맨 위로</a></p>
