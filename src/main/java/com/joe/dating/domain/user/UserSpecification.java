package com.joe.dating.domain.user;

import com.joe.dating.domain.user.models.CompletionStatus;
import com.joe.dating.domain.user.models.Profile;
import org.springframework.data.jpa.domain.Specification;

import com.joe.dating.domain.block.Block;

import javax.persistence.criteria.Join;
import javax.persistence.criteria.Root;
import javax.persistence.criteria.Subquery;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Date;

public class UserSpecification {

    public static Specification<User> hasCommonFields() {
        return (root, query, cb) ->
                    cb.and(
                            cb.equal(root.get("isDeleted"), "N"),
                            cb.or(cb.isNull(root.get("isBanned")), cb.equal(root.get("isBanned"), "N")),
                            cb.equal(root.get("completionStatus"), CompletionStatus.COMPLETE.getId()),
                            cb.equal(root.get("siteId"), 3),
                            cb.isNotNull(root.get("birthDate"))
                    );
    }

    public static Specification<User> hasCountry(String countryId) {
        return (root, query, cb) -> {
            Join<User, Profile> profile =
                    root.join("profile");

            return cb.equal(profile.get("countryId"), countryId);
        };
    }

    public static Specification<User> hasRegion(String regionId) {
        return (root, query, cb) -> {
            Join<User, Profile> profile =
                    root.join("profile");

            return cb.equal(profile.get("regionId"), regionId);
        };
    }

    public static Specification<User> hasCity(String cityId) {
        return (root, query, cb) -> {
            Join<User, Profile> profile =
                    root.join("profile");

            return cb.equal(profile.get("cityId"), cityId);
        };
    }

    public static Specification<User> ageFrom(int age) {
        return (root, query, cb) -> cb.lessThanOrEqualTo(root.get("birthDate"), java.sql.Date.valueOf(LocalDate.now().minusYears(age)));
    }

    public static Specification<User> ageTo(int age) {
        return (root, query, cb) -> cb.greaterThanOrEqualTo(root.get("birthDate"), getDate(LocalDateTime.now().minusYears(age)));
    }


    public static Specification<User> gender(String gender) {
        return (root, query, cb) -> cb.equal(root.get("gender"), gender);
    }

    public static Specification<User> genderSeeking(String genderSeeking) {
        return (root, query, cb) -> cb.equal(root.get("genderSeeking"), genderSeeking);
    }

    /**
     * Mutual invisibility: exclude users the searcher blocked and users
     * who blocked the searcher.
     */
    public static Specification<User> notBlockedEitherDirection(Long searcherId) {
        return (root, query, cb) -> {
            Subquery<Long> blockedBySearcher = query.subquery(Long.class);
            Root<Block> b1 = blockedBySearcher.from(Block.class);
            blockedBySearcher.select(b1.get("blocked").get("id"))
                    .where(cb.equal(b1.get("blocker").get("id"), searcherId));

            Subquery<Long> blockedSearcher = query.subquery(Long.class);
            Root<Block> b2 = blockedSearcher.from(Block.class);
            blockedSearcher.select(b2.get("blocker").get("id"))
                    .where(cb.equal(b2.get("blocked").get("id"), searcherId));

            return cb.and(
                    cb.not(root.get("id").in(blockedBySearcher)),
                    cb.not(root.get("id").in(blockedSearcher))
            );
        };
    }

    private static Date getDate(LocalDateTime localDate) {
        return Date.from(localDate.atZone(ZoneId.systemDefault()).toInstant());
    }
}
