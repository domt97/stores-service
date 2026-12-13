package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;
import com.dotran.oms.store.application.dto.invitation.InvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.usecase.invitation.CreateInvitationUseCase;
import com.dotran.oms.store.application.usecase.invitation.ListInvitationsUseCase;
import com.dotran.oms.store.application.usecase.invitation.RevokeInvitationUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.request.CreateInvitationRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.CreatedInvitationResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.InvitationPageResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.RevokeInvitationResponse;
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
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Invitations to join a merchant as MANAGER or STAFF (ADR 0008, BR-MER-07/10). Every path needs a user token in every
 * mode. Accepting one comes in stores A2b.
 */
@Tag(name = "Merchant Invitations", description = "Invite MANAGER and STAFF members; list and revoke invitations")
@SecurityRequirement(name = SecurityConfig.BEARER)
@WebAdapter
@RestController
@RequestMapping("/v1/store/merchants/{merchantId}/invitations")
@RequiredArgsConstructor
public class InvitationController {

    private final CreateInvitationUseCase createInvitation;
    private final ListInvitationsUseCase listInvitations;
    private final RevokeInvitationUseCase revokeInvitation;

    @Operation(summary = "Invite a member",
            description = "OWNER: MANAGER or STAFF for any stores (or none). MANAGER: STAFF for stores it holds. "
                    + "The code is returned once; give it to the person invited")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "Invitation and its code (shown once)",
                    content = @Content(schema = @Schema(implementation = CreatedInvitationResponse.class))),
            @ApiResponse(responseCode = "400", description = "Role not MANAGER/STAFF, storeIds missing or over 100",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "STAFF, or a MANAGER inviting a MANAGER or without stores",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not a member, or a store the member does not hold",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping
    public ResponseEntity<CreatedInvitationResponse> create(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @RequestBody CreateInvitationRequest request) {
        CreatedInvitationDto dto = createInvitation.create(new CreateInvitationCmd(MerchantId.of(merchantId),
                request == null ? null : request.role(), request == null ? null : request.storeIds(), actor));
        return ResponseEntity.status(HttpStatus.CREATED).cacheControl(CacheControl.noStore())
                .body(new CreatedInvitationResponse(dto.invitationId(), dto.code(), dto.expiresAt()));
    }

    @Operation(summary = "List invitations",
            description = "OWNER: all. MANAGER: the invitations it could create now. Never the code")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page",
                    content = @Content(schema = @Schema(implementation = InvitationPageResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad pageSize or cursor",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "STAFF",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not a member",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping
    public InvitationPageResponse list(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "1..50, default 20") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "nextAfter of the previous page") @RequestParam(required = false) String after) {
        PageDto<InvitationDto> page = listInvitations.list(MerchantId.of(merchantId), actor,
                KeysetCursor.decode(after), KeysetCursor.pageSize(pageSize));
        return new InvitationPageResponse(page.items().stream()
                .map(i -> new InvitationPageResponse.Item(i.invitationId(), i.role(), i.storeIds(), i.status(),
                        i.expiresAt(), i.createdByMemberId(), i.createdAt(), i.acceptedByUserId()))
                .toList(), KeysetCursor.encode(page.nextAfter()));
    }

    @Operation(summary = "Revoke an invitation", description = "Repeating it changes nothing; an accepted one is 409")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "REVOKED",
                    content = @Content(schema = @Schema(implementation = RevokeInvitationResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "STAFF",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not a member, or an invitation it may not see",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "INVITATION_USED: already accepted",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/{invitationId}/revoke")
    public RevokeInvitationResponse revoke(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Invitation ID", required = true) @PathVariable UUID invitationId) {
        return new RevokeInvitationResponse(invitationId,
                revokeInvitation.revoke(MerchantId.of(merchantId), invitationId, actor));
    }
}
