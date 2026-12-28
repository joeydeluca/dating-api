package com.joe.dating.domain.photorating;

import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

/**
 * Offline fallback used only when PHOTO_RATING_LOCAL_FALLBACK=true.
 * Scores lighting, sharpness, and a simple centre-subject check from pixels.
 * Production stays on Rekognition.
 */
@Component
public class LocalPhotoAnalyzer {
    public FaceSignals analyze(byte[] imageBytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(imageBytes));
            if (image == null) {
                throw new PhotoRatingException("unreadable",
                        "That photo could not be read. Please try a JPEG or PNG photo.", 400);
            }
            int w = image.getWidth();
            int h = image.getHeight();
            long brightnessSum = 0;
            long samples = 0;
            double sharpAcc = 0;
            int skin = 0;
            int centre = 0;
            int minX = w, minY = h, maxX = 0, maxY = 0;
            int step = Math.max(1, Math.min(w, h) / 160);
            for (int y = 1; y < h - 1; y += step) {
                for (int x = 1; x < w - 1; x += step) {
                    int rgb = image.getRGB(x, y);
                    int r = (rgb >> 16) & 0xff;
                    int g = (rgb >> 8) & 0xff;
                    int b = rgb & 0xff;
                    int lum = (r * 3 + g * 4 + b) / 8;
                    brightnessSum += lum;
                    samples++;
                    int right = image.getRGB(x + 1, y);
                    int down = image.getRGB(x, y + 1);
                    int lumR = (((right >> 16) & 0xff) * 3 + ((right >> 8) & 0xff) * 4 + (right & 0xff)) / 8;
                    int lumD = (((down >> 16) & 0xff) * 3 + ((down >> 8) & 0xff) * 4 + (down & 0xff)) / 8;
                    sharpAcc += Math.abs(lum - lumR) + Math.abs(lum - lumD);
                    boolean inCentre = x > w * 0.2 && x < w * 0.8 && y > h * 0.1 && y < h * 0.85;
                    if (inCentre) {
                        centre++;
                        if (isSkin(r, g, b)) {
                            skin++;
                            if (x < minX) minX = x;
                            if (y < minY) minY = y;
                            if (x > maxX) maxX = x;
                            if (y > maxY) maxY = y;
                        }
                    }
                }
            }
            float brightness = samples == 0 ? 50f : (brightnessSum * 100f) / (samples * 255f);
            float sharpness = samples == 0 ? 50f : (float) Math.min(100.0, (sharpAcc / samples) * 4.0);
            float skinRatio = centre == 0 ? 0f : (skin * 1f) / centre;
            if (skinRatio < 0.08f || maxX <= minX || maxY <= minY) {
                return FaceSignals.noFace("local");
            }
            float faceLeft = minX / (float) w;
            float faceTop = minY / (float) h;
            float faceWidth = (maxX - minX) / (float) w;
            float faceHeight = (maxY - minY) / (float) h;
            return new FaceSignals(true, 1, brightness, sharpness, faceWidth, faceHeight, faceLeft, faceTop,
                    0f, 0f, 0f, brightness > 45f, true, "local");
        } catch (PhotoRatingException e) {
            throw e;
        } catch (Exception e) {
            throw new PhotoRatingException("unreadable",
                    "That photo could not be read. Please try a JPEG or PNG photo.", 400);
        }
    }

    private boolean isSkin(int r, int g, int b) {
        int y = (int) (0.299 * r + 0.587 * g + 0.114 * b);
        int cb = 128 + (int) (-0.168736 * r - 0.331264 * g + 0.5 * b);
        int cr = 128 + (int) (0.5 * r - 0.418688 * g - 0.081312 * b);
        return y > 40 && cr >= 133 && cr <= 173 && cb >= 77 && cb <= 127;
    }
}
