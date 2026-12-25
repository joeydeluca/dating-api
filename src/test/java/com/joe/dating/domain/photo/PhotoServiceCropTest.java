package com.joe.dating.domain.photo;

import com.joe.dating.cloud.CloudStorage;
import com.joe.dating.cloud.RekognitionService;
import com.joe.dating.common.NiceTryException;
import com.joe.dating.domain.user.UserService;
import org.junit.Test;

import static org.mockito.Mockito.*;

public class PhotoServiceCropTest {

    @Test(expected = NiceTryException.class)
    public void cropPhoto_otherUsersPhoto_rejected() throws Exception {
        PhotoRepository repo = mock(PhotoRepository.class);
        Photo photo = new Photo();
        photo.setProfileId(2L);
        when(repo.getOne(99L)).thenReturn(photo);
        PhotoService service = new PhotoService(mock(CloudStorage.class), repo,
                mock(UserService.class), mock(RekognitionService.class));
        service.cropPhoto(1L, 99L, 0, 0, 10, 10);
    }
}
