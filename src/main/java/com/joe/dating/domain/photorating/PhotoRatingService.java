package com.joe.dating.domain.photorating;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PhotoRatingService {
    private final Logger logger = LoggerFactory.getLogger(PhotoRatingService.class);
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final int MAX_DIMENSION = 4096;

    private final RekognitionPhotoAnalyzer rekognition;
    private final LocalPhotoAnalyzer local;

    @Value("${photo.rating.enabled:true}")
    boolean enabled;

    @Value("${photo.rating.local-fallback:false}")
    boolean localFallback;

    public PhotoRatingService(RekognitionPhotoAnalyzer rekognition, LocalPhotoAnalyzer local) {
        this.rekognition = rekognition;
        this.local = local;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Map<String, Object> rate(MultipartFile file) {
        if (!enabled) {
            throw new PhotoRatingException("disabled", "The photo rater is offline right now.", 503);
        }
        byte[] bytes = readAndValidate(file);
        try {
            FaceSignals signals = analyze(bytes);
            if (!signals.faceFound) {
                throw new PhotoRatingException("no_face",
                        "We could not find a face in that photo. Try a clear, well-lit picture of you looking toward the camera.", 400);
            }
            return buildResult(signals);
        } finally {
            Arrays.fill(bytes, (byte) 0);
        }
    }

    FaceSignals analyze(byte[] bytes) {
        if (localFallback) {
            logger.info("photo-rating using local fallback analyzer");
            return local.analyze(bytes);
        }
        return rekognition.analyze(bytes);
    }

    byte[] readAndValidate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new PhotoRatingException("missing_file", "Choose a photo first.", 400);
        }
        if (file.getSize() > MAX_BYTES) {
            throw new PhotoRatingException("too_large", "Please use a photo smaller than 5 MB.", 413);
        }
        byte[] bytes;
        try {
            bytes = file.getBytes();
        } catch (Exception e) {
            throw new PhotoRatingException("unreadable", "That photo could not be read. Please try a JPEG or PNG photo.", 400);
        }
        if (bytes.length > MAX_BYTES) {
            throw new PhotoRatingException("too_large", "Please use a photo smaller than 5 MB.", 413);
        }
        if (!isJpegOrPng(bytes)) {
            throw new PhotoRatingException("bad_type", "Please upload a JPEG or PNG photo.", 400);
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image == null) {
                throw new PhotoRatingException("unreadable", "That photo could not be read. Please try a JPEG or PNG photo.", 400);
            }
            if (image.getWidth() > MAX_DIMENSION || image.getHeight() > MAX_DIMENSION) {
                throw new PhotoRatingException("too_large", "Please use a photo that is 4096 pixels or smaller on each side.", 400);
            }
            if (image.getWidth() < 80 || image.getHeight() < 80) {
                throw new PhotoRatingException("too_small", "That photo is too small to rate. Try a clearer picture.", 400);
            }
        } catch (PhotoRatingException e) {
            throw e;
        } catch (Exception e) {
            throw new PhotoRatingException("unreadable", "That photo could not be read. Please try a JPEG or PNG photo.", 400);
        }
        logger.info("photo-rating accepted sizeBytes=" + bytes.length);
        return bytes;
    }

    static boolean isJpegOrPng(byte[] bytes) {
        if (bytes == null || bytes.length < 8) {
            return false;
        }
        boolean jpeg = (bytes[0] & 0xff) == 0xff && (bytes[1] & 0xff) == 0xd8 && (bytes[2] & 0xff) == 0xff;
        boolean png = (bytes[0] & 0xff) == 0x89 && bytes[1] == 0x50 && bytes[2] == 0x4e && bytes[3] == 0x47;
        return jpeg || png;
    }

    Map<String, Object> buildResult(FaceSignals s) {
        int lighting = scoreLighting(s.brightness);
        int sharpness = scoreSharpness(s.sharpness);
        int framing = scoreFraming(s);
        int expression = scoreExpression(s);
        int score = clamp(Math.round(lighting * 0.28f + sharpness * 0.22f + framing * 0.28f + expression * 0.22f), 48, 96);

        List<String> tips = new ArrayList<String>();
        if (lighting < 70) {
            tips.add(s.brightness < 45
                    ? "The photo looks a little dark. Face a window or lamp so your eyes catch the light."
                    : "The light is a bit harsh. Soft side-light usually looks kinder than overhead glare.");
        }
        if (sharpness < 70) {
            tips.add("The shot is a little soft. Hold still, tap to focus on your eyes, and try again.");
        }
        if (framing < 70) {
            tips.add(framingTip(s));
        }
        if (expression < 70) {
            tips.add(!s.eyesOpen
                    ? "A blink stole the moment. Try one more with your eyes open and a relaxed half-smile."
                    : "A small, genuine smile usually reads warmer than a posed grin or a serious stare.");
        }
        if (tips.isEmpty()) {
            tips.add("This is already a clear, friendly photo. Keep the same light and let your personality do the talking.");
        }

        String comment = commentFor(score, s, lighting, framing, expression);
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("score", score);
        body.put("comment", comment);
        body.put("tips", tips);
        body.put("lighting", lighting);
        body.put("framing", framing);
        body.put("expression", expression);
        body.put("entertainment", true);
        body.put("disclaimer", "This score is entertainment, not a measurement of attractiveness. Ugly Schmucks cares more about personality.");
        if (s.faceCount > 1) {
            body.put("note", "We scored the largest face in the photo.");
        }
        body.put("photoStored", false);
        return body;
    }

    private int scoreLighting(float brightness) {
        if (brightness >= 48 && brightness <= 78) return 92;
        if (brightness >= 38 && brightness <= 86) return 78;
        if (brightness >= 28 && brightness <= 92) return 64;
        return 52;
    }

    private int scoreSharpness(float sharpness) {
        if (sharpness >= 60) return 92;
        if (sharpness >= 40) return 80;
        if (sharpness >= 22) return 66;
        return 52;
    }

    private int scoreFraming(FaceSignals s) {
        float cx = s.faceLeft + s.faceWidth / 2f;
        float cy = s.faceTop + s.faceHeight / 2f;
        float size = Math.max(s.faceWidth, s.faceHeight);
        int score = 88;
        if (size < 0.18f) score -= 22;
        else if (size < 0.26f) score -= 10;
        else if (size > 0.78f) score -= 12;
        if (Math.abs(cx - 0.5f) > 0.22f) score -= 12;
        else if (Math.abs(cx - 0.5f) > 0.14f) score -= 6;
        if (cy < 0.22f || cy > 0.72f) score -= 8;
        if (Math.abs(s.yaw) > 28 || Math.abs(s.pitch) > 24) score -= 10;
        else if (Math.abs(s.yaw) > 16 || Math.abs(s.pitch) > 14) score -= 5;
        return clamp(score, 48, 96);
    }

    private int scoreExpression(FaceSignals s) {
        int score = 74;
        if (s.smile) score += 12;
        if (s.eyesOpen) score += 8;
        else score -= 16;
        if (Math.abs(s.roll) > 18) score -= 6;
        return clamp(score, 48, 96);
    }

    private String framingTip(FaceSignals s) {
        float size = Math.max(s.faceWidth, s.faceHeight);
        if (size < 0.22f) {
            return "Step a little closer, or crop so your face fills more of the frame.";
        }
        if (size > 0.78f) {
            return "Give the camera a bit more room — a little space around your head looks more relaxed.";
        }
        return "Centre your face and look toward the camera. A straight-on crop usually feels friendlier.";
    }

    private String commentFor(int score, FaceSignals s, int lighting, int framing, int expression) {
        if (lighting < 68 && s.brightness < 45) {
            return "The lighting is doing you no favours, but the photo still has a friendly spark. A brighter spot would help — and personality still wins here.";
        }
        if (framing < 68) {
            return "Fun photo energy. A tighter, more centred crop would let people actually meet your eyes.";
        }
        if (expression >= 84 && s.smile) {
            return "That smile is doing real work. This is a warm, easy photo — the kind that invites a conversation.";
        }
        if (score >= 84) {
            return "Clear, friendly, and easy to look at. The camera likes this one. Come for the score, stay for the personality.";
        }
        if (score >= 70) {
            return "Solid everyday photo. A little more light or a softer smile could lift it, but nobody here is grading cheekbones.";
        }
        return "The photo can be improved, and that is allowed. Better light and a relaxed expression go a long way — then let people meet the person, not the pixels.";
    }

    private int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }
}
