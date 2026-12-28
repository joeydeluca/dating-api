package com.joe.dating.domain.photorating;

import com.amazonaws.services.rekognition.AmazonRekognition;
import com.amazonaws.services.rekognition.AmazonRekognitionClientBuilder;
import com.amazonaws.services.rekognition.model.Attribute;
import com.amazonaws.services.rekognition.model.BoundingBox;
import com.amazonaws.services.rekognition.model.DetectFacesRequest;
import com.amazonaws.services.rekognition.model.DetectFacesResult;
import com.amazonaws.services.rekognition.model.DetectModerationLabelsRequest;
import com.amazonaws.services.rekognition.model.DetectModerationLabelsResult;
import com.amazonaws.services.rekognition.model.FaceDetail;
import com.amazonaws.services.rekognition.model.Image;
import com.amazonaws.services.rekognition.model.ImageQuality;
import com.amazonaws.services.rekognition.model.ModerationLabel;
import com.amazonaws.services.rekognition.model.Pose;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.nio.ByteBuffer;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Uses the existing AWS Rekognition account already used for member-photo
 * moderation. Image bytes stay in memory and are never written to S3.
 */
@Component
public class RekognitionPhotoAnalyzer implements PhotoFaceAnalyzer {
    private final Logger logger = LoggerFactory.getLogger(RekognitionPhotoAnalyzer.class);

    private static final Set<String> BANNED = new HashSet<String>() {{
        add("Explicit Nudity");
        add("Violence");
        add("Visually Disturbing");
        add("Drugs");
        add("Hate Symbols");
    }};

    @Override
    public FaceSignals analyze(byte[] imageBytes) {
        AmazonRekognition client = AmazonRekognitionClientBuilder.defaultClient();
        ByteBuffer buffer = ByteBuffer.wrap(imageBytes);
        try {
            moderate(client, buffer);
            buffer.rewind();
            DetectFacesResult faces = client.detectFaces(new DetectFacesRequest()
                    .withImage(new Image().withBytes(buffer))
                    .withAttributes(Attribute.ALL));
            List<FaceDetail> details = faces.getFaceDetails();
            if (details == null || details.isEmpty()) {
                return FaceSignals.noFace("rekognition");
            }
            FaceDetail best = largest(details);
            BoundingBox box = best.getBoundingBox();
            ImageQuality quality = best.getQuality();
            Pose pose = best.getPose();
            float brightness = quality != null && quality.getBrightness() != null ? quality.getBrightness() : 50f;
            float sharpness = quality != null && quality.getSharpness() != null ? quality.getSharpness() : 50f;
            float width = box != null && box.getWidth() != null ? box.getWidth() : 0.3f;
            float height = box != null && box.getHeight() != null ? box.getHeight() : 0.3f;
            float left = box != null && box.getLeft() != null ? box.getLeft() : 0.35f;
            float top = box != null && box.getTop() != null ? box.getTop() : 0.2f;
            float yaw = pose != null && pose.getYaw() != null ? pose.getYaw() : 0f;
            float pitch = pose != null && pose.getPitch() != null ? pose.getPitch() : 0f;
            float roll = pose != null && pose.getRoll() != null ? pose.getRoll() : 0f;
            boolean smile = best.getSmile() != null && Boolean.TRUE.equals(best.getSmile().getValue());
            boolean eyesOpen = best.getEyesOpen() == null || Boolean.TRUE.equals(best.getEyesOpen().getValue());
            return new FaceSignals(true, details.size(), brightness, sharpness, width, height, left, top,
                    yaw, pitch, roll, smile, eyesOpen, "rekognition");
        } catch (PhotoRatingException e) {
            throw e;
        } catch (Exception e) {
            logger.error("Rekognition photo rating failed", e);
            throw new PhotoRatingException("scoring_unavailable",
                    "The photo rater is taking a break. Please try again in a minute.", 503);
        }
    }

    private void moderate(AmazonRekognition client, ByteBuffer buffer) {
        DetectModerationLabelsResult result = client.detectModerationLabels(
                new DetectModerationLabelsRequest()
                        .withImage(new Image().withBytes(buffer))
                        .withMinConfidence(75F));
        List<ModerationLabel> labels = result.getModerationLabels();
        if (labels == null) {
            return;
        }
        for (ModerationLabel label : labels) {
            String parent = label.getParentName();
            String name = label.getName();
            if (BANNED.contains(parent) || BANNED.contains(name)) {
                throw new PhotoRatingException("inappropriate",
                        "That photo cannot be rated here. Please try a different picture.", 400);
            }
        }
    }

    private FaceDetail largest(List<FaceDetail> details) {
        FaceDetail best = details.get(0);
        float bestArea = area(best);
        for (int i = 1; i < details.size(); i++) {
            float next = area(details.get(i));
            if (next > bestArea) {
                best = details.get(i);
                bestArea = next;
            }
        }
        return best;
    }

    private float area(FaceDetail face) {
        if (face.getBoundingBox() == null) {
            return 0f;
        }
        Float w = face.getBoundingBox().getWidth();
        Float h = face.getBoundingBox().getHeight();
        return (w == null ? 0f : w) * (h == null ? 0f : h);
    }
}
