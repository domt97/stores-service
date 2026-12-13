package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.exception.ValidationException;
import lombok.experimental.UtilityClass;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;

/**
 * Opaque {@code after} cursors of the keyset pages (base64url of an id) and their page size (1..{@value #MAX_PAGE_SIZE},
 * default {@value #DEFAULT_PAGE_SIZE}). A bad value is a 400 with the usual error body, never echoed.
 */
@UtilityClass
class KeysetCursor {

    static final int DEFAULT_PAGE_SIZE = 20;
    static final int MAX_PAGE_SIZE = 50;
    static final String INVALID_CURSOR = "Invalid cursor";
    static final String INVALID_PAGE_SIZE = "pageSize must be between 1 and " + MAX_PAGE_SIZE;

    static UUID decode(String after) {
        if (after == null || after.isEmpty()) {
            return null;
        }
        try {
            return UUID.fromString(new String(Base64.getUrlDecoder().decode(after), StandardCharsets.US_ASCII));
        } catch (IllegalArgumentException e) {
            throw new ValidationException(INVALID_CURSOR);
        }
    }

    static String encode(UUID id) {
        return id == null ? null
                : Base64.getUrlEncoder().withoutPadding().encodeToString(id.toString().getBytes(StandardCharsets.US_ASCII));
    }

    static int pageSize(Integer pageSize) {
        int size = pageSize == null ? DEFAULT_PAGE_SIZE : pageSize;
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new ValidationException(INVALID_PAGE_SIZE);
        }
        return size;
    }
}
