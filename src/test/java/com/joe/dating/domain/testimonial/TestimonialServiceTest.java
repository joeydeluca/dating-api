package com.joe.dating.domain.testimonial;

import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.validaiton.ValidationException;
import org.junit.Before;
import org.junit.Test;

import java.util.Collections;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class TestimonialServiceTest {

    private TestimonialRepository repository;
    private UserService userService;
    private TestimonialService service;

    @Before
    public void setup() {
        repository = mock(TestimonialRepository.class);
        userService = mock(UserService.class);
        service = new TestimonialService(repository, userService);
        User user = new User(5L);
        user.setIsBanned(false);
        when(userService.findOne(5L)).thenReturn(user);
        when(repository.findByUserIdOrderByCreatedAtDesc(5L)).thenReturn(Collections.<Testimonial>emptyList());
        when(repository.save(any(Testimonial.class))).thenAnswer(invocation -> invocation.getArguments()[0]);
    }

    @Test(expected = ValidationException.class)
    public void consentIsRequired() {
        service.submit(5L, "Alex", "This site helped me meet someone kind.", false);
    }

    @Test
    public void submitStaysPendingUntilApproval() {
        Testimonial saved = service.submit(5L, "Alex", "This site helped me meet someone kind.", true);
        assertEquals("pending", saved.getStatus());
        assertTrue(saved.isConsent());
        assertEquals("Alex", saved.getDisplayName());
    }

    @Test
    public void publicListOmitsUnconsentedRows() {
        Testimonial approved = new Testimonial();
        approved.setDisplayName("Alex");
        approved.setBody("This site helped me meet someone kind.");
        approved.setConsent(false);
        approved.setStatus("approved");
        when(repository.findByStatusOrderByCreatedAtDesc("approved"))
                .thenReturn(Collections.singletonList(approved));

        assertTrue(service.publicApproved().isEmpty());
    }
}
