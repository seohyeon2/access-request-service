CREATE TABLE access_request (
    id               VARCHAR(36)  NOT NULL PRIMARY KEY,
    requester_id     VARCHAR(64)  NOT NULL,
    idempotency_key  VARCHAR(64)  NOT NULL,
    request_hash     VARCHAR(64)  NOT NULL,
    target_system    VARCHAR(32)  NOT NULL,
    permission_level VARCHAR(16)  NOT NULL,
    reason           VARCHAR(500) NOT NULL,
    requested_days   INT          NOT NULL,
    status           VARCHAR(32)  NOT NULL,
    risk_level       VARCHAR(16),
    risk_score       INT,
    check_run_no     INT          NOT NULL,
    decided_by       VARCHAR(64),
    decision_reason  VARCHAR(500),
    decided_at       TIMESTAMP(6) NULL,
    expires_at       TIMESTAMP(6) NULL,
    submitted_at     TIMESTAMP(6) NULL,
    created_at       TIMESTAMP(6) NOT NULL,
    updated_at       TIMESTAMP(6) NOT NULL,
    version          BIGINT       NOT NULL,
    CONSTRAINT uk_request_idem UNIQUE (requester_id, idempotency_key)
);
CREATE INDEX idx_request_status_submitted ON access_request (status, submitted_at);
CREATE INDEX idx_request_requester_status ON access_request (requester_id, status);
CREATE INDEX idx_request_status_expires ON access_request (status, expires_at);

CREATE TABLE attachment (
    id           VARCHAR(36)  NOT NULL PRIMARY KEY,
    request_id   VARCHAR(36)  NOT NULL,
    content_type VARCHAR(64)  NOT NULL,
    size_bytes   BIGINT       NOT NULL,
    sha256       VARCHAR(64)  NOT NULL,
    storage_key  VARCHAR(128),
    active       BOOLEAN      NOT NULL,
    uploaded_at  TIMESTAMP(6) NOT NULL,
    purged_at    TIMESTAMP(6) NULL
);
CREATE INDEX idx_attachment_request ON attachment (request_id, active);

CREATE TABLE check_record (
    id          VARCHAR(36)   NOT NULL PRIMARY KEY,
    request_id  VARCHAR(36)   NOT NULL,
    run_no      INT           NOT NULL,
    check_type  VARCHAR(32)   NOT NULL,
    result      VARCHAR(16)   NOT NULL,
    score       DOUBLE,
    detail      VARCHAR(1000) NOT NULL,
    created_at  TIMESTAMP(6)  NOT NULL
);
CREATE INDEX idx_check_request_run ON check_record (request_id, run_no);

-- 추가 전용. 애플리케이션은 UPDATE/DELETE 를 하지 않는다.
CREATE TABLE audit_log (
    id          VARCHAR(36)   NOT NULL PRIMARY KEY,
    request_id  VARCHAR(36)   NOT NULL,
    actor       VARCHAR(64)   NOT NULL,
    action      VARCHAR(64)   NOT NULL,
    from_status VARCHAR(32),
    to_status   VARCHAR(32),
    detail      VARCHAR(1000),
    created_at  TIMESTAMP(6)  NOT NULL
);
CREATE INDEX idx_audit_request ON audit_log (request_id, created_at);
