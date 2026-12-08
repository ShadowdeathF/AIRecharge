package com.airecharge.recharge;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.PageRequest;
import org.springframework.transaction.annotation.Transactional;
import java.util.HashSet;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Transactional
class TaskPaginationTests {
    @Autowired RechargeTasks tasks;

    @Test void entireOrderIsReachableWithOwnerAndStatusFilters() {
        UUID owner = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID item = UUID.randomUUID();
        for (int i=0; i<104; i++) {
            var task = new RechargeTask();
            task.setOrderId(order);
            task.setOrderItemId(item);
            task.setUnitNo(i + 1);
            task.setUserId(i == 103 ? UUID.randomUUID() : owner);
            task.setRequestKey(UUID.randomUUID().toString());
            task.setStatus(i == 102 ? "QUEUED" : "WAIT_AUTHORIZATION");
            tasks.save(task);
        }
        tasks.flush();
        var first = tasks.mine(owner,order,"WAIT_AUTHORIZATION", PageRequest.of(0,100));
        var last = tasks.mine(owner,order,"WAIT_AUTHORIZATION", PageRequest.of(1,100));
        var ids = new HashSet<>(first.map(RechargeTask::getId).getContent());
        ids.addAll(last.map(RechargeTask::getId).getContent());
        assertEquals(102,first.getTotalElements());
        assertEquals(102,ids.size());
        assertEquals(2,last.getNumberOfElements());
        assertEquals(103,tasks.search("WAIT_AUTHORIZATION",order,PageRequest.of(0,20)).getTotalElements());
    }
}
