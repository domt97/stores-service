package com.dotran.oms.store.infrastructure.rest.internal;

import com.dotran.oms.core.annotation.WebAdapter;
import com.dotran.oms.store.application.usecase.cartitems.GetCartItemsUseCase;
import com.dotran.oms.store.infrastructure.metrics.InternalReadMetrics;
import com.dotran.oms.store.infrastructure.rest.dto.request.CartItemsRequest;
import com.dotran.oms.store.infrastructure.rest.dto.response.CartItemsResponse;
import com.dotran.oms.store.infrastructure.rest.mapper.CartItemsRestMapper;
import io.micrometer.core.instrument.MeterRegistry;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Internal endpoint for cart-service (ADR 0011): not in the public OpenAPI, not routed by oms-gateway. The caller needs a
 * service token of a client named for this path in {@code app.security.internal-access}. {@code POST} because of the
 * list; read-only.
 * Answers: 200, also when a store or a code is not found; 400 (the request's limits, {@link CartItemsRequest}); 401 (no
 * valid service token); 403 (a client that is not named); 503 {@code CART_ITEMS_BUSY} + {@code Retry-After} (too many cart
 * reads at once) or {@code AUTH_UNAVAILABLE} (no signing key loaded).
 */
@Hidden
@WebAdapter
@RestController
@RequestMapping("/internal/v1/store")
public class CartItemsInternalController {

    private final GetCartItemsUseCase getCartItemsUseCase;
    private final CartItemsRestMapper cartItemsRestMapper;
    private final InternalReadMetrics metrics;

    public CartItemsInternalController(GetCartItemsUseCase getCartItemsUseCase, CartItemsRestMapper cartItemsRestMapper,
                                       ObjectProvider<MeterRegistry> registries) {
        this.getCartItemsUseCase = getCartItemsUseCase;
        this.cartItemsRestMapper = cartItemsRestMapper;
        this.metrics = new InternalReadMetrics(registries);
    }

    @PostMapping("/cart-items")
    public CartItemsResponse cartItems(@RequestBody @Valid CartItemsRequest request) {
        CartItemsResponse response = cartItemsRestMapper.toResponse(
                getCartItemsUseCase.get(cartItemsRestMapper.toCmd(request)));
        response.stores().forEach(s -> metrics.answered(s.reasons()));
        return response;
    }
}
