package com.joe.dating.rest;

import com.joe.dating.domain.photoroast.PhotoRoastService;
import com.joe.dating.security.RateLimiter;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/photo-roast")
public class PhotoRoastResource {
  private final PhotoRoastService roast;
  private final RateLimiter limiter;

  public PhotoRoastResource(PhotoRoastService roast, RateLimiter limiter) {
    this.roast = roast;
    this.limiter = limiter;
  }

  private Map<String, Object> err(String code, String message) {
    Map<String, Object> m = new LinkedHashMap<String, Object>();
    m.put("error", code);
    m.put("message", message);
    return m;
  }

  @GetMapping("/status")
  public ResponseEntity<?> status() {
    return ResponseEntity.ok(roast.status());
  }

  /** Public, unauthenticated. Photo is scored in memory and discarded. */
  @PostMapping
  public ResponseEntity<?> roast(@RequestParam("file") MultipartFile file, HttpServletRequest http) {
    String ip = RateLimiter.clientIp(http);
    limiter.check("photo-roast:" + ip, 6, 60 * 60 * 1000L);
    limiter.check("photo-roast-day:" + ip, 12, 24 * 60 * 60 * 1000L);
    try {
      return ResponseEntity.ok(roast.roast(file));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(err("invalid_photo", e.getMessage()));
    } catch (IllegalStateException e) {
      if ("daily_cap".equals(e.getMessage())) {
        return ResponseEntity.status(429).body(err("daily_cap", "The roast booth is taking a breather. Try again tomorrow."));
      }
      return ResponseEntity.status(503).body(err("ai_unavailable", "The roast booth is warming up. Try again in a bit."));
    } catch (Exception e) {
      return ResponseEntity.status(503).body(err("ai_unavailable", "The roast booth is warming up. Try again in a bit."));
    }
  }
}
