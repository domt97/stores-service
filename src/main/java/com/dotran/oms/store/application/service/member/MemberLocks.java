package com.dotran.oms.store.application.service.member;

import com.dotran.oms.store.common.id.MerchantMemberId;
import lombok.experimental.UtilityClass;

import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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

    /** How a member row is locked: an acting member or a creator is read, a target is written. */
    public enum Mode {
        /** {@code FOR SHARE}. */
        SHARE,
        /** {@code FOR NO KEY UPDATE}: the stronger one. */
        NO_KEY_UPDATE
    }

    /** One row to lock, in this mode. */
    public record Lock(MerchantMemberId id, Mode mode) {
    }

    /**
     * The rows to lock, in lock order, one entry per row: a row named twice gets the stronger mode (taking FOR SHARE and
     * then upgrading the same row would let two transactions deadlock). Null ids (absent members) are left out.
     */
    public static List<Lock> plan(Map<MerchantMemberId, Mode> wanted) {
        Map<MerchantMemberId, Mode> merged = new HashMap<>();
        wanted.forEach((id, mode) -> {
            if (id != null) {
                merged.merge(id, mode, (a, b) -> a == Mode.NO_KEY_UPDATE || b == Mode.NO_KEY_UPDATE
                        ? Mode.NO_KEY_UPDATE : Mode.SHARE);
            }
        });
        return merged.entrySet().stream().sorted(Map.Entry.comparingByKey(ORDER))
                .map(e -> new Lock(e.getKey(), e.getValue())).toList();
    }

    /** Distinct ids in lock order; nulls (an absent member) are left out. */
    public static List<MerchantMemberId> order(Collection<MerchantMemberId> ids) {
        return ids.stream().filter(Objects::nonNull).distinct().sorted(ORDER).toList();
    }
}
