package com.tranche.bakery.order;

import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Central delivery-scheduling rules shared by the date picker (presentation)
 * and the save action (enforcement).
 *
 * Rules:
 *  - No delivery on the configured closed days (bakery.delivery.closed-days; none = open every day).
 *  - Bagels need 48h notice (18h cold fermentation) and plum cakes rest 24h after baking
 *    -> one extra lead day for any cart containing them.
 *  - Focaccia and sweet rolls are weekend-only (Friday, Saturday, Sunday).
 *  - Daily capacity, two pools: oven bakes (yeasted, default 15 items) and quick bakes
 *    (menu items flagged quickBake, default 30). A cart must fit both pools; the website
 *    offers a day while either pool has room.
 */
@Component
@RequiredArgsConstructor
public class DeliveryRules {

    private final OrderItemRepository orderItemRepository;

    @Value("${bakery.order.cutoff-hour}")
    private int cutoffHour;

    @Value("${bakery.order.daily-capacity:15}")
    private int dailyCapacity;

    @Value("${bakery.order.quick-capacity:30}")
    private int quickCapacity;

    private final Set<DayOfWeek> closedDays = EnumSet.noneOf(DayOfWeek.class);

    @Value("${bakery.delivery.closed-days:}")
    void setClosedDays(String days) {
        closedDays.clear();
        for (String day : days.split(",")) {
            if (!day.isBlank()) closedDays.add(DayOfWeek.valueOf(day.trim().toUpperCase(Locale.ROOT)));
        }
    }

    /** Orders in these statuses reserve capacity for their delivery date. */
    private static final Set<OrderStatus> CAPACITY_STATUSES = Set.of(
            OrderStatus.PENDING_CONFIRMATION,
            OrderStatus.PENDING_PAYMENT_SCREENSHOT,
            OrderStatus.PAYMENT_SCREENSHOT_RECEIVED,
            OrderStatus.PAYMENT_SCREENSHOT_VERIFIED,
            OrderStatus.PAYMENT_REVIEW_REQUIRED,
            OrderStatus.CONFIRMED,
            OrderStatus.IN_BAKING,
            OrderStatus.OUT_FOR_DELIVERY);

    /** Statuses that reserve a baking slot (daily capacity check). */
    public static Set<OrderStatus> capacityStatuses() {
        return CAPACITY_STATUSES;
    }

    /**
     * Confirmed (paid) demand basis for the dynamic batch discount. Only orders that
     * are actually paid/confirmed count toward reaching a band threshold, so unpaid
     * pending carts never establish a batch for other customers.
     */
    private static final Set<OrderStatus> BATCH_DEMAND_STATUSES = Set.of(
            OrderStatus.CONFIRMED,
            OrderStatus.IN_BAKING,
            OrderStatus.OUT_FOR_DELIVERY);

    /** Confirmed/paid statuses that count toward batch-discount demand. */
    public static Set<OrderStatus> batchDemandStatuses() {
        return BATCH_DEMAND_STATUSES;
    }

    /** itemCount is every item in the cart; quickCount is the part of it that uses the quick cap. */
    public record CartFlags(boolean needsExtraDay, boolean hasWeekendOnly, int itemCount, boolean friendsAndFamily,
                            int quickCount) {
        public CartFlags(boolean needsExtraDay, boolean hasWeekendOnly, int itemCount, boolean friendsAndFamily) {
            this(needsExtraDay, hasWeekendOnly, itemCount, friendsAndFamily, 0);
        }
    }

    /** Bagels (cold ferment) and plum cakes (rested 24 h after baking) need one extra day of notice. */
    private static boolean needsExtraDay(String lowerName) {
        return lowerName.contains("bagel") || lowerName.contains("plum cake");
    }

    /** Focaccia and the sweet rolls (cinnamon, babka, cardamom) deliver on weekends only; the Christmas babka loaf does not. */
    private static boolean isWeekendOnly(String lowerName) {
        return lowerName.contains("focaccia")
                || lowerName.contains("cinnamon")
                || (lowerName.contains("babka") && !lowerName.contains("babka loaf"))
                || lowerName.contains("cardamom");
    }

    /** Inspect an order's items to determine flags and total quantity. */
    public CartFlags flagsForOrder(Long orderId, boolean friendsAndFamily) {
        boolean extraDay = false;
        boolean hasWeekendOnly = false;
        int itemCount = 0;
        int quickCount = 0;
        if (orderId != null) {
            for (OrderItem item : orderItemRepository.findAllByOrderId(orderId)) {
                String name = item.getMenuItem().getName().toLowerCase();
                if (needsExtraDay(name)) extraDay = true;
                if (isWeekendOnly(name)) hasWeekendOnly = true;
                itemCount += item.getQuantity();
                if (item.getMenuItem().isQuickBake()) quickCount += item.getQuantity();
            }
        }
        return new CartFlags(extraDay, hasWeekendOnly, itemCount, friendsAndFamily, quickCount);
    }

