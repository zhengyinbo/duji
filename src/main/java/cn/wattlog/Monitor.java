package cn.wattlog;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.*;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.math.*;
import java.time.*;
import java.util.*;
import static cn.wattlog.MeterSource.ZONE;

record Prefs(BigDecimal low, BigDecimal high, int stale, Integer minutes) {}
record Day(String date,BigDecimal usage,String state,Long from,Long to) {}
record Alarm(long id,long ts,String kind,String msg,boolean active,String delivery){}
record Poll(long id,long ts,String meter,int attempt,String outcome,String detail,Long readAt,
            BigDecimal total,BigDecimal remaining,BigDecimal watts,BigDecimal volts,BigDecimal amps,BigDecimal price){}
@RestController
@RequestMapping("/api")
class Monitor {
    // Version 1.x authenticates only this owner, including scheduled work without a session.
    static final int OWNER=1;
    final CredentialStore credentials;
    final TransactionTemplate tx;
    final JdbcTemplate db;
    final MeterSource source;
    final ObjectProvider<JavaMailSender> mail;
    volatile long attempted;
    private long nextSmsLogin;
    volatile String error="";
    static final int MAX_RETRIES=2, RETRY_SECONDS=30;
    static final String TOKEN_ALERT="电表 Token 失效或无权访问", QUERY_ALERT="同步失败";
    private int retries;
    private boolean connecting;
    private String failureKind="";
    private String retryReason="";
    Monitor(JdbcTemplate db,MeterSource source,ObjectProvider<JavaMailSender> mail,CredentialStore credentials){
        this.db=db;this.source=source;this.mail=mail;this.credentials=credentials;
        tx=new TransactionTemplate(new DataSourceTransactionManager(Objects.requireNonNull(db.getDataSource())));
    }
    static long now(){return Instant.now().getEpochSecond();}
    static LocalDate date(long t){return Instant.ofEpochSecond(t).atZone(ZONE).toLocalDate();}
    static final RowMapper<Sample> row=(r,n)->new Sample(r.getLong("ts"),r.getBigDecimal("total"),r.getBigDecimal("remaining"),r.getString("origin"),r.getBigDecimal("watts"),r.getBigDecimal("volts"),r.getBigDecimal("amps"),r.getBigDecimal("price"));
    static final RowMapper<Alarm> alarmRow=(r,n)->new Alarm(r.getLong("id"),r.getLong("ts"),r.getString("kind"),r.getString("msg"),r.getBoolean("active"),r.getString("delivery"));
    static final RowMapper<Poll> pollRow=(r,n)->new Poll(r.getLong("id"),r.getLong("ts"),r.getString("meter"),
        r.getInt("attempt"),r.getString("outcome"),r.getString("detail"),r.getObject("read_at",Long.class),
        r.getBigDecimal("total"),r.getBigDecimal("remaining"),r.getBigDecimal("watts"),r.getBigDecimal("volts"),
        r.getBigDecimal("amps"),r.getBigDecimal("price"));
    @PostConstruct void initialize(){
        if(db.queryForObject("select count(*) from prefs where id=?",Integer.class,OWNER)==0)
            db.update("insert into prefs(id,meter,low,high,stale) values(?,?,20,15,3)",OWNER,source.id());
        if(!source.id().equals(db.queryForObject("select meter from prefs where id=?",String.class,OWNER)))
            throw new IllegalStateException("请为不同电表使用独立数据库");
        var cfg=notice();
        if(cfg.enabled()){
            String saved=credentials.read(OWNER,"smtp",cfg.sender());
            if(saved!=null){temporary=cfg.client(saved);tempFrom=cfg.sender();}
        }
        String token=credentials.read(OWNER,"meter",source.id());
        if(token!=null){
            source.authorize(token);
            attempted=db.queryForObject("select coalesce(max(ts),0) from polls where owner_id=? and meter=?",Long.class,OWNER,source.id());
        }
        db.query("select * from events where owner_id=? and active=true and kind in (?,?) order by id desc limit 1",
            alarmRow,OWNER,TOKEN_ALERT,QUERY_ALERT).stream().findFirst().ifPresent(a->{failureKind=a.kind();error=a.msg();});
    }
    Prefs prefs(){return db.queryForObject("select * from prefs where id=?",(r,n)->new Prefs(r.getBigDecimal("low"),r.getBigDecimal("high"),r.getInt("stale"),r.getInt("minutes")),OWNER);}
    Sample last(){return db.query("select * from samples where owner_id=? order by ts desc limit 1",row,OWNER).stream().findFirst().orElse(null);}
    static boolean valid(BigDecimal x){return x!=null && x.scale()<=4 && x.abs().compareTo(BigDecimal.valueOf(1000000000))<0;}
    synchronized boolean save(Sample s){
        if(!valid(s.total()) || s.total().signum()<0 || !valid(s.remaining()) || s.ts()>now()+120 || s.ts()<946684800L)
            throw new SourceError("读数或平台时间异常，已拒绝入库");
        Sample prev=last();
        if(prev!=null){
            if(prev.ts()>s.ts())throw new SourceError("平台时间早于已有记录");
            if(prev.ts()==s.ts()){
                if(prev.total().compareTo(s.total())==0 && prev.remaining().compareTo(s.remaining())==0) return false;
                throw new SourceError("同一时间读数冲突");
            }
            if(s.total().compareTo(prev.total())<0)throw new SourceError("累计电量回退，请核实换表或清零情况");
        }
        db.update("insert into samples(owner_id,ts,total,remaining,origin,watts,volts,amps,price) values(?,?,?,?,?,?,?,?,?)",
            OWNER,s.ts(),s.total(),s.remaining(),s.origin(),s.watts(),s.volts(),s.amps(),s.price());
        return true;
    }
    static List<Day> daily(List<Sample> samples,LocalDate today,int length){
        Map<LocalDate,List<Sample>> days=new TreeMap<>();
        for(Sample s:samples)days.computeIfAbsent(date(s.ts()),k->new ArrayList<>()).add(s);
        List<Day> out=new ArrayList<>();
        for(LocalDate d=today.minusDays(length-1);!d.isAfter(today);d=d.plusDays(1)){
            List<Sample> group=days.getOrDefault(d,List.of());
            Sample a=group.isEmpty()?null:group.get(0);
            Sample b=group.isEmpty()?null:group.get(group.size()-1);
            var next=days.get(d.plusDays(1));
            boolean closes=next!=null && nearStart(next.get(0));
            if(closes && a!=null)b=next.get(0);
            boolean enough=a!=null && b.ts()>a.ts();
            String state=a==null?"无记录":!enough?"待补齐":!nearStart(a)?"部分时段":closes?"完整":d.equals(today)?"今日累计":"部分时段";
            out.add(new Day(d.toString(),enough?b.total().subtract(a.total()):null,state,a==null?null:a.ts(),enough?b.ts():null));
        }
        return out;
    }
    static boolean nearStart(Sample s){return Instant.ofEpochSecond(s.ts()).atZone(ZONE).getHour()==0;}
    List<Day> days(int n){
        var d=date(now());
        return daily(db.query("select * from samples where owner_id=? and ts>=? order by ts",row,OWNER,d.minusDays(n-1).atStartOfDay(ZONE).toEpochSecond()),d,n);
    }
    private JavaMailSender temporary;
    private String tempFrom="";
    private long tested;
    Notice notice(){
        return db.queryForObject("select * from prefs where id=?",(r,n)->r.getBoolean("configured")
            ? new Notice(r.getBoolean("enabled"),r.getString("recipient"),r.getString("sender"))
            : new Notice(!source.get("notify-to","").isBlank(),source.get("notify-to",""),source.env.getProperty("spring.mail.username","")),OWNER);
    }
    JavaMailSender sender(Notice cfg){
        if(!cfg.enabled()||!Notice.address(cfg.recipient())||!Notice.address(cfg.sender()))return null;
        if(temporary!=null&&tempFrom.equals(cfg.sender()))return temporary;
        return cfg.sender().equals(source.env.getProperty("spring.mail.username",""))?mail.getIfAvailable():null;
    }
    boolean canMail(){return sender(notice())!=null;}
    @PostMapping("/notice") synchronized Map<String,Object> configure(@RequestBody Map<String,String> data,jakarta.servlet.http.HttpServletRequest req){
        if(!local(req))throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        boolean enabled="true".equals(data.get("enabled"));
        Notice cfg=new Notice(enabled,Objects.toString(data.get("recipient"),"").trim(),Objects.toString(data.get("sender"),"").trim());
        String secret=Objects.toString(data.get("secret"),"").trim();
        if(!enabled)cfg=new Notice(false,"","");
        else if(!Notice.address(cfg.recipient())||!Notice.address(cfg.sender()))
            return Map.of("ok",false,"msg","请检查发件和收件邮箱地址");
        else if(!secret.isEmpty()){
            if(cfg.host()==null||secret.length()>512)return Map.of("ok",false,"msg","请使用支持的发件邮箱和 SMTP 授权码");
        }else if(sender(cfg)==null)return Map.of("ok",false,"msg","请输入发件邮箱的 SMTP 授权码");
        Notice chosen=cfg;
        tx.executeWithoutResult(status->{
            if(!enabled||!chosen.sender().equals(notice().sender()))credentials.clear(OWNER,"smtp");
            if(enabled&&!secret.isEmpty())credentials.put(OWNER,"smtp",chosen.sender(),secret);
            db.update("update prefs set configured=true,enabled=?,recipient=?,sender=? where id=?",enabled,chosen.recipient(),chosen.sender(),OWNER);
            if(!enabled)db.update("update events set delivery='站内' where owner_id=? and delivery in ('待发送','重试')",OWNER);
        });
        if(!enabled||!tempFrom.equals(cfg.sender())){temporary=null;tempFrom="";}
        if(enabled&&!secret.isEmpty()){temporary=cfg.client(secret);tempFrom=cfg.sender();}
        evaluate();
        return Map.of("ok",true,"msg",enabled?"已保存，可发送测试邮件验证":"已关闭邮件通知并删除已保存的邮箱授权");
    }
    void deliver(String title,String body){
        var cfg=notice();var client=sender(cfg);
        var msg=new SimpleMailMessage();
        msg.setFrom(cfg.sender());msg.setTo(cfg.recipient());msg.setSubject("度记 · "+title);msg.setText(body);
        Objects.requireNonNull(client).send(msg);
    }
    @PostMapping("/test-mail") synchronized Map<String,String> testMail(jakarta.servlet.http.HttpServletRequest req){
        if(!local(req))throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        if(!canMail())return Map.of("msg","请先配置并保存邮箱");
        if(tested>now()-60)return Map.of("msg","测试邮件每分钟最多一封");
        tested=now();
        try{deliver("测试邮件","邮件通知已连通。达到提醒阈值时，你会在此邮箱收到预警。");return Map.of("msg","邮件服务器已接受，请查收测试邮件");}
        catch(Exception e){return Map.of("msg","发送失败，请检查 SMTP 服务、授权码、收件地址和网络");}
    }
    void alert(String kind,boolean trigger,String msg){
        if(!trigger){db.update("update events set active=false where owner_id=? and kind=? and active=true",OWNER,kind);return;}
        String exists="select count(*) from events where owner_id=? and kind=?"+(kind.startsWith("高用电 ")?"":" and active=true");
        if(db.queryForObject(exists,Integer.class,OWNER,kind)==0)
            db.update("insert into events(owner_id,ts,kind,msg,active,delivery) values(?,?,?,?,true,?)",OWNER,now(),kind,msg,canMail()&&(source.ready()||kind.equals(failureKind))?"待发送":"站内");
    }
    synchronized void evaluate(){
        var p=prefs();var s=last();
        alert(QUERY_ALERT,QUERY_ALERT.equals(failureKind),error);
        alert(TOKEN_ALERT,TOKEN_ALERT.equals(failureKind),error);
        if(retries==0){
            boolean stale=source.ready() && error.isEmpty() && s!=null && s.ts()<now()-3600L*p.stale();
            alert("数据过期",stale,"超过 "+p.stale()+" 小时未获取新读数，请核实电表连接");
        }
        if(s==null)return;
        alert("低电量",s.remaining().compareTo(p.low())<=0,"剩余 "+fmt(s.remaining())+" 度，已达 "+fmt(p.low())+" 度提醒线");
        var ds=days(2);
        for(Day day:ds){
            String kind="高用电 "+day.date();
            alert(kind,day.usage()!=null && day.usage().compareTo(p.high())>=0,day.date()+" 已记录用电 "+fmt(day.usage())+" 度，达到 "+fmt(p.high())+" 度提醒线");
        }
        db.update("update events set active=false where owner_id=? and kind like '高用电 %' and kind<>?", OWNER,"高用电 "+date(now()));
    }
    static String fmt(BigDecimal n){return n==null?"—":n.setScale(2,RoundingMode.HALF_UP).toPlainString();}
    @Scheduled(fixedDelay=60000,initialDelay=5000)
    synchronized void inspect(){
        evaluate();
        if(!canMail()||(!source.ready()&&error.isBlank()))return;
        db.update("update events set delivery='待发送' where owner_id=? and active=true and delivery='站内' and (kind='低电量' or ts>?)",OWNER,now()-86400);
        db.query("select * from events where owner_id=? and delivery in ('待发送','重试') and (active=true or kind like '高用电 %') and (kind='低电量' or ts>?) order by id limit 5",alarmRow,OWNER,now()-86400).forEach(this::sendAlert);
    }
    private void sendAlert(Alarm a){
        String result="已发邮件";
        try{
            deliver(a.kind(),a.msg()+"\n发生时间（北京时间）"+LocalDateTime.ofInstant(Instant.ofEpochSecond(a.ts()),ZONE).toString().replace('T',' '));
        }catch(Exception ex){result=a.delivery().equals("重试")?"邮件失败":"重试";}
        db.update("update events set delivery=? where owner_id=? and id=?",result,OWNER,a.id());
    }
    @org.springframework.context.event.EventListener(org.springframework.boot.context.event.ApplicationReadyEvent.class)
    void startup(){evaluate();}
    long nextQuery(){return attempted+(retries>0?RETRY_SECONDS:60L*prefs().minutes());}
    @Scheduled(fixedDelay=5000)
    synchronized void tick(){ if(source.ready()&&now()>=nextQuery())sync(); }
    private boolean local(jakarta.servlet.http.HttpServletRequest req){
        return Set.of("127.0.0.1","::1","0:0:0:0:0:0:0:1").contains(req.getRemoteAddr())
            && Set.of("localhost","127.0.0.1","[::1]").contains(req.getServerName())
            && req.getHeader("Forwarded")==null && req.getHeader("X-Forwarded-For")==null;
    }
    @PostMapping(value="/connect",consumes="application/json")
    synchronized Map<String,Object> connect(@RequestBody Map<String,String> data,jakarta.servlet.http.HttpServletRequest req){
        if(!local(req))throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        if(attempted>now()-30)return Map.of("ok",false,"msg","请间隔 30 秒再试");
        if(source.ready())return Map.of("ok",false,"msg","已有电表授权，请先断开连接");
        try{
            if(data.keySet().equals(Set.of("mobile","code"))){
                String mobile=data.get("mobile"),code=data.get("code");
                if(mobile==null||!mobile.matches("1[3-9][0-9]{9}")||code==null||!code.matches("[0-9]{6}"))
                    return Map.of("ok",false,"msg","请输入 11 位手机号和 6 位短信验证码");
                long time=now();
                if(time<nextSmsLogin)return Map.of("ok",false,"msg","请在 "+(nextSmsLogin-time)+" 秒后再登录");
                nextSmsLogin=time+60;
                source.login(mobile,code);
            }else if(data.keySet().equals(Set.of("access"))){
                source.authorize(data.get("access"));
            }else return Map.of("ok",false,"msg","请选择一种连接方式");
        }
        catch(SourceError e){return Map.of("ok",false,"msg",e.getMessage());}
        resetQuery();
        connecting=true;
        return sync();
    }
    private long checked;
    @PostMapping("/diagnose") synchronized Map<String,String> diagnose(jakarta.servlet.http.HttpServletRequest req){
        if(!local(req))throw new org.springframework.web.server.ResponseStatusException(HttpStatus.FORBIDDEN);
        if(checked>now()-15)return Map.of("msg","请间隔 15 秒再检查");
        checked=now();
        return Map.of("msg",source.connectivity());
    }
    @PostMapping("/disconnect") synchronized void disconnect(){
        clearMeter();resetQuery();evaluate();
    }
    private void clearMeter(){
        credentials.clear(OWNER,"meter");
        source.disconnect();
    }
    private void resetQuery(){
        retries=0;
        connecting=false;
        retryReason="";
        error="";
        failureKind="";
    }
    private Map<String,Object> failed(String reason,boolean auth){
        if(retries<MAX_RETRIES){
            retries++;
            retryReason=reason;
            return Map.of("ok",false,"retrying",true,"msg",reason+"。将在 30 秒后自动重试（"+retries+"/"+MAX_RETRIES+"）");
        }
        boolean pause=auth||connecting;
        retries=0;
        connecting=false;
        retryReason="";
        if(pause)clearMeter();
        failureKind=auth?TOKEN_ALERT:QUERY_ALERT;
        String action=auth?"请在度记「监控设置」使用翼来租短信验证码或新 Token 重新连接。"
            :pause?"首次连接未成功，请检查网络和电表授权后重新连接。":"请检查网络和翼来租授权。系统将按设置的间隔继续查询。";
        error="查询电表并重试 "+MAX_RETRIES+" 次后仍失败。"+reason+"。"+action;
        evaluate();
        // Only a newly queued failure is urgent. The regular dispatcher handles SMTP retries.
        db.query("select * from events where owner_id=? and kind=? and active=true and delivery='待发送'",alarmRow,OWNER,failureKind).forEach(this::sendAlert);
        return Map.of("ok",false,"msg",error);
    }
    private void logPoll(String outcome,String detail,Sample s){
        db.update("insert into polls(owner_id,meter,ts,attempt,outcome,detail,read_at,total,remaining,watts,volts,amps,price) values(?,?,?,?,?,?,?,?,?,?,?,?,?)",
            OWNER,source.id(),attempted,retries+1,outcome,detail,s==null?null:s.ts(),s==null?null:s.total(),
            s==null?null:s.remaining(),s==null?null:s.watts(),s==null?null:s.volts(),s==null?null:s.amps(),s==null?null:s.price());
    }
    @PostMapping("/sync") synchronized Map<String,Object> sync(){
        if(!source.ready())return Map.of("ok",false,"msg","请先在监控设置中连接");
        if(attempted>now()-30)return Map.of("ok",false,"msg","查询间隔至少 30 秒");
        attempted=now();
        Sample sample;
        try{sample=source.fetch();}
        catch(SourceError e){
            logPoll(e instanceof AuthError?"授权失败":"查询失败",e.getMessage(),null);
            return failed(e.getMessage(),e instanceof AuthError);
        }catch(Exception e){
            logPoll("查询失败","查询异常",null);
            return failed("查询异常，请检查服务状态",false);
        }
        boolean added;
        try{
            added=Boolean.TRUE.equals(tx.execute(status->{
                boolean fresh=save(sample);
                logPoll(fresh?"新读数":"未更新","",sample);
                if(connecting)source.persist(credentials,OWNER);
                return fresh;
            }));
        }catch(SourceError e){
            logPoll("读数异常",e.getMessage(),sample);
            return failed(e.getMessage(),false);
        }catch(Exception e){
            return failed("保存失败，请检查服务状态",false);
        }
        resetQuery();
        evaluate();
        return Map.of("ok",true,"msg",added?"已保存新读数":"平台抄表时间未变，未重复记录");
    }
    @PostMapping("/prefs") synchronized ResponseEntity<Void> prefs(@RequestBody Prefs p){
        if(!valid(p.low())||!valid(p.high())||p.low().scale()>2||p.high().scale()>2||p.low().signum()<=0||p.high().signum()<=0||p.stale()<1||p.stale()>168)
            return ResponseEntity.badRequest().build();
        int minutes=p.minutes()==null?prefs().minutes():p.minutes();
        if(minutes<1||minutes>1440)return ResponseEntity.badRequest().build();
        db.update("update prefs set low=?, high=?, stale=?,minutes=? where id=?",p.low(),p.high(),p.stale(),minutes,OWNER);evaluate();
        return ResponseEntity.noContent().build();
    }
    @GetMapping("/view") synchronized Map<String,Object> history(
        @RequestParam(defaultValue="") String history,@RequestParam(defaultValue="9223372036854775807") long before){
        return switch(history){
            case "" -> view();
            case "samples" -> page("select * from samples where owner_id=? and ts<? order by ts desc limit 101",row,before);
            case "polls" -> page("select * from polls where owner_id=? and id<? order by id desc limit 101",pollRow,before);
            case "alerts" -> page("select * from events where owner_id=? and id<? order by id desc limit 101",alarmRow,before);
            default -> throw new org.springframework.web.server.ResponseStatusException(HttpStatus.BAD_REQUEST);
        };
    }
    private <T> Map<String,Object> page(String sql,RowMapper<T> mapper,long before){
        var items=db.query(sql,mapper,OWNER,before);
        return Map.of("items",items.subList(0,Math.min(100,items.size())),"more",items.size()>100);
    }
    synchronized Map<String,Object> view(){
        Map<String,Object> m=new LinkedHashMap<>();
        var s=last();var p=prefs();
        m.put("meter",source.id());m.put("room",source.get("room",""));m.put("prefs",p);
        m.put("ready",source.ready());m.put("error",error);m.put("attempted",attempted);
        m.put("retry",retries);m.put("retryLimit",MAX_RETRIES);m.put("retryReason",retryReason);m.put("failureKind",failureKind);
        m.put("stale",s==null||now()-s.ts()>3600L*p.stale());m.put("mail",canMail());m.put("notice",notice());m.put("next",source.ready()?nextQuery():null);
        m.put("last",s);m.put("days",days(30));
        m.put("samples",db.query("select * from samples where owner_id=? order by ts desc limit 100",row,OWNER));
        m.put("count",db.queryForObject("select count(*) from samples where owner_id=?",Long.class,OWNER));
        m.put("alerts",db.query("select * from events where owner_id=? order by active desc, id desc limit 50",alarmRow,OWNER));
        return m;
    }
    @GetMapping(value="/export",produces="text/csv;charset=UTF-8") ResponseEntity<String> export(){
        StringBuilder csv=new StringBuilder("\uFEFF抄表时间（北京时间）,累计电量（度）,剩余电量（度）,来源,功率（W）,电压（V）,电流（A）,电价（元每度）\r\n");
        db.query("select * from samples where owner_id=? order by ts",(RowCallbackHandler)rs->{
            Sample s=row.mapRow(rs,0);
            csv.append(LocalDateTime.ofInstant(Instant.ofEpochSecond(s.ts()),ZONE).format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")))
                .append(",").append(s.total().toPlainString()).append(",").append(s.remaining().toPlainString()).append(",").append(s.origin());
            for(BigDecimal v:new BigDecimal[]{s.watts(),s.volts(),s.amps(),s.price()})csv.append(",").append(v==null?"":v.toPlainString());
            csv.append("\r\n");
        },OWNER);
        return ResponseEntity.ok().header("Content-Disposition","attachment; filename=wattlog.csv").body(csv.toString());
    }
}
