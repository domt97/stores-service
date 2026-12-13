package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;

public interface EditMemberUseCase {

    /** New role and stores (one snapshot); the same role and stores: nothing written; a stale version: 409 MEMBER_CHANGED. */
    MemberDto edit(EditMemberCmd cmd);
}
