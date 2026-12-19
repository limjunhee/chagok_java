# chagok

## 로컬 실행 환경 설정 (.env)

JWT 서명에 쓰는 비밀 값(`JWT_SECRET`)은 git에 올리지 않고, 각자 PC의 `.env` 파일에 둡니다.
`application.properties`는 `jwt.secret=${JWT_SECRET}`로 값을 읽기만 하고, `.env`는 `.gitignore`로 제외되어 있습니다.

> `.env`가 없거나 값이 비어 있으면 서버가 `Could not resolve placeholder 'JWT_SECRET'` 오류로 시작되지 않습니다.

### 1. 비밀 값 만들기

PowerShell에서 아래 명령을 실행하면 32바이트 난수를 Base64로 만든 값이 출력됩니다.

```powershell
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); [Convert]::ToBase64String($b)
```

- 값은 **Base64 형식, 32바이트 이상**이어야 합니다. 위 명령을 쓰면 조건을 만족합니다.
- 팀원마다 서로 다른 값을 써도 됩니다. 토큰은 각자 띄운 서버가 발급하고 검증합니다.

### 2. `.env` 파일 만들기x

프로젝트 루트(`build.gradle`이 있는 폴더)에 이름이 정확히 **`.env`** 인 파일을 만들고, 1번에서 나온 값을 넣습니다.

```properties
JWT_SECRET=1번에서_출력된_값
```

- 파일 이름은 `.env` 그대로여야 합니다. `JWT_SECRET.env`, `.env.txt`처럼 바꾸면 git에서 제외되지 않고 서버도 읽지 못합니다.
- 값에 따옴표(`"`)를 붙이지 않습니다.
- 메모장으로 만들 경우 인코딩은 **UTF-8**(BOM 없음)로 저장합니다.

PowerShell로 한 번에 만들 수도 있습니다. 프로젝트 루트에서 실행하세요.

```powershell
$b = New-Object byte[] 32; [Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($b); "JWT_SECRET=" + [Convert]::ToBase64String($b) | Out-File -Encoding ascii .env
```

### 3. git에서 제외됐는지 확인

```powershell
git check-ignore -v .env
```

`.gitignore:...:.env    .env`처럼 규칙이 출력되면 정상입니다. 아무것도 출력되지 않으면 파일 이름을 다시 확인하세요.
`git status`에 `.env`가 보이면 **커밋하지 말고** 이름과 `.gitignore`부터 확인합니다.

### 4. 서버 실행

`.env`는 서버를 실행하는 폴더 기준으로 읽습니다. VS Code에서 프로젝트 루트 폴더를 열고 실행하면 됩니다.

```powershell
.\gradlew.bat bootRun
```

### 선택 설정

| 키 | 기본값 | 설명 |
|---|---|---|
| `JWT_EXPIRATION_MS` | `3600000` (1시간) | 토큰 유효 시간(밀리초). 필요하면 `.env`에 `JWT_EXPIRATION_MS=7200000`처럼 추가 |

### 주의

- `.env`의 값을 커밋, 메신저, 이슈 등에 붙여 넣지 않습니다. 이 값을 알면 누구든 관리자 토큰을 만들 수 있습니다.
- 값이 외부에 노출됐다면 새 값으로 바꾸고 서버를 다시 시작합니다. 기존에 발급된 토큰은 모두 무효가 됩니다.
- 배포 서버에서는 `.env` 대신 서버의 환경 변수 `JWT_SECRET`으로 넣습니다.

## 회원용 FCM 푸시

관리자 선택 발송과 503 해결 절차는 [FCM 구현 안내](../FCM_IMPLEMENTATION.md)를 참고하세요.
React에서 등록 기기를 선택하면 `TEST_PUSH_INSTALLATION_ID`는 비워 두어도 됩니다.
`local` 프로필의 `GET /api/admin/push/test/targets`로 최근 100대와 Firebase 초기화 상태를 조회하고,
`POST /api/admin/push/test`에 `{ "installationId": "선택한 UUID" }`를 보내면 됩니다.
본문 없는 기존 POST만 환경 변수의 UUID를 사용합니다.

