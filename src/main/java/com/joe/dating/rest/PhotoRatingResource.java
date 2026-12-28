package com.joe.dating.rest;

import com.joe.dating.domain.photorating.PhotoRatingException;
import com.joe.dating.domain.photorating.PhotoRatingService;
import com.joe.dating.security.RateLimiter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Public entertainment photo rating. No login. Photos are scored in memory
 * and discarded; nothing is written to S3 or the database.
 */
@RestController
@RequestMapping("/api/photo-rating")
public class PhotoRatingResource {
    private final PhotoRatingService ratings;
    private final RateLimiter limiter;

    public PhotoRatingResource(PhotoRatingService ratings, RateLimiter limiter) {
        this.ratings = ratings;
        this.limiter = limiter;
    }

    @PostMapping
    public ResponseEntity<?> rate(@RequestParam(value = "file", required = false) MultipartFile file,
                                  HttpServletRequest http) {
        String ip = RateLimiter.clientIp(http);
        limiter.check("photo-rating-ip:" + ip, 8, 60 * 60 * 1000L);
        limiter.check("photo-rating-global", 180, 60 * 60 * 1000L);
        try {
            return ResponseEntity.ok(ratings.rate(file));
        } catch (PhotoRatingException e) {
            return ResponseEntity.status(e.getStatus()).body(error(e.getCode(), e.getMessage()));
        }
    }

    private Map<String, Object> error(String code, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("error", message);
        body.put("code", code);
        return body;
    }
}
