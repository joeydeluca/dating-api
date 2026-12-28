package com.joe.dating.domain.photoroast;

import org.junit.Test;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.converter.StringHttpMessageConverter;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.client.RestTemplate;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Map;

import static org.junit.Assert.*;

public class PhotoRoastServiceTest {
  PhotoRoastService s = new PhotoRoastService();

  @Test public void rejectsEmpty() {
    try {
      s.readAndValidate(new MockMultipartFile("file", "x.jpg", "image/jpeg", new byte[0]));
      fail();
    } catch (IllegalArgumentException e) {
      assertTrue(e.getMessage().toLowerCase().contains("jpeg") || e.getMessage().toLowerCase().contains("photo"));
    }
  }

  @Test public void rejectsTextDisguisedAsJpeg() {
    try {
      s.readAndValidate(new MockMultipartFile("file", "notes.jpg", "image/jpeg", "not a photo".getBytes()));
      fail();
    } catch (IllegalArgumentException e) {
      assertTrue(e.getMessage().contains("JPEG or PNG"));
    }
  }

  @Test public void acceptsPngAndJpegMagic() throws Exception {
    byte[] png = pngBytes(80, 80, Color.PINK);
    byte[] jpg = jpegBytes(80, 80, Color.ORANGE);
    assertArrayEquals(png, s.readAndValidate(new MockMultipartFile("file", "a.png", "image/png", png)));
    assertArrayEquals(jpg, s.readAndValidate(new MockMultipartFile("file", "a.jpg", "image/jpeg", jpg)));
  }

  @Test public void rejectsTinyImage() throws Exception {
    try {
      s.decode(pngBytes(16, 16, Color.BLACK));
      fail("tiny image should have been rejected");
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().toLowerCase().contains("small"));
    }
  }

  @Test public void rejectsHugeDimensions() throws Exception {
    // 8000x8000 = 64MP > 50MP cap, even though the PNG file itself is small.
    try {
      s.decode(pngBytes(8000, 8000, Color.BLACK));
      fail("huge-dimension image should have been rejected");
    } catch (IllegalArgumentException expected) {
      assertTrue(expected.getMessage().toLowerCase().contains("too large"));
    }
  }

  @Test public void parseJsonFromFence() {
    Map<String, Object> r = s.parseRoast("```json\n{\"score\":77,\"headline\":\"Hat vs lamp\",\"jokes\":[\"The lamp is winning.\"],\"faceFound\":true}\n```");
    assertEquals(77, r.get("score"));
    assertEquals("Hat vs lamp", r.get("headline"));
  }

  @Test public void mockVariesAndCanMissFace() throws Exception {
    s.mock = true;
    BufferedImage red = s.decode(jpegBytes(64, 64, Color.RED));
    BufferedImage busy = busyImage();
    Map<String, Object> a = s.sanitize(s.mockRoast(red, jpegBytes(64, 64, Color.RED)));
    Map<String, Object> b = s.sanitize(s.mockRoast(busy, jpegBytesFrom(busy)));
    assertEquals(false, a.get("faceFound"));
    assertNotNull(a.get("score"));
    assertNotNull(a.get("jokes"));
    assertEquals(false, a.get("photoStored"));
    assertTrue(((Number) a.get("score")).intValue() >= 1);
    assertTrue(((Number) b.get("score")).intValue() <= 40);
    assertTrue(a.get("jokes").toString().length() > 10);
    assertNotEquals(a.get("score").toString() + a.get("headline"), b.get("score").toString() + b.get("headline"));
    assertTrue(String.valueOf(a.get("closer")).contains("good fit for Ugly Schmucks"));
    assertTrue(String.valueOf(a.get("closer")).toLowerCase().contains("join"));
  }

  @Test public void disabledWithoutKey() {
    s.aiEnabled = false;
    s.apiKey = "";
    s.mock = false;
    assertFalse(s.isConfigured());
  }

  @Test public void extractJsonHandlesNoise() {
    assertEquals("{\"score\":1}", PhotoRoastService.extractJson("here {\"score\":1} thanks"));
  }

  static byte[] pngBytes(int w, int h, Color c) throws Exception {
    return write(w, h, c, "png");
  }
  static byte[] jpegBytes(int w, int h, Color c) throws Exception {
    return write(w, h, c, "jpg");
  }
  @Test public void aiResponsesAreReadAsUtf8() {
    RestTemplate rt = s.timedRestTemplate();
    boolean found = false;
    for (HttpMessageConverter<?> converter : rt.getMessageConverters()) {
      if (converter instanceof StringHttpMessageConverter) {
        assertEquals(StandardCharsets.UTF_8, ((StringHttpMessageConverter) converter).getDefaultCharset());
        found = true;
      }
    }
    assertTrue(found);
  }

  static byte[] write(int w, int h, Color c, String fmt) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(c); g.fillRect(0, 0, w, h); g.dispose();
    return jpegOrPng(img, fmt);
  }
  static BufferedImage busyImage() {
    BufferedImage img = new BufferedImage(96, 96, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < 96; y++) for (int x = 0; x < 96; x++) img.setRGB(x, y, (x * 40 + y * 17) << 8 | (x * 13));
    return img;
  }
  static byte[] jpegBytesFrom(BufferedImage img) throws Exception { return jpegOrPng(img, "jpg"); }
  static byte[] jpegOrPng(BufferedImage img, String fmt) throws Exception {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(img, fmt, out);
    return out.toByteArray();
  }
}