### API

세 요청 모두 `Authorization: Bearer <JWT>` 헤더에 Spring의 회원 로그인(`POST /login_member`)으로 발급받은 토큰을 보냅니다. 서버는 JWT에서 회원을 확인하며 `ROLE_MEMBER`만 허용합니다.

| 메서드와 경로 | 요청 본문 | 성공 응답 |
|---|---|---|
| `PUT /api/me/push-installations/{installationId}` | `{"fid":"<Firebase Installation ID>","platform":"ANDROID"}` | `204` 등록 또는 갱신 |
| `DELETE /api/me/push-installations/{installationId}?confirm=true` | 없음 | `204` 명시적인 본인 기기 연결 해제. 이미 해제된 경우도 동일 |
| `POST /api/me/push-installations/{installationId}/test` | 없음 | `204` Firebase가 본인 기기 한 대에 대한 발송 요청을 수락. `local` 프로필에서만 제공 |

Flutter는 최초 실행 시 설치별 UUID인 `installationId`를 생성해 저장하고, FID가 바뀌어도 같은 UUID를 사용합니다. `platform`은 `ANDROID` 또는 `WEB`입니다. 로그인과 FID 갱신 시 현재 회원 JWT로 `PUT`을 호출합니다. 같은 설치에서 계정을 바꾸면 새 회원의 `PUT`이 기기 연결을 넘겨받습니다.
일반 로그아웃은 회원 세션만 정리하고 설치 등록을 유지합니다. `DELETE`는 `?confirm=true`를 붙인 명시적 기기 해제 API이며,
확인 표시 없는 구버전 앱의 로그아웃 DELETE에는 204를 반환하고 등록을 보존합니다.
회원 탈퇴와 Firebase UNREGISTERED 정리는 계속 적용됩니다. FID 발급은 Firebase SDK가,
우리 회원-설치-FID 매핑의 저장/갱신은 앱과 이 서버가 담당합니다.

기기 목록에서 항목이 사라진 원인을 구분하도록 서버에 등록/명시적 해제/탈퇴 정리/FCM 무효 등록 정리 로그를 남깁니다.
FID/JWT/키 값은 기록하지 않습니다. `UNCONFIRMED_DELETE`는 구버전 삭제 요청을 보존했다는 뜻이며,
`EXPLICIT_USER_ACTION`, `MEMBER_REMOVAL`, `FCM_UNREGISTERED`는 각 정리 경로를 나타냅니다.
서버 보호 변경을 적용하려면 수정한 Java 서버로 재시작해야 합니다.

Android 테스트 메시지는 서버에서 정한 `notification.title`, `notification.body`와 `data.type = "TEST"`를 포함합니다.
WEB 대상은 Service Worker가 한 번 표시하도록 `data.type`, `data.title`, `data.body`만 보내며
`notification`은 추가하지 않습니다. HTTP localhost에서의 클릭 이동도 Worker가 처리합니다.
웹 설정은 [localhost:64017 FCM 안내](../chagok_app/docs/FCM_WEB_LOCAL.md)를 참고하세요.
서버는 기기가 없거나 다른 회원 기기이면 `404`를 반환합니다. FCM이 등록 해제를 확인한 경우 기기 등록을 삭제하고 `404`를 반환합니다. FCM이 비활성화됐거나 일시적으로 실패하면 `503`, 그 밖의 Firebase 발송 오류는 `502`를 반환합니다.

### Spring 로컬 실행

