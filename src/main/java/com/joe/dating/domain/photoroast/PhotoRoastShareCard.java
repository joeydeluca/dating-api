package com.joe.dating.domain.photoroast;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Builds the 1200x630 link-preview card for a shared photo roast.
 * The private share bucket is never exposed; callers serve these bytes
 * from the API.
 */
final class PhotoRoastShareCard {
  static final int WIDTH = 1200;
  static final int HEIGHT = 630;

  private PhotoRoastShareCard() {}

  static byte[] jpeg(byte[] photoJpeg, Object score, Object headline) {
    BufferedImage photo = null;
    try {
      if (photoJpeg != null && photoJpeg.length > 0) {
        photo = ImageIO.read(new ByteArrayInputStream(photoJpeg));
      }
    } catch (Exception ignored) {
      photo = null;
    }
    BufferedImage card = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = card.createGraphics();
    try {
      g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.setColor(new Color(0xfff7fa));
      g.fillRect(0, 0, WIDTH, HEIGHT);
      g.setColor(new Color(0x3b1032));
      g.fillRect(0, 0, WIDTH, 92);
      g.setColor(new Color(0xd81b60));
      g.fillRect(0, 92, WIDTH, 10);
      g.setColor(new Color(0xffd1e3));
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 28));
      g.drawString("UGLY SCHMUCKS PHOTO ROAST", 48, 58);

      int photoX = 48;
      int photoY = 140;
      int photoSize = 430;
      g.setColor(new Color(0x241428));
      g.fill(new RoundRectangle2D.Float(photoX - 4, photoY - 4, photoSize + 8, photoSize + 8, 28, 28));
      g.setClip(new RoundRectangle2D.Float(photoX, photoY, photoSize, photoSize, 22, 22));
      if (photo != null) {
        drawCover(g, photo, photoX, photoY, photoSize, photoSize);
      } else {
        g.setColor(new Color(0xffd1e3));
        g.fillRect(photoX, photoY, photoSize, photoSize);
      }
      g.setClip(null);

      int textX = 520;
      int textW = 632;
      g.setColor(new Color(0xd81b60));
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 92));
      String scoreText = score == null ? "" : String.valueOf(score);
      g.drawString(scoreText, textX, 250);
      int scoreW = g.getFontMetrics().stringWidth(scoreText);
      g.setColor(new Color(0x241428));
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 32));
      g.drawString("/100", textX + scoreW + 12, 242);
      g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
      g.setColor(new Color(0x777777));
      g.drawString("comedy roast score", textX + scoreW + 12, 272);

      g.setColor(new Color(0x241428));
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 36));
      drawWrapped(g, headline == null ? "Photo roast" : String.valueOf(headline), textX, 340, textW, 44, 4);

      g.setColor(new Color(0x3b1032));
      g.fillRect(0, 574, WIDTH, 56);
      g.setColor(Color.WHITE);
      g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
      g.drawString("www.uglyschmucks.com/photo-roast", 48, 610);
    } finally {
      g.dispose();
      if (photo != null) photo.flush();
    }
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream();
      ImageIO.write(card, "jpg", out);
      card.flush();
      return out.toByteArray();
    } catch (Exception e) {
      throw new IllegalStateException("share_unavailable");
    }
  }

  private static void drawCover(Graphics2D g, BufferedImage photo, int x, int y, int w, int h) {
    double scale = Math.max(w / (double) photo.getWidth(), h / (double) photo.getHeight());
    int dw = Math.max(1, (int) Math.round(photo.getWidth() * scale));
    int dh = Math.max(1, (int) Math.round(photo.getHeight() * scale));
    int dx = x + (w - dw) / 2;
    int dy = y + (h - dh) / 2;
    g.drawImage(photo, dx, dy, dw, dh, null);
  }

  private static void drawWrapped(Graphics2D g, String text, int x, int y, int maxWidth, int lineHeight, int maxLines) {
    FontMetrics fm = g.getFontMetrics();
    List<String> lines = wrap(fm, text == null ? "" : text.trim(), maxWidth);
    int n = Math.min(maxLines, lines.size());
    for (int i = 0; i < n; i++) {
      String line = lines.get(i);
      if (i == maxLines - 1 && lines.size() > maxLines) {
        while (line.length() > 1 && fm.stringWidth(line + "...") > maxWidth) {
          line = line.substring(0, line.length() - 1);
        }
        line = line + "...";
      }
      g.drawString(line, x, y + i * lineHeight);
    }
  }

  private static List<String> wrap(FontMetrics fm, String text, int maxWidth) {
    List<String> lines = new ArrayList<String>();
    if (text.isEmpty()) {
      lines.add("");
      return lines;
    }
    String[] words = text.split("\\s+");
    StringBuilder cur = new StringBuilder();
    for (int i = 0; i < words.length; i++) {
      String word = words[i];
      String next = cur.length() == 0 ? word : cur + " " + word;
      if (fm.stringWidth(next) <= maxWidth) {
        cur.setLength(0);
        cur.append(next);
      } else {
        if (cur.length() > 0) lines.add(cur.toString());
        cur.setLength(0);
        cur.append(word);
      }
    }
    if (cur.length() > 0) lines.add(cur.toString());
    return lines;
  }
}
