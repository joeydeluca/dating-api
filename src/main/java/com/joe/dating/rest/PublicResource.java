package com.joe.dating.rest;

import com.joe.dating.domain.activity.SiteActivityService;
import com.joe.dating.domain.testimonial.TestimonialService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api/public")
public class PublicResource {

    private final SiteActivityService siteActivityService;
    private final TestimonialService testimonialService;

    public PublicResource(SiteActivityService siteActivityService, TestimonialService testimonialService) {
        this.siteActivityService = siteActivityService;
        this.testimonialService = testimonialService;
    }

    @GetMapping("/site-activity")
    public ResponseEntity<Map<String, Object>> siteActivity() {
        return ResponseEntity.ok(siteActivityService.publicSnapshot());
    }

    @GetMapping("/testimonials")
    public ResponseEntity<Map<String, Object>> testimonials() {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("testimonials", testimonialService.publicApproved());
        return ResponseEntity.ok(body);
    }
}
