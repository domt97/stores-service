package com.dotran.oms.store.infrastructure.rest.api;

import com.dotran.oms.core.domain.id.UserId;
import com.dotran.oms.core.exception.ForbiddenException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.store.application.command.invitation.CreateInvitationCmd;
import com.dotran.oms.store.application.dto.invitation.CreatedInvitationDto;
import com.dotran.oms.store.application.dto.member.PageDto;
import com.dotran.oms.store.application.usecase.invitation.CreateInvitationUseCase;
import com.dotran.oms.store.application.usecase.invitation.ListInvitationsUseCase;
import com.dotran.oms.store.application.usecase.invitation.RevokeInvitationUseCase;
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

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The invitation endpoints through the security chains and the error handlers (services mocked): every path needs a
 * token even in OPTIONAL mode; the error codes and bodies. That STAFF and strangers never lock an invitation is proven in
 * the service test and against Postgres, not here.
 */
@WebMvcTest(controllers = {InvitationController.class, InvitationAcceptController.class}, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("Invitation endpoints: security slice")
class InvitationSecuritySliceTest {

    private static final UUID M = UUID.fromString("00000000-0000-0000-0000-00000000a001");
    private static final UUID I = UUID.fromString("00000000-0000-0000-0000-0000000001a1");
    private static final String CODE = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA";

    @Autowired private MockMvc mvc;
    @MockBean private CreateInvitationUseCase create;
    @MockBean private ListInvitationsUseCase list;
    @MockBean private RevokeInvitationUseCase revoke;
    @MockBean private com.dotran.oms.store.application.usecase.invitation.AcceptInvitationUseCase accept;

    private static JwtRequestPostProcessor user() {
        return jwt().jwt(j -> j.subject("kc-lan").audience(List.of("oms-api")).claim("azp", "oms-gateway"));
    }

    private static String body(String role, String stores) {
        return "{\"role\":\"" + role + "\",\"storeIds\":" + stores + "}";
    }

    @Test
    @DisplayName("no token → 401 on …/invitations itself and on its sub-paths (OPTIONAL mode)")
    void tokenRequired() throws Exception {
        mvc.perform(post("/v1/store/merchants/{m}/invitations", M).contentType(MediaType.APPLICATION_JSON)
                .content(body("STAFF", "[]"))).andExpect(status().isUnauthorized());
        mvc.perform(get("/v1/store/merchants/{m}/invitations", M)).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/store/merchants/{m}/invitations/{i}/revoke", M, I)).andExpect(status().isUnauthorized());
        mvc.perform(post("/v1/store/invitations/accept").contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + CODE + "\"}")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("accept: 200 with the membership (never the code); 409 codes; the command carries the token's user")
    void accepting() throws Exception {
        UUID member = UUID.randomUUID();
        when(accept.accept(any())).thenReturn(new com.dotran.oms.store.application.dto.invitation.AcceptedInvitationDto(
                member, M, "STAFF", List.of()))
                .thenThrow(MemberConflictException.invitationInvalid())
                .thenThrow(MemberConflictException.alreadyMember());
        var call = post("/v1/store/invitations/accept").with(user()).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + CODE + "\"}");

        var ok = mvc.perform(call).andExpect(status().isOk()).andExpect(jsonPath("$.memberId").value(member.toString()))
                .andReturn();
        assertThat(ok.getResponse().getContentAsString()).doesNotContain(CODE);
        mvc.perform(call).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INVITATION_INVALID"));
        mvc.perform(call).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_MEMBER"));
        ArgumentCaptor<com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd> cmd =
                ArgumentCaptor.forClass(com.dotran.oms.store.application.command.invitation.AcceptInvitationCmd.class);
        verify(accept, org.mockito.Mockito.times(3)).accept(cmd.capture());
        assertThat(cmd.getValue().user()).isEqualTo(UserId.of("kc-lan"));
        assertThat(cmd.getValue().code()).isEqualTo(CODE);
    }

    @Test
    @DisplayName("create: 201 with the code once and no-store; the command carries the token's user")
    void created() throws Exception {
        when(create.create(any())).thenReturn(new CreatedInvitationDto(I, CODE, Instant.parse("2026-12-20T09:00:00Z")));

        mvc.perform(post("/v1/store/merchants/{m}/invitations", M).with(user()).contentType(MediaType.APPLICATION_JSON)
                        .content(body("STAFF", "[\"" + UUID.randomUUID() + "\"]")))
                .andExpect(status().isCreated())
                .andExpect(header().string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                .andExpect(jsonPath("$.code").value(CODE))
                .andExpect(jsonPath("$.invitationId").value(I.toString()));
        ArgumentCaptor<CreateInvitationCmd> cmd = ArgumentCaptor.forClass(CreateInvitationCmd.class);
        verify(create).create(cmd.capture());
        assertThat(cmd.getValue().actor()).isEqualTo(UserId.of("kc-lan"));
        assertThat(cmd.getValue().role()).isEqualTo("STAFF");
    }

    @Test
    @DisplayName("errors keep their status and code: 403, 404 (INFO), 409 INVITATION_USED, 503 MEMBER_BUSY")
    void errors() throws Exception {
        when(revoke.revoke(any(), any(), any()))
                .thenThrow(new ForbiddenException())
                .thenThrow(new MemberAccessNotFoundException("Invitation not found"))
                .thenThrow(MemberConflictException.invitationUsed())
                .thenThrow(new MemberBusyException(new RuntimeException("x")));
        var revokeCall = post("/v1/store/merchants/{m}/invitations/{i}/revoke", M, I).with(user());

        mvc.perform(revokeCall).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mvc.perform(revokeCall).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("Invitation not found"));
        mvc.perform(revokeCall).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INVITATION_USED"));
        mvc.perform(revokeCall).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("MEMBER_BUSY"));
    }

    @Test
    @DisplayName("list: one page as JSON; a bad pageSize is a 400")
    void listing() throws Exception {
        when(list.list(any(), any(), any(), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(new PageDto<>(List.of(), null));
        mvc.perform(get("/v1/store/merchants/{m}/invitations", M).with(user())).andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty());
        mvc.perform(get("/v1/store/merchants/{m}/invitations", M).with(user()).param("pageSize", "51"))
                .andExpect(status().isBadRequest());
    }
}