    /** The next {@code count} deliverable days (ignoring cart constraints), for nudges. */
    public List<LocalDate> upcomingDeliverableDays(int count) {
        CartFlags empty = new CartFlags(false, false, 0, false);
        List<LocalDate> days = new ArrayList<>();
        LocalDate d = earliestDate(empty);
        int scanned = 0;
        while (days.size() < count && scanned < 60) {
            if (isDeliverableDay(d, empty)) days.add(d);
            d = d.plusDays(1);
            scanned++;
        }
        return days;
    }

    public int getDailyCapacity() {
        return dailyCapacity;
    }

    public int getQuickCapacity() {
        return quickCapacity;
    }

    /** Oven (non-quick) items already reserved for a delivery date across active orders. */
    public long bookedQuantity(LocalDate date) {
        return orderItemRepository.sumBookedQuantity(date, CAPACITY_STATUSES, false);
    }

    /** Remaining oven capacity for a delivery date (never negative). */
    public long remainingCapacity(LocalDate date) {
        return Math.max(0, dailyCapacity - bookedQuantity(date));
    }

    /** Remaining quick-bake capacity for a delivery date (never negative). */
    public long remainingQuickCapacity(LocalDate date) {
        return Math.max(0, quickCapacity - orderItemRepository.sumBookedQuantity(date, CAPACITY_STATUSES, true));
    }

    /** Each pool must fit its share of the cart; an empty cart (chat date-first) needs one oven slot. */
    public boolean hasCapacity(LocalDate date, CartFlags flags) {
        int oven = flags.itemCount() <= 0 ? 1 : flags.itemCount() - flags.quickCount();
        return (oven <= 0 || remainingCapacity(date) >= oven)
                && (flags.quickCount() <= 0 || remainingQuickCapacity(date) >= flags.quickCount());
    }

    /** Whether a day has room in either pool. */
    public boolean hasAnyCapacity(LocalDate date) {
        return remainingCapacity(date) > 0 || remainingQuickCapacity(date) > 0;
    }

    /** Earliest deliverable date given the cutoff and the extra lead day (bagels, plum cakes). */
    public LocalDate earliestDate(CartFlags flags) {
        int baseLead = LocalTime.now().getHour() >= cutoffHour ? 2 : 1;
        int lead = baseLead + (flags.needsExtraDay() ? 1 : 0);
        return LocalDate.now().plusDays(lead);
    }

    /** Day-of-week eligibility (configured closed days; focaccia & sweet rolls weekend-only). */
    public boolean isDeliverableDay(LocalDate date, CartFlags flags) {
        DayOfWeek dow = date.getDayOfWeek();
        if (closedDays.contains(dow)) {
            return false;
        }
        // Friends & Family may take weekend-only items on any open delivery day.
        if (flags.hasWeekendOnly() && !flags.friendsAndFamily()
                && dow != DayOfWeek.FRIDAY
                && dow != DayOfWeek.SATURDAY
                && dow != DayOfWeek.SUNDAY) {
            return false;
        }
        return true;
    }

    /** A date the customer may actually select: right day type AND has room. */
    public boolean isAvailable(LocalDate date, CartFlags flags) {
        return isDeliverableDay(date, flags) && hasCapacity(date, flags);
    }

    /** Full validity: not before the earliest date AND available. */
    public boolean isValidDeliveryDate(LocalDate date, CartFlags flags) {
        return !date.isBefore(earliestDate(flags)) && isAvailable(date, flags);
    }

    /**
     * Whether a single menu item can be delivered on the given date, applying the
     * same day-type and lead-time rules used for a whole cart. Used by the
     * date-first menu to hide items that do not fit the customer chosen morning
     * (e.g. focaccia on a weekday, or a bagel that cannot clear its 48h ferment).
     */
    public boolean itemDeliverableOn(String itemName, LocalDate date, boolean friendsAndFamily) {
        String n = itemName == null ? "" : itemName.toLowerCase();
        CartFlags flags = new CartFlags(needsExtraDay(n), isWeekendOnly(n), 1, friendsAndFamily);
        return isDeliverableDay(date, flags) && !date.isBefore(earliestDate(flags));
    }

    /** The soonest day we would normally offer (day-type valid), ignoring capacity. */
    public LocalDate firstDeliverableDay(CartFlags flags) {
        LocalDate d = earliestDate(flags);
        int scanned = 0;
        while (!isDeliverableDay(d, flags) && scanned < 60) {
            d = d.plusDays(1);
            scanned++;
        }
        return d;
    }

    /** The soonest day the customer can actually book (day-type valid AND has room). */
    public LocalDate firstAvailableDate(CartFlags flags) {
        LocalDate d = earliestDate(flags);
        int scanned = 0;
        while (!isAvailable(d, flags) && scanned < 60) {
            d = d.plusDays(1);
            scanned++;
        }
        return d;
    }
}