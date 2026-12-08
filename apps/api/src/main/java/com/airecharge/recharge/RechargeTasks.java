package com.airecharge.recharge;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.*;

import java.time.*;
import java.util.*;

public interface RechargeTasks extends JpaRepository<RechargeTask, UUID> {
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RechargeTask t where t.orderId=:orderId order by t.id")
    List<RechargeTask> lockOrderTasks(UUID orderId);

    List<RechargeTask> findByOrderIdOrderByCreatedAtAsc(UUID orderId);

    @Query("select distinct t.orderId from RechargeTask t where t.orderId in :ids")
    Set<UUID> ordersWithTasks(Collection<UUID> ids);

    @Query(
            "select t from RechargeTask t where t.userId=:user and (cast(:orderId as uuid) is null"
                    + " or t.orderId=:orderId) and (cast(:state as string) is null or t.status=:state) order by t.createdAt desc,t.id desc")
    Page<RechargeTask> mine(UUID user, UUID orderId, String state, Pageable limit);

    @Query(
            "select t from RechargeTask t where (cast(:state as string) is null or t.status=:state)"
                + " and (cast(:orderId as uuid) is null or t.orderId=:orderId) order by t.createdAt"
                + " desc,t.id desc")
    Page<RechargeTask> search(String state, UUID orderId, Pageable limit);

    @Query("select t.id from RechargeTask t where t.nextPoll<=:now order by t.nextPoll,t.id")
    List<UUID> due(LocalDateTime now, Pageable limit);

    @Query("select t.orderId from RechargeTask t where t.id=:id")
    Optional<UUID> orderFor(UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select t from RechargeTask t where t.id=:id")
    Optional<RechargeTask> lock(UUID id);

    @Query("select t.status,count(t) from RechargeTask t group by t.status")
    List<Object[]> counts();

    @Query(
            "select count(t) from RechargeTask t where t.providerCode=:provider and"
                    + " t.submissionStarted=true and t.status in"
                    + " ('PROCESSING','VERIFYING','ENTITLEMENT_PENDING','MANUAL_REVIEW')")
    long inFlight(String provider);

    long countByCreatedAtGreaterThanEqual(LocalDateTime start);
}
