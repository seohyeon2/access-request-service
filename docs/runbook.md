# 운영 런북

장애나 문의가 왔을 때 확인 순서와 조치입니다.

## 0. 먼저 볼 것
- **요청 ID:** 모든 응답 헤더(`X-Request-Id`)와 오류 본문(`requestId`)에 있다. 문의한 사람에게 이 값을 받아 로그에서 검색하면, 인증부터 비동기 검사까지 같은 ID 로 이어진 로그를 볼 수 있다.
- **상태 점검:** `GET /actuator/health` (인증 없음, 상세 숨김). 지표는 `/actuator/metrics` (인증 필요).
- **감사 로그:** 모든 상태 변경과 증빙 열람이 `audit_log` 에 남는다.

```sql
SELECT created_at, actor, action, from_status, to_status, detail
FROM audit_log WHERE request_id = ? ORDER BY created_at;
```

## 1. "제출했는데 계속 처리 중이에요" (SUBMITTED / CHECKING 에 멈춤)
- 원인 후보: 검사 중 서버 재시작, 비동기 스레드 풀 포화.
- 확인: 로그의 `request {} 검사 준비 실패`, `검사 실패`, `동시 변경 감지`. 스레드 이름 `access-check-*`.
- 조치: `StuckRequestRecoveryJob` 이 5분(`access.recovery.stuck-after`) 넘게 멈춘 건을 1분마다 다시 실행한다. 반복되면 풀 크기(`spring.task.execution.pool`)와 큐 적재량을 확인한다.

## 2. "파일을 못 올려요"
- 413: 앱 한도 5MB 초과. 응답 `detail` 에 실제 크기와 한도가 있다. 한도 변경은 `access.upload.max-bytes`, 서버 전체 한도(`spring.servlet.multipart`)는 항상 그보다 크게 둔다.
- 400: 허용하지 않는 형식이거나 내용이 형식과 다름(위조된 PDF 등).
- 401/403 이 온다면 인증 문제다. 크기 초과가 403 으로 보이는 일은 `/error` 를 인증에서 제외해 막아 두었으므로, 설정 변경 이력을 먼저 확인한다.

## 3. "승인됐는데 권한이 사라졌어요"
- `AccessExpiryJob` 이 `expires_at` 이 지난 권한을 `EXPIRED` 로 회수한다(10분마다). 감사 로그 `ACCESS_EXPIRED` 를 확인하고, 필요하면 새로 신청하도록 안내한다.

## 4. 결정 요청이 409
- "다른 담당자가 먼저 처리": 화면 정보가 오래되었다. 상세 조회로 최신 `version` 을 받아 다시 시도한다.
- "승인할 수 없습니다 ... 함께 가질 수 없습니다": 승인 직전 직무 분리 재확인에 걸렸다(ADR-0005). 신청자에게 기존 권한 반납 여부를 확인한다.

## 5. 증빙 파일 열람이 410
- 반려되거나 권한이 만료된 지 30일(`access.retention.days`)이 지나 원본이 삭제되었다. 메타데이터, 해시, 감사 로그는 남아 있다.
- 승인되어 사용 중인 권한의 증빙은 지우지 않는다.

## 6. 서버가 시작되지 않음: `ACCESS_ENCRYPTION_KEY`
- 암호화 키는 기본값이 없다. 환경변수나 시크릿 매니저로 32바이트(Base64) 키를 주입한다. 로컬에서는 `SPRING_PROFILES_ACTIVE=local`.

## 7. 암호화 키 교체
- 현재는 키 하나로 암호화한다. 교체 시에는 새 키로 다시 암호화하는 배치가 필요하며, 이 작업은 다음 과제로 남겨 두었다.
