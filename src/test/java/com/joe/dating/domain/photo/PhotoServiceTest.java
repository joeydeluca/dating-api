package com.joe.dating.domain.photo;

import com.joe.dating.cloud.CloudStorage;
import com.joe.dating.cloud.RekognitionService;
import com.joe.dating.common.NiceTryException;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.Profile;
import org.junit.Before;
import org.junit.Test;
import org.springframework.web.multipart.MultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.Matchers.any;
import static org.mockito.Matchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class PhotoServiceTest {

    private CloudStorage cloudStorage;
    private PhotoRepository photoRepository;
    private UserService userService;
    private RekognitionService rekognitionService;
    private PhotoService service;

    @Before
    public void setUp() {
        cloudStorage = mock(CloudStorage.class);
        photoRepository = mock(PhotoRepository.class);
        userService = mock(UserService.class);
        rekognitionService = mock(RekognitionService.class);
        service = new PhotoService(cloudStorage, photoRepository, userService, rekognitionService);
    }

    private MultipartFile imageFile() throws Exception {
        BufferedImage image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream os = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", os);
        MultipartFile file = mock(MultipartFile.class);
        when(file.getInputStream()).thenReturn(new ByteArrayInputStream(os.toByteArray()));
        return file;
    }

    private Photo savedPhoto() {
        Photo photo = new Photo();
        photo.setId(42L);
        photo.setProfileId(1L);
        when(photoRepository.save(any(Photo.class))).thenReturn(photo);
        return photo;
    }

    @Test
    public void createPhoto_uploadFailure_deletesRowAndObjectAndRethrows() throws Exception {
        Photo photo = savedPhoto();
        RuntimeException uploadFailure = new RuntimeException("S3 down");
        doThrow(uploadFailure).when(cloudStorage).uploadImage(any(InputStream.class), eq("42_large.jpg"));

        try {
            service.createPhoto(1L, imageFile());
            fail("expected upload failure to be rethrown");
        } catch (RuntimeException e) {
            assertEquals(uploadFailure, e);
        }
        verify(cloudStorage).deleteImage("42_large.jpg");
        verify(photoRepository).delete(photo);
        verify(rekognitionService, never()).executeImageModeration(any(String.class));
    }

    @Test
    public void createPhoto_moderationFailure_deletesRowAndObjectAndRethrows() throws Exception {
        Photo photo = savedPhoto();
        RuntimeException moderationFailure = new RuntimeException("moderation rejected");
        doThrow(moderationFailure).when(rekognitionService).executeImageModeration("42_large.jpg");

        try {
            service.createPhoto(1L, imageFile());
            fail("expected moderation failure to be rethrown");
        } catch (RuntimeException e) {
            assertEquals(moderationFailure, e);
        }
        verify(cloudStorage).deleteImage("42_large.jpg");
        verify(photoRepository).delete(photo);
    }

    @Test
    public void createPhoto_cleanupFailure_doesNotMaskOriginalOrSkipRowDelete() throws Exception {
        Photo photo = savedPhoto();
        RuntimeException uploadFailure = new RuntimeException("S3 down");
        doThrow(uploadFailure).when(cloudStorage).uploadImage(any(InputStream.class), eq("42_large.jpg"));
        doThrow(new RuntimeException("delete failed too")).when(cloudStorage).deleteImage("42_large.jpg");

        try {
            service.createPhoto(1L, imageFile());
            fail("expected upload failure to be rethrown");
        } catch (RuntimeException e) {
            assertEquals(uploadFailure, e);
        }
        verify(photoRepository).delete(photo);
    }

    @Test(expected = NiceTryException.class)
    public void setProfilePhoto_otherUsersPhoto_rejected() {
        Photo photo = new Photo();
        photo.setProfileId(2L);
        when(photoRepository.getOne(99L)).thenReturn(photo);
        service.setProfilePhoto(1L, 99L);
    }

    @Test(expected = NiceTryException.class)
    public void deletePhoto_otherUsersPhoto_rejected() {
        Photo photo = new Photo();
        photo.setProfileId(2L);
        when(photoRepository.getOne(99L)).thenReturn(photo);
        service.deletePhoto(1L, 99L);
    }

    @Test
    public void deletePhoto_profilePhoto_clearsHasProfilePhoto() {
        Photo photo = new Photo();
        photo.setId(42L);
        photo.setProfileId(1L);
        photo.setProfilePhoto(true);
        when(photoRepository.getOne(42L)).thenReturn(photo);

        User user = new User();
        Profile profile = new Profile();
        profile.setHasProfilePhoto(true);
        user.setProfile(profile);
        when(userService.findOne(1L)).thenReturn(user);

        service.deletePhoto(1L, 42L);

        assertFalse(profile.getHasProfilePhoto());
        verify(photoRepository).delete(photo);
        verify(userService).save(user);
    }

    @Test
    public void deletePhoto_nonProfilePhoto_leavesHasProfilePhotoAlone() {
        Photo photo = new Photo();
        photo.setId(42L);
        photo.setProfileId(1L);
        photo.setProfilePhoto(false);
        when(photoRepository.getOne(42L)).thenReturn(photo);

        service.deletePhoto(1L, 42L);

        verify(photoRepository).delete(photo);
        verify(userService, never()).findOne(any(Long.class));
        verify(userService, never()).save(any(User.class));
    }

    @Test(expected = ValidationException.class)
    public void createPhoto_unsupportedFormat_rejectedWithFriendlyError() throws Exception {
        MultipartFile file = mock(MultipartFile.class);
        when(file.getInputStream()).thenReturn(new ByteArrayInputStream("not an image".getBytes("UTF-8")));
        when(file.getSize()).thenReturn(12L);
        when(file.getContentType()).thenReturn("image/heic");
        service.createPhoto(1L, file);
    }

    @Test
    public void createPhoto_largeCameraImage_resizesAndUploads() throws Exception {
        // 4080x3072 ~ Pixel camera dimensions; must not OOM/fail and
        // uploaded large image must be 500px wide.
        BufferedImage image = new BufferedImage(4080, 3072, BufferedImage.TYPE_INT_RGB);
        ByteArrayOutputStream os = new ByteArrayOutputStream();
        ImageIO.write(image, "jpg", os);
        final byte[] bytes = os.toByteArray();
        MultipartFile file = mock(MultipartFile.class);
        when(file.getInputStream()).thenReturn(new ByteArrayInputStream(bytes));
        when(file.getSize()).thenReturn((long) bytes.length);
        Photo photo = savedPhoto();
        final ByteArrayOutputStream uploaded = new ByteArrayOutputStream();
        org.mockito.Mockito.doAnswer(invocation -> {
            InputStream in = (InputStream) invocation.getArguments()[0];
            byte[] buf = new byte[8192]; int n;
            while ((n = in.read(buf)) > 0) { uploaded.write(buf, 0, n); }
            return null;
        }).when(cloudStorage).uploadImage(any(InputStream.class), eq("42_large.jpg"));

        Photo result = service.createPhoto(1L, file);

        assertEquals(photo, result);
        BufferedImage large = ImageIO.read(new ByteArrayInputStream(uploaded.toByteArray()));
        assertEquals(500, large.getWidth());
        assertTrue(uploaded.size() < bytes.length);
        verify(rekognitionService).executeImageModeration("42_large.jpg");
    }
}
