-- F7 멱등성: 같은 Idempotency-Key 에 다른 본문이 오는지 판별하는 첫 요청 본문의 SHA-256 (AC-23).
-- idempotency_key 가 NULL 이면 이 값도 NULL.
ALTER TABLE vouchers ADD COLUMN request_hash VARCHAR(64);
