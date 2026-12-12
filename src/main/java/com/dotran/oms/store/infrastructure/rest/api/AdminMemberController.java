package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.member.AssignOwnerCmd;
import com.dotran.oms.store.application.command.member.RepublishMembersCmd;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;
import com.dotran.oms.store.application.usecase.member.AssignMerchantOwnerUseCase;
import com.dotran.oms.store.application.usecase.member.RepublishMemberSnapshotsUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.AssignOwnerRequest;
import com.dotran.oms.store.infrastructure.rest.dto.request.RepublishMembersRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.OwnerAssignmentResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.RepublishResultResponse;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Platform-admin operations on memberships (T9): the {@code platform-admin} realm role from an {@code oms-admin} token,
 * checked in the security chain. Not routed by the gateway; called inside the network. The admin's subject is recorded
 * as {@code updated_by_user_id} and is in the MDC as {@code userId}.
 */
@Tag(name = "Merchant Members (admin)", description = "Assign or transfer the OWNER; republish member snapshots")
@SecurityRequirement(name = SecurityConfig.BEARER)
@WebAdapter
@RestController
@RequestMapping("/v1/store/admin")
@RequiredArgsConstructor
public class AdminMemberController {

    private final AssignMerchantOwnerUseCase assignOwner;
    private final RepublishMemberSnapshotsUseCase republish;

    @Operation(summary = "Assign or transfer the OWNER",
            description = "The old OWNER (if any) is removed; the user becomes OWNER. Repeating it for the current OWNER writes nothing")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The OWNER after the call",
                    content = @Content(schema = @Schema(implementation = OwnerAssignmentResponse.class))),
            @ApiResponse(responseCode = "400", description = "Invalid user id",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Not a platform admin (role and client)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Unknown merchant",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "OWNER_CONFLICT: the membership changed meanwhile",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/merchants/{merchantId}/owner")
    public OwnerAssignmentResponse assignOwner(@CurrentUser UserId admin,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @RequestBody AssignOwnerRequest request) {
        OwnerAssignmentDto dto = assignOwner.assign(
                new AssignOwnerCmd(MerchantId.of(merchantId), request == null ? null : request.userId(), admin));
        return new OwnerAssignmentResponse(dto.memberId(), dto.merchantId(), dto.userId(), dto.role(), dto.version(),
                dto.changed());
    }

    @Operation(summary = "Republish member snapshots",
            description = "At most 500 members or 5 s per call. Finished only when busy is false and nextCursor is null")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "What this call published, and where to continue",
                    content = @Content(schema = @Schema(implementation = RepublishResultResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "Not a platform admin (role and client)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/merchant-members/republish")
    public RepublishResultResponse republish(@CurrentUser UserId admin,
                                             @RequestBody(required = false) RepublishMembersRequest request) {
        MerchantId merchantId = request == null || request.merchantId() == null ? null
                : MerchantId.of(request.merchantId());
        RepublishResultDto dto = republish.republish(
                new RepublishMembersCmd(merchantId, request == null ? null : request.after(), admin));
        return new RepublishResultResponse(dto.published(), dto.nextCursor(), dto.busy());
    }
}
