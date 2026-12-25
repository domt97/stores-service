package com.dotran.oms.store.infrastructure.persistence;

/** Which database constraint an integrity error is about. */
final class ConstraintViolations {

    private ConstraintViolations() {
    }

    /**
     * Hibernate reports the constraint name ({@code ConstraintViolationException}); with JDBC batching the driver
     * message sits further down the chain (BatchUpdateException → PSQLException), so every cause is checked.
     */
    static boolean violates(Throwable ex, String constraint) {
        for (Throwable cause = ex; cause != null; cause = cause.getCause()) {
            if (cause instanceof org.hibernate.exception.ConstraintViolationException violation
                    && constraint.equalsIgnoreCase(violation.getConstraintName())) {
                return true;
            }
            if (cause.getMessage() != null && cause.getMessage().contains(constraint)) {
                return true;
            }
            if (cause instanceof java.sql.SQLException sql && sql.getNextException() != null
                    && sql.getNextException().getMessage() != null
                    && sql.getNextException().getMessage().contains(constraint)) {
                return true;
            }
        }
        return false;
    }
}
