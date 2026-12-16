# AGENTS.md

이 저장소에서 일하는 AI 코딩 에이전트(Claude Code, Codex 등)와 사람이 함께 따르는 작업 규칙입니다.

## 프로젝트 한눈에 보기
- 사내 시스템 접근 권한 신청과 승인 백엔드. Kotlin 2.1, Spring Boot 3.4, MySQL 8, Flyway.
- 패키지: `config` 설정, `domain` 엔티티와 상태, `check` 정책 검사, `service` 업무 로직, `job` 배치, `web` API.
- 상태 흐름과 정책 표는 README, 설계 결정은 `docs/adr/`, 운영 대응은 `docs/runbook.md`.

## 명령
| 목적 | 명령 |
|---|---|
| 전체 테스트 (H2, Docker 가 있으면 MySQL 컨테이너 테스트 포함) | `./gradlew test` |
| 특정 테스트 | `./gradlew test --tests "com.portfolio.access.UnitTests"` |
| 컴파일만 | `./gradlew compileKotlin compileTestKotlin` |
| 로컬 실행 | `docker compose up -d && SPRING_PROFILES_ACTIVE=local ./gradlew bootRun` |

## 완료의 기준
- **`./gradlew test` 가 통과하기 전에는 작업이 끝났다고 말하지 않는다.** 실행하지 못했다면 "확인하지 못함"이라고 적는다.
- 동작을 바꾸면 테스트를 함께 바꾸거나 추가한다. 실패 상황(4xx, 동시성, 재시도)은 성공 경로만큼 테스트한다.
- 추측한 원인은 재현으로 확인한 뒤 고친다. 예: 저장 시 SQL 수는 `PersistenceQueryCountTest` 처럼 숫자로 확인한다.

## 코드 규칙
- 상태 변경은 `AccessRequest.transitionTo/decide/expire/revise` 로만 한다. 엔티티 필드를 직접 바꾸지 않는다.
- 새 정책은 `PolicyCheck` 구현 + `PolicyRegistry` 등록으로 추가한다. 흐름(`CheckRunner`) 코드는 바꾸지 않는다.
- 검사 결과 `detail` 은 신청자에게 그대로 보이는 문장이다. **신청자가 바로 고칠 수 있게** 기준값과 현재값을 함께 쓴다.
- 오류 응답은 `GlobalExceptionHandler` 의 ProblemDetail 로 통일한다. 실제 원인과 다른 상태 코드(예: 크기 초과를 403으로)를 돌려주지 않는다.
- 로그에는 개인정보와 비밀값을 남기지 않는다. 요청 추적은 MDC 의 `requestId` 로 한다.
- 상태를 바꾸는 작업은 같은 트랜잭션 안에서 `AuditService.record` 로 감사 로그를 남긴다.
- id(UUID)를 직접 만드는 엔티티에 `@Version` 을 둘 때는 `Long? = null` 로 둔다(merge 로 SELECT 가 추가되는 문제, ADR-0004).

## 하지 말 것
- 이미 적용된 Flyway 마이그레이션(`V1__init.sql` 등)을 수정하지 않는다. 새 버전 파일을 추가한다.
- 비밀값(암호화 키, 비밀번호)을 코드나 커밋에 넣지 않는다. 기본 설정(`application.yml`)에는 기본값도 두지 않는다. 데모 값은 `application-local.yml` 에만 둔다.
- 새 API 경로를 추가하면 `SecurityConfig` 에 접근 규칙도 추가한다(규칙이 없으면 `denyAll` 로 막힌다).
- 배치는 `runInChunks` 로 묶음 단위 트랜잭션을 쓴다. 전체를 한 트랜잭션으로 읽어 처리하지 않는다.
- `data/` (암호화된 증빙 원본)와 `.env*` 를 읽거나 커밋하지 않는다.
- 테스트를 통과시키려고 검증을 약하게 만들거나 테스트를 지우지 않는다. 필요하면 이유를 PR 에 적고 사람의 확인을 받는다.

## PR
- `.github/pull_request_template.md` 를 채운다: 변경 이유, 확인 방법, 영향 범위, 롤백 방법.
- 설계가 바뀌면 `docs/adr/` 에 기록을 추가한다.
