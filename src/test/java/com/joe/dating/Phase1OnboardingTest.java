package com.joe.dating;

import com.joe.dating.domain.block.BlockRepository;
import com.joe.dating.domain.block.BlockService;
import com.joe.dating.domain.location.City;
import com.joe.dating.domain.location.Country;
import com.joe.dating.domain.location.Region;
import com.joe.dating.domain.report.ProfileReportRepository;
import com.joe.dating.domain.report.ReportReason;
import com.joe.dating.domain.report.ReportService;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserService;
import com.joe.dating.domain.user.models.CompletionStatus;
import com.joe.dating.domain.user.models.Gender;
import com.joe.dating.domain.user.models.Profile;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.rest.RecipientProfile;
import com.joe.dating.security.AuthContext;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.junit4.SpringRunner;

import java.time.LocalDate;

import static org.junit.Assert.*;

/**
 * Phase 1 integration: basics-only onboarding, block mutual
 * invisibility in search, stored reports with dedupe, 18+ enforcement.
 * Runs on H2 with the seeded location data (Canada=43, Ontario=37).
 */
@ActiveProfiles("test")
@RunWith(SpringRunner.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ContextConfiguration(classes = {DatingApplication.class})
public class Phase1OnboardingTest {

    @Autowired
    private UserService userService;
    @Autowired
    private BlockService blockService;
    @Autowired
    private BlockRepository blockRepository;
    @Autowired
    private ReportService reportService;
    @Autowired
    private ProfileReportRepository reportRepository;

    private Profile basicsProfile() {
        Profile profile = new Profile();
        Country country = new Country();
        country.setCountryId("43");
        Region region = new Region();
        region.setRegionId("37");
        City city = new City();
        city.setCityId("5976");
        profile.setCountry(country);
        profile.setRegion(region);
        profile.setCity(city);
        return profile;
    }

    private Long createCompletedUser(String suffix, Gender gender, Gender seeking) {
        AuthContext auth = userService.create(
                "phase1-" + suffix + "@test.local", "phase1" + suffix,
                "password123", gender, seeking);
        User join = new User();
        join.setBirthDate(LocalDate.now().minusYears(30));
        join.setProfile(basicsProfile());
        join.setAgreeToTerms(true);
        User completed = userService.completeUserJoin(auth.getUserId(), join);
        assertEquals(CompletionStatus.COMPLETE.getId(), completed.getCompletionStatus());
        return auth.getUserId();
    }

    private boolean searchContains(Long searcherId, Gender gender, Gender seeking, Long targetId) {
        Page<RecipientProfile> page = userService.searchProfiles(
                searcherId, gender, seeking, 0, 50, 18, 65, "43", null, null);
        for (RecipientProfile profile : page.getContent()) {
            if (targetId.equals(profile.getUserId())) {
                // Badge data is present and honest by default.
                assertFalse(profile.isEmailVerified());
                assertFalse(profile.isHasProfilePhoto());
                return true;
            }
        }
        return false;
    }

    @Test
    public void basicsOnly_blockExcludesFromSearchBothDirections_reportStored() {
        String suffix = String.valueOf(System.nanoTime() % 100000000L);
        Long manId = createCompletedUser("m" + suffix, Gender.M, Gender.W);
        Long womanId = createCompletedUser("w" + suffix, Gender.W, Gender.M);

        assertTrue(searchContains(manId, Gender.M, Gender.W, womanId));
        assertTrue(searchContains(womanId, Gender.W, Gender.M, manId));

        blockService.block(manId, womanId);
        // Idempotent second block.
        blockService.block(manId, womanId);
        assertEquals(1, blockRepository.findByBlockerIdOrderByCreatedAtDesc(manId).size());

        assertFalse("blocked user must leave searcher's results",
                searchContains(manId, Gender.M, Gender.W, womanId));
        assertFalse("blocker must leave blocked user's results",
                searchContains(womanId, Gender.W, Gender.M, manId));
        assertTrue(blockService.isBlockedEitherDirection(womanId, manId));

        blockService.unblock(manId, womanId);
        assertTrue(searchContains(manId, Gender.M, Gender.W, womanId));

        ReportService.ReportResult first =
                reportService.report(womanId, manId, ReportReason.FAKE_SCAM, "asked for money");
        assertFalse(first.isDuplicate());
        ReportService.ReportResult second =
                reportService.report(womanId, manId, ReportReason.FAKE_SCAM, "asked again");
        assertTrue(second.isDuplicate());
        assertEquals(1, reportRepository.findByReportedIdOrderByCreatedAtDesc(manId).size());
        assertEquals(ReportReason.FAKE_SCAM,
                reportRepository.findByReportedIdOrderByCreatedAtDesc(manId).get(0).getReason());
    }

    @Test
    public void underageJoin_rejected() {
        String suffix = String.valueOf(System.nanoTime() % 100000000L);
        AuthContext auth = userService.create(
                "phase1-young" + suffix + "@test.local", "phase1young" + suffix,
                "password123", Gender.M, Gender.W);
        User join = new User();
        join.setBirthDate(LocalDate.now().minusYears(17));
        join.setProfile(basicsProfile());
        join.setAgreeToTerms(true);
        try {
            userService.completeUserJoin(auth.getUserId(), join);
            fail("underage join-completion must be rejected");
        } catch (ValidationException expected) {
            assertEquals("birthDate", expected.getFieldName());
        }
    }
}
