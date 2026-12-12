package com.dotran.oms.store.application.usecase.member;

import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;

public interface RepublishMemberSnapshotsUseCase {

    /** Publishes each member's current snapshot again (version + 1), at most 500 members or 5 s per call. */
    RepublishResultDto republish(RepublishMembersCmd cmd);
}
