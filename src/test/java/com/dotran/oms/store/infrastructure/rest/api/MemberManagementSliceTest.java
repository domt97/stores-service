package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.exception.ValidationException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.store.application.command.member.EditMemberCmd;
import com.dotran.oms.store.application.dto.member.MemberDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.dto.member.RemovedMemberDto;
import com.dotran.oms.store.application.usecase.member.EditMemberUseCase;
import com.dotran.oms.store.application.usecase.member.ListMembersUseCase;
import com.dotran.oms.store.application.usecase.member.RemoveMemberUseCase;
import com.dotran.oms.store.common.id.MerchantMemberId;
import com.dotran.oms.store.domain.exception.MemberAccessNotFoundException;
import com.dotran.oms.store.domain.exception.MemberBusyException;
import com.dotran.oms.store.domain.exception.MemberConflictException;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.JwtRequestPostProcessor;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.head;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The member list, edit and remove endpoints (stores A3) through the security chains and the error handlers (services
 * mocked): every path needs a token even in OPTIONAL mode (regression: the members path was missing from
 * {@code authenticated-paths}); the error codes and bodies. The policy itself is the service test's and Postgres's.
 */
@WebMvcTest(controllers = MerchantMemberController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Member management endpoints: security slice")
class MemberManagementSliceTest {

    private static final UUID M = UUID.fromString("00000000-0000-0000-0000-00000000a001");
    private static final UUID MEMBER = UUID.fromString("00000000-0000-0000-0000-0000000002b1");
    private static final UUID Q1 = UUID.fromString("00000000-0000-0000-0000-0000000000b1");

    @Autowired private MockMvc mvc;
    @MockBean private ListMembersUseCase list;
    @MockBean private EditMemberUseCase edit;
    @MockBean private RemoveMemberUseCase remove;

    private static JwtRequestPostProcessor user() {
        return jwt().jwt(j -> j.subject("kc-lan").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
    }

    private static String body(String role, String stores, String version) {
        return "{\"role\":" + role + ",\"storeIds\":" + stores + ",\"version\":" + version + "}";
    }

    @Test
    @DisplayName("no token → 401 on …/members, PUT …/members/{id} and …/remove, also HEAD (OPTIONAL mode); no use case runs")
    void tokenRequired() throws Exception {
        mvc.perform(get("/v1/store/merchants/{m}/members", M)).andExpect(status().isUnauthorized())
                .andExpect(header().string("WWW-Authenticate", "Bearer"))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(head("/v1/store/merchants/{m}/members", M)).andExpect(status().isUnauthorized());
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).contentType(MediaType.APPLICATION_JSON)
                .content(body("\"STAFF\"", "[]", "1"))).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/store/merchants/{m}/members/{id}/remove", M, MEMBER))
                .andExpect(status().isUnauthorized());
        verify(list, never()).list(any(), any(), any(), anyInt());
        verify(edit, never()).edit(any());
        verify(remove, never()).remove(any(), any(), any());
    }

    @Test
    @DisplayName("list: a page as JSON with userId, storeIds, status, version; bad pageSize or cursor → 400")
    void listing() throws Exception {
        when(list.list(any(), any(), any(), anyInt())).thenReturn(new PageDto<>(List.of(
                new MemberDto(MEMBER, "kc-hoa", "STAFF", List.of(Q1), "ACTIVE", 3)), null));
        mvc.perform(get("/v1/store/merchants/{m}/members", M).with(user())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].memberId").value(MEMBER.toString()))
                .andExpect(jsonPath("$.items[0].userId").value("kc-hoa"))
                .andExpect(jsonPath("$.items[0].storeIds[0]").value(Q1.toString()))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"))
                .andExpect(jsonPath("$.items[0].version").value(3))
                .andExpect(jsonPath("$.nextAfter").doesNotExist());
        verify(list).list(eq(MerchantId.of(M)), eq(UserId.of("kc-lan")), any(), eq(20));
        mvc.perform(get("/v1/store/merchants/{m}/members", M).with(user()).param("pageSize", "51"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/v1/store/merchants/{m}/members", M).with(user()).param("after", "not-a-cursor"))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("edit: 200 member; the command carries the raw body, the path ids and the token's user")
    void editing() throws Exception {
        when(edit.edit(any())).thenReturn(new MemberDto(MEMBER, "kc-hoa", "MANAGER", List.of(Q1), "ACTIVE", 4));
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).with(user())
                        .contentType(MediaType.APPLICATION_JSON).content(body("\"MANAGER\"", "[\"" + Q1 + "\"]", "3")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("MANAGER"))
                .andExpect(jsonPath("$.version").value(4));
        ArgumentCaptor<EditMemberCmd> cmd = ArgumentCaptor.forClass(EditMemberCmd.class);
        verify(edit).edit(cmd.capture());
        assertThat(cmd.getValue()).isEqualTo(new EditMemberCmd(MerchantId.of(M), MerchantMemberId.of(MEMBER),
                "MANAGER", List.of(Q1), 3L, UserId.of("kc-lan")));
    }

    @Test
    @DisplayName("edit 400s: malformed member id or JSON; a version that is not a JSON integer (1.9, \"3\", true, 1e2); the service's shape errors keep 400")
    void editBadRequests() throws Exception {
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, "nope").with(user())
                .contentType(MediaType.APPLICATION_JSON).content(body("\"STAFF\"", "[]", "1")))
                .andExpect(status().isBadRequest());
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).with(user())
                .contentType(MediaType.APPLICATION_JSON).content("{\"role\":")).andExpect(status().isBadRequest());
        for (String version : new String[]{"1.9", "\"3\"", "true", "1e2"}) {
            mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).with(user())
                            .contentType(MediaType.APPLICATION_JSON).content(body("\"STAFF\"", "[]", version)))
                    .andExpect(status().isBadRequest());
        }
        verify(edit, never()).edit(any());
        when(edit.edit(any())).thenThrow(new ValidationException("role must be MANAGER or STAFF"));
        mvc.perform(put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).with(user())
                        .contentType(MediaType.APPLICATION_JSON).content(body("\"OWNER\"", "[]", "null")))
                .andExpect(status().isBadRequest());
    }

    @Test
    @DisplayName("edit errors: 403 FORBIDDEN, 404 Member not found, 409 MEMBER_CHANGED, 503 MEMBER_BUSY + Retry-After")
    void editErrors() throws Exception {
        when(edit.edit(any()))
                .thenThrow(new ForbiddenException())
                .thenThrow(new MemberAccessNotFoundException("Member not found"))
                .thenThrow(MemberConflictException.memberChanged())
                .thenThrow(new MemberBusyException(new RuntimeException("x")));
        var call = put("/v1/store/merchants/{m}/members/{id}", M, MEMBER).with(user())
                .contentType(MediaType.APPLICATION_JSON).content(body("\"STAFF\"", "[]", "1"));
        mvc.perform(call).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(call).andExpect(status().isNotFound()).andExpect(jsonPath("$.error").value("Member not found"));
        mvc.perform(call).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("MEMBER_CHANGED"));
        mvc.perform(call).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("MEMBER_BUSY"));
    }

    @Test
    @DisplayName("remove: 200 REMOVED with its version; malformed id 400; 404 and 503 bodies")
    void removing() throws Exception {
        when(remove.remove(any(), any(), any()))
                .thenReturn(new RemovedMemberDto(MEMBER, "REMOVED", 5))
                .thenThrow(new MemberAccessNotFoundException("Member not found"))
                .thenThrow(new MemberBusyException(new RuntimeException("x")));
        var call = post("/v1/store/merchants/{m}/members/{id}/remove", M, MEMBER).with(user());
        mvc.perform(call).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REMOVED"))
                .andExpect(jsonPath("$.version").value(5));
        verify(remove).remove(MerchantId.of(M), MerchantMemberId.of(MEMBER), UserId.of("kc-lan"));
        mvc.perform(call).andExpect(status().isNotFound());
        mvc.perform(call).andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.code").value("MEMBER_BUSY"));
        mvc.perform(post("/v1/store/merchants/{m}/members/{id}/remove", M, "nope").with(user()))
                .andExpect(status().isBadRequest());
    }
}
