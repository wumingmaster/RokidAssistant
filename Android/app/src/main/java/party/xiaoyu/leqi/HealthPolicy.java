package party.xiaoyu.leqi;
public final class HealthPolicy extends android.app.Activity {
  @Override public void onCreate(android.os.Bundle state){
    super.onCreate(state);
    android.widget.TextView t=new android.widget.TextView(this);
    t.setTextSize(18);t.setPadding(42,140,42,90);
    t.setText("乐奇助手 · 运动健康\n\n仅在主动刷新或显示时读取已授权的步数、心率、运动时长、活动能量、睡眠和心率变异性。小米运动健康的数据由系统健康连接提供。\n\n手表首次配对需在前台核对数字。开启自动同步后，加密保存配对凭据，在后台接收最新 HRV，仅在手机加密保留最新一条，可随时暂停或解除配对。扫码仅在本机识别，不保存照片。确认导入后会加密保存一条 SDNN 记录，可在日常页清除。\n\n点击在眼镜上显示后，经 Rokid 连接传输本次摘要。眼镜端不保存，轻点可关闭。不写入健康记录，不上传至乐奇助手服务器。可在系统健康连接撤销权限。");
    android.widget.ScrollView scroll=new android.widget.ScrollView(this);scroll.addView(t);setContentView(scroll);
  }
}
