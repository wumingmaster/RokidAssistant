package party.xiaoyu.leqi;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.*;
import java.security.spec.*;
import java.util.*;
import javax.crypto.*;
import javax.crypto.spec.*;

/** Single-use P-256 handshake, HKDF-SHA256, then a single authenticated SDNN packet. */
final class HrvSession {
    private final KeyPair local;
    private byte[] key;
    private int index;
    private final ByteArrayOutputStream input=new ByteArrayOutputStream();
    String code, sample;
    byte[] pairing;
    private byte[] challenge;
    private static byte[] mac(byte[] secret,int tag,byte[] data)throws Exception{
        Mac h=Mac.getInstance("HmacSHA256");
        h.init(new SecretKeySpec(secret,"HmacSHA256"));
        h.update((byte)tag);
        return h.doFinal(data);
    }
    // Phone proves possession of the pairing secret. Each read gets a fresh session.
    HrvSession(byte[] secret)throws Exception{
        local=null;
        if(secret.length!=32)throw new InvalidKeyException();
        byte[] nonce=new byte[16];
        new SecureRandom().nextBytes(nonce);
        challenge=new byte[48];
        System.arraycopy(nonce,0,challenge,0,16);
        System.arraycopy(mac(secret,1,nonce),0,challenge,16,32);
        key=mac(secret,2,nonce);
    }

    HrvSession() throws Exception {
        KeyPairGenerator gen=KeyPairGenerator.getInstance("EC");
        gen.initialize(new ECGenParameterSpec("secp256r1"));
        local=gen.generateKeyPair();
    }
    byte[] publicBytes(){return challenge!=null?challenge:local.getPublic().getEncoded();}

    void accept(byte[] chunk) throws Exception {
        if(sample!=null || chunk==null || chunk.length<3 || chunk.length>20 ||
           (chunk[0]&127)!=(key==null?1:2) || chunk[1]!=index ||
           input.size()+chunk.length-2>(key==null?91:64))throw new GeneralSecurityException();
        input.write(chunk,2,chunk.length-2);
        index++;
        if((chunk[0]&128)==0)return;
        byte[] msg=input.toByteArray();
        input.reset();
        index=0;
        if(key==null){
            byte[] phone=publicBytes();
            if(msg.length!=91 || !Arrays.equals(Arrays.copyOf(phone,27),Arrays.copyOf(msg,27)))
                throw new InvalidKeyException();
            PublicKey peer=KeyFactory.getInstance("EC").generatePublic(new X509EncodedKeySpec(msg));
            KeyAgreement agreement=KeyAgreement.getInstance("ECDH");
            agreement.init(local.getPrivate());
            agreement.doPhase(peer,true);
            Mac mac=Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec("Leqi-HRV-1".getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            byte[] prk=mac.doFinal(agreement.generateSecret());
            mac.init(new SecretKeySpec(prk,"HmacSHA256"));
            mac.update(phone);mac.update(msg);mac.update((byte)1);
            key=mac.doFinal();
            mac.update(key);mac.update(phone);mac.update(msg);mac.update((byte)2);
            byte[] check=mac.doFinal();
            pairing=mac(key,0,"Leqi-HRV-pair-v1".getBytes(StandardCharsets.UTF_8));
            long n=0;
            for(int i=0;i<4;i++)n=n*256+(check[i]&255);
            code=String.format(Locale.ROOT,"%06d",n%1000000);
        }else{
            if(msg.length<29)throw new GeneralSecurityException();
            Cipher aes=Cipher.getInstance("AES/GCM/NoPadding");
            aes.init(Cipher.DECRYPT_MODE,new SecretKeySpec(key,"AES"),new GCMParameterSpec(128,msg,0,12));
            sample=new String(aes.doFinal(msg,12,msg.length-12),StandardCharsets.UTF_8);
        }
    }
}
