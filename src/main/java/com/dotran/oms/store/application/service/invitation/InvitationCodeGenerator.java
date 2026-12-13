package com.dotran.oms.store.application.service.invitation;

import com.dotran.oms.store.domain.valueobject.InvitationCode;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

/** New invitation codes: 32 bytes from one shared {@link SecureRandom} (never {@code getInstanceStrong}: it can block). */
@Component
public class InvitationCodeGenerator {

    private final SecureRandom random = new SecureRandom();

    public InvitationCode next() {
        byte[] bytes = new byte[32];
        random.nextBytes(bytes);
        return InvitationCode.fromBytes(bytes);
    }
}
