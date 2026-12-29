package com.junhyeok.wonjang.voucher.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class AccountLockRepository {

    private final JdbcTemplate jdbc;

    public AccountLockRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 잔액이 줄어드는 계정 행을 트랜잭션이 끝날 때까지 잠근다.
    // FOR UPDATE 를 쓰면 안 된다. entries INSERT 의 FK 검사가 계정 행에 거는 FOR KEY SHARE 와 충돌해
    // A→B 와 B→A 가 동시에 오면 교착이 난다. FOR NO KEY UPDATE 는 출금끼리만 막는다.
    public void lockForWithdrawal(long accountId) {
        jdbc.queryForObject("SELECT id FROM accounts WHERE id = ? FOR NO KEY UPDATE", Long.class, accountId);
    }
}
