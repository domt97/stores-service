package com.dotran.oms.store.domain.valueobject;

import com.dotran.oms.core.exception.ValidationException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * An invitation's bearer code (U13): 32 random bytes as base64url without padding, 43 characters, 256 bits. It is a
 * secret: shown once to its creator, never stored (only {@link #hash()}), never logged or echoed; {@link #toString()}
 * is redacted. The hash is SHA-256 of the 43-character ASCII string (not of the decoded bytes: base64 decoding ignores
 * the last character's unused bits, so hashing the string keeps one code = one hash).
 */
public final class InvitationCode {

    public static final int LENGTH = 43;
    private static final Pattern SHAPE = Pattern.compile("[A-Za-z0-9_-]{" + LENGTH + "}");
    public static final String INVALID = "Invalid invitation code";

    private final String value;

    private InvitationCode(String value) {
        this.value = value;
    }

    /** From 32 random bytes (the generator's output). */
    public static InvitationCode fromBytes(byte[] random) {
        if (random == null || random.length != 32) {
            throw new IllegalArgumentException("an invitation code needs 32 random bytes");
        }
        return new InvitationCode(Base64.getUrlEncoder().withoutPadding().encodeToString(random));
    }

    /** A code sent by a client: 400 when it does not have the shape, without echoing it. */
    public static InvitationCode parse(String value) {
        if (value == null || !SHAPE.matcher(value).matches()) {
            throw new ValidationException(INVALID);
        }
        return new InvitationCode(value);
    }

    /** SHA-256 of the code string: the only form that is stored. */
    public byte[] hash() {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.US_ASCII));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 not available", e);
        }
    }

    /** The code itself: only for the 201 that hands it to its creator. */
    public String reveal() {
        return value;
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof InvitationCode other && value.equals(other.value);
    }

    @Override
    public int hashCode() {
        return Objects.hash(value);
    }

    @Override
    public String toString() {
        return "InvitationCode[redacted]";
    }
}
