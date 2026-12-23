package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.store.application.command.merchant.CreateMerchantCmd;
import com.dotran.oms.store.application.dto.MerchantDto;
import com.dotran.oms.store.application.dto.member.OwnerAssignmentDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.dto.member.RepublishResultDto;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.Membership;
import com.dotran.oms.store.application.repository.MerchantMemberRepository.StoreSummary;
import com.dotran.oms.store.application.usecase.member.AssignMerchantOwnerUseCase;
import com.dotran.oms.store.application.usecase.member.ListMemberStoresUseCase;
import com.dotran.oms.store.application.usecase.member.ListMyMembershipsUseCase;
import com.dotran.oms.store.application.usecase.member.RepublishMemberSnapshotsUseCase;
import com.dotran.oms.store.application.usecase.merchant.CreateMerchantUseCase;
import com.dotran.oms.store.application.usecase.merchant.GetMerchantUseCase;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.OwnerConflictException;
import com.dotran.oms.store.infrastructure.rest.mapper.MerchantRestMapperImpl;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The security chains of {@link SecurityConfig} with the committed settings, through MockMvc: which paths need a
 * token, the admin role and client, the error bodies. {@code jwt()} puts an authenticated token in the context and so
 * bypasses the decoder: issuer, audience and expiry are covered by oms-core's own tests, not here.
 */
@WebMvcTest(controllers = {MemberController.class, AdminMemberController.class, MerchantController.class},
        properties = {
                "oms.security.issuer-uri=http://idp.test/realms/oms",
                "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
        })
