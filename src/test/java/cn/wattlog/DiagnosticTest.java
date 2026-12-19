package cn.wattlog;
import java.io.*;
import java.net.*;
import java.net.http.*;
import java.util.zip.*;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;
import org.springframework.mock.env.MockEnvironment;
import com.fasterxml.jackson.databind.ObjectMapper;
import static cn.wattlog.MeterSource.Reply;

class DiagnosticTest {
    static MockEnvironment environment(){
        return new MockEnvironment().withProperty("meter.id","DEMO001").withProperty("meter.house-id","10001");
    }
    @Test void requiresValidDeploymentSettings(){
        var json=new ObjectMapper();
        assertThrows(IllegalArgumentException.class,()->new MeterSource(new MockEnvironment(),json));
        assertThrows(IllegalArgumentException.class,()->new MeterSource(environment().withProperty("meter.house-id","12/34"),json));
        assertThrows(IllegalArgumentException.class,()->new MeterSource(environment().withProperty("meter.id","REPLACE_WITH_METER_SN"),json));
    }
    private final MeterSource src=new MeterSource(environment(),new ObjectMapper());
    private void expect(Reply reply,String contains){
        String msg=assertThrows(SourceError.class,()->src.decode(reply)).getMessage();
        assertTrue(msg.contains(contains),msg);
        assertFalse(msg.contains("sensitive"));
    }
    @Test void distinguishNetworkFailures(){
        var dns=new ConnectException();dns.initCause(new java.nio.channels.UnresolvedAddressException());
        assertTrue(MeterSource.explain(dns).contains("DNS"));
        assertTrue(MeterSource.explain(new javax.net.ssl.SSLHandshakeException("sensitive")).contains("TLS"));
        assertTrue(MeterSource.explain(new HttpTimeoutException("sensitive")).contains("读取超时"));
        assertTrue(MeterSource.explain(new HttpConnectTimeoutException("sensitive")).contains("连接超时"));
        assertFalse(MeterSource.explain(new IOException("sensitive")).contains("sensitive"));
    }
    @Test void statuses(){
        for(int status:new int[]{301,401,403,407,429,500,503})expect(new Reply(status,new byte[0]),String.valueOf(status));
        expect(new Reply(200,"{\"code\":987,\"message\":\"sensitive\"}".getBytes()),"987");
        expect(new Reply(200,"{\"code\":500,\"message\":\"请重新登录 sensitive\"}".getBytes()),"登录失效");
    }
    @Test void bodies(){
        expect(new Reply(200,"<html>sensitive".getBytes()),"网页");
        expect(new Reply(200,new byte[0]),"为空");
        expect(new Reply(200,"invalid sensitive".getBytes()),"JSON");
        expect(new Reply(200,"[]".getBytes()),"业务状态码");
        expect(new Reply(200,"sensitive".getBytes(),"gzip"),"解压失败");
        expect(new Reply(200,"sensitive".getBytes(),"br"),"压缩格式");
    }
    @Test void compressed()throws Exception{
        byte[] payload=getClass().getResourceAsStream("/reading.json").readAllBytes();
        for(String encoding:new String[]{"gzip","deflate"}){
            var out=new ByteArrayOutputStream();
            try(var compressed=encoding.equals("gzip")?new GZIPOutputStream(out):new DeflaterOutputStream(out)){compressed.write(payload);}
            assertEquals(src.decode(new Reply(200,payload)),src.decode(new Reply(200,out.toByteArray(),encoding)));
            if(encoding.equals("gzip"))assertEquals(src.decode(new Reply(200,payload)),src.decode(new Reply(200,out.toByteArray())));
        }
    }
    @Test void noAuthInProbe(){
        MeterSource fake=new MeterSource(environment(),new ObjectMapper()){
            @Override Reply send(HttpRequest req){
                assertEquals("HEAD",req.method());assertEquals("/",req.uri().getPath());
                assertTrue(req.headers().firstValue("token").isEmpty());
                assertTrue(req.headers().firstValue("cookie").isEmpty());
                return new Reply(200,new byte[0]);
            }
        };
        assertThrows(SourceError.class,()->fake.authorize("token:sensitive"));
        fake.authorize("sensitive");assertTrue(fake.connectivity().contains("HTTP 200"));assertTrue(fake.ready());
    }
}
