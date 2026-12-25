package com.dotran.oms.store.infrastructure.rest.internal;

import com.dotran.oms.core.exception.NotFoundException;
import com.dotran.oms.core.logging.MdcProperties;
import com.dotran.oms.core.rest.logging.RequestLoggingProperties;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.application.service.cartitems.CartItemsBusyException;
import com.dotran.oms.store.application.service.orderquote.OrderQuoteBusyException;
import com.dotran.oms.store.application.usecase.cartitems.GetCartItemsUseCase;
import com.dotran.oms.store.application.usecase.orderquote.GetOrderQuoteUseCase;
import com.dotran.oms.store.infrastructure.rest.mapper.CartItemsRestMapper;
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

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Who may call {@code /internal}, with the committed settings. "Passes" is the use case's 404, so the request got through
 * the chain. {@code jwt()} bypasses the decoder: that a token with another audience is a 401 is oms-core's test.
 */
@WebMvcTest(controllers = {OrderQuoteInternalController.class, CartItemsInternalController.class}, properties = {
        "oms.security.issuer-uri=http://idp.test/realms/oms",
        "oms.security.jwk-set-uri=http://idp.test/realms/oms/certs"
})
@Import({SecurityConfig.class, OrderQuoteRestMapper.class, CartItemsRestMapper.class, MdcProperties.class, RequestLoggingProperties.class})
@DisplayName("/internal: security slice")
class InternalAccessSliceTest {

    @Autowired private MockMvc mvc;
    @MockBean private GetOrderQuoteUseCase quote;
    @MockBean private GetCartItemsUseCase cartItems;

    @BeforeEach
    void unknownMerchant() {
        when(quote.get(any())).thenThrow(new NotFoundException("Merchant not found"));
        when(cartItems.get(any())).thenReturn(new CartItemsDto(Instant.parse("2026-12-25T03:00:00Z"), List.of()));
    }

    private static MockHttpServletRequestBuilder cartItems(String body) {
        return post("/internal/v1/store/cart-items").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder cartItems() {
        return cartItems("{\"stores\": [" + store(UUID.randomUUID().toString(), 1) + "]}");
    }

    private static String store(String storeId, int codes) {
        return "{\"merchantId\": \"" + UUID.randomUUID() + "\", \"storeId\": \"" + storeId + "\", \"skus\": ["
                + IntStream.range(0, codes).mapToObj(i -> "\"S" + i + "\"").collect(Collectors.joining(",")) + "]}";
    }

    private static String stores(int count, int codesEach) {
        return "{\"stores\": [" + IntStream.range(0, count).mapToObj(i -> store(UUID.randomUUID().toString(), codesEach))
                .collect(Collectors.joining(",")) + "]}";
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
    @DisplayName("order-quote: order-service and ops pass; cart-items: cart-service passes")
    void namedClients() throws Exception {
        for (String client : List.of("order-service", "ops")) {
            mvc.perform(orderQuote().with(token(client))).andExpect(status().isNotFound());
        }
        mvc.perform(cartItems().with(token("cart-service"))).andExpect(status().isOk());
    }

    @Test
    @DisplayName("no token or a malformed one 401, nothing read")
    void withoutToken() throws Exception {
        mvc.perform(orderQuote()).andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        mvc.perform(orderQuote().header("Authorization", "Bearer garbage")).andExpect(status().isUnauthorized());
        mvc.perform(cartItems()).andExpect(status().isUnauthorized());
        verifyNoInteractions(quote, cartItems);
    }

    @Test
    @DisplayName("another client, a different case or no azp: 403 FORBIDDEN, nothing read")
    void otherClients() throws Exception {
        for (String client : new String[]{"cart-service", "oms-gateway", "inventory-service", "ORDER-SERVICE", "", null}) {
            mvc.perform(orderQuote().with(token(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        for (String client : new String[]{"order-service", "ops", "oms-gateway", "", null}) {
            mvc.perform(cartItems().with(token(client))).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        verifyNoInteractions(quote, cartItems);
    }

    @Test
    @DisplayName("a path or method without an entry: 403 for every client, 401 without a token")
    void unnamedPath() throws Exception {
        for (String client : List.of("order-service", "ops", "cart-service")) {
            for (MockHttpServletRequestBuilder unnamed : List.of(get("/internal/v1/store/cart-items"),
                    post("/internal/v1/store/cart-items/x"), post("/internal/v1/store/other"), post("/internal/x"))) {
                mvc.perform(unnamed.with(token(client))).andExpect(status().isForbidden());
            }
        }
        mvc.perform(post("/internal/v1/store/other")).andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("cart-items: 10 stores and 100 codes pass, null and unknown codes too")
    void cartItemsLimits() throws Exception {
        for (String body : List.of(stores(10, 10), stores(1, 100), "{\"stores\": [{\"merchantId\": \"" + UUID.randomUUID()
                + "\", \"storeId\": \"" + UUID.randomUUID() + "\", \"skus\": [null, \"\"]}]}")) {
            mvc.perform(cartItems(body).with(token("cart-service"))).andExpect(status().isOk());
        }
    }

    @Test
    @DisplayName("cart-items: anything outside the limits is a 400, nothing read; the limits across stores name the property")
    void cartItemsRefused() throws Exception {
        String id = UUID.randomUUID().toString();
        for (String body : List.of("{}", "{\"stores\": null}", "{\"stores\": []}", "{\"stores\": [null]}", stores(11, 1),
                stores(1, 0), "{\"stores\": [{\"storeId\": \"" + id + "\", \"skus\": [\"A\"]}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"skus\": [\"A\"]}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"storeId\": \"" + id + "\"}]}",
                "{\"stores\": [{\"merchantId\": \"" + id + "\", \"storeId\": \"x\", \"skus\": [\"A\"]}]}", "not json")) {
            mvc.perform(cartItems(body).with(token("cart-service"))).andExpect(status().isBadRequest());
        }
        for (String body : List.of(stores(1, 101), stores(2, 51), "{\"stores\": [" + store(id, 1) + "," + store(id, 1) + "]}")) {
            mvc.perform(cartItems(body).with(token("cart-service"))).andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.errors[0]").value("stores: each store once, at most 100 SKU codes in all"));
        }
        verifyNoInteractions(cartItems);
    }

    @Test
    @DisplayName("cart-items without a free permit: 503 CART_ITEMS_BUSY with Retry-After")
    void busy() throws Exception {
        when(cartItems.get(any())).thenThrow(new CartItemsBusyException());
        mvc.perform(cartItems().with(token("cart-service"))).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("CART_ITEMS_BUSY"));
    }

    @Test
    @DisplayName("order-quote without a free permit: 503 ORDER_QUOTE_BUSY with Retry-After")
    void quoteBusy() throws Exception {
        doThrow(new OrderQuoteBusyException()).when(quote).get(any());
        mvc.perform(orderQuote().with(token("order-service"))).andExpect(status().isServiceUnavailable())
                .andExpect(header().string("Retry-After", "1")).andExpect(jsonPath("$.code").value("ORDER_QUOTE_BUSY"));
    }

    @Nested
    // every mistake ENFORCE refuses to start with: the former setting, a wrong path, a blank client
    @TestPropertySource(properties = {"oms.security.internal-mode=OPEN", "app.security.internal-clients=order-service",
            "app.security.internal-access[0].path=nonsense", "app.security.internal-access[0].clients="})
    @DisplayName("the emergency switch, internal-mode OPEN, with broken lists")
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
