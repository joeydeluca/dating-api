package com.joe.dating.rest;

import com.joe.dating.domain.photoroast.PhotoRoastService;
import com.joe.dating.domain.photoroast.PhotoRoastShareService;
import com.joe.dating.security.RateLimiter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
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
  private final PhotoRoastShareService shares;
  private final RateLimiter limiter;

  public PhotoRoastResource(PhotoRoastService roast, PhotoRoastShareService shares, RateLimiter limiter) {
    this.roast = roast;
    this.shares = shares;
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
    Map<String, Object> body = roast.status();
    body.put("shareEnabled", shares.enabled());
    body.put("shareRetentionDays", shares.retentionDays());
    return ResponseEntity.ok(body);
  }

  /** Public, unauthenticated. Photo is scored in memory and discarded. */
  @PostMapping
  public ResponseEntity<?> roast(@RequestParam("file") MultipartFile file, HttpServletRequest http) {
    String ip = RateLimiter.clientIp(http);
    limiter.check("photo-roast:" + ip, 6, 60 * 60 * 1000L);
    limiter.check("photo-roast-day:" + ip, 12, 24 * 60 * 60 * 1000L);
    try {
      Map<String, Object> result = roast.roast(file);
      result.put("shareProof", shares.issueProof(file.getBytes(), result));
      return ResponseEntity.ok(result);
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

  /** Stores the photo only after the user opts in to a share link. */
  @PostMapping("/share")
  public ResponseEntity<?> share(@RequestParam("file") MultipartFile file,
                                 @RequestParam("shareProof") String shareProof,
                                 @RequestParam("result") String result,
                                 @RequestParam("consent") String consent,
                                 HttpServletRequest http) {
    String ip = RateLimiter.clientIp(http);
    limiter.check("photo-roast-share:" + ip, 6, 60 * 60 * 1000L);
    limiter.check("photo-roast-share-day:" + ip, 12, 24 * 60 * 60 * 1000L);
    try {
      return ResponseEntity.ok(shares.create(file, shareProof, result, "true".equalsIgnoreCase(consent)));
    } catch (IllegalArgumentException e) {
      return ResponseEntity.badRequest().body(err("invalid_share", e.getMessage()));
    } catch (IllegalStateException e) {
      if ("share_full".equals(e.getMessage())) {
        return ResponseEntity.status(429).body(err("share_full", "The share booth is full. Try again later, or share the score without the photo."));
      }
      return ResponseEntity.status(503).body(err("share_unavailable", "Photo sharing is unavailable right now. You can still share the score."));
    } catch (Exception e) {
      return ResponseEntity.status(503).body(err("share_unavailable", "Photo sharing is unavailable right now. You can still share the score."));
    }
  }

  @GetMapping("/share/{token}")
  public ResponseEntity<?> readShare(@PathVariable("token") String token, HttpServletRequest http) {
    limiter.check("photo-roast-share-read:" + RateLimiter.clientIp(http), 60, 60 * 60 * 1000L);
    Map<String, Object> share = shares.read(token);
    if (share == null) return ResponseEntity.status(404).body(err("missing_share", "That roast link is gone or expired."));
    return ResponseEntity.ok(share);
  }

  @GetMapping("/share/{token}/photo")
  public ResponseEntity<byte[]> sharePhoto(@PathVariable("token") String token, HttpServletRequest http) {
    limiter.check("photo-roast-share-read:" + RateLimiter.clientIp(http), 120, 60 * 60 * 1000L);
    byte[] photo = shares.photo(token);
    if (photo == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(null);
    return jpeg(photo);
  }

  /** Branded preview card image for link unfurls. Missing shares stay private. */
  @GetMapping("/share/{token}/preview")
  public ResponseEntity<byte[]> sharePreview(@PathVariable("token") String token, HttpServletRequest http) {
    limiter.check("photo-roast-share-read:" + RateLimiter.clientIp(http), 120, 60 * 60 * 1000L);
    byte[] preview = shares.preview(token);
    if (preview == null) return ResponseEntity.status(HttpStatus.NOT_FOUND).body(null);
    return jpeg(preview);
  }

  /** Crawler-friendly card. Humans are sent on to the photo roast page. */
  @GetMapping(value = "/share/{token}/card", produces = MediaType.TEXT_HTML_VALUE)
  public ResponseEntity<String> shareCard(@PathVariable("token") String token, HttpServletRequest http) {
    limiter.check("photo-roast-share-read:" + RateLimiter.clientIp(http), 60, 60 * 60 * 1000L);
    String page = publicSharePage(http, token);
    String html = shares.cardHtml(token, page);
    String origin = publicOrigin(http);
    html = html.replace("content=\"/api/photo-roast/share/", "content=\"" + origin + "/api/photo-roast/share/")
        .replace("src=\"/api/photo-roast/share/", "src=\"" + origin + "/api/photo-roast/share/");
    return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(html);
  }

  private ResponseEntity<byte[]> jpeg(byte[] bytes) {
    HttpHeaders headers = new HttpHeaders();
    headers.setContentType(MediaType.IMAGE_JPEG);
    headers.setCacheControl("public, max-age=300");
    headers.set("X-Content-Type-Options", "nosniff");
    return new ResponseEntity<byte[]>(bytes, headers, HttpStatus.OK);
  }

  private String publicSharePage(HttpServletRequest http, String token) {
    StringBuilder page = new StringBuilder(shares.publicPage());
    page.append("?share=").append(token);
    boolean sawUtmSource = false;
    boolean sawUtmMedium = false;
    boolean sawUtmCampaign = false;
    java.util.Enumeration<String> names = http.getParameterNames();
    while (names.hasMoreElements()) {
      String name = names.nextElement();
      if (name == null || "share".equals(name)) continue;
      if (!name.matches("[A-Za-z0-9_]+")) continue;
      String value = http.getParameter(name);
      if (value == null) continue;
      page.append('&').append(name).append('=').append(urlEncode(value));
      if ("utm_source".equals(name)) sawUtmSource = true;
      if ("utm_medium".equals(name)) sawUtmMedium = true;
      if ("utm_campaign".equals(name)) sawUtmCampaign = true;
    }
    if (!sawUtmSource) page.append("&utm_source=share");
    if (!sawUtmMedium) page.append("&utm_medium=referral");
    if (!sawUtmCampaign) page.append("&utm_campaign=photo_roast");
    return page.toString();
  }

  private String urlEncode(String value) {
    try {
      return java.net.URLEncoder.encode(value, "UTF-8").replace("+", "%20");
    } catch (Exception e) {
      return "";
    }
  }

  private String publicOrigin(HttpServletRequest http) {
    String proto = http.getHeader("X-Forwarded-Proto");
    if (proto == null || proto.trim().isEmpty()) proto = http.getScheme();
    String host = http.getHeader("X-Forwarded-Host");
    if (host == null || host.trim().isEmpty()) host = http.getHeader("Host");
    if (host == null) host = "";
    // Link previews reject plain http image URLs. The public API hosts are HTTPS.
    if ("http".equalsIgnoreCase(proto) && (host.contains("cloudfront.net") || host.contains("uglyschmucks.com")
        || host.contains("amazonaws.com"))) {
      proto = "https";
    }
    return proto + "://" + host;
  }
}
