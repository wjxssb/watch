import com.limelight.binding.video.HevcSpsCrop;
import java.nio.file.*; import java.io.*;
public class HevcCropCheck {
  public static void main(String[] a) throws Exception {
    byte[] in = Files.readAllBytes(Paths.get(a[0])); int w=Integer.parseInt(a[2]), h=Integer.parseInt(a[3]);
    ByteArrayOutputStream out = new ByteArrayOutputStream(); int changed=0, sps=0;
    java.util.List<Integer> starts = new java.util.ArrayList<>();
    for (int i=0;i+3<in.length;i++) if (in[i]==0&&in[i+1]==0&&in[i+2]==1) { starts.add(i>0&&in[i-1]==0?i-1:i); i+=2; }
    starts.add(in.length);
    for (int k=0;k+1<starts.size();k++) { int s=starts.get(k), e=starts.get(k+1);
      byte[] nal=java.util.Arrays.copyOfRange(in,s,e); int sc = nal[2]==1?3:4; int type=(nal[sc]>>1)&0x3f;
      if (type==33) { sps++; byte[] f=HevcSpsCrop.fix(nal,w,h); if (f!=nal) changed++; nal=f; }
      out.write(nal); }
    Files.write(Paths.get(a[1]), out.toByteArray());
    System.out.println("sps="+sps+" changed="+changed);
  }
}
