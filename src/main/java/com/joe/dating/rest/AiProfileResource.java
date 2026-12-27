package com.joe.dating.rest;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.joe.dating.domain.aiprofile.AiProfileService;
import com.joe.dating.domain.user.*;
import com.joe.dating.security.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api/ai-profile")
public class AiProfileResource {
  private final AiProfileService ai; private final AuthService auth; private final UserService users; private final RateLimiter limiter;
  public AiProfileResource(AiProfileService ai,AuthService auth,UserService users,RateLimiter limiter){this.ai=ai;this.auth=auth;this.users=users;this.limiter=limiter;}
  @JsonIgnoreProperties(ignoreUnknown=true) public static class Req{public String text; public String getText(){return text;} public void setText(String t){text=t;}}
  private Map<String,Object> map(Object...kv){Map<String,Object> m=new LinkedHashMap<>();for(int i=0;i<kv.length;i+=2)m.put((String)kv[i],kv[i+1]);return m;}
  @GetMapping("/status") public ResponseEntity<?> status(@RequestHeader("authorization") String tok){
    AuthContext c=auth.verifyToken(tok); User u=users.findOne(c.getUserId());
    return ResponseEntity.ok(map("enabled",ai.isConfigured(),"paid",users.isPaidEntitled(u),"teaserAvailable",ai.teaserAvailable(c.getUserId())));
  }
  @PostMapping("/rewrite") public ResponseEntity<?> rewrite(@RequestHeader("authorization") String tok,@RequestBody Req req){
    AuthContext c=auth.verifyToken(tok);
    if(!ai.isConfigured()) return ResponseEntity.status(503).body(map("error","ai_disabled"));
    limiter.check("ai-profile:"+c.getUserId(),20,60*60*1000L);
    User u=users.findOne(c.getUserId()); boolean paid=users.isPaidEntitled(u);
    if(!paid && !ai.teaserAvailable(c.getUserId())) return ResponseEntity.status(402).body(map("error","paywall","trigger","ai_profile"));
    String text; try{text=ai.moderate(req==null?null:req.text);}catch(IllegalArgumentException e){return ResponseEntity.badRequest().body(map("error",e.getMessage()));}
    String full; try{full=ai.rewrite(text);}catch(Exception e){return ResponseEntity.status(502).body(map("error","ai_unavailable"));}
    if(paid) return ResponseEntity.ok(map("paid",true,"teaser",false,"result",full));
    ai.consumeTeaser(c.getUserId());
    return ResponseEntity.ok(map("paid",false,"teaser",true,"preview",AiProfileService.teaser(full),"error","paywall"));
  }
  @PostMapping("/first-message") public ResponseEntity<?> first(@RequestHeader("authorization") String tok,@RequestBody Req req){
    AuthContext c=auth.verifyToken(tok);
    if(!ai.isConfigured()) return ResponseEntity.status(503).body(map("error","ai_disabled"));
    limiter.check("ai-profile:"+c.getUserId(),20,60*60*1000L);
    User u=users.findOne(c.getUserId());
    if(!users.isPaidEntitled(u)) return ResponseEntity.status(402).body(map("error","paywall","trigger","ai_profile"));
    String text; try{text=ai.moderate(req==null?null:req.text);}catch(IllegalArgumentException e){return ResponseEntity.badRequest().body(map("error",e.getMessage()));}
    try{return ResponseEntity.ok(map("paid",true,"result",ai.firstMessages(text)));}
    catch(Exception e){return ResponseEntity.status(502).body(map("error","ai_unavailable"));}
  }
}
