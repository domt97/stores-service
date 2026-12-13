package com.dotran.oms.store.application.command.invitation;

import com.dotran.oms.core.domain.id.UserId;

import java.util.Objects;

/** Accept an invitation: the raw code (checked by the use case) and the signed-in user. Never prints the code. */
public record AcceptInvitationCmd(String code, UserId user) {

    public AcceptInvitationCmd {
        Objects.requireNonNull(user, "user");
    }

    @Override
    public String toString() {
        return "AcceptInvitationCmd[code=[redacted], user=" + user + "]";
    }
}
