package com.dotran.oms.store.infrastructure.rest.dto.request;

import jakarta.validation.Constraint;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;
import jakarta.validation.Payload;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What must hold across the stores of a cart (BR-CRT-07): each store once, at most {@link CartItemsRequest#MAX_SKUS} codes in
 * all, counted as sent. On the property, so the answer names it. It runs in the same pass as the other constraints, which
 * report null lists, entries and ids: here they are skipped.
 */
@Target(ElementType.FIELD)
@Retention(RetentionPolicy.RUNTIME)
@Constraint(validatedBy = CartStores.Validator.class)
@interface CartStores {

    String message() default "each store once, at most " + CartItemsRequest.MAX_SKUS + " SKU codes in all";

    Class<?>[] groups() default {};

    Class<? extends Payload>[] payload() default {};

    class Validator implements ConstraintValidator<CartStores, List<CartItemsRequest.StoreItems>> {

        @Override
        public boolean isValid(List<CartItemsRequest.StoreItems> stores, ConstraintValidatorContext context) {
            if (stores == null) {
                return true;
            }
            Set<UUID> seen = new HashSet<>();
            int codes = 0;
            for (CartItemsRequest.StoreItems store : stores) {
                if (store == null) {
                    continue;
                }
                if (store.getStoreId() != null && !seen.add(store.getStoreId())) {
                    return false;
                }
                codes += store.getSkus() == null ? 0 : store.getSkus().size();
            }
            return codes <= CartItemsRequest.MAX_SKUS;
        }
    }
}
