package com.dotran.oms.store.infrastructure.rest.internal;

import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.store.application.usecase.orderquote.GetOrderQuoteUseCase;
import com.dotran.oms.store.infrastructure.rest.mapper.OrderQuoteRestMapper;
import com.dotran.oms.store.infrastructure.security.SecurityConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who may call {@code /internal}, with the committed settings. "Passes" is the use case's 404, so the request got through
 * the chain. {@code jwt()} bypasses the decoder: that a token with another audience is a 401 is oms-core's test.
 */
@WebMvcTest(controllers = OrderQuoteInternalController.class, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, OrderQuoteRestMapper.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("/internal: security slice")
class InternalAccessSliceTest {

    @Autowired private MockMvc mvc;
    @MockBean private GetOrderQuoteUseCase quote;

    @BeforeEach
    void unknownMerchant() {
        when(quote.get(any())).thenThrow(new NotFoundException("Merchant not found"));
    }

    private static MockHttpServletRequestBuilder orderQuote() {
        return post("/internal/v1/store/merchants/{m}/stores/{s}/order-quote", UUID.randomUUID(), UUID.randomUUID())
                .contentType(MediaType.APPLICATION_JSON).content("{\"skus\": []}");
    }

    private static RequestPostProcessor token(String client) {
        return jwt().jwt(j -> {
            j.subject("service-account").audience(List.of("oms-internal"));
            if (client != null) {
                j.claim("azp", client);
            }
        });
    }

    @Test
    @DisplayName("order-service and ops pass")
    void namedClients() throws Exception {
        for (String client : List.of("order-service", "ops")) {
            mvc.perform(orderQuote().with(token(client))).andExpect(status().isNotFound());
        }
    }

    @Test
    @DisplayName("no token or a malformed one 401, nothing read")
    void withoutToken() throws Exception {
        mvc.perform(orderQuote()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(orderQuote().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        verifyNoInteractions(quote);
    }

    @Test
    @DisplayName("another client, a different case or no azp: 403 FORBIDDEN, nothing read")
    void otherClients() throws Exception {
        for (String client : new String[]{"oms-gateway", "inventory-service", "ORDER-SERVICE", "", null}) {
            mvc.perform(orderQuote().with(token(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        verifyNoInteractions(quote);
    }

    @Nested
    @TestPropertySource(properties = {"oms.security.internal-mode=OPEN", "app.security.internal-clients="})
    @DisplayName("the emergency switch, internal-mode OPEN")
    class Open {

        /** This class's own context: the outer fields belong to the one with the committed settings. */
        @Autowired private MockMvc openMvc;
        @Autowired private GetOrderQuoteUseCase openQuote;

        @Test
        @DisplayName("no token and any client pass, whatever the list says; a malformed token is still 401")
        void open() throws Exception {
            when(openQuote.get(any())).thenThrow(new NotFoundException("Merchant not found"));
            openMvc.perform(orderQuote()).andExpect(status().isNotFound());
            openMvc.perform(orderQuote().with(token("inventory-service"))).andExpect(status().isNotFound());
            openMvc.perform(orderQuote().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        }
    }
}
