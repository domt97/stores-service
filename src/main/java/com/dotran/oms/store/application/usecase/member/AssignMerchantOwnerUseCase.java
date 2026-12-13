package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;

public interface AssignMerchantOwnerUseCase {

    /** Assigns the OWNER, or transfers it from the current one (U10). Idempotent for the current OWNER (D-A3). */
    OwnerAssignmentDto assign(AssignOwnerCmd cmd);
}
