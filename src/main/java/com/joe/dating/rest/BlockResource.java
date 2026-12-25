package com.joe.dating.rest;

import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.joe.dating.domain.block.Block;
import com.joe.dating.domain.block.BlockService;
import com.joe.dating.domain.user.User;
import com.joe.dating.security.AuthContext;
import com.joe.dating.security.AuthService;
import com.joe.dating.security.RateLimiter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Date;
import java.util.List;
import java.util.stream.Collectors;

/**
 * Block endpoints. The blocker is always taken from the JWT; any
 * blocker id in a request body is ignored (unknown properties are
 * dropped), so one user cannot block on behalf of another.
 *
 * POST   /api/blocks                  {blockedUserId} -> 200 BlockedUserDto (idempotent)
 * DELETE /api/blocks/{blockedUserId}  -> 204 (idempotent)
 * GET    /api/blocks                  -> 200 [BlockedUserDto] newest first
 */
@RestController
@RequestMapping("/api/blocks")
public class BlockResource {

    private final BlockService blockService;
    private final AuthService authService;
    private final RateLimiter rateLimiter;

    public BlockResource(BlockService blockService, AuthService authService, RateLimiter rateLimiter) {
        this.blockService = blockService;
        this.authService = authService;
        this.rateLimiter = rateLimiter;
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public static class BlockRequest {
        private Long blockedUserId;

        public Long getBlockedUserId() {
            return blockedUserId;
        }

        public void setBlockedUserId(Long blockedUserId) {
            this.blockedUserId = blockedUserId;
        }
    }

    public static class BlockedUserDto {
        private Long blockedUserId;
        private String username;
        private String profilePhotoUrl;
        @JsonFormat(shape = JsonFormat.Shape.STRING, pattern = "yyyy-MM-dd'T'HH:mm:ss.SSSZ")
        private Date createdAt;

        public BlockedUserDto() {
        }

        public BlockedUserDto(Block block) {
            User blocked = block.getBlocked();
            this.blockedUserId = blocked == null ? null : blocked.getId();
            this.username = blocked == null ? null : blocked.getUsername();
            this.profilePhotoUrl = (blocked == null || blocked.getProfile() == null)
                    ? null : blocked.getProfile().getProfilePhotoUrl();
            this.createdAt = block.getCreatedAt();
        }

        public Long getBlockedUserId() {
            return blockedUserId;
        }

        public void setBlockedUserId(Long blockedUserId) {
            this.blockedUserId = blockedUserId;
        }

        public String getUsername() {
            return username;
        }

        public void setUsername(String username) {
            this.username = username;
        }

        public String getProfilePhotoUrl() {
            return profilePhotoUrl;
        }

        public void setProfilePhotoUrl(String profilePhotoUrl) {
            this.profilePhotoUrl = profilePhotoUrl;
        }

        public Date getCreatedAt() {
            return createdAt;
        }

        public void setCreatedAt(Date createdAt) {
            this.createdAt = createdAt;
        }
    }

    @PostMapping
    public ResponseEntity<BlockedUserDto> block(
            @RequestHeader(value = "authorization") String authToken,
            @RequestBody BlockRequest request) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        rateLimiter.check("block:" + authContext.getUserId(), 100, 60 * 60 * 1000L);
        Block block = blockService.block(authContext.getUserId(),
                request == null ? null : request.getBlockedUserId());
        return ResponseEntity.ok(new BlockedUserDto(block));
    }

    @DeleteMapping("/{blockedUserId}")
    public ResponseEntity<Void> unblock(
            @RequestHeader(value = "authorization") String authToken,
            @PathVariable("blockedUserId") Long blockedUserId) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        blockService.unblock(authContext.getUserId(), blockedUserId);
        return ResponseEntity.noContent().build();
    }

    @GetMapping
    public ResponseEntity<List<BlockedUserDto>> listBlocked(
            @RequestHeader(value = "authorization") String authToken) {
        AuthContext authContext = this.authService.verifyToken(authToken);
        List<BlockedUserDto> blocked = blockService.listBlocked(authContext.getUserId())
                .stream().map(BlockedUserDto::new).collect(Collectors.toList());
        return ResponseEntity.ok(blocked);
    }
}
