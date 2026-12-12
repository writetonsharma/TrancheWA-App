package com.tranche.bakery.order;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface OrderRepository extends JpaRepository<Order, Long>, JpaSpecificationExecutor<Order> {

        @EntityGraph(attributePaths = "customer")
        Optional<Order> findWithCustomerById(Long id);

    Optional<Order> findTopByCustomerIdAndStatusOrderByCreatedAtDesc(Long customerId, OrderStatus status);

    Optional<Order> findTopByCustomerIdAndStatusInOrderByCreatedAtDesc(Long customerId, Collection<OrderStatus> statuses);

    // Atomic, race-safe confirm: flips to CONFIRMED only if not already, so a duplicate/retried payment
    // webhook (or two events for one payment) confirms and notifies the customer exactly once. Returns rows updated.
    @Modifying(clearAutomatically = true)
    @Query("UPDATE Order o SET o.status = :confirmed WHERE o.id = :id AND o.status <> :confirmed")
    int confirmIfNotConfirmed(@Param("id") Long id, @Param("confirmed") OrderStatus confirmed);

    // "Last order" / reorder must ignore ₹0 subscription weekly orders (subscriptionId IS NULL) so it repeats a real order.
    Optional<Order> findTopByCustomerIdAndSubscriptionIdIsNullAndStatusInOrderByCreatedAtDesc(
            Long customerId, Collection<OrderStatus> statuses);

    // Returning-customer fast path: the most recent REAL (non-subscription) order that had a delivery /
    // loaf preference set, so a repeat order can reuse it instead of re-asking. Excludes the current order.
    Optional<Order> findTopByCustomerIdAndIdNotAndSubscriptionIdIsNullAndDeliveryPreferenceIsNotNullOrderByCreatedAtDesc(
            Long customerId, Long excludeId);

    Optional<Order> findTopByCustomerIdAndIdNotAndSubscriptionIdIsNullAndLoafPreferenceIsNotNullOrderByCreatedAtDesc(
            Long customerId, Long excludeId);

    List<Order> findAllByStatusOrderByCreatedAtDesc(OrderStatus status);

    List<Order> findAllByStatusIn(Collection<OrderStatus> statuses);

    List<Order> findAllByStatusAndCreatedAtBetweenOrderByCreatedAtAsc(
            OrderStatus status, LocalDateTime from, LocalDateTime to);

    List<Order> findAllByStatusAndCreatedAtBeforeOrderByCreatedAtAsc(
            OrderStatus status, LocalDateTime before);

    @Query("SELECT o FROM Order o WHERE o.status = :status AND o.createdAt BETWEEN :from AND :to ORDER BY o.createdAt ASC")
    List<Order> findConfirmedBetween(@Param("status") OrderStatus status,
                                     @Param("from") LocalDateTime from,
                                     @Param("to") LocalDateTime to);

    List<Order> findAllByStatusAndDeliveryDateOrderByDeliveryDateAsc(OrderStatus status, java.time.LocalDate deliveryDate);

    List<Order> findAllByStatusInAndDeliveryDateOrderByDeliveryDateAsc(Collection<OrderStatus> statuses, java.time.LocalDate deliveryDate);

    List<Order> findAllByCustomerIdAndStatus(Long customerId, OrderStatus status);

    Optional<Order> findTopByCustomerIdAndStatusAndDeliveryDate(Long customerId, OrderStatus status, java.time.LocalDate deliveryDate);

    List<Order> findAllByCustomerIdAndStatusAndCutoffCancelledTrueOrderByUpdatedAtDesc(Long customerId, OrderStatus status);

    // Live, undelivered orders that still carry no pinned location — offered the customer's
    // newly saved pin after a standalone pin update.
    List<Order> findAllByCustomerIdAndStatusInAndDeliveryDateGreaterThanEqualAndLocationLatIsNullOrderByDeliveryDateAsc(
            Long customerId, Collection<OrderStatus> statuses, java.time.LocalDate from);

    List<Order> findAllByCustomerIdAndStatusInAndDeliveryDateGreaterThanEqual(
            Long customerId, Collection<OrderStatus> statuses, java.time.LocalDate from);

    List<Order> findAllByStatusInAndDeliveryDateBetweenOrderByDeliveryDateAsc(Collection<OrderStatus> statuses, java.time.LocalDate from, java.time.LocalDate to);

    List<Order> findAllByStatusInAndUpdatedAtAfterOrderByUpdatedAtDesc(Collection<OrderStatus> statuses, LocalDateTime after);

    List<Order> findAllByCustomerIdInOrderByCreatedAtDesc(Collection<Long> customerIds);

    List<Order> findAllByCustomerIdOrderByCreatedAtDesc(Long customerId);

    List<Order> findAllByStatusInAndDeliveryDateIsNullOrderByCreatedAtDesc(Collection<OrderStatus> statuses);

    long countByCustomerIdAndStatus(Long customerId, OrderStatus status);

    List<Order> findAllBySubscriptionIdAndStatusIn(Long subscriptionId, Collection<OrderStatus> statuses);

    List<Order> findAllBySourceOrderByCreatedAtDesc(OrderSource source);
}
