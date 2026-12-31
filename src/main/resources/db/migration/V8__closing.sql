-- F6 일마감 (ADR-003, ADR-004)

-- 어디까지 마감됐는지. 항상 한 행이고, 마감과 전표 입력이 이 행의 락으로 순서를 정한다.
-- closed_through 가 NULL 이면 아직 한 번도 마감하지 않은 상태.
CREATE TABLE ledger_state (
    id             SMALLINT PRIMARY KEY CHECK (id = 1),
    closed_through DATE
);
INSERT INTO ledger_state (id) VALUES (1);

-- 마감 이력. 누가 언제 마감했는지 (AC-26).
CREATE TABLE closings (
    closed_through DATE         PRIMARY KEY,
    created_by     VARCHAR(50)  NOT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT now()
);

-- 스냅샷 이후 전표만 골라 읽기 위한 인덱스. 없으면 스냅샷이 있어도 전표 전체를 훑는다.
CREATE INDEX idx_vouchers_date ON vouchers (voucher_date);
