package com.joe.dating.domain.report;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Date;
import java.util.List;

public interface ProfileReportRepository extends JpaRepository<ProfileReport, Long> {
    List<ProfileReport> findByReportedIdOrderByCreatedAtDesc(Long reportedId);

    List<ProfileReport> findByStatusOrderByCreatedAtDesc(String status);

    List<ProfileReport> findAllByOrderByCreatedAtDesc();

    @Query("SELECT r FROM profile_reports r WHERE r.reporter.id = :reporterId " +
            "AND r.reported.id = :reportedId AND r.reason = :reason AND r.createdAt > :since " +
            "ORDER BY r.createdAt DESC")
    List<ProfileReport> findRecentDuplicate(@Param("reporterId") Long reporterId,
                                            @Param("reportedId") Long reportedId,
                                            @Param("reason") String reason,
                                            @Param("since") Date since);
}
