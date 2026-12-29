package com.joe.dating.domain.photoroast;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Optional public share for a photo roast. A photo is stored only after the
 * user opts in. Links are unguessable, photos are re-encoded to strip EXIF,
 * and shares expire.
 */
@Service
public class PhotoRoastShareService {
  static final long PROOF_TTL_MS = 30L * 60L * 1000L;
  static final int RETENTION_DAYS = 30;
  static final String TOKEN_RE = "[A-Za-z0-9_-]{32}";

  private final PhotoRoastService roast;
  private final ObjectMapper mapper = new ObjectMapper();
  private final SecureRandom random = new SecureRandom();
  private final PhotoRoastShareStore store;
  private final String secret;
  private final int maxShares;
  private final String publicPage;

  @Autowired
  public PhotoRoastShareService(
      PhotoRoastService roast,
      @Value("${PHOTO_ROAST_SHARE_SECRET:}") String secret,
      @Value("${PHOTO_ROAST_SHARE_BUCKET:}") String bucket,
      @Value("${PHOTO_ROAST_SHARE_DIR:}") String dir,
      @Value("${PHOTO_ROAST_SHARE_MAX:500}") int maxShares,
      @Value("${PHOTO_ROAST_PUBLIC_URL:https://www.uglyschmucks.com/photo-roast}") String publicPage,
      @Value("${PHOTO_ROAST_MOCK:false}") boolean mock) {
    this.roast = roast;
    this.maxShares = maxShares;
    this.publicPage = publicPage;
    String resolvedSecret = secret == null ? "" : secret.trim();
    if (resolvedSecret.isEmpty() && mock) resolvedSecret = "local-photo-roast-share";
    this.secret = resolvedSecret;
    this.store = openStore(bucket, dir);
  }

  PhotoRoastShareService(PhotoRoastService roast, PhotoRoastShareStore store, String secret, int maxShares, String publicPage) {
    this.roast = roast;
    this.store = store;
    this.secret = secret;
    this.maxShares = maxShares;
    this.publicPage = publicPage;
  }

  public boolean enabled() {
    return store != null && secret != null && !secret.isEmpty();
  }

  public int retentionDays() { return RETENTION_DAYS; }

  public String publicPage() { return publicPage; }

  public String issueProof(byte[] uploaded, Map<String, Object> result) {
    if (!enabled() || uploaded == null || result == null) return "";
    long exp = System.currentTimeMillis() + PROOF_TTL_MS;
    String body = exp + "." + sha256(uploaded) + "." + resultDigest(result);
    return body + "." + hmac(body);
  }

  public Map<String, Object> create(MultipartFile file, String proof, String resultJson, boolean consent) {
    if (!enabled()) throw new IllegalStateException("share_unavailable");
    if (!consent) throw new IllegalArgumentException("Confirm that anyone with the link can view the photo.");
    cleanup();
    if (store.count() >= maxShares) throw new IllegalStateException("share_full");
    byte[] raw = roast.readAndValidate(file);
    Map<String, Object> result = parseResult(resultJson);
    verifyProof(proof, raw, result);
    BufferedImage image = roast.decode(raw);
    byte[] jpeg = roast.toJpeg(image);
    image.flush();
    String token = newToken();
    long expires = System.currentTimeMillis() + RETENTION_DAYS * 24L * 60L * 60L * 1000L;
    Map<String, Object> stored = roast.sanitize(result);
    stored.put("photoStored", true);
    stored.put("expiresAt", expires);
    try {
      store.put(token, jpeg, mapper.writeValueAsString(stored), expires);
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("share_unavailable");
    } finally {
      roastWipe(raw);
      roastWipe(jpeg);
    }
    Map<String, Object> out = new LinkedHashMap<String, Object>();
    out.put("token", token);
    out.put("expiresAt", expires);
    out.put("retentionDays", RETENTION_DAYS);
    return out;
  }

