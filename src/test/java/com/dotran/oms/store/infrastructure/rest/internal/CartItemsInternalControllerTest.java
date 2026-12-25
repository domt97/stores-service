package com.dotran.oms.store.infrastructure.rest.internal;

import com.dotran.oms.core.domain.id.MerchantId;
import com.dotran.oms.core.domain.id.StoreId;
import com.dotran.oms.store.application.command.cartitems.GetCartItemsCmd;
import com.dotran.oms.store.application.dto.cartitems.CartItemRow;
import com.dotran.oms.store.application.dto.cartitems.CartItemsDto;
import com.dotran.oms.store.domain.enums.MerchantStatus;
import com.dotran.oms.store.domain.enums.OpenReason;
import com.dotran.oms.store.domain.enums.ProductSkuStatus;
import com.dotran.oms.store.domain.enums.ProductStatus;
import com.dotran.oms.store.domain.enums.StoreStatus;
import com.dotran.oms.store.domain.valueobject.OpenStatus;
import com.dotran.oms.store.infrastructure.rest.dto.request.CartItemsRequest;
import com.dotran.oms.store.infrastructure.rest.mapper.CartItemsRestMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import io.swagger.v3.oas.annotations.Hidden;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("CartItemsInternalController")
class CartItemsInternalControllerTest {

    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).build();

    @Test
    @DisplayName("the request becomes the command; the answer is the contract's JSON; an unreadable schedule is counted")
    void delegatesAndMaps() throws Exception {
        UUID merchant = UUID.randomUUID();
        UUID open = UUID.randomUUID();
        UUID unreadable = UUID.randomUUID();
        UUID missing = UUID.randomUUID();
        UUID product = UUID.randomUUID();
        AtomicReference<GetCartItemsCmd> cmd = new AtomicReference<>();
        MeterRegistry registry = new SimpleMeterRegistry();
        CartItemsDto dto = new CartItemsDto(Instant.parse("2026-12-25T03:00:00Z"), List.of(
                new CartItemsDto.StoreItems(merchant, open, true, "Tea", StoreStatus.ACTIVE, MerchantStatus.ACTIVE, "VND",
                        new OpenStatus(true, EnumSet.noneOf(OpenReason.class), List.of()),
                        List.of(CartItemsDto.Item.of(new CartItemRow(open, "TEA-L", product, "Green tea", "L",
                                "https://img.test/t.jpg", new BigDecimal("35000.00"), "VND", ProductSkuStatus.ACTIVE,
                                ProductStatus.ACTIVE)))),
                new CartItemsDto.StoreItems(merchant, unreadable, true, "Cake", StoreStatus.INACTIVE, MerchantStatus.ACTIVE,
                        "VND", new OpenStatus(false, EnumSet.of(OpenReason.INVALID_SCHEDULE, OpenReason.STORE_NOT_ACTIVE),
                        List.of()), List.of()),
                CartItemsDto.StoreItems.notFound(merchant, missing, List.of(CartItemsDto.Item.notFound("X")))));
        var controller = new CartItemsInternalController(c -> {
            cmd.set(c);
            return dto;
        }, new CartItemsRestMapper(), new StaticListableBeanFactory(Map.of("registry", registry))
                .getBeanProvider(MeterRegistry.class));
        assertThat(registry.get("store.schedule.unreadable").counter().count()).as("0 from the start").isZero();
        assertThat(registry.get("store.cart_items.refused").counter().count()).isZero();

        var response = controller.cartItems(new CartItemsRequest(List.of(
                new CartItemsRequest.StoreItems(merchant, open, List.of("TEA-L")))));

        assertThat(cmd.get()).isEqualTo(new GetCartItemsCmd(List.of(
                new GetCartItemsCmd.StoreItems(MerchantId.of(merchant), StoreId.of(open), List.of("TEA-L")))));
        assertThat(registry.get("store.schedule.unreadable").counter().count()).isEqualTo(1);
        JsonNode expected = json.readTree("""
                {"now": "2026-12-25T03:00:00Z", "stores": [
                  {"merchantId": "%1$s", "storeId": "%2$s", "found": true, "name": "Tea", "status": "ACTIVE",
                   "merchantStatus": "ACTIVE", "currency": "VND", "open": true, "reasons": [], "skus": [
                     {"sku": "TEA-L", "found": true, "productId": "%5$s", "productName": "Green tea", "skuName": "L",
                      "thumbnailUrl": "https://img.test/t.jpg", "price": 35000.00, "currency": "VND", "status": "ACTIVE",
                      "productStatus": "ACTIVE"}]},
                  {"merchantId": "%1$s", "storeId": "%3$s", "found": true, "name": "Cake", "status": "INACTIVE",
                   "merchantStatus": "ACTIVE", "currency": "VND", "open": false,
                   "reasons": ["STORE_NOT_ACTIVE", "INVALID_SCHEDULE"], "skus": []},
                  {"merchantId": "%1$s", "storeId": "%4$s", "found": false, "name": null, "status": null,
                   "merchantStatus": null, "currency": null, "open": null, "reasons": [], "skus": [
                     {"sku": "X", "found": false, "productId": null, "productName": null, "skuName": null,
                      "thumbnailUrl": null, "price": null, "currency": null, "status": null, "productStatus": null}]}]}
                """.formatted(merchant, open, unreadable, missing, product));
        assertThat(json.readTree(json.writeValueAsString(response))).isEqualTo(expected);
    }

    @Test
    @DisplayName("not in the public OpenAPI")
    void hidden() {
        assertThat(CartItemsInternalController.class.isAnnotationPresent(Hidden.class)).isTrue();
    }
}
