package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto;
import com.dotran.oms.store.application.usecase.invitation.AcceptInvitationUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.AcceptInvitationRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.AcceptedInvitationResponse;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Accepting an invitation (ADR 0008). No merchant in the path (decided in the master plan, §3): the user is not a member
 * yet; the code is the capability and names the merchant. Needs a user token in every mode.
 */
@Tag(name = "Merchant Invitations", description = "Invite MANAGER and STAFF members; list and revoke invitations")
@SecurityRequirement(name = SecurityConfig.BEARER)
@WebAdapter
@RestController
@RequestMapping("/v1/store/invitations")
@RequiredArgsConstructor
public class InvitationAcceptController {

    private final AcceptInvitationUseCase acceptInvitation;

    @Operation(summary = "Accept an invitation", description = "Joins the merchant as the invitation's MANAGER or STAFF")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The membership",
                    content = @Content(schema = @Schema(implementation = AcceptedInvitationResponse.class))),
            @ApiResponse(responseCode = "400", description = "Malformed code",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Unknown, revoked or expired code",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "INVITATION_USED, INVITATION_INVALID or ALREADY_MEMBER",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/accept")
    public AcceptedInvitationResponse accept(@CurrentUser UserId user, @RequestBody AcceptInvitationRequest request) {
        AcceptedInvitationDto dto = acceptInvitation.accept(new AcceptInvitationCmd(
                request == null ? null : request.code(), user));
        return new AcceptedInvitationResponse(dto.memberId(), dto.merchantId(), dto.role(), dto.storeIds());
    }
}
