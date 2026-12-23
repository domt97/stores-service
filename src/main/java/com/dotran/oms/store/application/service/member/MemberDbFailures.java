package com.dotran.oms.store.application.service.member;

import com.dotran.oms.store.domain.exception.MemberBusyException;
import lombok.experimental.UtilityClass;
import org.postgresql.util.PSQLException;
import org.springframework.transaction.TransactionTimedOutException;

import java.sql.SQLException;
import java.util.Set;

/**
 * Turns a lock wait that ran out into {@link MemberBusyException} (503 {@code MEMBER_BUSY}) for the member writes
 * and for the lock {@link SellerAccessGuard} takes on the acting member; every other failure keeps its own handling. Classified by SQL state, never by Spring's exception class: Spring
 * reports a Postgres lock timeout as {@code UncategorizedSQLException} on JDBC paths, not {@code CannotAcquireLockException}.
 */
@UtilityClass
public class MemberDbFailures {

    /** Lock timeout, deadlock, statement cancel (the statement or transaction deadline). */
    private static final Set<String> BUSY_STATES = Set.of("55P03", "40P01", "57014");

    public static boolean isBusy(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransactionTimedOutException
                    || cause instanceof SQLException sql && BUSY_STATES.contains(sql.getSQLState())) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** {@code exception} as a {@link MemberBusyException} when it is busy; otherwise unchanged. */
    public static RuntimeException translate(RuntimeException exception) {
        return isBusy(exception) ? new MemberBusyException(exception) : exception;
    }

    /**
     * True when {@code exception} is a unique-key violation (23505) of exactly {@code constraint}: read from the Postgres
     * error's fields (pgjdbc {@code ServerErrorMessage.getConstraint()}), never from the message text.
     */
    public static boolean isUniqueViolation(Throwable exception, String constraint) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof PSQLException psql && "23505".equals(psql.getSQLState())
                    && psql.getServerErrorMessage() != null
                    && constraint.equals(psql.getServerErrorMessage().getConstraint())) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }

    /** True when {@code exception} is a unique-key violation (23505) anywhere in its chain. */
    public static boolean isUniqueViolation(Throwable exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && "23505".equals(sql.getSQLState())) {
                return true;
            }
            if (cause.getCause() == cause) {
                break;
            }
        }
        return false;
    }
}
