package com.joe.dating.domain.block;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;

public interface BlockRepository extends JpaRepository<Block, Long> {
    Block findByBlockerIdAndBlockedId(Long blockerId, Long blockedId);

    List<Block> findByBlockerIdOrderByCreatedAtDesc(Long blockerId);

    List<Block> findByBlockerIdOrBlockedId(Long blockerId, Long blockedId);

    /** Count of blocks between the pair in either direction (0, 1 or 2). */
    @Query("SELECT COUNT(b) FROM blocks b WHERE " +
            "(b.blocker.id = :userA AND b.blocked.id = :userB) OR " +
            "(b.blocker.id = :userB AND b.blocked.id = :userA)")
    Long countBetween(@Param("userA") Long userA, @Param("userB") Long userB);
}