1. 위 절차대로 `.env`를 만들고 로컬 PostgreSQL을 실행합니다. Flutter 앱과 동일한 Firebase 프로젝트에서 Firebase Cloud Messaging API를 활성화하고, 서버가 사용할 서비스 계정에 `cloudmessaging.messages.create` 권한을 부여합니다. 예를 들어 Firebase Cloud Messaging API Admin 역할에 이 권한이 포함됩니다. [FCM 발송 권한 설정](https://firebase.google.com/docs/cloud-messaging/send/v1-api#authorize_a_service_account_from_a_different_project)
2. 서비스 계정을 가장할 권한(`roles/iam.serviceAccountTokenCreator`)이 있다면 아래 명령으로 로컬 ADC(Application Default Credentials)를 준비합니다. 서비스 계정 키를 쓰는 환경에서는 저장소 밖에 보관한 JSON 파일의 절대 경로를 PowerShell의 `$env:GOOGLE_APPLICATION_CREDENTIALS`에 지정합니다. ADC는 이 환경 변수를 우선 확인합니다. [로컬 ADC 설정](https://docs.cloud.google.com/docs/authentication/set-up-adc-local-dev-environment#service-account-credentials)

   ```powershell
   $fcmServiceAccount = "chagok-fcm@your-firebase-project-id.iam.gserviceaccount.com"
   gcloud auth application-default login --impersonate-service-account $fcmServiceAccount
   ```

3. 같은 PowerShell에서 Firebase 프로젝트 ID를 지정하고 `local` 프로필로 실행합니다. `FCM_PROJECT_ID`가 비어 있거나 서버가 ADC를 읽을 수 없으면 푸시 발송이 비활성화됩니다. 배포 서버의 ADC는 실행 환경에서 설정합니다.

   ```powershell
   $env:FCM_PROJECT_ID = "your-firebase-project-id"
   $env:SPRING_PROFILES_ACTIVE = "local"
   .\gradlew.bat bootRun
   ```

### Android 실기기 수신 확인

1. Flutter 앱에 `firebase_messaging` 17.0.0 이상을 사용하고, Android 매니페스트의 `<application>`에 다음 설정을 추가합니다. [Flutter FID 등록 설정](https://firebase.google.com/docs/cloud-messaging/migrate/tokens-to-fids#flutter)

   ```xml
   <meta-data android:name="firebase_messaging_installation_id_enabled" android:value="true" />
   ```

2. 앱에서 `FirebaseMessaging.instance.onRegistered`를 구독해 FCM에 등록된 FID를 받습니다. 등록을 직접 시작할 때는 구독 후 `FirebaseMessaging.instance.register()`를 호출합니다. 실기기에서 알림 권한을 허용하고, 로컬 Spring 서버의 회원 계정으로 로그인합니다. 앱에서 로컬 서버에 연결할 때는 개발 PC의 네트워크 주소를 사용하고, 등록 요청이 `204`를 반환하는지 확인합니다.
3. 개발 PC의 별도 PowerShell에서 아래 명령을 실행합니다. 앱의 `PUT` 연동을 준비 중이라면 주석 처리된 세 줄을 실행해 기기를 직접 등록할 수 있습니다. `POST`를 실행하기 전에 홈 버튼으로 앱을 백그라운드에 둡니다.

   ```powershell
   $installationId = Read-Host "앱의 installationId"
   $jwt = Read-Host "회원 JWT"
   $url = "http://localhost:8080/api/me/push-installations/$installationId"
   $headers = @{ Authorization = "Bearer $jwt" }

   # $fid = Read-Host "onRegistered에서 받은 FID"
   # $body = @{ fid = $fid; platform = "ANDROID" } | ConvertTo-Json
   # (Invoke-WebRequest -UseBasicParsing -Method Put -Uri $url -Headers $headers -ContentType "application/json" -Body $body).StatusCode

   (Invoke-WebRequest -UseBasicParsing -Method Post -Uri "$url/test" -Headers $headers).StatusCode
   ```

4. API 응답 `204`와 Android 알림창에 표시된 테스트 알림을 모두 확인합니다. 앱이 포그라운드에 있으면 알림이 기본적으로 표시되지 않으므로, 포그라운드에서 시험할 때는 `FirebaseMessaging.onMessage`에서 수신 메시지를 확인합니다. [Flutter의 메시지 수신 동작](https://firebase.google.com/docs/cloud-messaging/flutter/receive-messages#foreground_messages)

자동 테스트는 `.\gradlew.bat test`로 실행합니다. 푸시 테스트는 Firebase 대역을 사용합니다.
