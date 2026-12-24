package com.dotran.oms.store.infrastructure.persistence;

import com.dotran.oms.core.annotation.PersistenceAdapter;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.store.application.repository.MerchantRegistrationCounterRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@code merchant_registration_counters} (V15) with one statement: the insert or the update locks the user's row, and the
 * condition is checked on the row as locked, so two registrations at the limit cannot both pass.
 */
@PersistenceAdapter
@RequiredArgsConstructor
public class MerchantRegistrationCounterPersistenceAdapter implements MerchantRegistrationCounterRepository {

    private static final String COUNT_ONE = """
            INSERT INTO merchant_registration_counters AS c (user_id, registered) VALUES (?, 1)
            ON CONFLICT (user_id) DO UPDATE SET registered = c.registered + 1 WHERE c.registered < ?
            """;

    private final JdbcTemplate jdbc;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean countOne(UserId user, int max) {
        return jdbc.update(COUNT_ONE, user.getValue(), max) == 1;
    }
}
