package com.joe.dating.domain.photorating;

import org.junit.Before;
import org.junit.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class PhotoRatingServiceTest {
    private PhotoRatingService service;

    @Before
    public void setUp() {
        service = new PhotoRatingService(new RekognitionPhotoAnalyzer(), new LocalPhotoAnalyzer());
        service.enabled = true;
        service.localFallback = true;
    }

    @Test
    public void rejectsMissingFile() {
        try {
            service.rate(null);
            fail();
        } catch (PhotoRatingException e) {
            assertEquals("missing_file", e.getCode());
        }
    }

    @Test
    public void rejectsGifBytes() throws Exception {
        MockMultipartFile file = new MockMultipartFile("file", "x.gif", "image/gif", "GIF89a-not-a-photo".getBytes("US-ASCII"));
        try {
            service.rate(file);
            fail();
        } catch (PhotoRatingException e) {
            assertEquals("bad_type", e.getCode());
        }
    }

    @Test
    public void rejectsOversizedFile() {
        byte[] huge = new byte[PhotoRatingService.MAX_BYTES + 10];
        huge[0] = (byte) 0xff;
        huge[1] = (byte) 0xd8;
        huge[2] = (byte) 0xff;
        MockMultipartFile file = new MockMultipartFile("file", "big.jpg", "image/jpeg", huge);
        try {
            service.rate(file);
            fail();
        } catch (PhotoRatingException e) {
            assertEquals("too_large", e.getCode());
        }
    }

    @Test
    public void noFaceOnBlankImage() throws Exception {
        MockMultipartFile file = png("blank.png", solid(180, 180, Color.BLUE));
        try {
            service.rate(file);
            fail();
        } catch (PhotoRatingException e) {
            assertEquals("no_face", e.getCode());
        }
    }

    @Test
    public void scoresPortraitLikeImage() throws Exception {
        MockMultipartFile file = png("face.png", portrait());
        Map<String, Object> result = service.rate(file);
        int score = ((Number) result.get("score")).intValue();
        assertTrue(score >= 48 && score <= 96);
        assertTrue(result.get("comment").toString().length() > 20);
        assertEquals(Boolean.FALSE, result.get("photoStored"));
        assertEquals(Boolean.TRUE, result.get("entertainment"));
        assertFalse(result.get("comment").toString().toLowerCase().contains("ugly"));
    }

    @Test
    public void jpegAndPngMagic() throws Exception {
        assertTrue(PhotoRatingService.isJpegOrPng(jpegBytes(portrait())));
        assertTrue(PhotoRatingService.isJpegOrPng(pngBytes(portrait())));
        assertFalse(PhotoRatingService.isJpegOrPng(new byte[] {1, 2, 3, 4, 5, 6, 7, 8}));
    }

    private MockMultipartFile png(String name, BufferedImage image) throws Exception {
        return new MockMultipartFile("file", name, "image/png", pngBytes(image));
    }

    private byte[] pngBytes(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    private byte[] jpegBytes(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", out);
        return out.toByteArray();
    }

    private BufferedImage solid(int w, int h, Color color) {
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(color);
        g.fillRect(0, 0, w, h);
        g.dispose();
        return image;
    }

    private BufferedImage portrait() {
        BufferedImage image = solid(240, 280, new Color(40, 70, 110));
        Graphics2D g = image.createGraphics();
        g.setColor(new Color(214, 164, 132));
        g.fillOval(60, 40, 120, 150);
        g.setColor(new Color(50, 30, 20));
        g.fillOval(90, 90, 16, 12);
        g.fillOval(134, 90, 16, 12);
        g.fillArc(95, 130, 50, 24, 200, 140);
        g.dispose();
        return image;
    }
}
