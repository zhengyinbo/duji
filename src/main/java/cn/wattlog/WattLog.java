package cn.wattlog;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.core.userdetails.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import jakarta.servlet.http.HttpServletRequest;
import java.security.Principal;
import java.util.*;

@SpringBootApplication @EnableScheduling
@RestController
public class WattLog {
    public static void main(String[] args){ SpringApplication.run(WattLog.class,args); }
    final JdbcTemplate db;
    final BCryptPasswordEncoder enc=new BCryptPasswordEncoder(12);
    WattLog(JdbcTemplate db){ this.db=db; }
    @Bean BCryptPasswordEncoder encoder(){return enc;}
    @Bean UserDetailsService users(){
        return name->db.query("select * from owner where id=? and name=?", (rs,n)->User.withUsername(name)
            .password(rs.getString("hash")).roles("OWNER").build(),Monitor.OWNER,name).stream().findFirst()
            .orElseThrow(()->new UsernameNotFoundException("账号或密码有误"));
    }
    @Bean SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(a->a.requestMatchers("/","/index.html","/app.js","/style.css","/api/session","/healthz","/api/setup","/error","/icon.svg").permitAll()
            .anyRequest().authenticated())
            .formLogin(l->l.loginPage("/").loginProcessingUrl("/api/login")
            .successHandler((r,s,a)->s.setStatus(204)).failureHandler((r,s,e)->s.setStatus(401)))
            .logout(l->l.logoutUrl("/api/logout").logoutSuccessHandler((r,s,a)->s.setStatus(204)))
            .exceptionHandling(e->e.authenticationEntryPoint((r,s,a)->s.setStatus(401)))
            .headers(h->h.contentSecurityPolicy(c->c.policyDirectives("default-src 'self'; style-src 'self' 'unsafe-inline'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'; object-src 'none'")))
            .build();
    }
    @GetMapping(value="/healthz",produces="text/plain") String health(){
        db.queryForObject("select count(*) from prefs",Integer.class);
        return "wattlog-1.7.0";
    }
    @PostMapping("/api/password") synchronized void password(@RequestBody Map<String,String> body, Principal user,HttpServletRequest req){
        String current=body.getOrDefault("current","");
        String next=body.getOrDefault("next","");
        if(current==null||next==null||next.isBlank()||next.length()<12||next.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72||next.equals(current))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        String hash=db.queryForObject("select hash from owner where name=?",String.class,user.getName());
        if(!enc.matches(current,hash))throw new ResponseStatusException(HttpStatus.CONFLICT);
        db.update("update owner set hash=? where name=?",enc.encode(next),user.getName());
        req.getSession().invalidate();
    }
    boolean first(){return db.queryForObject("select count(*) from owner",Integer.class)==0;}
    @GetMapping("/api/session") Map<String,Object> session(CsrfToken csrf,Principal user){
        return Map.of("csrf",csrf.getToken(),"setup",first(),"user",user==null?"":user.getName());
    }
    @PostMapping("/api/setup") synchronized void create(@RequestParam String username,@RequestParam String password,HttpServletRequest req){
        if(!first() || !Set.of("127.0.0.1","::1","0:0:0:0:0:0:0:1").contains(req.getRemoteAddr())
            || !Set.of("localhost","127.0.0.1","[::1]").contains(req.getServerName())
            || req.getHeader("X-Forwarded-For")!=null || req.getHeader("Forwarded")!=null)
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        if(!username.matches("[\\p{L}0-9_@.\\-]{2,36}") || password.isBlank() || password.length()<10 || password.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        db.update("insert into owner values(1,?,?)",username,enc.encode(password));
    }
}