@Import({SecurityConfig.class, MerchantRestMapperImpl.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Member endpoints: security slice")
class MemberSecuritySliceTest {

    private static final UUID M = UUID.fromString("00000000-0000-0000-0000-00000000a001");
    private static final String SUB = "kc-7f3a1c2e";

    @Autowired private MockMvc mvc;
    @MockBean private ListMyMembershipsUseCase myMemberships;
    @MockBean private ListMemberStoresUseCase memberStores;
    @MockBean private AssignMerchantOwnerUseCase assignOwner;
    @MockBean private RepublishMemberSnapshotsUseCase republish;
    @MockBean private CreateMerchantUseCase createMerchant;
    @MockBean private GetMerchantUseCase getMerchant;

    private static JwtRequestPostProcessor user() {
        return jwt().jwt(j -> j.subject(SUB).audience(List.of("oms-api")).claim("azp", "oms-gateway"));
    }

    private static JwtRequestPostProcessor admin(String client) {
        return jwt().jwt(j -> j.subject("kc-admin").audience(List.of("oms-api")).claim("azp", client))
                .authorities(new SimpleGrantedAuthority("ROLE_platform-admin"));
    }

    private static String body(MvcResult result) throws Exception {
        return result.getResponse().getContentAsString();
    }

    @Test
    @DisplayName("the member and admin paths need a token: 401 with WWW-Authenticate and an ErrorResponse")
    void newPathsNeedToken() throws Exception {
        for (var request : List.of(get("/v1/store/me/memberships"), get("/v1/store/merchants/{m}/stores", M),
                post("/v1/store/admin/merchants/{m}/owner", M).contentType(MediaType.APPLICATION_JSON).content("{}"),
                post("/v1/store/admin/merchant-members/republish"))) {
            mvc.perform(request).andExpect(status().isUnauthorized())
                    .andExpect(header().string("WWW-Authenticate", "Bearer"))
                    .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        }
    }

    @Test
    @DisplayName("HEAD on GET …/stores without a token: 401 (the required @CurrentUser covers oms-core's HEAD gap)")
    void headStores() throws Exception {
        mvc.perform(head("/v1/store/merchants/{m}/stores", M)).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("the merchant's details need a token; the user reaches the use case, which decides")
    void merchantDetails() throws Exception {
        when(getMerchant.getById(any(), eq(UserId.of(SUB)))).thenReturn(mock(MerchantDto.class));
        mvc.perform(get("/v1/store/merchants/{m}", M)).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/merchants/{m}", M).with(user())).andExpect(status().isOk());
    }

    @Test
    @DisplayName("admin paths: user token 403, platform-admin from another client 403, from oms-admin 200")
    void adminRoleAndClient() throws Exception {
        when(assignOwner.assign(any())).thenReturn(new OwnerAssignmentDto(UUID.randomUUID(), M, "kc-tuan", "OWNER", 0,
                true));
        String content = "{\"userId\":\"kc-tuan\"}";

        mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(user())
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(admin("oms-gateway"))
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isForbidden());
        mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(admin("oms-admin"))
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.changed").value(true));

        ArgumentCaptor<com.dotran.oms.store.application.command.member.AssignOwnerCmd> cmd =
                ArgumentCaptor.forClass(com.dotran.oms.store.application.command.member.AssignOwnerCmd.class);
        verify(assignOwner).assign(cmd.capture());
        assertThat(cmd.getValue().admin()).isEqualTo(UserId.of("kc-admin"));
        assertThat(cmd.getValue().userId()).isEqualTo("kc-tuan");
    }

    @Test
    @DisplayName("republish: the cursor contract in the JSON")
    void republishResponse() throws Exception {
        UUID cursor = UUID.randomUUID();
        when(republish.republish(any())).thenReturn(new RepublishResultDto(3, cursor, true));

        mvc.perform(post("/v1/store/admin/merchant-members/republish").with(admin("oms-admin"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"after\":null}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.published").value(3))
                .andExpect(jsonPath("$.nextCursor").value(cursor.toString()))
                .andExpect(jsonPath("$.busy").value(true));
    }

    @Test
    @DisplayName("my memberships and my stores with a token; the next page as an opaque cursor that round-trips")
    void memberReads() throws Exception {
        UUID next = UUID.randomUUID();
        when(myMemberships.list(eq(UserId.of(SUB)), eq(null), eq(20))).thenReturn(new PageDto<>(
                List.of(new Membership(UUID.randomUUID(), M, "PhoMart", "OWNER")), next));
        MvcResult page = mvc.perform(get("/v1/store/me/memberships").with(user()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].merchantName").value("PhoMart"))
                .andReturn();
        String cursor = com.jayway.jsonpath.JsonPath.read(body(page), "$.nextAfter");
        assertThat(cursor).doesNotContain(next.toString());

        when(memberStores.list(any(), eq(UserId.of(SUB)), eq(next), eq(5))).thenReturn(new PageDto<>(
                List.of(new StoreSummary(UUID.randomUUID(), "Q1", "Quan 1", "ACTIVE")), null));
        mvc.perform(get("/v1/store/merchants/{m}/stores", M).with(user()).param("pageSize", "5").param("after", cursor))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].code").value("Q1"))
                .andExpect(jsonPath("$.nextAfter").doesNotExist());
    }

    @Test
    @DisplayName("pageSize 0 or 51 and a bad cursor: 400 ErrorResponse that never echoes the input")
    void badPaging() throws Exception {
        for (String size : List.of("0", "51")) {
            mvc.perform(get("/v1/store/me/memberships").with(user()).param("pageSize", size))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.status").value(400));
        }
        MvcResult bad = mvc.perform(get("/v1/store/me/memberships").with(user()).param("after", "not-a-cursor!"))
                .andExpect(status().isBadRequest()).andReturn();
        assertThat(body(bad)).doesNotContain("not-a-cursor");
    }

    @Test
    @DisplayName("MEMBER_BUSY → 503 with Retry-After and code; OWNER_CONFLICT → 409 with code; no user id in either body")
    void errorCodes() throws Exception {
        when(assignOwner.assign(any())).thenThrow(new MemberBusyException(new RuntimeException("x")))
                .thenThrow(new OwnerConflictException()).thenThrow(new ValidationException("Invalid user id"));
        String content = "{\"userId\":\"kc-tuan\"}";

        MvcResult busy = mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(admin("oms-admin"))
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isServiceUnavailable()).andExpect(header().string("Retry-After", "1"))
                .andExpect(jsonPath("$.code").value("MEMBER_BUSY")).andReturn();
        MvcResult conflict = mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(admin("oms-admin"))
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("OWNER_CONFLICT")).andReturn();
        MvcResult invalid = mvc.perform(post("/v1/store/admin/merchants/{m}/owner", M).with(admin("oms-admin"))
                        .contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isBadRequest()).andReturn();
        for (MvcResult r : List.of(busy, conflict, invalid)) {
            assertThat(body(r)).doesNotContain("kc-tuan").doesNotContain("kc-admin");
        }
    }

    @Test
    @DisplayName("registration: 401 without a token, nothing created; with one the registrant is the token's sub")
    void registration() throws Exception {
        when(createMerchant.create(any())).thenReturn(mock(MerchantDto.class));
        String content = "{\"code\":\"PHO\",\"name\":\"PhoMart\"}";

        mvc.perform(post("/v1/store/merchants").contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/store/merchants").with(user()).contentType(MediaType.APPLICATION_JSON).content(content))
                .andExpect(status().isCreated());

        ArgumentCaptor<CreateMerchantCmd> cmd = ArgumentCaptor.forClass(CreateMerchantCmd.class);
        verify(createMerchant).create(cmd.capture());
        assertThat(cmd.getValue().getRegistrant()).isEqualTo(UserId.of(SUB));
    }
}
