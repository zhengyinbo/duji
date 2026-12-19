package cn.wattlog;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.time.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties={"spring.datasource.url=jdbc:h2:mem:test;DB_CLOSE_DELAY=-1","meter.house-id=10001","meter.id=DEMO001","meter.url=","meter.notify-to=","spring.config.import=optional:classpath:unused.properties"})
@AutoConfigureMockMvc @Transactional
class MonitorTest {
 @org.junit.jupiter.api.io.TempDir static java.nio.file.Path keys;
 @org.springframework.test.context.DynamicPropertySource
 static void keyPath(org.springframework.test.context.DynamicPropertyRegistry r){
    r.add("meter.key-file",()->keys.resolve("master.key").toString());
 }
 @BeforeEach void account(TestInfo info){
    if(!Set.of("sessionFlow","webDeployment").contains(info.getTestMethod().orElseThrow().getName()))
      monitor.db.update("insert into owner values(1,'tester','unused')");
 }
 @Autowired Monitor monitor;
 @Autowired MeterSource source;
 @Autowired MockMvc mvc;
 @Autowired ObjectMapper json;
 Sample sample(long t,String a,String b){return new Sample(t,new BigDecimal(a),new BigDecimal(b),"测试");}
 @Test void checksMeter()throws Exception{
   var root=json.readTree(getClass().getResourceAsStream("/reading.json"));
   var devices=(com.fasterxml.jackson.databind.node.ArrayNode)root.at("/data/device");
   devices.insert(0,json.createObjectNode().put("sn","another").put("type",2));
   var s=source.parse(root);
   assertEquals(new BigDecimal("50.25"),s.remaining());
   assertEquals(new BigDecimal("100.125"),s.total());
   assertEquals(new BigDecimal("110.125"),s.watts());
   assertEquals(LocalDateTime.of(2024,1,2,0,30,0),LocalDateTime.ofInstant(Instant.ofEpochSecond(s.ts()),MeterSource.ZONE));
   devices.add(devices.get(1).deepCopy());
   assertThrows(SourceError.class,()->source.parse(root));devices.remove(2);
   var meter=(com.fasterxml.jackson.databind.node.ObjectNode)devices.get(1);
   meter.put("house_id",0);
   assertThrows(SourceError.class,()->source.parse(root));meter.put("house_id",10001);
   meter.put("total","NaN");
   assertThrows(SourceError.class,()->source.parse(root));devices.remove(1);
   assertThrows(SourceError.class,()->source.parse(root));
 }
 @Test void sampleDatabaseMigration()throws Exception{
    var testEnv=DiagnosticTest.environment();
    var m=new Monitor(monitor.db,new MeterSource(testEnv,json),monitor.mail,monitor.credentials);
    m.initialize();
    assertEquals(0L,m.view().get("count"));
    var fixture=source.parse(json.readTree(getClass().getResourceAsStream("/reading.json")));
    m.save(sample(fixture.ts()-100,"99","51"));
    m.save(sample(fixture.ts()-50,"100","50"));
    m.save(fixture);
    m.initialize();
    assertEquals(3L,m.view().get("count"));
    assertEquals("平台查询",m.last().origin());
    assertEquals(0,new BigDecimal("100.125").compareTo(m.last().total()));
    assertEquals(0,new BigDecimal("220.00").compareTo(m.last().volts()));
    assertTrue(m.export().getBody().contains("110.1250"));
    assertFalse(m.export().getBody().contains("mobile"));
    assertFalse(m.save(source.parse(json.readTree(getClass().getResourceAsStream("/reading.json")))));
    assertFalse(source.ready());
 }
 @Test void transport()throws Exception{
    var testEnv=DiagnosticTest.environment();
    class Stub extends MeterSource{
      int response=200;
      Stub(){super(testEnv,MonitorTest.this.json);}
      @Override Reply send(java.net.http.HttpRequest r)throws Exception{
        assertEquals("GET",r.method());assertEquals(java.net.URI.create("https://ylz.yimitongxun.com/mp/house/10001"),r.uri());
        assertEquals("test-only",r.headers().firstValue("token").orElse(""));
        return new Reply(response,getClass().getResourceAsStream("/reading.json").readAllBytes());
      }
    }
    Stub fake=new Stub();
    assertThrows(SourceError.class,fake::fetch);
    assertThrows(SourceError.class,()->fake.authorize("invalid\nheader"));
    fake.authorize("test-only");
    assertEquals(new BigDecimal("0.50"),fake.fetch().amps());
    fake.response=302;assertThrows(SourceError.class,fake::fetch);
    fake.response=401;assertThrows(AuthError.class,fake::fetch);assertTrue(fake.ready());
    assertThrows(AuthError.class,()->fake.parse(json.createObjectNode().put("code",403)));
 }
 @Test void accounting(){
   var d=LocalDate.of(2026,12,10);
   long t=d.atStartOfDay(MeterSource.ZONE).toEpochSecond();
   var ds=Monitor.daily(List.of(sample(t+176,"100.00","50.375"),sample(t+86400,"104.82","125.7"),sample(t+86400*3,"114.52","116.0")),d.plusDays(3),4);
   assertEquals(new BigDecimal("4.82"),ds.get(0).usage());
   assertEquals("完整",ds.get(0).state());
   assertNull(ds.get(1).usage());assertNull(ds.get(2).usage());assertNull(ds.get(3).usage());
 }
 @Test void dedupAndAlarms(){
   long t=Monitor.now()-90;
   var a=sample(t,"370","20");assertTrue(monitor.save(a));assertFalse(monitor.save(a));
   monitor.evaluate();monitor.evaluate();
   assertEquals(1,((List<?>)monitor.view().get("alerts")).size());
   assertThrows(SourceError.class,()->monitor.save(sample(t,"372","18")));
   assertThrows(SourceError.class,()->monitor.save(sample(t+1,"369","18")));
   assertThrows(SourceError.class,()->monitor.save(sample(t-1,"370","20")));
   assertThrows(SourceError.class,()->monitor.save(sample(t+600,"370","20")));
   assertTrue(monitor.save(sample(t+20,"371","119")));monitor.evaluate();
   assertFalse(((Alarm)((List<?>)monitor.view().get("alerts")).get(0)).active());
   assertFalse((boolean)monitor.sync().get("ok"));
 }
 String csrf(MockHttpSession session)throws Exception{
    return json.readTree(mvc.perform(get("/api/session").session(session)).andExpect(status().isOk()).andReturn().getResponse().getContentAsString()).get("csrf").asText();
 }
 @Test void sessionFlow()throws Exception{
    var session=new MockHttpSession();String key=csrf(session);
    mvc.perform(get("/api/view")).andExpect(status().isUnauthorized());
    mvc.perform(get("/api/export")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/setup")).andExpect(status().isForbidden());
    String pw=UUID.randomUUID().toString();
    mvc.perform(post("/api/setup").session(session).param("_csrf",key).param("username","tester").param("password",pw)).andExpect(status().isOk());
    mvc.perform(post("/api/setup").session(session).param("_csrf",key).param("username","tester").param("password",pw)).andExpect(status().isForbidden());
    mvc.perform(post("/api/login").session(session).param("_csrf",key).param("username","tester").param("password","invalid")).andExpect(status().isUnauthorized());
    mvc.perform(post("/api/login").session(session).param("_csrf",key).param("username","tester").param("password",pw)).andExpect(status().isNoContent());
    key=csrf(session);
    mvc.perform(get("/api/view").session(session)).andExpect(status().isOk()).andExpect(jsonPath("$.ready").value(false));
    mvc.perform(post("/api/connect").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content("{}")).andExpect(jsonPath("$.ok").value(false));
    mvc.perform(post("/api/connect").session(session).header("X-CSRF-TOKEN",key).header("X-Forwarded-For","127.0.0.1").contentType("application/json").content("{}")).andExpect(status().isForbidden());
    mvc.perform(post("/api/disconnect").session(session).header("X-CSRF-TOKEN",key)).andExpect(status().isOk());
    mvc.perform(post("/api/prefs").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content("{\"low\":25,\"high\":12,\"stale\":6}")).andExpect(status().isNoContent());
    mvc.perform(get("/api/view").session(session)).andExpect(jsonPath("$.prefs.low").value(25));
    mvc.perform(get("/api/export").session(session)).andExpect(status().isOk());
    mvc.perform(post("/api/logout").session(session).param("_csrf",key)).andExpect(status().isNoContent());
    assertTrue(session.isInvalid());
 }

 @Test void suppliedReadings(){
   long t=LocalDateTime.parse("2024-01-02T00:00:00").atZone(MeterSource.ZONE).toEpochSecond();
   var samples=List.of(sample(t,"100.00","50.375"),sample(t+496,"100.06","50.315"));
   var day=Monitor.daily(samples,LocalDate.of(2024,1,2),1).get(0);
   assertEquals(new BigDecimal("0.06"),day.usage());
   assertEquals("今日累计",day.state());
   assertEquals(0,day.usage().compareTo(samples.get(0).remaining().subtract(samples.get(1).remaining())));
 }
 @Test void polling()throws Exception{
   var mockEnv=DiagnosticTest.environment().withProperty("meter.url","https://example.invalid/authorized");
   class MockSource extends MeterSource{
      MockSource(){super(mockEnv,MonitorTest.this.json);}
      Sample response;
      @Override Sample fetch(){if(response==null)throw new SourceError("授权失效");return response;}
   }
   var fake=new MockSource();fake.authorize("test-only");
   var watch=new Monitor(monitor.db,fake,monitor.mail,monitor.credentials);
   long t=Monitor.now()-14400;
   fake.response=sample(t,"370","35");watch.tick();watch.evaluate();
   assertEquals("数据过期",((Alarm)((List<?>)watch.view().get("alerts")).get(0)).kind());
   fake.response=sample(t+14400,"371","34");watch.attempted=0;watch.tick();
   assertEquals(2L,watch.view().get("count"));
   assertFalse((boolean)watch.view().get("stale"));
   fake.response=null;watch.attempted=0;watch.tick();
   assertEquals(1,watch.view().get("retry"));
   assertEquals("",watch.error);
   for(int i=0;i<2;i++){watch.attempted-=30;watch.tick();}
   assertTrue(watch.error.contains("授权失效"));
   assertEquals("同步失败",((Alarm)((List<?>)watch.view().get("alerts")).get(0)).kind());
 }
 class MeterStub extends MeterSource {
   int calls;
   Reply reply=new Reply(200,new byte[0]);
   MeterStub(){super(DiagnosticTest.environment(),MonitorTest.this.json);}
   @Override Reply send(java.net.http.HttpRequest request)throws Exception{
     calls++;
     if(reply==null)throw new java.net.http.HttpTimeoutException("secret-marker");
     return reply;
   }
   void validReading()throws Exception{
     var root=json.readTree(getClass().getResourceAsStream("/reading.json"));
     for(var m:root.at("/data/device"))if(m.path("sn").asText().equals(id()))
       ((com.fasterxml.jackson.databind.node.ObjectNode)m).put("read_at",LocalDateTime.now(ZONE).minusSeconds(15).withNano(0).toString());
     reply=new Reply(200,json.writeValueAsBytes(root));
   }
 }
 class Alerts extends Monitor {
   final List<String> sent=new ArrayList<>();
   final org.springframework.mock.web.MockHttpServletRequest request=new org.springframework.mock.web.MockHttpServletRequest();
   boolean failMail;
   Alerts(MeterStub stub){
     super(MonitorTest.this.monitor.db,stub,MonitorTest.this.monitor.mail,MonitorTest.this.monitor.credentials);
     configure(Map.of("enabled","true","recipient","test@example.org","sender","test@qq.com","secret","smtp-marker"),request);
   }
   @Override void deliver(String title,String body){
     if(failMail)throw new IllegalStateException("smtp-marker");
     sent.add(title+" "+body);
   }
   void due(){attempted-=30;tick();}
   void poll(){attempted=0;tick();}
   void connectNow(){connect(Map.of("access","secret-marker"),request);}
 }
 static final Map<String,String> SMS=Map.of("mobile","13900000000","code","012345");
 class SmsStub extends MeterStub {
   int logins;
   Reply loginReply=new Reply(200,"""
       {"code":200,"data":{"mobile":"13900000000","token":"login-marker","other":"profile-marker"}}
       """.getBytes());
   @Override Reply send(java.net.http.HttpRequest request)throws Exception{
     if(request.uri().equals(LOGIN)){
       logins++;
       assertEquals("https://ylz.yimitongxun.com/mp/user/login",request.uri().toString());
       assertEquals("POST",request.method());
       assertEquals("application/json",request.headers().firstValue("content-type").orElse(""));
       assertTrue(request.headers().firstValue("token").isEmpty());
       var bytes=new java.io.ByteArrayOutputStream();
       request.bodyPublisher().orElseThrow().subscribe(new java.util.concurrent.Flow.Subscriber<java.nio.ByteBuffer>(){
         public void onSubscribe(java.util.concurrent.Flow.Subscription s){s.request(Long.MAX_VALUE);}
         public void onNext(java.nio.ByteBuffer part){
           byte[] chunk=new byte[part.remaining()];part.get(chunk);bytes.writeBytes(chunk);
         }
         public void onError(Throwable e){fail(e);}
         public void onComplete(){}
       });
       assertEquals(json.readTree("{\"mobile\":13900000000,\"code\":12345,\"who\":\"tenant\"}"),json.readTree(bytes.toByteArray()));
       if(loginReply==null)throw new java.net.http.HttpTimeoutException("profile-marker");
       return loginReply;
     }
     assertEquals(java.net.URI.create("https://ylz.yimitongxun.com/mp/house/10001"),request.uri());assertEquals("GET",request.method());
     assertEquals("login-marker",request.headers().firstValue("token").orElse(""));
     return super.send(request);
   }
 }
 @Test void smsConnectsOnlyToBoundMeter()throws Exception{
   var fake=new SmsStub();var w=new Alerts(fake);fake.validReading();
   var result=w.connect(SMS,w.request);
   assertEquals(true,result.get("ok"));assertEquals(1L,w.view().get("count"));
   assertTrue(fake.ready());assertEquals(1,fake.logins);assertEquals(1,fake.calls);
   String visible=result+json.writeValueAsString(w.view())+w.export().getBody()+w.sent;
   for(String secret:List.of("login-marker","profile-marker",SMS.get("mobile"),SMS.get("code")))
     assertFalse(visible.contains(secret));
   w.disconnect();assertFalse(fake.ready());
 }
 @Test void smsNeverReplayedDuringMeterRetry()throws Exception{
   var fake=new SmsStub();var w=new Alerts(fake);
   assertEquals(true,w.connect(SMS,w.request).get("retrying"));
   fake.validReading();w.due();
   assertEquals(1,fake.logins);assertEquals(2,fake.calls);
   assertEquals(1L,w.view().get("count"));assertTrue(fake.ready());
 }
 @Test void wrongMeterCannotWriteAndClearsAuthorization()throws Exception{
   var fake=new SmsStub();var w=new Alerts(fake);fake.validReading();
   fake.reply=new MeterSource.Reply(200,new String(fake.reply.body()).replace(fake.id(),"other-meter").getBytes());
   w.connect(SMS,w.request);w.due();w.due();
   assertFalse(fake.ready());assertEquals(0L,w.view().get("count"));
   assertEquals(1,fake.logins);assertEquals(3,fake.calls);
   assertEquals(1,w.sent.size());assertFalse(w.sent.toString().contains("login-marker"));
 }
 @Test void smsInputAndThrottling(){
   var fake=new SmsStub();var w=new Alerts(fake);
   for(var bad:List.of(Map.of("mobile","bad","code","123456"),Map.of("mobile",SMS.get("mobile"),"code","1a3456"),
       Map.of("mobile",SMS.get("mobile"),"code","123456","access","other"),Map.of("code","123456")))
     assertEquals(false,w.connect(bad,w.request).get("ok"));
   assertEquals(0,fake.logins);
   fake.loginReply=new MeterSource.Reply(200,"{\"code\":400,\"message\":\"profile-marker\"}".getBytes());
   var result=w.connect(SMS,w.request);
   assertEquals(false,result.get("ok"));assertFalse(result.toString().contains("profile-marker"));
   assertTrue(w.connect(SMS,w.request).get("msg").toString().contains("秒"));
   w.poll();assertEquals(1,fake.logins);assertEquals(0,fake.calls);assertTrue(w.sent.isEmpty());
 }
 @Test void loginFailsClosed(){
   var fake=new SmsStub();
   for(String body:List.of("not JSON","{}","{\"code\":200,\"data\":{\"mobile\":\"13900000000\"}}",
       "{\"code\":200,\"data\":{\"mobile\":\"13900000001\",\"token\":\"profile-marker\"}}",
       "{\"code\":403,\"data\":{\"mobile\":\"13900000000\",\"token\":\"profile-marker\"}}",
       "{\"code\":200,\"data\":{\"mobile\":\"13900000000\",\"token\":\"bad token\"}}")){
     fake.loginReply=new MeterSource.Reply(200,body.getBytes());
     assertThrows(SourceError.class,()->fake.login(SMS.get("mobile"),SMS.get("code")));
     assertFalse(fake.ready());
   }
   for(int status:new int[]{302,403,429,503,0}){
     fake.loginReply=status==0?null:new MeterSource.Reply(status,"profile-marker".getBytes());
     var e=assertThrows(SourceError.class,()->fake.login(SMS.get("mobile"),SMS.get("code")));
     assertFalse(e.getMessage().contains("profile-marker"));assertFalse(fake.ready());
   }
 }
 @Test void restartRestoresEncryptedCredentialsAndClearRevokes()throws Exception{
   var fake=new SmsStub();var w=new Alerts(fake);
   fake.validReading();assertEquals(true,w.connect(SMS,w.request).get("ok"));
   var db=w.db;
   assertEquals(2,db.queryForObject("select count(*) from credentials where owner_id=1",Integer.class));
   for(var bytes:db.queryForList("select sealed from credentials",byte[].class)){
     assertFalse(new String(bytes).contains("marker"));
   }
   var store=new CredentialStore(db,keys.resolve("master.key").toString());
   var resumed=new SmsStub();var restarted=new Monitor(db,resumed,monitor.mail,store);
   restarted.initialize();assertTrue(restarted.canMail());assertTrue(resumed.ready());
   assertEquals("login-marker",resumed.query().headers().firstValue("token").orElseThrow());
   assertEquals("smtp-marker",((org.springframework.mail.javamail.JavaMailSenderImpl)restarted.sender(restarted.notice())).getPassword());
   assertEquals(w.attempted,restarted.attempted);
   assertNull(store.read(2,"meter",resumed.id()));
   assertThrows(IllegalStateException.class,()->store.read(1,"meter","wrong"));
   assertThrows(IllegalStateException.class,()->store.read(1,"smtp","different@qq.com"));
   assertThrows(IllegalStateException.class,()->new CredentialStore(db,keys.resolve("missing.key").toString()));
   var req=w.request;
   assertEquals(true,restarted.configure(Map.of("enabled","true","recipient","new@example.org","sender","test@qq.com"),req).get("ok"));
   assertEquals("smtp-marker",store.read(1,"smtp","test@qq.com"));
   assertEquals(false,restarted.configure(Map.of("enabled","true","recipient","new@example.org","sender","other@qq.com"),req).get("ok"));
   restarted.disconnect();assertNull(store.read(1,"meter",resumed.id()));
   restarted.configure(Map.of("enabled","false"),req);
   assertEquals(0,db.queryForObject("select count(*) from credentials",Integer.class));
   var clean=new Monitor(db,new SmsStub(),monitor.mail,store);clean.initialize();
   assertFalse(clean.source.ready());assertFalse(clean.canMail());
 }
 @Test void pollAuditIncludesDuplicatesFailuresAndRetries()throws Exception{
   var fake=new MeterStub();var w=new Alerts(fake);
   fake.validReading();w.connectNow();w.poll();
   fake.reply=new MeterSource.Reply(401,null);w.poll();w.due();w.due();
   assertEquals(1L,w.view().get("count"));assertFalse(fake.ready());
   assertNull(w.credentials.read(1,"meter",fake.id()));
   assertEquals("smtp-marker",w.credentials.read(1,"smtp","test@qq.com"));
   var rows=w.db.query("select * from polls order by id",Monitor.pollRow);
   assertEquals(5,rows.size());assertEquals("新读数",rows.get(0).outcome());
   assertEquals("未更新",rows.get(1).outcome());assertEquals(rows.get(0).readAt(),rows.get(1).readAt());
   assertNotNull(rows.get(1).watts());assertNull(rows.get(2).readAt());
   assertEquals(3,rows.get(4).attempt());assertEquals("授权失败",rows.get(4).outcome());
   String visible=json.writeValueAsString(w.history("polls",Long.MAX_VALUE))+w.view();
   assertFalse(visible.contains("marker"));
 }
 @Test void fullHistoryPaginationAndOwnerScope(){
   long ts=Monitor.now()-500;
   for(int i=0;i<105;i++){
     monitor.db.update("insert into samples(owner_id,ts,total,remaining,origin) values(1,?,50,30,'test')",ts+i);
     monitor.db.update("insert into events(owner_id,ts,kind,msg,active,delivery) values(1,?,'test','test',false,'test')",ts+i);
     monitor.db.update("insert into polls(owner_id,ts,meter,attempt,outcome,detail) values(1,?,'test',1,'test','')",ts+i);
   }
   monitor.db.update("insert into samples(owner_id,ts,total,remaining,origin) values(2,?,50,30,'private-other')",ts+200);
   monitor.db.update("insert into events(owner_id,ts,kind,msg,active,delivery) values(2,?,'test','private-other',false,'test')",ts+200);
   assertEquals(105L,monitor.view().get("count"));assertFalse(monitor.export().getBody().contains("private-other"));
   assertFalse(monitor.view().toString().contains("private-other"));
   for(String kind:List.of("samples","polls","alerts")){
     var first=monitor.history(kind,Long.MAX_VALUE);var items=(List<?>)first.get("items");
     assertEquals(100,items.size());assertEquals(true,first.get("more"));
     var end=items.get(99);long before=end instanceof Sample s?s.ts():end instanceof Poll p?p.id():((Alarm)end).id();
     var next=monitor.history(kind,before);assertEquals(5,((List<?>)next.get("items")).size());
     assertEquals(false,next.get("more"));assertFalse(first.toString().contains("private-other"));
   }
 }
 @Test void failureNeverPersistsUnverifiedToken(){
   var fake=new MeterStub();var w=new Alerts(fake);
   w.connectNow();assertTrue(fake.ready());assertNull(w.credentials.read(1,"meter",fake.id()));
   w.due();w.due();assertNull(w.credentials.read(1,"meter",fake.id()));
 }
 @Test void expiredTokenRetriesThenPausesAndMailsOnce()throws Exception{
   var fake=new MeterStub();var w=new Alerts(fake);
   fake.reply=new MeterSource.Reply(401,null);
   w.connectNow();w.inspect();w.tick();
   assertEquals(1,fake.calls);assertEquals(w.attempted+30,w.nextQuery());
   assertTrue(fake.ready());assertTrue(w.sent.isEmpty());
   fake.reply=new MeterSource.Reply(200,"{\"code\":500,\"msg\":\"Token 已过期 secret-marker\"}".getBytes());
   w.due();w.inspect();assertEquals(2,fake.calls);assertTrue(w.sent.isEmpty());
   w.due();assertEquals(3,fake.calls);assertFalse(fake.ready());
   assertNull(w.view().get("next"));assertEquals(1,w.sent.size());
   assertTrue(w.sent.get(0).contains("Token"));assertTrue(w.sent.get(0).contains("重新连接"));
   assertFalse((w.sent+json.writeValueAsString(w.view())).contains("secret-marker"));
   w.inspect();w.poll();assertEquals(3,fake.calls);assertEquals(1,w.sent.size());
 }
 @Test void retryCanRecoverAndRepeatedReadingIsNotAFailure()throws Exception{
   var fake=new MeterStub();var w=new Alerts(fake);
   w.connectNow();w.inspect();assertTrue(w.sent.isEmpty());
   fake.reply=null;w.due();w.inspect();assertTrue(w.sent.isEmpty());
   fake.validReading();w.due();w.poll();w.inspect();
   assertEquals(1L,w.view().get("count"));assertEquals(0,w.view().get("retry"));
   assertEquals("",w.error);assertTrue(w.sent.isEmpty());assertTrue(fake.ready());
   assertEquals(w.attempted+1800,w.nextQuery());
 }
 @Test void failuresDeduplicateUntilSuccessfulQuery()throws Exception{
   var fake=new MeterStub();var w=new Alerts(fake);
   fake.validReading();w.connectNow();
   fake.reply=null;w.poll();w.due();assertEquals(0,w.sent.size());w.due();
   assertEquals(1,w.sent.size());assertFalse(w.sent.get(0).contains("secret-marker"));
   assertTrue(w.sent.get(0).startsWith("同步失败"));assertTrue(fake.ready());
   fake.reply=new MeterSource.Reply(200,"{\"code\":200,\"data\":null}".getBytes());
   w.poll();w.due();w.due();w.inspect();assertEquals(1,w.sent.size());
   fake.validReading();w.poll();assertEquals("",w.error);
   fake.reply=null;w.poll();w.due();w.due();assertEquals(2,w.sent.size());
 }
 @Test void disconnectCancelsPendingRetry(){
   var fake=new MeterStub();var w=new Alerts(fake);
   w.connectNow();w.disconnect();w.due();w.inspect();
   assertEquals(1,fake.calls);assertTrue(w.sent.isEmpty());assertEquals(0,w.view().get("retry"));
 }
 @Test void emailRetryWorksAfterDisconnectAndDisabledMailStaysLocal(){
   var fake=new MeterStub();var w=new Alerts(fake);
   fake.reply=new MeterSource.Reply(403,null);w.failMail=true;
   w.connectNow();w.due();w.due();assertFalse(fake.ready());
   assertEquals("重试",((Alarm)((List<?>)w.view().get("alerts")).get(0)).delivery());
   w.failMail=false;w.inspect();w.inspect();assertEquals(1,w.sent.size());
   w.disconnect();w.configure(Map.of("enabled","false"),w.request);
   w.attempted=0;w.connectNow();w.due();w.due();w.inspect();
   assertEquals(1,w.sent.size());assertEquals("站内",((Alarm)((List<?>)w.view().get("alerts")).get(0)).delivery());
 }
 @Test void highUse(){
    long t=Monitor.now()-3;
    if(!Monitor.date(t).equals(Monitor.date(t+2)))t-=60;
    monitor.save(sample(t,"370","50"));monitor.save(sample(t+2,"386","34"));
    monitor.evaluate();monitor.evaluate();
    assertEquals(1,((List<?>)monitor.view().get("alerts")).size());
    assertTrue(((Alarm)((List<?>)monitor.view().get("alerts")).get(0)).kind().startsWith("高用电"));
 }
 @Test void webFiles()throws Exception{
    for(String path:List.of("/index.html","/app.js","/style.css","/icon.svg"))
       mvc.perform(get(path)).andExpect(status().isOk());
 }

 @Test void intervalAndNotifications() throws Exception {
    var fake=new MeterSource(DiagnosticTest.environment(),json){
        int queries;
        @Override Sample fetch(){queries++;return sample(Monitor.now()-60,"350","20");}
    };
    var received=new ArrayList<String>();
    var w=new Monitor(monitor.db,fake,monitor.mail,monitor.credentials){
        @Override void deliver(String subject,String body){received.add(subject);}
    };
    var req=new org.springframework.mock.web.MockHttpServletRequest();
    assertEquals(30,w.prefs().minutes());
    assertEquals(400,w.prefs(new Prefs(BigDecimal.TEN,BigDecimal.ONE,3,0)).getStatusCode().value());
    assertEquals(204,w.prefs(new Prefs(BigDecimal.valueOf(20),BigDecimal.TEN,3,7)).getStatusCode().value());
    var d=Map.of("enabled","true","recipient","test@example.org","sender","test@qq.com","secret","dummy-marker");
    assertEquals(true,w.configure(d,req).get("ok"));
    assertFalse(json.writeValueAsString(w.view()).contains("dummy-marker"));
    fake.authorize("test-only");w.attempted=Monitor.now()-410;w.tick();assertEquals(0,fake.queries);
    w.attempted-=20;w.tick();assertEquals(1,fake.queries);
    w.inspect();w.inspect();assertEquals(List.of("低电量"),received);
    w.testMail(req);w.testMail(req);assertEquals(2,received.size());
    w.configure(Map.of("enabled","false"),req);assertFalse(w.canMail());
 }
 @Test void emailValidation(){
    assertFalse(Notice.address("bad@example.org\r\nBcc:someone@example.org"));
    assertNull(new Notice(true,"me@example.org","user@unknown.example").host());
    assertEquals("smtp.163.com",new Notice(true,"me@example.org","user@163.com").host());
 }

 @Test void webDeployment()throws Exception{
    mvc.perform(get("/healthz")).andExpect(status().isOk()).andExpect(content().string("wattlog-1.7.0"));
    var session=new MockHttpSession();String key=csrf(session);
    String invalidSms=json.writeValueAsString(Map.of("mobile","invalid","code","123"));
    mvc.perform(post("/api/connect").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content(invalidSms)).andExpect(status().isUnauthorized());
    var old=UUID.randomUUID().toString();var next=UUID.randomUUID().toString();
    mvc.perform(post("/api/setup").session(session).param("_csrf",key).param("username","tester").param("password",old)).andExpect(status().isOk());
    mvc.perform(post("/api/login").session(session).param("_csrf",key).param("username","tester").param("password",old)).andExpect(status().isNoContent());
    key=csrf(session);
    mvc.perform(post("/api/connect").session(session).contentType("application/json").content(invalidSms)).andExpect(status().isForbidden());
    mvc.perform(post("/api/connect").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content(invalidSms)).andExpect(jsonPath("$.ok").value(false));
    mvc.perform(post("/api/password").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content(json.writeValueAsString(Map.of("current","wrong","next",next)))).andExpect(status().isConflict());
    mvc.perform(post("/api/password").session(session).header("X-CSRF-TOKEN",key).contentType("application/json").content(json.writeValueAsString(Map.of("current",old,"next",next)))).andExpect(status().isOk());
    assertTrue(session.isInvalid());
    session=new MockHttpSession();
    mvc.perform(post("/api/login").session(session).param("_csrf",csrf(session)).param("username","tester").param("password",next)).andExpect(status().isNoContent());
 }
}
