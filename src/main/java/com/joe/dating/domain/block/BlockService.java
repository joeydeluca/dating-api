package com.joe.dating.domain.block;

import com.joe.dating.common.NotFoundException;
import com.joe.dating.domain.favorite.Favorite;
import com.joe.dating.domain.favorite.FavoriteRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Caching;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static com.joe.dating.config.CacheConfig.*;

/**
 * Block/unblock plus the mutual-invisibility checks used by search,
 * profile view, message, flirt and favorite.
 *
 * The blocker is always the authenticated (JWT) user; callers must never
 * pass a blocker id taken from a request body (IDOR).
 */
@Component
public class BlockService {

    private static final Logger logger = LoggerFactory.getLogger(BlockService.class);

    private final BlockRepository blockRepository;
    private final UserRepository userRepository;
    private final FavoriteRepository favoriteRepository;

    public BlockService(BlockRepository blockRepository, UserRepository userRepository,
                        FavoriteRepository favoriteRepository) {
        this.blockRepository = blockRepository;
        this.userRepository = userRepository;
        this.favoriteRepository = favoriteRepository;
    }

    /**
     * Idempotent: blocking someone already blocked returns the existing row.
     * Also removes favorites in both directions so neither party keeps the
     * other in their favorites list.
     */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PROFILE_SEARCH_CACHE, allEntries = true),
            @CacheEvict(cacheNames = FAVORITES_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = FAVORITES_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = MESSAGES_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = MESSAGES_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = FLIRTS_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = FLIRTS_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = PROFILE_VIEWS_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = PROFILE_VIEWS_BY_ID_CACHE, key = "#blockedId")
    })
    public Block block(Long blockerId, Long blockedId) {
        if (blockedId == null) {
            throw new ValidationException("blockedUserId", "blockedUserId is required");
        }
        if (blockedId.equals(blockerId)) {
            throw new ValidationException("blockedUserId", "You cannot block yourself");
        }
        User blocked = userRepository.findOne(blockedId);
        if (blocked == null || blocked.isDeleted()) {
            throw new NotFoundException();
        }
        Block existing = blockRepository.findByBlockerIdAndBlockedId(blockerId, blockedId);
        if (existing != null) {
            return existing;
        }
        Block block = new Block();
        block.setBlocker(new User(blockerId));
        block.setBlocked(blocked);
        Block saved = blockRepository.save(block);
        removeFavorite(blockerId, blockedId);
        removeFavorite(blockedId, blockerId);
        logger.info("User blocked; blockerId={}, blockedId={}", blockerId, blockedId);
        return saved;
    }

    /** Idempotent: unblocking someone not blocked is a no-op. */
    @Transactional
    @Caching(evict = {
            @CacheEvict(cacheNames = PROFILE_SEARCH_CACHE, allEntries = true),
            @CacheEvict(cacheNames = FAVORITES_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = FAVORITES_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = MESSAGES_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = MESSAGES_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = FLIRTS_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = FLIRTS_BY_ID_CACHE, key = "#blockedId"),
            @CacheEvict(cacheNames = PROFILE_VIEWS_BY_ID_CACHE, key = "#blockerId"),
            @CacheEvict(cacheNames = PROFILE_VIEWS_BY_ID_CACHE, key = "#blockedId")
    })
    public void unblock(Long blockerId, Long blockedId) {
        if (blockedId == null || blockedId.equals(blockerId)) {
            return;
        }
        Block existing = blockRepository.findByBlockerIdAndBlockedId(blockerId, blockedId);
        if (existing != null) {
            blockRepository.delete(existing);
            logger.info("User unblocked; blockerId={}, blockedId={}", blockerId, blockedId);
        }
    }

    public List<Block> listBlocked(Long blockerId) {
        return blockRepository.findByBlockerIdOrderByCreatedAtDesc(blockerId);
    }

    /** True if either user has blocked the other. Self is never "blocked". */
    public boolean isBlockedEitherDirection(Long userA, Long userB) {
        if (userA == null || userB == null || userA.equals(userB)) {
            return false;
        }
        Long count = blockRepository.countBetween(userA, userB);
        return count != null && count > 0;
    }

    /**
     * Mutual invisibility guard for profile view / message / flirt /
     * favorite. Throws 404 (NotFoundException) rather than 403 so the
     * response does not confirm that a block exists.
     */
    public void assertNotBlocked(Long userA, Long userB) {
        if (isBlockedEitherDirection(userA, userB)) {
            throw new NotFoundException();
        }
    }

    /** Ids of everyone in a block relationship with userId, either direction. */
    public Set<Long> blockedEitherDirectionIds(Long userId) {
        Set<Long> ids = new HashSet<>();
        for (Block block : blockRepository.findByBlockerIdOrBlockedId(userId, userId)) {
            if (block.getBlocker() != null && userId.equals(block.getBlocker().getId())) {
                if (block.getBlocked() != null) {
                    ids.add(block.getBlocked().getId());
                }
            } else if (block.getBlocker() != null) {
                ids.add(block.getBlocker().getId());
            }
        }
        ids.remove(userId);
        return ids;
    }

    private void removeFavorite(Long fromUserId, Long toUserId) {
        Favorite favorite = favoriteRepository.findByFromUserIdAndToUserId(fromUserId, toUserId);
        if (favorite != null) {
            favoriteRepository.delete(favorite);
        }
    }
}
