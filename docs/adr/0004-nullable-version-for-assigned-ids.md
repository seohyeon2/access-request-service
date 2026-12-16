# 0004. 직접 만든 id 를 쓰는 엔티티의 version 은 null 로 시작한다

- 상태: 채택
- 날짜: 2026-12

## 상황
AI 도구는 "id 를 직접 넣는 엔티티를 저장하면 낙관적 락 예외가 난다"고 설명했지만, 재현해 보니 예외는 나지 않았다. 대신 Hibernate 통계로 새 신청 1건 저장 시 SQL 수를 세어 보니 기대 1번, 실제 2번(SELECT + INSERT)이었다.

## 원인
Spring Data `save()` 는 version 이 기본형(`Long = 0`)이면 id 유무로 새 엔티티인지 판단한다. UUID 를 직접 넣어 id 가 항상 있으므로 `merge` 로 처리되어 SELECT 가 먼저 나간다.

## 결정
- `@Version var version: Long? = null`. null 이면 새 엔티티로 판단되어 `persist` 된다.
- `PersistenceQueryCountTest` 로 "새 신청 저장 = SQL 1번"을 고정해 회귀를 막는다.

## 남은 과제
- version 이 없는 엔티티(감사 로그, 검사 결과)도 같은 이유로 SELECT 가 나간다. `Persistable` 구현을 검토한다.
