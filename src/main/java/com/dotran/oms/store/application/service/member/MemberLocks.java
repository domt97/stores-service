package com.dotran.oms.store.application.service.member;

import com.dotran.oms.store.common.id.MerchantMemberId;
import lombok.experimental.UtilityClass;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * The one order in which member rows are locked (C-L2): ascending lowercase UUID string, which is Postgres's uuid
 * order ({@code UUID.compareTo} is not: it compares signed longs). One statement per row; a row named twice is locked
 * once. Every transaction that locks more than one member row uses this order, so two of them never wait on each other
 * in a cycle.
 */
@UtilityClass
public class MemberLocks {

    public static final Comparator<MerchantMemberId> ORDER = Comparator.comparing(id -> id.getValue().toString());

    /** Distinct ids in lock order; nulls (an absent member) are left out. */
    public static List<MerchantMemberId> order(Collection<MerchantMemberId> ids) {
        return ids.stream().filter(Objects::nonNull).distinct().sorted(ORDER).toList();
    }
}
