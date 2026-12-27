package com.joe.dating.domain.profilefix;
import org.slf4j.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import javax.annotation.PostConstruct;
import javax.sql.DataSource;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
/** One-off Schmuck Profile Fix orders. Fully isolated from subscriptions:
 *  fulfilment/refund here never touches users.is_paid. */
@Service
public class ProfileFixOrderService {
  private static final Logger log=LoggerFactory.getLogger(ProfileFixOrderService.class);
  public static final String ITEM_NUMBER="schmuck-profile-fix";
  public static final double PRICE=9.99;
  static final String DDL="CREATE TABLE IF NOT EXISTS profile_fix_orders ("+
    " id bigint(20) NOT NULL AUTO_INCREMENT, token_hash varchar(64) NOT NULL,"+
    " bio text, status varchar(16) NOT NULL DEFAULT 'pending',"+
    " txn_id varchar(64) DEFAULT NULL, amount varchar(16) DEFAULT NULL,"+
    " result text, created_at datetime DEFAULT NULL, paid_at datetime DEFAULT NULL,"+
    " PRIMARY KEY (id), UNIQUE KEY uq_pf_token (token_hash), KEY idx_pf_txn (txn_id)"+
    ") ENGINE=InnoDB DEFAULT CHARSET=utf8";
  private final JdbcTemplate jdbc; private volatile boolean ready=false;
  @org.springframework.beans.factory.annotation.Autowired public ProfileFixOrderService(DataSource ds){this.jdbc=new JdbcTemplate(ds);}
  ProfileFixOrderService(JdbcTemplate j){this.jdbc=j;}
  @PostConstruct public void init(){
    try{ jdbc.execute(DDL); ready=true; log.info("profile_fix_orders ready"); }
    catch(Exception e){ log.error("profile_fix_orders DDL failed; checkout orders unavailable, subscriptions unaffected",e); }
  }
  public boolean isReady(){return ready;}
  static String hash(String token){
    try{ byte[] d=MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      StringBuilder sb=new StringBuilder(); for(byte b:d) sb.append(String.format("%02x",b)); return sb.toString();
    }catch(Exception e){throw new IllegalStateException(e);}
  }
  public String createOrder(String bio){
    if(!ready) init(); if(!ready) throw new IllegalStateException("orders_unavailable");
    String token=UUID.randomUUID().toString().replace("-","");
    jdbc.update("INSERT INTO profile_fix_orders (token_hash,bio,status,created_at) VALUES (?,?, 'pending', NOW())",hash(token),bio);
    return token;
  }
  public Map<String,Object> find(String token){
    if(token==null||!token.matches("[a-f0-9]{32}")) return null;
    List<Map<String,Object>> rows=jdbc.queryForList("SELECT status,bio,result,txn_id FROM profile_fix_orders WHERE token_hash=?",hash(token));
    return rows.isEmpty()?null:rows.get(0);
  }
  /** IPN fulfilment. Returns true if handled as profile-fix (never subscription). */
  public boolean handleIpn(String rawItem,String rawCustom,String txnType,String status,Double gross,String currency,String txnId){
    boolean ours=ITEM_NUMBER.equals(rawItem)||(rawCustom!=null&&rawCustom.startsWith("pf_"));
    if(!ours) return false;
    if(rawCustom==null||!rawCustom.startsWith("pf_")){ log.error("ProfileFix IPN missing pf_ custom txn={}",txnId); return true; }
    String token=rawCustom.substring(3);
    Map<String,Object> order=find(token);
    if(order==null){ log.error("ProfileFix IPN unknown order txn={}",txnId); return true; }
    String cur=(String)order.get("status");
    if("Refunded".equals(status)||"Reversed".equals(status)){
      jdbc.update("UPDATE profile_fix_orders SET status='refunded',result=NULL WHERE token_hash=?",hash(token));
      log.info("ProfileFix order refunded txn={} (subscription untouched)",txnId); return true;
    }
    if("Canceled_Reversal".equals(status)){
      if("refunded".equals(cur)) jdbc.update("UPDATE profile_fix_orders SET status='paid' WHERE token_hash=?",hash(token));
      return true;
    }
    if(!"web_accept".equals(txnType)||!"Completed".equals(status)){
      log.info("ProfileFix IPN not completed: type={} status={} txn={}",txnType,status,txnId); return true;
    }
    if(currency==null||!"USD".equalsIgnoreCase(currency)||gross==null||gross<PRICE-0.01){
      log.error("ProfileFix IPN amount/currency mismatch gross={} currency={} txn={}",gross,currency,txnId); return true;
    }
    if("paid".equals(cur)||"fulfilled".equals(cur)){
      log.info("ProfileFix IPN duplicate ignored txn={}",txnId); return true;
    }
    jdbc.update("UPDATE profile_fix_orders SET status='paid',txn_id=?,amount=?,paid_at=NOW() WHERE token_hash=? AND status='pending'",
      txnId,String.valueOf(gross),hash(token));
    log.info("ProfileFix order PAID txn={}",txnId);
    return true;
  }
  public void saveResult(String token,String result){
    jdbc.update("UPDATE profile_fix_orders SET status='fulfilled',result=? WHERE token_hash=? AND status IN ('paid','fulfilled')",result,hash(token));
  }
}
