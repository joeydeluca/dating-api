package com.joe.dating.domain.activity;

import org.junit.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.util.Map;

import static org.junit.Assert.*;

public class SiteActivityServiceTest {

    @Test
    public void unavailableDataOmitsCounts() {
        DriverManagerDataSource ds = new DriverManagerDataSource();
        ds.setDriverClassName("org.h2.Driver");
        ds.setUrl("jdbc:h2:mem:activity_missing;MODE=MYSQL;DB_CLOSE_DELAY=-1");
        SiteActivityService service = new SiteActivityService(ds, 5, 7);

        Map<String, Object> snapshot = service.publicSnapshot();

        assertEquals(7, snapshot.get("windowDays"));
        assertFalse(snapshot.containsKey("recentlyActiveMembers"));
        assertFalse(snapshot.containsKey("email"));
        assertFalse(snapshot.containsKey("users"));
    }
}
