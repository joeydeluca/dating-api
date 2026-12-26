package com.joe.dating.domain.message;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface MessageRepository extends JpaRepository<Message, Long> {
    List<Message> findByFromUserIdOrToUserId(Long fromUserId, Long toUserId);
    List<Message> findByFromUserIdAndToUserId(Long fromUserId, Long toUserId);
    long countByFromUserIdAndToUserId(Long fromUserId, Long toUserId);

    /**
     * Free intros already used: distinct recipients whose conversation
     * this user started, i.e. they sent a message to that recipient
     * before receiving any message from them (message id is the
     * sequence). First replies to inbound messages do not count.
     * Note this also counts intros sent while previously paid, so a
     * lapsed payer does not get a fresh free intro (documented in
     * docs/PHASE-2.md).
     */
    @Query("SELECT COUNT(DISTINCT m.toUser.id) FROM messages m "
            + "WHERE m.fromUser.id = :userId "
            + "AND NOT EXISTS (SELECT i.id FROM messages i "
            + "WHERE i.fromUser.id = m.toUser.id AND i.toUser.id = :userId AND i.id < m.id)")
    Long countFreeIntrosUsed(@Param("userId") Long userId);
}
