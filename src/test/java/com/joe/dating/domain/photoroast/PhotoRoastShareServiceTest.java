package com.joe.dating.domain.photoroast;

import org.junit.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;

import static org.junit.Assert.*;

public class PhotoRoastShareServiceTest {
  @Test public void storesOnlyAfterConsentAndStripsToJpeg() throws Exception {
    File dir = Files.createTempDirectory("roast-share").toFile();
    PhotoRoastService roast = new PhotoRoastService();
    PhotoRoastShareService shares = new PhotoRoastShareService(
        roast, new FilePhotoRoastShareStore(dir), "test-secret", 10, "https://www.uglyschmucks.com/photo-roast");
    byte[] png = pngBytes(80, 80, Color.MAGENTA);
    MockMultipartFile file = new MockMultipartFile("file", "face.png", "image/png", png);
    Map<String, Object> result = roast.sanitize(sample());
    String proof = shares.issueProof(png, result);
    try {
      shares.create(file, proof, json(result), false);
      fail("consent required");
    } catch (IllegalArgumentException e) {
      assertTrue(e.getMessage().toLowerCase().contains("link"));
    }
    Map<String, Object> created = shares.create(file, proof, json(result), true);
    String token = String.valueOf(created.get("token"));
    assertEquals(32, token.length());
    Map<String, Object> loaded = shares.read(token);
    assertEquals(result.get("headline"), loaded.get("headline"));
    byte[] stored = shares.photo(token);
    assertTrue(PhotoRoastService.isJpeg(stored));
    assertNull(shares.read("not-a-real-token"));
    byte[] preview = shares.preview(token);
    assertTrue(PhotoRoastService.isJpeg(preview));
    BufferedImage card = ImageIO.read(new java.io.ByteArrayInputStream(preview));
    assertEquals(1200, card.getWidth());
    assertEquals(630, card.getHeight());
    String html = shares.cardHtml(token, "https://www.uglyschmucks.com/photo-roast?share=" + token + "&utm_source=share");
    assertTrue(html.contains("summary_large_image"));
    assertTrue(html.contains("/preview"));
    assertTrue(html.contains("Kitchen lighting filed a complaint"));
    assertTrue(html.contains("og:title"));
    String missing = shares.cardHtml("abcdefghijklmnopqrstuvwxyz123456", "https://www.uglyschmucks.com/photo-roast");
    assertTrue(missing.contains("Roast my photo | Ugly Schmucks"));
    assertFalse(missing.contains("summary_large_image"));
    assertNull(shares.preview("abcdefghijklmnopqrstuvwxyz123456"));
  }

  @Test public void rejectsMismatchedPhoto() throws Exception {
    File dir = Files.createTempDirectory("roast-share").toFile();
    PhotoRoastService roast = new PhotoRoastService();
    PhotoRoastShareService shares = new PhotoRoastShareService(
        roast, new FilePhotoRoastShareStore(dir), "test-secret", 10, "https://www.uglyschmucks.com/photo-roast");
    byte[] png = pngBytes(80, 80, Color.MAGENTA);
    byte[] other = pngBytes(80, 80, Color.CYAN);
    Map<String, Object> result = roast.sanitize(sample());
    String proof = shares.issueProof(png, result);
    try {
      shares.create(new MockMultipartFile("file", "other.png", "image/png", other), proof, json(result), true);
      fail("mismatched photo");
    } catch (IllegalArgumentException e) {
      assertTrue(e.getMessage().contains("Roast it again"));
    }
  }

  @Test public void expiredShareIsDeleted() throws Exception {
    File dir = Files.createTempDirectory("roast-share").toFile();
    FilePhotoRoastShareStore store = new FilePhotoRoastShareStore(dir);
    store.put("abcdefghijklmnopqrstuvwxyz123456", new byte[] {1, 2, 3}, "{\"score\":12}", System.currentTimeMillis() - 1000);
    PhotoRoastShareService shares = new PhotoRoastShareService(
        new PhotoRoastService(), store, "test-secret", 10, "https://www.uglyschmucks.com/photo-roast");
    assertNull(shares.read("abcdefghijklmnopqrstuvwxyz123456"));
    assertNull(store.get("abcdefghijklmnopqrstuvwxyz123456"));
  }

  private static Map<String, Object> sample() {
    Map<String, Object> m = new java.util.LinkedHashMap<String, Object>();
    m.put("score", 22);
    m.put("headline", "Kitchen lighting filed a complaint");
    m.put("jokes", java.util.Arrays.asList("The sink asked for a retake."));
    m.put("faceFound", true);
    return m;
  }

  private static String json(Map<String, Object> result) throws Exception {
    return new com.fasterxml.jackson.databind.ObjectMapper().writeValueAsString(result);
  }

  static byte[] pngBytes(int w, int h, Color c) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(c);
    g.fillRect(0, 0, w, h);
    g.dispose();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(img, "png", out);
    return out.toByteArray();
  }
}
