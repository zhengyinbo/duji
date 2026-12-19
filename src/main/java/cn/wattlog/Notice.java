package cn.wattlog;

import org.springframework.mail.javamail.JavaMailSenderImpl;
import jakarta.mail.internet.InternetAddress;
import java.util.*;

record Notice(boolean enabled,String recipient,String sender){
    static final Map<String,String> SERVERS=Map.of("qq.com","smtp.qq.com","163.com","smtp.163.com",
        "126.com","smtp.126.com","gmail.com","smtp.gmail.com","foxmail.com","smtp.qq.com");
    static boolean address(String value){
        if(value==null||value.length()>254||!value.matches("[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+[.][a-zA-Z]{2,}"))return false;
        try{new InternetAddress(value,true).validate();return true;}catch(Exception e){return false;}
    }
    String host(){return SERVERS.get(sender.substring(sender.lastIndexOf('@')+1).toLowerCase(Locale.ROOT));}
    JavaMailSenderImpl client(String secret){
        var smtp=new JavaMailSenderImpl();
        smtp.setHost(Objects.requireNonNull(host()));smtp.setPort(465);
        smtp.setUsername(sender);smtp.setPassword(secret);smtp.setDefaultEncoding("UTF-8");
        var props=smtp.getJavaMailProperties();
        for(String k:List.of("auth","ssl.enable","ssl.checkserveridentity"))props.setProperty("mail.smtp."+k,"true");
        for(String k:List.of("connectiontimeout","timeout","writetimeout"))props.setProperty("mail.smtp."+k,"6000");
        return smtp;
    }
}
