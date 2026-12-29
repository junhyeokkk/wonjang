-- AC-26: 계정 등록·비활성화도 요청자와 시각을 기록한다.
-- 이 버전 전에 만든 계정은 요청자를 알 수 없어 'unknown' 으로 채운다. 이후 INSERT 는 값이 필수.
ALTER TABLE accounts ADD COLUMN created_by VARCHAR(50) NOT NULL DEFAULT 'unknown';
ALTER TABLE accounts ALTER COLUMN created_by DROP DEFAULT;

-- 활성 계정과, 이 버전 전에 비활성화된 계정은 NULL.
ALTER TABLE accounts ADD COLUMN deactivated_by VARCHAR(50);
ALTER TABLE accounts ADD COLUMN deactivated_at TIMESTAMPTZ;