  public Map<String, Object> read(String token) {
    ShareRecordOrNull found = load(token);
    if (found == null) return null;
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> stored = mapper.readValue(found.json, Map.class);
      stored.put("token", token);
      stored.put("expiresAt", found.expiresAt);
      stored.put("photoStored", true);
      stored.put("retentionDays", RETENTION_DAYS);
      return stored;
    } catch (Exception e) {
      return null;
    }
  }

  public byte[] photo(String token) {
    ShareRecordOrNull found = load(token);
    if (found == null) return null;
    return store.photo(token);
  }

  /** Branded 1200x630 preview card. Null when the share is missing or expired. */
  public byte[] preview(String token) {
    Map<String, Object> share = read(token);
    if (share == null) return null;
    byte[] photo = store.photo(token);
    if (photo == null) return null;
    return PhotoRoastShareCard.jpeg(photo, share.get("score"), share.get("headline"));
  }

  public String cardHtml(String token, String pageUrl) {
    Map<String, Object> share = read(token);
    if (share == null) return genericCardHtml(pageUrl);
    String score = String.valueOf(share.get("score"));
    String headline = esc(String.valueOf(share.get("headline")));
    String image = esc(apiPreviewUrl(token));
    String dest = esc(pageUrl);
    String title = "Photo roast " + esc(score) + "/100: " + headline;
    String desc = headline + " Comedy roast from Ugly Schmucks. Personality still beats the picture.";
    return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
        + "<title>" + title + "</title>"
        + "<meta name=\"robots\" content=\"noindex\">"
        + "<meta property=\"og:title\" content=\"" + title + "\">"
        + "<meta property=\"og:description\" content=\"" + desc + "\">"
        + "<meta property=\"og:image\" content=\"" + image + "\">"
        + "<meta property=\"og:image:secure_url\" content=\"" + image + "\">"
        + "<meta property=\"og:image:width\" content=\"" + PhotoRoastShareCard.WIDTH + "\">"
        + "<meta property=\"og:image:height\" content=\"" + PhotoRoastShareCard.HEIGHT + "\">"
        + "<meta property=\"og:image:type\" content=\"image/jpeg\">"
        + "<meta property=\"og:url\" content=\"" + dest + "\">"
        + "<meta property=\"og:type\" content=\"website\">"
        + "<meta property=\"og:site_name\" content=\"Ugly Schmucks\">"
        + "<meta name=\"twitter:card\" content=\"summary_large_image\">"
        + "<meta name=\"twitter:title\" content=\"" + title + "\">"
        + "<meta name=\"twitter:description\" content=\"" + desc + "\">"
        + "<meta name=\"twitter:image\" content=\"" + image + "\">"
        + "<meta http-equiv=\"refresh\" content=\"0;url=" + dest + "\">"
        + "<link rel=\"canonical\" href=\"" + dest + "\">"
        + "</head><body>"
        + "<p>" + title + "</p>"
        + "<p><img src=\"" + image + "\" alt=\"Shared photo roast preview\" style=\"max-width:100%\"></p>"
        + "<p>" + headline + "</p>"
        + "<p><a href=\"" + dest + "\">Open this roast</a></p>"
        + "</body></html>";
  }

  /** Generic photo-roast preview used when a share token is missing or expired. */
  public String genericCardHtml(String pageUrl) {
    String dest = esc(pageUrl == null || pageUrl.trim().isEmpty() ? publicPage : pageUrl);
    String title = "Roast my photo | Ugly Schmucks";
    String desc = "Upload a photo for a free comedy roast and a joke score. Sharp, silly, and personality still beats the picture.";
    return "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\">"
        + "<title>" + title + "</title>"
        + "<meta name=\"robots\" content=\"noindex\">"
        + "<meta property=\"og:title\" content=\"" + title + "\">"
        + "<meta property=\"og:description\" content=\"" + desc + "\">"
        + "<meta property=\"og:url\" content=\"" + dest + "\">"
        + "<meta property=\"og:type\" content=\"website\">"
        + "<meta property=\"og:site_name\" content=\"Ugly Schmucks\">"
        + "<meta name=\"twitter:card\" content=\"summary\">"
        + "<meta name=\"twitter:title\" content=\"" + title + "\">"
        + "<meta name=\"twitter:description\" content=\"" + desc + "\">"
        + "<meta http-equiv=\"refresh\" content=\"0;url=" + dest + "\">"
        + "<link rel=\"canonical\" href=\"" + dest + "\">"
        + "</head><body>"
        + "<p>" + title + "</p>"
        + "<p><a href=\"" + dest + "\">Open the photo roast</a></p>"
        + "</body></html>";
  }

  @Scheduled(fixedDelay = 60L * 60L * 1000L)
  public void cleanup() {
    if (store != null) store.deleteExpired(System.currentTimeMillis());
  }

  private ShareRecordOrNull load(String token) {
    if (!enabled() || token == null || !token.matches(TOKEN_RE)) return null;
    PhotoRoastShareStore.ShareRecord rec = store.get(token);
    if (rec == null) return null;
    if (rec.expiresAt <= System.currentTimeMillis()) {
      store.delete(token);
      return null;
    }
    return new ShareRecordOrNull(rec.json, rec.expiresAt);
  }

  private void verifyProof(String proof, byte[] raw, Map<String, Object> result) {
    if (proof == null) throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    String[] parts = proof.split("\\.");
    if (parts.length != 4) throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    long exp;
    try { exp = Long.parseLong(parts[0]); } catch (Exception e) {
      throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    }
    if (exp < System.currentTimeMillis()) {
      throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    }
    String body = parts[0] + "." + parts[1] + "." + parts[2];
    if (!hmac(body).equals(parts[3]) || !sha256(raw).equals(parts[1]) || !resultDigest(result).equals(parts[2])) {
      throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    }
  }

  private Map<String, Object> parseResult(String resultJson) {
    try {
      @SuppressWarnings("unchecked")
      Map<String, Object> parsed = mapper.readValue(resultJson == null ? "{}" : resultJson, Map.class);
      return parsed;
    } catch (Exception e) {
      throw new IllegalArgumentException("This roast can no longer be shared with the photo. Roast it again.");
    }
  }

  String resultDigest(Map<String, Object> result) {
    StringBuilder sb = new StringBuilder();
    sb.append(result.get("score")).append('|');
    sb.append(result.get("headline")).append('|');
    Object jokes = result.get("jokes");
    if (jokes instanceof List) {
      for (Object j : (List<?>) jokes) sb.append(j).append('\n');
    }
    sb.append('|').append(result.get("pose"));
    sb.append('|').append(result.get("expression"));
    sb.append('|').append(result.get("background"));
    sb.append('|').append(result.get("lighting"));
    sb.append('|').append(result.get("framing"));
    sb.append('|').append(result.get("faceFound"));
    return sha256(sb.toString().getBytes(StandardCharsets.UTF_8));
  }

  private String newToken() {
    byte[] buf = new byte[24];
    random.nextBytes(buf);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(buf);
  }

  private String apiPreviewUrl(String token) {
    return "/api/photo-roast/share/" + token + "/preview";
  }

  private PhotoRoastShareStore openStore(String bucket, String dir) {
    String b = bucket == null ? "" : bucket.trim();
    if (!b.isEmpty()) {
      if ("trojan-faces".equalsIgnoreCase(b) || "dating-bucket".equalsIgnoreCase(b)) {
        throw new IllegalStateException("Photo roast shares need a dedicated bucket");
      }
      return new S3PhotoRoastShareStore(b);
    }
    String d = dir == null ? "" : dir.trim();
    if (!d.isEmpty()) return new FilePhotoRoastShareStore(new File(d));
    return null;
  }

  private String hmac(String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    } catch (Exception e) {
      throw new IllegalStateException("share_unavailable");
    }
  }

  static String sha256(byte[] raw) {
    try {
      byte[] dig = MessageDigest.getInstance("SHA-256").digest(raw);
      StringBuilder sb = new StringBuilder();
      for (byte b : dig) sb.append(String.format("%02x", b & 0xff));
      return sb.toString();
    } catch (Exception e) {
      throw new IllegalStateException("share_unavailable");
    }
  }

  private static void roastWipe(byte[] b) {
    if (b != null) java.util.Arrays.fill(b, (byte) 0);
  }

  private static String esc(String s) {
    if (s == null) return "";
    return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }

  private static final class ShareRecordOrNull {
    final String json;
    final long expiresAt;
    ShareRecordOrNull(String json, long expiresAt) {
      this.json = json;
      this.expiresAt = expiresAt;
    }
  }
}
