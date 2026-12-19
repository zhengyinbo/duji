package cn.wattlog;
import com.fasterxml.jackson.databind.*;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;
import java.math.BigDecimal;
import java.net.URI;
import java.net.http.*;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.Set;

record Sample(long ts,BigDecimal total,BigDecimal remaining,String origin,
              BigDecimal watts,BigDecimal volts,BigDecimal amps,BigDecimal price){
    Sample(long ts,BigDecimal total,BigDecimal remaining,String origin){
        this(ts,total,remaining,origin,null,null,null,null);
    }
}
class SourceError extends RuntimeException { SourceError(String s){super(s);} }
class AuthError extends SourceError { AuthError(String code){super(code+" · 授权被拒绝，Token 可能已过期或无权访问");} }

@Component
class MeterSource {
    static final ZoneId ZONE=ZoneId.of("Asia/Shanghai");
    // Only fixed endpoints. Never forward credentials across a redirect.
    private static final URI BASE=URI.create("https://ylz.yimitongxun.com/");
    static final URI LOGIN=BASE.resolve("/mp/user/login");
    private final String houseId,meterId;
    private final URI house;
    final Environment env;
    final ObjectMapper json;
    private volatile String access="";
    private final HttpClient client=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(6))
            .followRedirects(HttpClient.Redirect.NEVER).build();
    MeterSource(Environment env,ObjectMapper json){
        this.env=env;this.json=json;
        houseId=get("house-id","").trim();
        meterId=get("id","").trim();
        if(!houseId.matches("[1-9][0-9]{0,18}")||!meterId.matches("[a-zA-Z0-9_-]{1,60}")||meterId.startsWith("REPLACE_"))
            throw new IllegalArgumentException("请在 private.properties 配置 meter.house-id 和 meter.id");
        house=BASE.resolve("/mp/house/"+houseId);
    }
    String get(String key,String other){return env.getProperty("meter."+key,other);}
    String id(){return meterId;}
    boolean ready(){return !access.isBlank();}
    void authorize(String text){
        if(text==null || text.regionMatches(true,0,"token:",0,6) || !text.matches("[!-~]{1,1024}"))throw new SourceError("请检查授权值，不要附带请求头或空格");
        access=text;
    }
    void disconnect(){access="";}
    void persist(CredentialStore store,int owner){
        if(!ready())throw new IllegalStateException("电表未连接");
        store.put(owner,"meter",id(),access);
    }
    void login(String mobile,String code){
        Reply reply;
        try{
            byte[] body=json.writeValueAsBytes(Map.of("mobile",Long.parseLong(mobile),
                "code",Integer.parseInt(code),"who","tenant"));
            var request=HttpRequest.newBuilder(LOGIN).timeout(Duration.ofSeconds(12))
                .header("Accept","application/json").header("Content-Type","application/json")
                .POST(HttpRequest.BodyPublishers.ofByteArray(body)).build();
            reply=send(request);
        }catch(Exception e){
            throw new SourceError("翼来租登录未确认。"+explain(e)+"，请稍后重新获取验证码");
        }
        // Do not log, persist or return the provider's profile or error messages.
        if(reply.status()==429)throw new SourceError("翼来租限制了登录频率，请稍后再试");
        String denied="翼来租未通过验证，请检查手机号和验证码是否正确、是否已过期";
        if(reply.status()==401||reply.status()==403)throw new SourceError(denied);
        JsonNode root;
        try{root=readBody(reply);}
        catch(SourceError e){throw new SourceError("翼来租登录响应异常，请稍后再试");}
        if(!"200".equals(root.path("code").asText()))throw new SourceError(denied);
        if(!mobile.equals(root.at("/data/mobile").asText()))
            throw new SourceError("无法核对翼来租返回的手机号，已停止连接");
        try{authorize(root.at("/data/token").textValue());}
        catch(SourceError e){throw new SourceError("翼来租未返回有效授权，请重新登录");}
    }
    HttpRequest query(){
        String key=access;
        if(key.isEmpty())throw new SourceError("尚未连接翼来租");
        return HttpRequest.newBuilder(house).timeout(Duration.ofSeconds(12))
            .header("Accept","application/json").header("Content-Type","application/json")
            .header("Accept-Encoding","gzip, deflate").header("token",key).GET().build();
    }
    record Reply(int status,byte[] body,String encoding) {
        Reply(int status,byte[] body){this(status,body,"");}
    }
    private static final int LIMIT=1024*1024;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(MeterSource.class);
    Reply send(HttpRequest request)throws Exception{
        var r=client.send(request,HttpResponse.BodyHandlers.ofByteArray());
        return new Reply(r.statusCode(),r.body(),r.headers().firstValue("Content-Encoding").orElse(""));
    }
    static String route(){
        try{return java.net.ProxySelector.getDefault().select(BASE).get(0).type()==java.net.Proxy.Type.DIRECT?"直连":"系统代理";}
        catch(Exception e){return "默认网络";}
    }
    static String explain(Exception e){
        for(Throwable t=e;t!=null;t=t.getCause()){
            if(t instanceof java.net.UnknownHostException || t instanceof java.nio.channels.UnresolvedAddressException)
                return "DNS · 无法解析服务器或代理地址";
            if(t instanceof javax.net.ssl.SSLHandshakeException || t instanceof java.security.cert.CertificateException)
                return "TLS · 安全握手或证书校验失败，请检查系统时间及 HTTPS 抓包设置";
            if(t instanceof javax.net.ssl.SSLException)return "TLS · 加密连接中断";
            if(t instanceof HttpConnectTimeoutException)return "连接超时 · 6 秒内未建立连接";
            if(t instanceof HttpTimeoutException || t instanceof java.net.SocketTimeoutException)
                return "读取超时 · 请求未在规定时间内完成";
            if(t instanceof java.net.NoRouteToHostException)return "网络不可达 · 请检查本机网络";
            if(t instanceof java.net.ProtocolException)return "HTTP · 通信协议错误";
        }
        if(e instanceof java.net.ConnectException)return "连接失败 · 服务或本机代理未能建立连接";
        if(e instanceof InterruptedException){Thread.currentThread().interrupt();return "请求已中断";}
        if(e instanceof java.io.IOException)return "网络传输失败 · 连接中断或代理异常";
        return "本机处理请求失败";
    }
    static String report(Exception e,String stage){
        String reason=e instanceof SourceError?e.getMessage():explain(e);
        // Never record exception messages, headers, URLs or response bodies.
        LOG.warn("阶段={} 网络={} 异常类型={} 诊断={}",stage,route(),e.getClass().getSimpleName(),reason);
        return reason;
    }
    String connectivity(){
        try{
            var req=HttpRequest.newBuilder(BASE).timeout(Duration.ofSeconds(12))
                    .method("HEAD",HttpRequest.BodyPublishers.noBody()).build();
            int status=send(req).status();
            return route()+" · 站点首页 HTTP "+status+"，仅检测网络，未验证授权";
        }catch(Exception e){return route()+" · "+report(e,"网络自检");}
    }
    Sample decode(Reply res){return parse(readBody(res));}
    private JsonNode readBody(Reply res){
        int status=res.status();
        if(status==401||status==403)throw new AuthError("HTTP "+status);
        if(status==407)throw new SourceError("HTTP 407 · 代理要求认证");
        if(status==429)throw new SourceError("HTTP 429 · 平台限流，请稍后再试");
        if(status>=300&&status<400)throw new SourceError("HTTP "+status+" · 平台返回重定向，已停止跟随");
        if(status!=200)throw new SourceError("查询未成功 · HTTP "+status);
        byte[] data=res.body();
        if(data==null||data.length==0)throw new SourceError("HTTP 200 · 响应为空");
        if(data.length>LIMIT)throw new SourceError("响应超过 1 MB");
        String coding=res.encoding().trim().toLowerCase(java.util.Locale.ROOT);
        if(data.length>=2&&(data[0]&255)==31&&(data[1]&255)==139) coding="gzip";
        if(!coding.isEmpty()&&!"identity".equals(coding)){
            var in=new java.io.ByteArrayInputStream(data);
            try(var stream=switch(coding){
                case "gzip","x-gzip" -> new java.util.zip.GZIPInputStream(in);
                case "deflate" -> new java.util.zip.InflaterInputStream(in);
                default -> throw new SourceError("HTTP 200 · 响应压缩格式不受支持");
            }){ data=stream.readNBytes(LIMIT+1); }
            catch(java.io.IOException ex){throw new SourceError("HTTP 200 · 响应解压失败");}
        }
        if(data.length>LIMIT)throw new SourceError("解压后响应超过 1 MB");
        String prefix=new String(data,0,Math.min(64,data.length),java.nio.charset.StandardCharsets.UTF_8)
            .replace("\uFEFF","").stripLeading();
        if(prefix.startsWith("<"))throw new SourceError("HTTP 200 · 收到网页或 XML，缺少电表 JSON 数据");
        JsonNode root;
        try{root=json.readTree(data);}
        catch(java.io.IOException e){throw new SourceError("HTTP 200 · 正文无法解析为 JSON");}
        if(root==null||root.isMissingNode()||root.isNull())throw new SourceError("HTTP 200 · 无有效内容");
        if(!root.isObject())throw new SourceError("HTTP 200 · 返回结构变化，缺少业务状态码");
        return root;
    }
    Sample fetch(){
        try{return decode(send(query()));}
        catch(AuthError e){report(e,"身份验证");throw e;}
        catch(SourceError e){report(e,"房屋响应");throw e;}
        catch(Exception e){throw new SourceError(route()+" · "+report(e,"房屋查询"));}
    }
    private BigDecimal number(JsonNode node,String field,boolean required){
        String s=node.path(field).asText("").trim();
        if(s.matches("-?[0-9]{1,9}(\\.[0-9]{1,4})?"))return new BigDecimal(s);
        if(required)throw new SourceError("缺少有效电表字段 "+field);
        return null;
    }
    Sample parse(JsonNode root){
        String code=root.path("code").asText();
        if(Set.of("401","403").contains(code))throw new AuthError("平台状态码 "+code);
        if(!"200".equals(code)||!root.path("data").isObject()){
            String status=code.matches("[0-9]{1,5}")?code:"未知";
            String note=(root.path("message").asText("")+" "+root.path("msg").asText(""))
                .toLowerCase(java.util.Locale.ROOT).replaceAll("\\s+","");
            if(note.matches("(?s).*(未登录|重新登录|请登录|登录(状态)?已?(失效|过期)|token已?(过期|失效|无效)|无效的?token|unauthenticated|unauthorized|invalidtoken|token(is|has)?expired|expiredtoken).*"))
                throw new AuthError("平台提示登录失效 · "+status);
            if(!root.hasNonNull("code"))throw new SourceError("HTTP 200 · 返回结构变化，缺少业务状态码");
            throw new SourceError("HTTP 200 · 平台业务状态码 "+status+"，未返回有效读数");
        }
        if(!houseId.equals(root.at("/data/house/id").asText()))throw new SourceError("房屋不匹配");
        JsonNode devices=root.at("/data/device"),meter=null;
        if(!devices.isArray())throw new SourceError("未找到设备列表");
        for(JsonNode candidate:devices){
            if(!id().equals(candidate.path("sn").asText()))continue;
            if(meter!=null)throw new SourceError("存在多条同表号记录，已拒绝写入");
            meter=candidate;
        }
        if(meter==null||!houseId.equals(meter.path("house_id").asText())||!"1".equals(meter.path("type").asText()))
            throw new SourceError("未找到该房屋绑定的目标电表");
        long t;
        try{
            t=LocalDateTime.parse(meter.path("read_at").asText().replace(' ','T'),
                DateTimeFormatter.ISO_LOCAL_DATE_TIME).atZone(ZONE).toEpochSecond();
        }catch(DateTimeException e){throw new SourceError("抄表时间无效，未入库");}
        return new Sample(t,number(meter,"total",true),number(meter,"du",true),"平台查询",
            number(meter,"power",false),number(meter,"volt",false),number(meter,"curr",false),number(meter,"price",false));
    }
}
