package com.joe.dating.domain.payment;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SubscriptionRepository extends JpaRepository<Subscription, Long> {
    List<Subscription> findByUserId(Long userId);
    Subscription findByProcessorSubscriptionId(String processorSubscriptionId);
}