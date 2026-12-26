package com.joe.dating.domain.block;

import com.joe.dating.common.NotFoundException;
import com.joe.dating.domain.favorite.FavoriteRepository;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.Arrays;
import java.util.Collections;
import java.util.Set;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class BlockServiceTest {

    private BlockRepository blockRepository;
    private UserRepository userRepository;
    private FavoriteRepository favoriteRepository;
    private BlockService blockService;

    @Before
    public void setup() {
        blockRepository = mock(BlockRepository.class);
        userRepository = mock(UserRepository.class);
        favoriteRepository = mock(FavoriteRepository.class);
        blockService = new BlockService(blockRepository, userRepository, favoriteRepository);
        User blocked = new User(2L);
        blocked.setIsDeleted(false);
        when(userRepository.findOne(2L)).thenReturn(blocked);
        when(blockRepository.save(any(Block.class))).thenAnswer(invocation -> (Block) invocation.getArguments()[0]);
    }

    @Test
    public void block_createsRowForJwtBlocker() {
        Block saved = blockService.block(1L, 2L);
        assertEquals(Long.valueOf(1L), saved.getBlocker().getId());
        assertEquals(Long.valueOf(2L), saved.getBlocked().getId());
        verify(blockRepository).save(any(Block.class));
    }

    @Test
    public void block_idempotent_returnsExistingWithoutSecondSave() {
        Block existing = new Block();
        existing.setBlocker(new User(1L));
        existing.setBlocked(new User(2L));
        when(blockRepository.findByBlockerIdAndBlockedId(1L, 2L)).thenReturn(existing);

        Block result = blockService.block(1L, 2L);

        assertSame(existing, result);
        verify(blockRepository, never()).save(any(Block.class));
    }

    @Test(expected = ValidationException.class)
    public void block_self_rejected() {
        blockService.block(1L, 1L);
    }

    @Test(expected = ValidationException.class)
    public void block_null_rejected() {
        blockService.block(1L, null);
    }

    @Test(expected = NotFoundException.class)
    public void block_nonexistentUser_404() {
        when(userRepository.findOne(99L)).thenReturn(null);
        blockService.block(1L, 99L);
    }

    @Test
    public void block_removesFavoritesBothDirections() {
        blockService.block(1L, 2L);
        verify(favoriteRepository).findByFromUserIdAndToUserId(1L, 2L);
        verify(favoriteRepository).findByFromUserIdAndToUserId(2L, 1L);
    }

    @Test
    public void unblock_idempotent_whenNotBlocked() {
        when(blockRepository.findByBlockerIdAndBlockedId(1L, 2L)).thenReturn(null);
        blockService.unblock(1L, 2L);
        verify(blockRepository, never()).delete(any(Block.class));
    }

    @Test
    public void unblock_onlyDeletesOwnBlock_notReverse() {
        // User 2 blocked user 1; user 1 unblocking 2 must not remove 2's block.
        when(blockRepository.findByBlockerIdAndBlockedId(1L, 2L)).thenReturn(null);
        blockService.unblock(1L, 2L);
        ArgumentCaptor<Block> captor = ArgumentCaptor.forClass(Block.class);
        verify(blockRepository, never()).delete(captor.capture());
        verify(blockRepository).findByBlockerIdAndBlockedId(1L, 2L);
        verify(blockRepository, never()).findByBlockerIdAndBlockedId(2L, 1L);
    }

    @Test
    public void isBlockedEitherDirection_checksBothWays() {
        when(blockRepository.countBetween(1L, 2L)).thenReturn(1L);
        assertTrue(blockService.isBlockedEitherDirection(1L, 2L));
        when(blockRepository.countBetween(1L, 3L)).thenReturn(0L);
        assertFalse(blockService.isBlockedEitherDirection(1L, 3L));
        assertFalse(blockService.isBlockedEitherDirection(1L, 1L));
    }

    @Test(expected = NotFoundException.class)
    public void assertNotBlocked_throws404WhenBlockedEitherDirection() {
        when(blockRepository.countBetween(2L, 1L)).thenReturn(1L);
        blockService.assertNotBlocked(2L, 1L);
    }

    @Test
    public void blockedEitherDirectionIds_collectsOtherPartyBothWays() {
        Block iBlocked = new Block();
        iBlocked.setBlocker(new User(1L));
        iBlocked.setBlocked(new User(2L));
        Block blockedMe = new Block();
        blockedMe.setBlocker(new User(3L));
        blockedMe.setBlocked(new User(1L));
        when(blockRepository.findByBlockerIdOrBlockedId(1L, 1L))
                .thenReturn(Arrays.asList(iBlocked, blockedMe));

        Set<Long> ids = blockService.blockedEitherDirectionIds(1L);

        assertEquals(2, ids.size());
        assertTrue(ids.contains(2L));
        assertTrue(ids.contains(3L));
        assertFalse(ids.contains(1L));
    }

    @Test
    public void blockedEitherDirectionIds_emptyWhenNoBlocks() {
        when(blockRepository.findByBlockerIdOrBlockedId(1L, 1L)).thenReturn(Collections.<Block>emptyList());
        assertTrue(blockService.blockedEitherDirectionIds(1L).isEmpty());
    }
}
