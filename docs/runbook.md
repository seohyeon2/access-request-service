# 운영 런북

장애나 문의가 왔을 때 확인 순서와 조치입니다. 모든 상태 변경은 `audit_log` 에 남으므로, 먼저 해당 신청의 감사 로그를 봅니다.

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
- 다른 담당자가 먼저 결정했거나 화면 정보가 오래되었다. 상세 조회로 최신 `version` 을 받아 다시 시도한다.

## 5. 증빙 파일 열람이 410
- 결정 후 30일(`access.retention.days`)이 지나 원본이 삭제되었다. 메타데이터, 해시, 감사 로그는 남아 있다.

## 6. 암호화 키 교체
- 현재는 키 하나로 암호화한다. 교체 시에는 새 키로 다시 암호화하는 배치가 필요하며, 이 작업은 다음 과제로 남겨 두었다.
