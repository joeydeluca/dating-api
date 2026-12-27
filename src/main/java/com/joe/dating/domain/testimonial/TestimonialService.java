package com.joe.dating.domain.testimonial;

import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.validaiton.ValidationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class TestimonialService {
    public static final int MAX_BODY = 500;
    public static final int MAX_NAME = 40;

    private final TestimonialRepository testimonialRepository;
    private final UserService userService;

    public TestimonialService(TestimonialRepository testimonialRepository, UserService userService) {
        this.testimonialRepository = testimonialRepository;
        this.userService = userService;
    }

    @Transactional
    public Testimonial submit(Long userId, String displayName, String body, boolean consent) {
        if (!consent) {
            throw new ValidationException("consent", "Explicit consent is required before a testimonial can be reviewed");
        }
        String name = displayName == null ? "" : displayName.trim();
        String text = body == null ? "" : body.trim();
        if (name.isEmpty() || name.length() > MAX_NAME) {
            throw new ValidationException("displayName", "Display name must be 1 to " + MAX_NAME + " characters");
        }
        if (text.length() < 20 || text.length() > MAX_BODY) {
            throw new ValidationException("body", "Testimonial must be 20 to " + MAX_BODY + " characters");
        }
        User user = userService.findOne(userId);
        if (user.isBanned()) {
            throw new ValidationException("user", "Unable to submit a testimonial");
        }
        List<Testimonial> existing = testimonialRepository.findByUserIdOrderByCreatedAtDesc(userId);
        if (existing != null) {
            for (Testimonial t : existing) {
                if ("pending".equals(t.getStatus()) || "approved".equals(t.getStatus())) {
                    throw new ValidationException("body", "You already have a testimonial waiting or published");
                }
            }
        }
        Testimonial t = new Testimonial();
        t.setUserId(userId);
        t.setDisplayName(name);
        t.setBody(text);
        t.setConsent(true);
        t.setStatus("pending");
        return testimonialRepository.save(t);
    }

    public List<Map<String, Object>> publicApproved() {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        List<Testimonial> approved = testimonialRepository.findByStatusOrderByCreatedAtDesc("approved");
        if (approved == null) {
            return out;
        }
        for (Testimonial t : approved) {
            if (!t.isConsent()) {
                continue;
            }
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("displayName", t.getDisplayName());
            row.put("body", t.getBody());
            out.add(row);
        }
        return out;
    }

    public List<Testimonial> listByStatus(String status) {
        return testimonialRepository.findByStatusOrderByCreatedAtDesc(status == null ? "pending" : status);
    }

    @Transactional
    public Testimonial review(Long id, boolean approve) {
        Testimonial t = testimonialRepository.findOne(id);
        if (t == null) {
            throw new ValidationException("id", "Testimonial not found");
        }
        if (!t.isConsent()) {
            throw new ValidationException("consent", "Cannot publish a testimonial without consent");
        }
        t.setStatus(approve ? "approved" : "rejected");
        t.setReviewedAt(new Date());
        return testimonialRepository.save(t);
    }
}
