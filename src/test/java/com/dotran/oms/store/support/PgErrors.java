package com.dotran.oms.store.support;

import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** Postgres errors as pgjdbc builds them, with the server's fields (SQL state, constraint) set. */
public final class PgErrors {

    private PgErrors() {
    }

    /** A unique violation (23505) of {@code constraint}. */
    public static PSQLException uniqueViolation(String constraint) {
        return new PSQLException(new ServerErrorMessage("SERROR\0C23505\0Mduplicate key\0n" + constraint + "\0"));
    }
}
