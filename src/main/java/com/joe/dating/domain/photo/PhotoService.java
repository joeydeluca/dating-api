package com.joe.dating.domain.photo;

import com.joe.dating.cloud.CloudStorage;
import com.joe.dating.cloud.RekognitionService;
import com.joe.dating.common.NiceTryException;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import org.imgscalr.Scalr;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;

import static com.joe.dating.config.CacheConfig.USER_BY_ID_CACHE;

@Component
public class PhotoService {
    private final Logger logger = LoggerFactory.getLogger(PhotoService.class);
    private final CloudStorage cloudStorage;
    private final PhotoRepository photoRepository;
    private final UserService userService;
    private final RekognitionService rekognitionService;

    private final int PHOTO_LARGE_WIDTH = 500;
    private final int PHOTO_MEDIUM_WIDTH = 191;
    private final int PHOTO_MEDIUM_HEIGHT = 212;

    public PhotoService(CloudStorage cloudStorage, PhotoRepository photoRepository, UserService userService, RekognitionService rekognitionService) {
        this.cloudStorage = cloudStorage;
        this.photoRepository = photoRepository;
        this.userService = userService;
        this.rekognitionService = rekognitionService;
    }

    public Photo createPhoto(Long profileId, MultipartFile file) throws IOException {
        // Phone-camera photos can be 4000px+/several MB; client now
        // downscales before upload, but never trust that. Log size/dims
        // (no filename/PII) so prod failures are diagnosable, validate
        // decodability, and use a lower-memory resize than ULTRA_QUALITY
        // (single t2.micro: full-size decode + ultra resize can OOM).
        BufferedImage originalImage;
        try {
            originalImage = ImageIO.read(file.getInputStream());
        } catch (Exception e) {
            logger.error("createPhoto: could not decode uploaded image. sizeBytes=" + file.getSize(), e);
            throw new ValidationException("file", "That photo could not be read. Please try a JPEG or PNG photo.");
        }
        if (originalImage == null) {
            logger.error("createPhoto: unsupported image format. sizeBytes=" + file.getSize()
                    + " contentType=" + file.getContentType());
            throw new ValidationException("file", "That photo format is not supported. Please try a JPEG or PNG photo.");
        }
        logger.info("createPhoto: sizeBytes=" + file.getSize()
                + " width=" + originalImage.getWidth() + " height=" + originalImage.getHeight());
        BufferedImage largeImage = Scalr.resize(originalImage, Scalr.Method.QUALITY,  Scalr.Mode.AUTOMATIC, PHOTO_LARGE_WIDTH);
        originalImage.flush();

        Photo photo = new Photo();
        photo.setProfileId(profileId);
        photo.setProfilePhoto(false);
        photo = photoRepository.save(photo);

        String s3filename = getLargePhotoFilename(photo.getId());

        try {
            cloudStorage.uploadImage(getInputStream(largeImage), s3filename);
            photo.setLargeFilename(s3filename);

            photo.incrementVersion();

            rekognitionService.executeImageModeration(s3filename);
            return photoRepository.save(photo);
        } catch (Exception e) {
            // Row was saved before upload (to get its id for the filename), so
            // any failure from here on must not leave an orphan row/object.
            // Cleanup is best effort and must not mask the original failure.
            try {
                cloudStorage.deleteImage(s3filename);
            } catch (Exception deleteException) {
                logger.error("Error deleting file from CloudStorage after failed createPhoto. filename=" + s3filename, deleteException);
            }
            try {
                photoRepository.delete(photo);
            } catch (Exception deleteException) {
                logger.error("Error deleting photo row after failed createPhoto. photoId=" + photo.getId(), deleteException);
            }
            logger.error("createPhoto failed after upload/moderation. filename=" + s3filename, e);
            throw e;
        }
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public Photo cropPhoto(Long userId, Long photoId, int x, int y, int width, int height) throws IOException {
        Photo photo = photoRepository.getOne(photoId);

        if(!userId.equals(photo.getProfileId())) {
            throw new NiceTryException();
        }

        URL largePhotoUrl = new URL(photo.getLargeUrl());
        BufferedImage largeImage = ImageIO.read(largePhotoUrl);

        BufferedImage largeCroppedImage = Scalr.crop(largeImage, x, y, width, height);
        BufferedImage mediumBufferedImage = Scalr.resize(largeCroppedImage, Scalr.Method.QUALITY,  Scalr.Mode.AUTOMATIC, PHOTO_MEDIUM_WIDTH, PHOTO_MEDIUM_HEIGHT);

        cloudStorage.uploadImage(getInputStream(mediumBufferedImage), getMediumPhotoFilename(photoId));
        photo.setMediumFilename(getMediumPhotoFilename(photoId));

        photo.incrementVersion();

        return photoRepository.save(photo);
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public Photo setProfilePhoto(Long userId, Long photoId) {
        Photo photo = photoRepository.getOne(photoId);

        if(!userId.equals(photo.getProfileId())) {
            throw new NiceTryException();
        }

        User user = userService.findOne(userId);
        if(user.getProfile().getPhotos() != null) {
            for(Photo p : user.getProfile().getPhotos()) {
                if (p.isProfilePhoto()) {
                    p.setProfilePhoto(false);
                    photoRepository.save(p);
                }
            }
        }

        photo.setProfilePhoto(true);

        if(!user.getProfile().getHasProfilePhoto()) {
            user.getProfile().setHasProfilePhoto(true);
            userService.save(user);
        }

        return photoRepository.save(photo);
    }

    @CacheEvict(cacheNames = USER_BY_ID_CACHE, key = "#userId")
    public void deletePhoto(Long userId, Long photoId) {
        Photo photo = photoRepository.getOne(photoId);

        if(!userId.equals(photo.getProfileId())) {
            throw new NiceTryException();
        }

        photoRepository.delete(photo);

        // hasProfilePhoto is only set when a photo is chosen as the profile
        // photo (setProfilePhoto clears any previous one), so deleting that
        // photo means there is no longer a profile photo.
        if(photo.isProfilePhoto()) {
            User user = userService.findOne(userId);
            if(user != null && user.getProfile() != null && user.getProfile().getHasProfilePhoto()) {
                user.getProfile().setHasProfilePhoto(false);
                userService.save(user);
            }
        }

        if(photo.getLargeFilename() != null) {
            try {
                cloudStorage.deleteImage(getLargePhotoFilename(photo.getId()));
            } catch (Exception e) {
                logger.error("Error deleting file from CloudStorage. large photoId=" + photoId, e);
            }
        }

        if(photo.getMediumFilename() != null) {
            try {
                cloudStorage.deleteImage(getMediumPhotoFilename(photo.getId()));
            } catch (Exception e) {
                logger.error("Error deleting file from CloudStorage. medium photoId=" + photoId, e);
            }
        }
    }

    private InputStream getInputStream(BufferedImage bufferedImage) throws IOException {
        ByteArrayOutputStream os = new ByteArrayOutputStream();
        ImageIO.write(bufferedImage, "jpg", os);
        return new ByteArrayInputStream(os.toByteArray());
    }

    private String getLargePhotoFilename(Long photoId) {
        return photoId + "_large.jpg";
    }

    private String getMediumPhotoFilename(Long photoId) {
        return photoId + "_medium.jpg";
    }

}
