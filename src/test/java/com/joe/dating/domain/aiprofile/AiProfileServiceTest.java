package com.joe.dating.domain.aiprofile;
import org.junit.Test; import static org.junit.Assert.*;
public class AiProfileServiceTest{
  AiProfileService s=new AiProfileService();
  @Test public void teaserTruncates(){String t=AiProfileService.teaser("{\"bio\":\""+new String(new char[300]).replace('\0','a')+"\"}");assertTrue(t.length()<=141);}
  @Test(expected=IllegalArgumentException.class) public void blocksContact(){s.moderate("hi find me on whatsapp please ok");}
  @Test(expected=IllegalArgumentException.class) public void blocksShort(){s.moderate("hi");}
  @Test public void teaserOnce(){assertTrue(s.teaserAvailable(1L));assertTrue(s.consumeTeaser(1L));assertFalse(s.teaserAvailable(1L));}
  @Test public void disabledByDefault(){assertFalse(s.isConfigured());}
}
