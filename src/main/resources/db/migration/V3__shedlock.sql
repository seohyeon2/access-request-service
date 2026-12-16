-- 여러 서버에서 같은 배치가 동시에 돌지 않도록 ShedLock 이 쓰는 잠금 테이블
CREATE TABLE shedlock (
    name       VARCHAR(64)  NOT NULL PRIMARY KEY,
    lock_until TIMESTAMP(3) NOT NULL,
    locked_at  TIMESTAMP(3) NOT NULL,
    locked_by  VARCHAR(255) NOT NULL
);
