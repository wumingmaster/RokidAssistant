package party.xiaoyu.leqi;

import android.app.Activity;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.hardware.Camera;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Local QR only. Camera frames never leave memory. */
@SuppressWarnings("deprecation")
public final class HealthScan extends Activity implements TextureView.SurfaceTextureListener {
  private Camera camera;
  private TextureView preview;
  private TextView tip;
  private boolean resumed;
  private final ExecutorService executor=Executors.newSingleThreadExecutor();
  @Override public void onCreate(Bundle state){
    super.onCreate(state);
    getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    LinearLayout column=new LinearLayout(this);column.setOrientation(LinearLayout.VERTICAL);
    column.setPadding(0,100,0,80);
    tip=new TextView(this);tip.setTextSize(18);tip.setPadding(24,22,24,32);
    tip.setText("对准 iPhone 乐奇助手的 HRV 二维码\n只在本机识别，不拍照、不上传。");
    column.addView(tip);
    preview=new TextureView(this);
    column.addView(preview,new LinearLayout.LayoutParams(-1,0,1));
    Button cancel=new Button(this);cancel.setText("返回");cancel.setOnClickListener(v->finish());
    column.addView(cancel);setContentView(column);
    preview.setSurfaceTextureListener(this);
    if(checkSelfPermission("android.permission.CAMERA")!=android.content.pm.PackageManager.PERMISSION_GRANTED)requestPermissions(new String[]{"android.permission.CAMERA"},1);
  }
  public void onRequestPermissionsResult(int code,String[] permissions,int[] results){
    super.onRequestPermissionsResult(code,permissions,results);
    if(results.length==0||results[0]!=0)tip.setText("未允许使用相机，可在应用权限中开启后再试。");
    else start();
  }
  @Override protected void onResume(){super.onResume();resumed=true;start();}
  @Override protected void onPause(){resumed=false;close();super.onPause();}
  @Override protected void onDestroy(){executor.shutdownNow();super.onDestroy();}
  private void close(){if(camera!=null){camera.setPreviewCallback(null);camera.release();camera=null;}}
  private void start(){
    if(!resumed||!preview.isAvailable()||camera!=null||checkSelfPermission("android.permission.CAMERA")!=android.content.pm.PackageManager.PERMISSION_GRANTED)return;
    try {
      Camera.CameraInfo info=new Camera.CameraInfo();
      Camera.getCameraInfo(0,info);
      camera=Camera.open(0);
      Camera.Parameters p=camera.getParameters();
      for(Camera.Size s:p.getSupportedPreviewSizes())if(s.width==1280 && s.height==720)p.setPreviewSize(1280,720);
      if(p.getSupportedFocusModes().contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE))
        p.setFocusMode(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE);
      camera.setParameters(p);
      camera.setDisplayOrientation((info.orientation-getWindowManager().getDefaultDisplay().getRotation()*90+360)%360);
      camera.setPreviewTexture(preview.getSurfaceTexture()); camera.startPreview();
      sample();
    }catch(Exception e){close();tip.setText("相机暂不可用，请返回后重试。");}
  }
  private void sample(){
    if(camera==null || !resumed)return;
    camera.setOneShotPreviewCallback((bytes,c)->{
      if(c!=camera||bytes==null)return;
      Camera.Size sz=c.getParameters().getPreviewSize();
      executor.execute(()->{
        String raw=null;
        try {
          PlanarYUVLuminanceSource src=new PlanarYUVLuminanceSource(bytes,sz.width,sz.height,0,0,sz.width,sz.height,false);
          raw=new QRCodeReader().decode(new BinaryBitmap(new HybridBinarizer(src))).getText();
        }catch(ReaderException|RuntimeException ignored){}
        String result=raw;
        runOnUiThread(()->{
          if(c!=camera||!resumed)return;
          if(HealthPanel.valid(result)){
            setResult(RESULT_OK,new Intent().putExtra("sample",result));close();finish();
          }else{
            if(result!=null)tip.setText("不是有效的近 7 天 HRV 码，请在 iPhone 上重新读取。");
            preview.postDelayed(this::sample,160);
          }
        });
      });
    });
  }
  public void onSurfaceTextureAvailable(SurfaceTexture s,int w,int h){start();}
  public void onSurfaceTextureSizeChanged(SurfaceTexture s,int w,int h){}
  public void onSurfaceTextureUpdated(SurfaceTexture s){}
  public boolean onSurfaceTextureDestroyed(SurfaceTexture s){close();return true;}
}
