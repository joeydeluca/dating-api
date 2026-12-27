package com.joe.dating.domain.profilefix;
import org.junit.*;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.junit.Assert.*;
import static org.mockito.Mockito.*;
public class ProfileFixOrderServiceTest {
  JdbcTemplate jdbc; ProfileFixOrderService svc; String token="0123456789abcdef0123456789abcdef";
  @Before public void setup(){
    jdbc=mock(JdbcTemplate.class); svc=new ProfileFixOrderService(jdbc);
    Map<String,Object> row=new HashMap<>(); row.put("status","pending"); row.put("bio","hi there bio");
    when(jdbc.queryForList(anyString(),anyString())).thenReturn(Collections.singletonList(row));
  }
  @Test public void subscriptionIpnNotOurs(){
    assertFalse(svc.handleIpn("2","7","subscr_payment","Completed",19.99,"USD","T1"));
    verify(jdbc,never()).update(anyString(),(Object[])any());
  }
  @Test public void validOneOffPaysOrder(){
    assertTrue(svc.handleIpn("schmuck-profile-fix","pf_"+token,"web_accept","Completed",9.99,"USD","T2"));
    verify(jdbc).update(contains("status='paid'"),eq("T2"),eq("9.99"),anyString());
  }
  @Test public void underpayRejected(){
    assertTrue(svc.handleIpn("schmuck-profile-fix","pf_"+token,"web_accept","Completed",0.01,"USD","T3"));
    verify(jdbc,never()).update(anyString(),(Object[])any());
  }
  @Test public void wrongCurrencyRejected(){
    assertTrue(svc.handleIpn("schmuck-profile-fix","pf_"+token,"web_accept","Completed",9.99,"CAD","T4"));
    verify(jdbc,never()).update(anyString(),(Object[])any());
  }
  @Test public void refundOnlyOrder(){
    assertTrue(svc.handleIpn("schmuck-profile-fix","pf_"+token,"web_accept","Refunded",-9.99,"USD","T5"));
    verify(jdbc).update(contains("status='refunded'"),anyString());
  }
  @Test public void pendingNotFulfilled(){
    assertTrue(svc.handleIpn("schmuck-profile-fix","pf_"+token,"web_accept","Pending",9.99,"USD","T6"));
    verify(jdbc,never()).update(anyString(),(Object[])any());
  }
}
