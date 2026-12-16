# 사내 시스템 접근 권한 신청과 승인 (access-request-service)

[![CI](https://github.com/seohyeon2/access-request-service/actions/workflows/ci.yml/badge.svg)](https://github.com/seohyeon2/access-request-service/actions/workflows/ci.yml)

임직원이 사내 시스템(로그 조회, 배포 파이프라인, 고객 DB, 송금 실행/승인) 권한을 신청하면,
정책 검사로 **저위험은 자동 승인**, **신청자가 고칠 수 있는 문제는 이유와 함께 바로 돌려보내고**,
나머지는 **보안 담당자가 검토**하는 백엔드입니다. 승인된 권한은 기간이 끝나면 자동으로 회수됩니다.

- Kotlin 2.1, Spring Boot 3.4 (Web, Data JPA, Security, Validation), MySQL 8, Flyway
- 테스트: JUnit5 + MockMvc, H2(MySQL 모드), Testcontainers MySQL 8 (CI 에서 실행)
- 실행 환경: JDK 17 이상, Docker (로컬 MySQL)

## 흐름

```
DRAFT ─submit─▶ SUBMITTED ─▶ CHECKING ─┬─ 모두 PASS ─────────▶ APPROVED ─기간 종료─▶ EXPIRED
                    ▲                   ├─ FAIL 있음 ─────────▶ RESUBMISSION_REQUIRED (holdReasons 로 이유 안내)
                    │                   └─ WARN(중·고위험) ───▶ PENDING_REVIEW ─▶ APPROVED / REJECTED / RESUBMISSION_REQUIRED
                    └──────────── 기간·사유 수정, 증빙 첨부 후 재제출 ◀──────────────┘
```

## 정책 검사 (check/)

| 검사 | 내용 | 결과 |
|---|---|---|
| DURATION_LIMIT | 조회 180일, 변경 90일, 관리자 30일 이내 | 넘으면 FAIL: "관리자 권한은 최대 30일까지 신청할 수 있습니다." |
| SEGREGATION_OF_DUTIES | 송금 실행과 송금 승인 권한을 함께 가질 수 없음 | FAIL |
| DUPLICATE_GRANT | 같은 시스템에 같거나 높은 권한을 이미 보유 | WARN |
| EVIDENCE | 관리자 권한, 민감 시스템은 증빙 파일 필요 | 없으면 FAIL |
| RISK_ASSESSMENT | 민감도, 권한 수준, 기간, 중복으로 점수 | 중·고위험이면 WARN → 담당자 검토 |

새 정책은 `PolicyCheck` 를 구현해 빈으로 등록하고 `PolicyRegistry` 에 추가하면 됩니다.

## 설계에서 신경 쓴 점

- **멱등 생성**: `Idempotency-Key` + (requester_id, idempotency_key) 유니크 제약. 재시도는 같은 신청을 200, 내용이 다르면 422.
- **비동기 검사**: `@TransactionalEventListener(AFTER_COMMIT)` + `@Async`. 선점, 검사, 완료를 짧은 트랜잭션으로 나누고, 멈춘 신청은 복구 배치가 다시 실행.
- **동시 결정**: `@Version` 낙관적 락 + `expectedVersion`. 늦은 쪽은 409.
- **이유가 담긴 오류**: 업로드 한도(5MB)를 앱에서 먼저 검사해 413 + 한국어 사유를 돌려줌. 서버 전체 한도는 10MB로 더 크게. `/error` 는 인증 없이 열어 오류 응답이 401/403 으로 바뀌지 않게 함.
- **보류 사유 안내**: 신청자 조회 API의 `holdReasons` 에 최근 검사에서 걸린 이유를 고쳐야 할 것부터 담음.
- **개인정보, 보안**: 증빙 파일은 AES-256-GCM 암호화 저장, 내용 검사(PDF 시그니처, 이미지 디코드), 열람도 감사 로그, `Cache-Control: no-store`, 권한이 끝난(반려, 만료) 뒤 보존기간이 지나면 원본 삭제(410). 사용 중인 권한의 증빙은 유지. 파일 삭제는 DB 커밋 후, 업로드 중 롤백되면 파일도 정리.
- **권한 자동 회수**: 만료 배치가 기간이 끝난 권한을 EXPIRED 로 바꿈.
- **추적 가능한 오류**: 모든 응답에 `X-Request-Id`, 오류 본문에 `requestId`. 비동기 검사 스레드까지 같은 ID 로 로그가 이어진다. `/actuator/health` 로 상태 점검.
- **승인 직전 직무 분리 재확인**: 검토 대기 중인 두 신청이 서로 충돌하면 나중 승인을 이유와 함께 409 로 막는다(ADR-0005).
- **실제 MySQL 확인**: H2 로 빠르게 테스트하고, 스키마와 유니크 제약은 Testcontainers MySQL 8 로 한 번 더 확인한다(Docker 없으면 건너뜀, CI 에서는 실행).
- **비밀값 기본값 없음**: 암호화 키는 기본 설정에 두지 않아, 주입되지 않으면 서버가 시작되지 않는다. 데모 키와 계정은 `local` 프로필에만.
- **기본 차단**: 접근 규칙에 없는 경로는 `denyAll`. 지표(`/actuator/**`)는 보안 담당자만, `health` 만 공개.
- **배치는 묶음 단위**: 만료, 보존, 복구 배치는 100건씩 별도 트랜잭션으로 처리해 한 건의 실패가 전체를 되돌리지 않게 함. 조회용 인덱스는 `V2` 마이그레이션.
- **배치 잠금, 승인 잠금, 중복 신청 차단**: 서버가 여러 대여도 배치는 한 대에서만(ShedLock). 같은 신청자에 대한 승인은 행 잠금으로 한 줄로 세워 직무 분리를 확인. 같은 권한의 진행 중 신청은 하나만(서비스 검사 + DB 유니크 제약).
- **이미지 압축 폭탄 방지**: 헤더만 읽어 해상도(4,000만 화소)를 확인하고 픽셀은 풀지 않는다.
- **저장 시 SQL 1회**: 직접 만든 UUID id 때문에 merge(SELECT+INSERT)가 되지 않도록 `version: Long? = null`. 쿼리 수 테스트로 회귀 방지.

## 실행

```bash
docker compose up -d                              # MySQL
SPRING_PROFILES_ACTIVE=local ./gradlew bootRun     # 데모 키와 계정은 local 프로필에만 있음
./gradlew test                # H2 로 실행, DB 불필요
```

데모 계정: `emp1001 / emp-pass`, `emp1002 / emp-pass` (EMPLOYEE), `sec-reviewer1 / sec-pass` (SECURITY)

```bash
# 관리자 권한 90일 신청 → 기간 초과, 증빙 누락으로 바로 돌려받음
ID=$(curl -s -u emp1001:emp-pass -H 'Idempotency-Key: demo-1' -H 'Content-Type: application/json' \
  -d '{"targetSystem":"DEPLOY_PIPELINE","permissionLevel":"ADMIN","reason":"배포 장애 대응","requestedDays":90}' \
  localhost:8080/api/v1/access-requests | jq -r .requestId)
curl -s -u emp1001:emp-pass -X POST localhost:8080/api/v1/access-requests/$ID/submit
sleep 1; curl -s -u emp1001:emp-pass localhost:8080/api/v1/access-requests/$ID | jq .holdReasons
```

## API

| 메서드 | 경로 | 역할 |
|---|---|---|
| POST | /api/v1/access-requests | 신청 생성 (Idempotency-Key 필수) |
| PATCH | /api/v1/access-requests/{id} | 기간, 사유 수정 (DRAFT, 재제출 요청 상태) |
| POST | /api/v1/access-requests/{id}/attachments | 증빙 업로드 (PDF, JPEG, PNG, 5MB) |
| POST | /api/v1/access-requests/{id}/submit | 제출 → 202 |
| GET | /api/v1/access-requests/{id} | 상태 + holdReasons |
| GET | /api/v1/review/access-requests?status= | 검토 목록 (오래 기다린 순) |
| GET | /api/v1/review/access-requests/{id} | 상세, 검사 결과, 감사 로그 |
| GET | /api/v1/review/access-requests/{id}/attachment | 증빙 열람 |
| POST | /api/v1/review/access-requests/{id}/decision | 승인, 반려, 재제출 요청 (expectedVersion) |

## 문서

| 문서 | 내용 |
|---|---|
| [AGENTS.md](AGENTS.md) | AI 코딩 에이전트와 사람이 함께 따르는 작업 규칙 (명령, 완료 기준, 금지 사항) |
| [.claude/settings.json](.claude/settings.json) | AI 도구 권한(비밀값, 증빙 폴더 읽기 금지)과 수정 후 자동 컴파일 훅 |
| [docs/adr/](docs/adr/README.md) | 설계 결정 기록 |
| [docs/runbook.md](docs/runbook.md) | 문의, 장애 대응 순서 |
| [.github/](.github) | CI(push, PR마다 테스트), PR, 이슈 템플릿, Dependabot(GitHub Actions 버전) |

## AI 활용

설계 검토, 테스트 시나리오 도출, 코드 초안에 AI(Claude)를 사용했습니다. 생성된 코드는 테스트로 동작을 확인했고,
AI가 예상한 문제(낙관적 락 예외)가 실제로는 재현되지 않고 다른 문제(SQL 2회)였던 것을 쿼리 수 테스트로 확인해 바로잡았습니다.
