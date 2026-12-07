package com.tranche.bakery.order;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderItemRepository extends JpaRepository<OrderItem, Long> {
    List<OrderItem> findAllByOrderId(Long orderId);

    @Query("select (count(oi) > 0) from OrderItem oi "
            + "where oi.order.id = :orderId and oi.menuItem.category.name = :categoryName")
    boolean existsByOrderIdAndCategoryName(@Param("orderId") Long orderId,
                                           @Param("categoryName") String categoryName);

    // Gift hampers are billed, not baked, so billing-only categories never consume the day's retail capacity.
    @Query("select coalesce(sum(oi.quantity), 0) from OrderItem oi "
            + "where oi.order.deliveryDate = :date and oi.order.status in :statuses "
            + "and oi.menuItem.category.retailVisible = true and oi.menuItem.quickBake = :quick")
    long sumBookedQuantity(@Param("date") LocalDate date,
                           @Param("statuses") Collection<OrderStatus> statuses,
                           @Param("quick") boolean quick);

    @Query("select coalesce(sum(oi.quantity), 0) from OrderItem oi "
            + "where oi.order.deliveryDate = :date and oi.order.status in :statuses "
            + "and oi.menuItem.category.retailVisible = true and oi.menuItem.quickBake = :quick "
            + "and oi.order.id <> :excludeOrderId")
    long sumBookedQuantityExcludingOrder(@Param("date") LocalDate date,
                                         @Param("statuses") Collection<OrderStatus> statuses,
                                         @Param("excludeOrderId") Long excludeOrderId,
                                         @Param("quick") boolean quick);

    @Query("select coalesce(sum(oi.quantity), 0) from OrderItem oi where oi.order.id = :orderId")
    int sumQuantityByOrderId(@Param("orderId") Long orderId);

    @Query("select coalesce(sum(oi.quantity), 0) from OrderItem oi "
            + "where oi.order.customer.id = :customerId and oi.order.status = :status "
            + "and oi.order.deliveryDate = :date")
    int sumQuantityByCustomerStatusAndDate(@Param("customerId") Long customerId,
                                           @Param("status") OrderStatus status,
                                           @Param("date") LocalDate date);

    @Query("select coalesce(sum(oi.quantity), 0) from OrderItem oi "
            + "where oi.menuItem.id = :itemId and oi.order.deliveryDate = :date "
            + "and oi.order.status in :statuses "
            + "and (:excludeOrderId is null or oi.order.id <> :excludeOrderId)")
    long sumBookedQuantityForItemExcludingOrder(@Param("itemId") Long itemId,
                                                @Param("date") LocalDate date,
                                                @Param("statuses") Collection<OrderStatus> statuses,
                                                @Param("excludeOrderId") Long excludeOrderId);

    @Query("select oi.menuItem.id, oi.order.deliveryDate, sum(oi.quantity) from OrderItem oi "
            + "where oi.order.deliveryDate in :dates and oi.order.status in :statuses "
            + "and oi.menuItem.category.retailVisible = true "
            + "group by oi.menuItem.id, oi.order.deliveryDate")
    List<Object[]> sumBookedByItemAndDate(@Param("dates") Collection<LocalDate> dates,
                                          @Param("statuses") Collection<OrderStatus> statuses);
}
