package com.joe.dating.domain.report;

import com.joe.dating.common.NotFoundException;
import com.joe.dating.domain.user.User;
import com.joe.dating.domain.user.UserRepository;
import com.joe.dating.domain.validaiton.ValidationException;
import com.joe.dating.email_sending.Email;
import com.joe.dating.email_sending.EmailSender;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;

import java.util.Collections;
import java.util.Date;

import static org.junit.Assert.*;
import static org.mockito.Mockito.*;

public class ReportServiceTest {

    private ProfileReportRepository reportRepository;
    private UserRepository userRepository;
    private EmailSender emailSender;
    private ReportService reportService;

    @Before
    public void setup() {
        reportRepository = mock(ProfileReportRepository.class);
        userRepository = mock(UserRepository.class);
        emailSender = mock(EmailSender.class);
        reportService = new ReportService(reportRepository, userRepository, emailSender);
        User reported = new User(2L);
        reported.setIsDeleted(false);
        when(userRepository.findOne(2L)).thenReturn(reported);
        when(reportRepository.findRecentDuplicate(anyLong(), anyLong(), anyString(), any(Date.class)))
                .thenReturn(Collections.<ProfileReport>emptyList());
        when(reportRepository.save(any(ProfileReport.class)))
                .thenAnswer(invocation -> (ProfileReport) invocation.getArguments()[0]);
    }

    @Test
    public void report_storesRowAndSendsEmail() {
        ReportService.ReportResult result =
                reportService.report(1L, 2L, ReportReason.HARASSMENT, "rude messages");

        assertFalse(result.isDuplicate());
        assertEquals(Long.valueOf(1L), result.getReport().getReporter().getId());
        assertEquals(Long.valueOf(2L), result.getReport().getReported().getId());
        assertEquals(ReportReason.HARASSMENT, result.getReport().getReason());
        assertEquals("rude messages", result.getReport().getDetails());
        verify(reportRepository).save(any(ProfileReport.class));
        verify(emailSender).sendEmail(any(Email.class));
    }

    @Test
    public void report_duplicateWithin24h_noSecondRowOrEmail() {
        ProfileReport existing = new ProfileReport();
        existing.setReporter(new User(1L));
        existing.setReported(new User(2L));
        existing.setReason(ReportReason.FAKE_SCAM);
        when(reportRepository.findRecentDuplicate(eq(1L), eq(2L), eq("fake_scam"), any(Date.class)))
                .thenReturn(Collections.singletonList(existing));

        ReportService.ReportResult result =
                reportService.report(1L, 2L, ReportReason.FAKE_SCAM, "again");

        assertTrue(result.isDuplicate());
        assertSame(existing, result.getReport());
        verify(reportRepository, never()).save(any(ProfileReport.class));
        verify(emailSender, never()).sendEmail(any(Email.class));
    }

    @Test
    public void report_underageAndScam_flaggedUrgentInEmail() throws Exception {
        reportService.report(1L, 2L, ReportReason.UNDERAGE, null);
        ArgumentCaptor<Email> captor = ArgumentCaptor.forClass(Email.class);
        verify(emailSender).sendEmail(captor.capture());
        // Email.getHtml() is package-private; read it reflectively.
        java.lang.reflect.Method getHtml = captor.getValue().getClass().getDeclaredMethod("getHtml");
        getHtml.setAccessible(true);
        String html = (String) getHtml.invoke(captor.getValue());
        assertTrue(html.contains("URGENT"));
        assertTrue(html.contains("underage"));
    }

    @Test(expected = ValidationException.class)
    public void report_self_rejected() {
        reportService.report(1L, 1L, ReportReason.OTHER, null);
    }

    @Test(expected = ValidationException.class)
    public void report_missingReason_rejected() {
        reportService.report(1L, 2L, null, null);
    }

    @Test(expected = ValidationException.class)
    public void report_detailsTooLong_rejected() {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < ReportService.MAX_DETAILS_LENGTH + 1; i++) {
            sb.append('x');
        }
        reportService.report(1L, 2L, ReportReason.OTHER, sb.toString());
    }

    @Test(expected = NotFoundException.class)
    public void report_nonexistentUser_404() {
        when(userRepository.findOne(99L)).thenReturn(null);
        reportService.report(1L, 99L, ReportReason.OTHER, null);
    }

    @Test
    public void reason_wireValuesRoundTrip() {
        assertEquals(ReportReason.FAKE_SCAM, ReportReason.fromValue("fake_scam"));
        assertEquals(ReportReason.INAPPROPRIATE_PHOTO, ReportReason.fromValue("inappropriate_photo"));
        assertEquals("harassment", ReportReason.HARASSMENT.getValue());
        assertEquals("underage", ReportReason.UNDERAGE.getValue());
        assertEquals("other", ReportReason.OTHER.getValue());
    }
}
