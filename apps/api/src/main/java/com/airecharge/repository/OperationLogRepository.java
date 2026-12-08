package com.airecharge.repository;

import com.airecharge.entity.OperationLog;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.UUID;

public interface OperationLogRepository extends JpaRepository<OperationLog, UUID>, JpaSpecificationExecutor<OperationLog> {

    default Page<OperationLog> findByFilters(UUID userId, String action, String targetType,
                                             LocalDateTime startDate, LocalDateTime endDate, Pageable pageable) {
        Pageable sorted = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "createdAt", "id"));
        return findAll((log, query, cb) -> {
            var predicates = new ArrayList<Predicate>();
            if (userId != null) predicates.add(cb.equal(log.get("userId"), userId));
            if (action != null) predicates.add(cb.like(log.get("action"), action + "%"));
            if (targetType != null) predicates.add(cb.equal(log.get("targetType"), targetType));
            if (startDate != null) predicates.add(cb.greaterThanOrEqualTo(log.get("createdAt"), startDate));
            if (endDate != null) predicates.add(cb.lessThanOrEqualTo(log.get("createdAt"), endDate));
            return cb.and(predicates.toArray(Predicate[]::new));
        }, sorted);
    }
}
