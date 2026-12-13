package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.usecase.member.EditMemberUseCase;
import com.dotran.oms.store.application.usecase.member.ListMembersUseCase;
import com.dotran.oms.store.application.usecase.member.RemoveMemberUseCase;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.infrastructure.rest.dto.request.EditMemberRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.MemberPageResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.MemberResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.RemovedMemberResponse;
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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * The members of a merchant (ADR 0008, BR-MER-07, U1 f/g/h, U11, U15): list, edit, remove. Every path needs a user token
 * in every mode. Changing the OWNER is the admin endpoint (U1 i).
 */
@Tag(name = "Merchant Members", description = "List, edit and remove the MANAGER and STAFF members of a merchant")
@SecurityRequirement(name = SecurityConfig.BEARER)
@WebAdapter
@RestController
@RequestMapping("/v1/store/merchants/{merchantId}/members")
@RequiredArgsConstructor
public class MerchantMemberController {

    private final ListMembersUseCase listMembers;
    private final EditMemberUseCase editMember;
    private final RemoveMemberUseCase removeMember;

    @Operation(summary = "List members",
            description = "ACTIVE members. OWNER: all. MANAGER: itself and the STAFF whose stores it all holds")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page",
                    content = @Content(schema = @Schema(implementation = MemberPageResponse.class))),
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
    public MemberPageResponse list(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "1..50, default 20") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "nextAfter of the previous page") @RequestParam(required = false) String after) {
        PageDto<MemberDto> page = listMembers.list(MerchantId.of(merchantId), actor, KeysetCursor.decode(after),
                KeysetCursor.pageSize(pageSize));
        return new MemberPageResponse(page.items().stream().map(MerchantMemberController::response).toList(),
                KeysetCursor.encode(page.nextAfter()));
    }

    @Operation(summary = "Edit a member",
            description = "OWNER: any MANAGER or STAFF, any role of the two and any stores (or none). MANAGER: STAFF "
                    + "whose stores it all holds, to stores it holds (at least one). Nobody edits itself or the OWNER. "
                    + "The same role and stores again: 200, nothing changed")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "The member as now stored",
                    content = @Content(schema = @Schema(implementation = MemberResponse.class))),
            @ApiResponse(responseCode = "400", description = "Role not MANAGER/STAFF, storeIds missing or over 100, "
                    + "version missing", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "STAFF; its own membership; a MANAGER granting MANAGER "
                    + "or no store", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not a member, a member it may not see, or a store it "
                    + "may not grant", content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "409", description = "MEMBER_CHANGED: reload the member and try again",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PutMapping("/{memberId}")
    public MemberResponse edit(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Member ID", required = true) @PathVariable UUID memberId,
            @RequestBody EditMemberRequest request) {
        return response(editMember.edit(new EditMemberCmd(MerchantId.of(merchantId), MerchantMemberId.of(memberId),
                request == null ? null : request.role(), request == null ? null : request.storeIds(),
                request == null ? null : request.version(), actor)));
    }

    @Operation(summary = "Remove a member",
            description = "Same permissions as an edit. The OWNER repeating it: 200, nothing changed; a MANAGER: 404")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "REMOVED",
                    content = @Content(schema = @Schema(implementation = RemovedMemberResponse.class))),
            @ApiResponse(responseCode = "400", description = "Malformed member id",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "403", description = "STAFF, or its own membership",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Not a member, or a member it may not see",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "503", description = "MEMBER_BUSY: try again (Retry-After)",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @PostMapping("/{memberId}/remove")
    public RemovedMemberResponse remove(@CurrentUser UserId actor,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "Member ID", required = true) @PathVariable UUID memberId) {
        RemovedMemberDto dto = removeMember.remove(MerchantId.of(merchantId), MerchantMemberId.of(memberId), actor);
        return new RemovedMemberResponse(dto.memberId(), dto.status(), dto.version());
    }

    private static MemberResponse response(MemberDto m) {
        return new MemberResponse(m.memberId(), m.userId(), m.role(), m.storeIds(), m.status(), m.version());
    }
}
