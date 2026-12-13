package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.rest.ErrorResponse;
import com.dotran.oms.core.security.CurrentUser;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.Membership;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.StoreSummary;
import com.dotran.oms.store.application.usecase.member.ListMemberStoresUseCase;
import com.dotran.oms.store.application.usecase.member.ListMyMembershipsUseCase;
import com.dotran.oms.store.infrastructure.rest.dto.response.MemberStorePageResponse;
import com.dotran.oms.store.infrastructure.rest.dto.response.MembershipPageResponse;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/** What a signed-in user may see about their own memberships (ADR 0008). Both paths need a token in every mode. */
@Tag(name = "Merchant Members", description = "The signed-in user's memberships and stores")
@SecurityRequirement(name = SecurityConfig.BEARER)
@WebAdapter
@RestController
@RequestMapping("/v1/store")
@RequiredArgsConstructor
public class MemberController {

    private final ListMyMembershipsUseCase myMemberships;
    private final ListMemberStoresUseCase memberStores;

    @Operation(summary = "My memberships", description = "The signed-in user's ACTIVE memberships, by merchant")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page",
                    content = @Content(schema = @Schema(implementation = MembershipPageResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad pageSize or cursor",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping("/me/memberships")
    public MembershipPageResponse myMemberships(@CurrentUser UserId user,
            @Parameter(description = "1..50, default 20") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "nextAfter of the previous page") @RequestParam(required = false) String after) {
        PageDto<Membership> page = myMemberships.list(user, KeysetCursor.decode(after), KeysetCursor.pageSize(pageSize));
        return new MembershipPageResponse(page.items().stream()
                .map(m -> new MembershipPageResponse.Item(m.memberId(), m.merchantId(), m.merchantName(), m.role()))
                .toList(), KeysetCursor.encode(page.nextAfter()));
    }

    @Operation(summary = "My stores of a merchant",
            description = "The stores the signed-in member holds (all for the OWNER); 404 for a non-member")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "One page",
                    content = @Content(schema = @Schema(implementation = MemberStorePageResponse.class))),
            @ApiResponse(responseCode = "400", description = "Bad pageSize or cursor",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "401", description = "No or invalid token",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
            @ApiResponse(responseCode = "404", description = "Unknown merchant, or not a member of it",
                    content = @Content(schema = @Schema(implementation = ErrorResponse.class)))
    })
    @GetMapping("/merchants/{merchantId}/stores")
    public MemberStorePageResponse memberStores(@CurrentUser UserId user,
            @Parameter(description = "Merchant ID", required = true) @PathVariable UUID merchantId,
            @Parameter(description = "1..50, default 20") @RequestParam(required = false) Integer pageSize,
            @Parameter(description = "nextAfter of the previous page") @RequestParam(required = false) String after) {
        PageDto<StoreSummary> page = memberStores.list(MerchantId.of(merchantId), user, KeysetCursor.decode(after),
                KeysetCursor.pageSize(pageSize));
        return new MemberStorePageResponse(page.items().stream()
                .map(s -> new MemberStorePageResponse.Item(s.storeId(), s.code(), s.name(), s.status()))
                .toList(), KeysetCursor.encode(page.nextAfter()));
    }
}
