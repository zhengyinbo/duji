package cn.wattlog;

import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.Arrays;
import javax.crypto.Cipher;
import javax.crypto.spec.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import static java.nio.charset.StandardCharsets.UTF_8;

@Component
final class CredentialStore {
    private final JdbcTemplate db;
    private final SecretKeySpec key;
    private final SecureRandom random=new SecureRandom();

    CredentialStore(JdbcTemplate db,@Value("${meter.key-file:${user.home}/.wattlog/master.key}") String location) throws IOException {
        this.db=db;
        Path path=Path.of(location).toAbsolutePath();
        if(Files.notExists(path,LinkOption.NOFOLLOW_LINKS)){
            if(db.queryForObject("select count(*) from credentials",Long.class)>0)
                throw new IllegalStateException("缺少度记密钥，请恢复原密钥后再启动");
            Files.createDirectories(path.getParent(),PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
            byte[] fresh=new byte[32];
            random.nextBytes(fresh);
            try{
                Files.createFile(path,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------")));
                Files.write(path,fresh,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
            }finally{Arrays.fill(fresh,(byte)0);}
        }
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.size(path)!=32
            ||Files.getPosixFilePermissions(path).stream().anyMatch(p->!p.name().startsWith("OWNER_")))
            throw new IllegalStateException("度记密钥应为仅所有者可读的 32 字节文件");
        byte[] bytes=Files.readAllBytes(path);
        try{key=new SecretKeySpec(bytes,"AES");}finally{Arrays.fill(bytes,(byte)0);}
    }

    private byte[] crypt(int mode,int owner,String purpose,String binding,byte[] nonce,byte[] data){
        try{
            Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode,key,new GCMParameterSpec(128,nonce));
            cipher.updateAAD(("wattlog/v1/"+owner+"/"+purpose+"/"+binding).getBytes(UTF_8));
            return cipher.doFinal(data);
        }catch(GeneralSecurityException e){
            throw new IllegalStateException("授权数据校验失败，请检查密钥与数据库是否匹配");
        }
    }
    void put(int owner,String purpose,String binding,String secret){
        byte[] nonce=new byte[12],plain=secret.getBytes(UTF_8);
        random.nextBytes(nonce);
        try{
            byte[] sealed=crypt(Cipher.ENCRYPT_MODE,owner,purpose,binding,nonce,plain);
            db.update("merge into credentials(owner_id,purpose,nonce,sealed,updated_at) key(owner_id,purpose) values(?,?,?,?,?)",
                owner,purpose,nonce,sealed,Monitor.now());
        }finally{Arrays.fill(plain,(byte)0);}
    }
    String read(int owner,String purpose,String binding){
        return db.query("select nonce,sealed from credentials where owner_id=? and purpose=?",(rs,n)->{
            byte[] plain=crypt(Cipher.DECRYPT_MODE,owner,purpose,binding,rs.getBytes(1),rs.getBytes(2));
            try{return new String(plain,UTF_8);}finally{Arrays.fill(plain,(byte)0);}
        },owner,purpose).stream().findFirst().orElse(null);
    }
    void clear(int owner,String purpose){
        db.update("delete from credentials where owner_id=? and purpose=?",owner,purpose);
    }
}
