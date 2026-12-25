package com.joe.dating.domain.block;

import com.joe.dating.domain.DatingEntity;
import com.joe.dating.domain.user.User;

import javax.persistence.*;
import java.util.Date;

/**
 * A one-way block: blocker no longer sees blocked, and blocked no longer
 * sees blocker (mutual invisibility is enforced at query/access time by
 * checking both directions). Prod runs hibernate ddl-auto=none, so the
 * table must be created by docs/phase-1-migration.sql before deploy.
 */
@Entity(name = "blocks")
@Table(name = "blocks", uniqueConstraints = {
        @UniqueConstraint(name = "uq_blocks_pair", columnNames = {"blocker_id", "blocked_id"})
})
public class Block extends DatingEntity {
    @ManyToOne()
    @JoinColumn(name = "blocker_id", updatable = false, nullable = false)
    private User blocker;

    @ManyToOne()
    @JoinColumn(name = "blocked_id", updatable = false, nullable = false)
    private User blocked;

    @Column(name = "created_at", columnDefinition = "DATETIME", updatable = false)
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdAt;

    @PrePersist
    public void before() {
        if (this.createdAt == null) {
            this.createdAt = new Date();
        }
    }

    public User getBlocker() {
        return blocker;
    }

    public void setBlocker(User blocker) {
        this.blocker = blocker;
    }

    public User getBlocked() {
        return blocked;
    }

    public void setBlocked(User blocked) {
        this.blocked = blocked;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }
}
