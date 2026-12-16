# 설계 결정 기록 (ADR)

중요한 설계 결정을 "상황, 결정, 검토한 대안, 결과"로 남깁니다. 결정을 바꿀 때는 기존 문서를 고치지 않고 새 문서를 추가해 이전 문서를 대체합니다.

| 번호 | 제목 | 상태 |
|---|---|---|
| [0001](0001-auto-return-fixable-violations.md) | 고칠 수 있는 위반은 담당자를 거치지 않고 이유와 함께 돌려보낸다 | 채택 |
| [0002](0002-idempotency-with-unique-constraint.md) | 신청 생성의 멱등성은 DB 유니크 제약으로 보장한다 | 채택 |
| [0003](0003-optimistic-lock-for-decisions.md) | 동시 결정은 낙관적 락과 expectedVersion 으로 막는다 | 채택 |
| [0004](0004-nullable-version-for-assigned-ids.md) | 직접 만든 id 를 쓰는 엔티티의 version 은 null 로 시작한다 | 채택 |
| [0005](0005-recheck-segregation-on-approval.md) | 직무 분리는 승인 직전에 한 번 더 확인한다 | 채택 |
| [0006](0006-mysql-container-test.md) | 테스트는 H2 로 빠르게, 스키마와 제약은 실제 MySQL 로 확인한다 | 채택 |
| [0007](0007-secure-defaults-and-chunked-batches.md) | 안전한 기본값과 묶음 단위 배치 | 채택 |
