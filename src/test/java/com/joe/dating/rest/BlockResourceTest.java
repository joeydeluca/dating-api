package com.joe.dating.rest;

import com.joe.dating.domain.block.Block;
import com.joe.dating.domain.block.BlockService;
import com.joe.dating.domain.user.User;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.assertEquals;
import static org.mockito.Mockito.*;

public class BlockResourceTest {

    private BlockService blockService;
    private BlockResource resource;

    @Before
    public void setup() {
        blockService = mock(BlockService.class);
        AuthService authService = mock(AuthService.class);
        resource = new BlockResource(blockService, authService, new RateLimiter());
        AuthContext ctx = new AuthContext();
        ctx.setUserId(1L);
        when(authService.verifyToken("token")).thenReturn(ctx);
        Block block = new Block();
        block.setBlocker(new User(1L));
        User blocked = new User(2L);
        blocked.setUsername("bob");
        block.setBlocked(blocked);
        when(blockService.block(anyLong(), anyLong())).thenReturn(block);
        when(blockService.listBlocked(1L)).thenReturn(Collections.singletonList(block));
    }

    @Test
    public void block_blockerAlwaysFromJwt_notBody() {
        BlockResource.BlockRequest request = new BlockResource.BlockRequest();
        request.setBlockedUserId(2L);

        BlockResource.BlockedUserDto dto = resource.block("token", request).getBody();

        // Even if a client tried to smuggle a different blocker id, the
        // request DTO has no such field and the service gets the JWT id.
        verify(blockService).block(1L, 2L);
        assertEquals(Long.valueOf(2L), dto.getBlockedUserId());
        assertEquals("bob", dto.getUsername());
    }

    @Test
    public void unblock_usesJwtId() {
        resource.unblock("token", 2L);
        verify(blockService).unblock(1L, 2L);
    }

    @Test
    public void listBlocked_usesJwtId() {
        assertEquals(1, resource.listBlocked("token").getBody().size());
        verify(blockService).listBlocked(1L);
    }
}
