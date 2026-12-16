-- 복구 배치(상태 + 마지막 변경 시각)와 보존기간 배치(아직 지우지 않은 증빙)를 위한 인덱스
CREATE INDEX idx_request_status_updated ON access_request (status, updated_at);
CREATE INDEX idx_attachment_purged ON attachment (purged_at, request_id);
