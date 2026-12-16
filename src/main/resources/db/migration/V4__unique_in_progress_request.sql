-- 같은 신청자가 같은 시스템, 같은 권한 수준을 "진행 중" 상태로 둘 이상 갖지 못하게 DB 가 마지막으로 막는다.
-- 진행 중일 때만 값이 있고(끝나면 NULL), 유니크 인덱스는 NULL 을 여러 개 허용하므로 끝난 신청은 몇 개든 남을 수 있다.
ALTER TABLE access_request ADD COLUMN in_progress_key VARCHAR(200) GENERATED ALWAYS AS (
    CASE WHEN status IN ('DRAFT', 'SUBMITTED', 'CHECKING', 'PENDING_REVIEW', 'RESUBMISSION_REQUIRED')
         THEN CONCAT(requester_id, ':', target_system, ':', permission_level)
    END
);
CREATE UNIQUE INDEX uk_request_in_progress ON access_request (in_progress_key);
