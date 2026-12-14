package party.xiaoyu.leqi;
import java.io.*;
import java.util.*;
import java.security.GeneralSecurityException;
class Check {
  static void feed(HrvSession s,int kind,byte[] msg)throws Exception{
    for(int i=0;i<msg.length;i+=18){
      int end=Math.min(i+18,msg.length);
      byte[] p=new byte[2+end-i];p[0]=(byte)(kind|(end==msg.length?128:0));p[1]=(byte)(i/18);
      System.arraycopy(msg,i,p,2,end-i);s.accept(p);
    }
  }
  public static void main(String[] args)throws Exception{
    for(int n=0;n<12;n++){
      HrvSession s=new HrvSession();
      Process proc=new ProcessBuilder("./swift-key",Base64.getEncoder().encodeToString(s.publicBytes())).start();
      BufferedReader in=new BufferedReader(new InputStreamReader(proc.getInputStream()));
      feed(s,1,Base64.getDecoder().decode(in.readLine()));
      if(!s.code.equals(in.readLine()))throw new AssertionError("code");
      byte[] seal=Base64.getDecoder().decode(in.readLine());
      HrvSession re=new HrvSession(s.pairing);
      PrintWriter w=new PrintWriter(proc.getOutputStream(),true);
      w.println(Base64.getEncoder().encodeToString(re.publicBytes()));
      byte[] auto=Base64.getDecoder().decode(in.readLine());
      feed(re,2,auto);
      if(!re.sample.equals("RbLEQI1:SDNN:1700000000:1200"))throw new AssertionError();
      try{feed(new HrvSession(s.pairing),2,auto);throw new AssertionError("replay");}catch(GeneralSecurityException expected){}
      if(n%2==0){
        feed(s,2,seal);
        if(!"LEQI1:SDNN:1700000000:1200".equals(s.sample))throw new AssertionError("body");
        try{feed(s,2,seal);throw new AssertionError("replay");}catch(GeneralSecurityException expected){}
      }else{
        seal[19]^=1;
        try{feed(s,2,seal);throw new AssertionError("tag");}catch(GeneralSecurityException expected){}
      }
    }
    System.out.println("PASS 12 exchanges: Swift->Java, SAS, tamper, replay");
  }
}
