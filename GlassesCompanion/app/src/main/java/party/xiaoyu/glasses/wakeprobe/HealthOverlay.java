package party.xiaoyu.glasses.wakeprobe;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

/** A transient view, deliberately separate from home mirroring and its preview. */
final class HealthOverlay extends LinearLayout {
    static final String PREFIX = "LEQI_HEALTH1:";
    private String last = "";
    private final Runnable expire = this::hidePanel;
    HealthOverlay(Activity owner) {
        super(owner);
        setOrientation(VERTICAL);
        setPadding(16,8,16,8);
        setBackgroundColor(Color.BLACK);
        setVisibility(GONE);
        owner.addContentView(this,new ViewGroup.LayoutParams(-1,-1));
    }
    boolean hidePanel() {
        if (getVisibility()!=VISIBLE) return false;
        removeCallbacks(expire);
        setVisibility(GONE);
        removeAllViews();
        return true;
    }
    private void row(String key,String value,int size,int weight) {
        LinearLayout line = new LinearLayout(getContext());
        line.setGravity(Gravity.CENTER_VERTICAL);
        for (String s:new String[]{key,value}) {
            TextView label=new TextView(getContext());
            label.setTextSize(size);
            label.setTextColor(s==key?0xff9cdb98:0xffcaffc7);
            label.setSingleLine(true);
            if (s==value) label.setTypeface(Typeface.DEFAULT_BOLD);
            label.setText(s);
            if (s==key) line.addView(label,new LayoutParams(0,-2,1));
            else line.addView(label);
        }
        addView(line,new LayoutParams(-1,0,weight));
    }
    private static String value(JSONObject d,String key,String unit) {
        int n=d.optInt(key,-1);
        return n<0 ? "—" : n+unit;
    }
    private static String time(JSONObject d,String key) {
        return new SimpleDateFormat("MM/dd HH:mm",Locale.CHINA).format(new Date(d.optLong(key)*1000L));
    }
    void receive(String raw) {
        try {
            if (raw.length()>800) return;
            JSONObject d=new JSONObject(raw.substring(PREFIX.length()));
            String id=d.getString("id");
            if (!id.matches("[a-f0-9]{16}")) return;
            if (!id.equals(last)) {
                last=id;
                removeAllViews();
                row("运动健康", time(d,"ts")+" 更新",19,4);
                row("今日步数",value(d,"steps"," 步"),26,6);
                row("最近心率"+(d.has("bpm")?"  "+time(d,"bt"):""),value(d,"bpm"," 次/分"),21,5);
                row("活动能量", value(d,"kcal"," 千卡"),22,5);
                row("今日运动", value(d,"exercise"," 分钟"),22,5);
                row("昨晚睡眠", value(d,"sleep"," 分钟"),22,5);
                for(String k:new String[]{"sdnn","rmssd"}) {
                    String val=d.has(k)?String.format(Locale.CHINA,"%.1f ms",d.getInt(k)/100.0):"—";
                    row("HRV "+k.toUpperCase(Locale.ROOT)+(d.has(k)?"  "+time(d,k+"t"):""),val,19,5);
                }
                row("轻点返回","1 分钟后关闭",16,4);
                setVisibility(VISIBLE);
                removeCallbacks(expire);
                postDelayed(expire,60000);
            }
            if(getVisibility()==VISIBLE) post(()->{
                if(isShown() && id.equals(last)) MainActivity.sendProcessReply("LEQI_HEALTH_OK:"+id);
            });
        } catch (org.json.JSONException ignored) {}
    }
}
