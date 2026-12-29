package com.junhyeok.wonjang.transfer.domain;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.Optional;

@Repository
public class AccountLockRepository {

    private final JdbcTemplate jdbc;

    public AccountLockRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    // 출금 계정 행을 트랜잭션이 끝날 때까지 잠그고 id 를 돌려준다. 없는 코드면 empty.
    // FOR UPDATE 를 쓰면 안 된다. entries INSERT 의 FK 검사가 계정 행에 거는 FOR KEY SHARE 와 충돌해
    // A→B 와 B→A 가 동시에 오면 교착이 난다. FOR NO KEY UPDATE 는 출금끼리만 막는다.
    public Optional<Long> lockForWithdrawal(String accountCode) {
        return jdbc.query("SELECT id FROM accounts WHERE code = ? FOR NO KEY UPDATE",
                (rs, i) -> rs.getLong("id"), accountCode).stream().findFirst();
    }
}
