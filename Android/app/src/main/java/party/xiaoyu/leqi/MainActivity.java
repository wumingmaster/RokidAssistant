package party.xiaoyu.leqi;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.ContentValues;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.InputType;
import android.widget.*;
import com.rokid.cxr.Caps;
import com.rokid.cxr.link.CXRLink;
import com.rokid.cxr.link.callbacks.*;
import com.rokid.cxr.link.utils.CxrDefs;
import com.rokid.sprite.aiapp.externalapp.auth.AuthResult;
import com.rokid.sprite.aiapp.externalapp.auth.AuthorizationHelper;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import org.json.JSONObject;

/** Android integration prototype. Does not log tokens or private home readings. */
public final class MainActivity extends Activity {
  private HealthPanel health;
  private static final String GLASSES = "party.xiaoyu.glasses.wakeprobe";
  private static final String HOME = BuildConfig.HOME_STATUS_URL;
  private TextView status, home, panoramaStatus;
  private EditText homeToken, intervalInput, durationInput;
  private ImageView panoramaImage;
  private boolean preparingTimelapse;
  private int timelapseStartGeneration;
  private RadioButton verticalSweep;
  private CheckBox rotation, panoMark, timeMark;
  private Thread panoJob;
  private int panoRun;
  private byte[] panoramaJpeg;
  private CXRLink link;
  private CameraTransfer camera;
  private GlassesOrganizer organizer;
  private GlassesRecorder recorder;
  private GlassesTimelapse timelapse;
  private TextView organizerText;
  private ImageView preview;
  private FullscreenViewfinder fullscreen;
  private boolean connected, bluetooth, pendingRecord;
  private DisplayRecording screen;
  private Button screenButton;
  private static final String SCREEN_HELP = "仅录镜片画面和眼镜麦克风，不调用摄像头。需同一 Wi-Fi 或直连网络。约每秒 2–3 帧，最长 2 分钟，离开应用自动结束。";
  private TextView screenHelp;
  private void screenStatus(String line) {
    status.setText(line);
    screenHelp.setText(line + "\n仅录镜片和眼镜麦克风，离开应用自动结束。");
  }
  private static final String START_SCREEN = "开始录屏（眼镜麦克风）";
  private boolean requestingMicrophone, sessionHasMicrophone;
  private volatile boolean fetching;
  private int connectAttempt;
  private LocalViewfinderNetwork network;
  private ViewfinderLink viewfinderLink;
  private CompanionSetup setup;
  private AlbumSync album;
  private boolean oneShotActive, preparingOneShot, sdkPhotoPending;
  private int sdkPhotoRun;
  private int shotGeneration;
  private String pendingAction;
  private AssistantTabs tabs;
  private AppUpdate appUpdate;
  private TextView albumStatus;
  private CharSequence albumBanner;
  private boolean albumActive, previewActive, hotspotVerified;
  private final android.os.Handler linkTimer = new android.os.Handler(android.os.Looper.getMainLooper());
  private int phoneBattery = -1, glassesBattery = -1;
  private boolean phoneCharging, glassesCharging;
  private final BroadcastReceiver phonePower = new BroadcastReceiver() {
    @Override public void onReceive(Context context, Intent intent) {
      int level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
      int scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
      phoneBattery = scale > 0 && level >= 0 && level <= scale ? Math.round(100f * level / scale) : -1;
      phoneCharging = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1) == BatteryManager.BATTERY_STATUS_CHARGING;
      showConnections();
    }
  };
  private final Runnable refreshHotspot = new Runnable() {
    public void run() {
      if (connected && bluetooth && link != null) link.getGlassDeviceInfo();
      if (connected && bluetooth && viewfinderLink != null && setup != null && setup.supportsAutoJoin())
        viewfinderLink.refreshHotspot();
      linkTimer.postDelayed(this, 15000);
    }
  };
  private void showConnections() {
    boolean open = network != null && network.credentials() != null;
    if (!open || !connected || !bluetooth) hotspotVerified = false;
    if (!connected || !bluetooth) glassesBattery = -1;
    tabs.connectionState(connected && bluetooth, open, hotspotVerified,
        phoneBattery, phoneCharging, glassesBattery, glassesCharging);
  }
  private LinearLayout timelapseControls, panoramaControls;
  private String audioRequest = "";
  private String deviceName = "";
  private final IGlassAppCbk appCallback =
      new IGlassAppCbk() {
        public void onInstallAppResult(boolean ok) {}

        public void onUnInstallAppResult(boolean ok) {}

        public void onOpenAppResult(boolean ok) {
          if (!ok) ui(() -> status.setText("未能打开眼镜配套"));
        }

        public void onStopAppResult(boolean ok) {}

        public void onGlassAppResume(boolean ok) {}

        public void onQueryAppResult(boolean ok) {}
      };

  private void ui(Runnable r) {
    runOnUiThread(r);
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    getWindow().setStatusBarColor(Color.rgb(245, 248, 245));
    getWindow()
        .getDecorView()
        .setSystemUiVisibility(
            getWindow().getDecorView().getSystemUiVisibility()
                | android.view.View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR);
    status = new TextView(this);
    status.setText("未连接眼镜");
    tabs = new AssistantTabs(this, status);
    appUpdate = new AppUpdate(this, tabs);
    LinearLayout box = tabs.page(AssistantTabs.Page.DEVICE);
    tabs.action(box, "连接并设置眼镜", this::authorize, true);
    tabs.heading(box, "无路由器直连");
    TextView hotspotInfo = new TextView(this);

    addButton(box, "创建手机直连网络（无路由器）", () -> network.start());
    box.addView(hotspotInfo);
    Button copyPassword = tabs.action(box, "复制热点密码", this::copyHotspotPassword, false);
    copyPassword.setVisibility(android.view.View.GONE);
    network =
        new LocalViewfinderNetwork(
            this,
            message -> {
              hotspotInfo.setText(message);
              showConnections();
              copyPassword.setVisibility(
                  network.credentials() != null
                      ? android.view.View.VISIBLE
                      : android.view.View.GONE);
              if (network.credentials() == null && viewfinderLink != null)
                viewfinderLink.releaseNetwork();
            });
    viewfinderLink =
        new ViewfinderLink(
            network,
            new ViewfinderLink.Host() {
              public boolean send(String command) {
                return sendCommand(command);
              }

              public void status(String message) {
                showViewfinderStatus(message);
              }

              public void connecting(boolean active) {
                status.setKeepScreenOn(active);
              }

              public void hotspotVerified(boolean verified) {
                hotspotVerified = verified;
                showConnections();
              }

              public void startTransfer(ViewfinderLink.Operation operation) {
                if (operation == ViewfinderLink.Operation.ALBUM)
                  album.start(getPreferences(0).getBoolean("album_original", false));
                else if (operation == ViewfinderLink.Operation.SCREENSHOT) {
                  if (ready()) captureDisplay(false);
                } else camera.start();
              }
            });
    addButton(
        box,
        "关闭手机直连网络",
        () -> {
          cancelShotPreparation();
          if (camera != null) camera.stop();
          keepPreviewAwake(false);
          viewfinderLink.cancel();
          viewfinderLink.releaseNetwork();
          network.stop();
        });
    TextView connectionHelp = new TextView(this);
    connectionHelp.setText("在 Rokid AI 配对后，到「拍摄」点「开启眼镜取景器」。配套 0.71 可在连接时唤醒眼镜并自动加入手机热点。");
    connectionHelp.setPadding(0, tabs.dp(12), 0, 0);
    box.addView(connectionHelp);
    box = tabs.page(AssistantTabs.Page.CAMERA);
    preview = new ImageView(this);
    preview.setAdjustViewBounds(true);
    preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
    preview.setBackgroundColor(Color.BLACK);
    box.addView(preview, new LinearLayout.LayoutParams(-1, tabs.dp(170)));
    preview.setContentDescription("全屏查看眼镜取景");
    preview.setOnClickListener(v -> openFullscreen());
    addButton(box, "开启眼镜取景器", this::startViewfinder);
    addButton(box, "全屏取景", this::openFullscreen);
    addButton(
        box,
        "拍照并同步原片",
        () -> {
          if (ready()) camera.shutter();
        });
    addButton(
        box,
        "停止取景",
        () -> {
          cancelShotPreparation();
          if (viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)) viewfinderLink.cancel();
          camera.stop();
          keepPreviewAwake(false);
          status.setText("已停止取景");
        });
    tabs.heading(box, "快捷拍照");
    addButton(box, "官方蓝牙拍照（存手机）", this::bluetoothPhoto);
    addButton(box, "一键拍照（仅存眼镜）", this::takePhoto);
    addButton(box, "一键拍照并回传原片", this::captureAndTransfer);
    box = tabs.page(AssistantTabs.Page.ALBUM);
    TextView albumHelp = new TextView(this);
    albumHelp.setText("导入还未同步的照片和视频。中断后再次同步，会从上次的进度继续。");
    box.addView(albumHelp);
    albumStatus = new TextView(this);
    albumStatus.setVisibility(android.view.View.GONE);
    CheckBox originalMedia = new CheckBox(this);
    originalMedia.setText("新同步的照片保留拍摄位置（需眼镜授权）");
    originalMedia.setChecked(getPreferences(0).getBoolean("album_original", false));
    originalMedia.setOnCheckedChangeListener(
        (v, checked) -> getPreferences(0).edit().putBoolean("album_original", checked).apply());

    album =
        new AlbumSync(
            this,
            new AlbumSync.Host() {
              public String address() throws Exception {
                return network.address();
              }

              public boolean send(String message) {
                return sendCommand(message);
              }

              public void active(boolean active) {
                ui(
                    () -> {
                      albumActive = active;
                      if (active) albumBanner = status.getText();
                      originalMedia.setEnabled(!active);
                      tabs.setKeepScreenOn(albumActive || previewActive);
                    });
              }

              public void status(String message) {
                ui(
                    () -> {
                      // A different operation may have taken over the shared banner.
                      if (status.getText() == albumBanner) {
                        status.setText(message);
                        albumBanner = status.getText();
                      }
                      albumStatus.setText(message);
                      albumStatus.setVisibility(android.view.View.VISIBLE);
                    });
              }
            });
    tabs.action(box, "同步相册", this::requestAlbumSync, true);
    box.addView(albumStatus);
    addButton(box, "暂停相册同步", () -> {
      if ("album".equals(pendingAction)) pendingAction = null;
      if (viewfinderLink.pendingFor(ViewfinderLink.Operation.ALBUM)) {
        viewfinderLink.cancel();
        status.setText("已暂停相册同步");
      }
      album.pause();
    });
    box.addView(originalMedia);
    tabs.heading(box, "眼镜截图");
    TextView screenshotHelp = new TextView(this);
    screenshotHelp.setText("只保存镜片上显示的内容，不调用摄像头。截图以 PNG 格式存入手机相册。");
    box.addView(screenshotHelp);
    addButton(box, "眼镜截图并保存", () -> {
      if (ready() && !viewfinderLink.pendingFor(ViewfinderLink.Operation.SCREENSHOT))
        captureDisplay(true);
    });
    addButton(box, "设置眼镜截图权限", this::openScreenshotSettings);
    tabs.heading(box, "眼镜录屏");
    screenHelp = new TextView(this);
    screenHelp.setMinLines(2);
    screenHelp.setText(SCREEN_HELP);
    box.addView(screenHelp);
    screenButton = tabs.action(box, START_SCREEN, this::toggleScreen, true);
    LinearLayout createPage = tabs.page(AssistantTabs.Page.CREATE);
    timelapseControls = tabs.disclosure(createPage, "延时摄影", "timelapse_open", state);
    box = timelapseControls;
    intervalInput = new EditText(this);
    intervalInput.setSingleLine(true);
    intervalInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    intervalInput.setHint("拍摄间隔（秒，最少 3）");
    intervalInput.setText("5");
    box.addView(intervalInput);
    durationInput = new EditText(this);
    durationInput.setSingleLine(true);
    durationInput.setInputType(InputType.TYPE_CLASS_NUMBER);
    durationInput.setHint("总时长（秒）");
    durationInput.setText("30");
    box.addView(durationInput);
    addButton(
        box,
        "开始眼镜延时摄影",
        () -> {
          if (!ready()) return;
          try {
            int interval = Integer.parseInt(intervalInput.getText().toString()),
                duration = Integer.parseInt(durationInput.getText().toString());
            if (interval < 3 || interval > 3600 || duration < interval || duration > 86400) {
              status.setText("间隔需为 3–3600 秒，总时长需至少一个间隔且不超过 24 小时");
              return;
            }
            if (startViewfinder())
              waitForCameraAndStart(interval, duration, 0, ++timelapseStartGeneration);
          } catch (Exception e) {
            status.setText("请输入有效的拍摄间隔和时长");
          }
        });
    timeMark = new CheckBox(this);
    timeMark.setText("延时视频添加眼镜水印");
    timeMark.setChecked(getPreferences(0).getBoolean("time_mark", true));
    timeMark.setOnCheckedChangeListener(
        (v, on) -> getPreferences(0).edit().putBoolean("time_mark", on).apply());
    box.addView(timeMark);
    addButton(box, "查看上次拍摄统计", () -> status.setText(timelapse.lastSummary()));
    addButton(box, "预览最近延时视频", () -> timelapse.open(false));
    addButton(box, "分享最近延时视频", () -> timelapse.open(true));
    addButton(
        box,
        "清理本次已成片的眼镜原片",
        () -> {
          if (ready()) timelapse.confirmCleanup();
        });
    addButton(
        box,
        "结束拍摄或导入并生成视频",
        () -> {
          ++timelapseStartGeneration;
          if (timelapse != null && timelapse.isActive()) timelapse.stop();
          else if (preparingTimelapse) {
            viewfinderLink.cancel();
            camera.stop();
            status.setText("已取消延时摄影");
          }
          preparingTimelapse = false;
        });
    panoramaControls = tabs.disclosure(createPage, "视频全景", "panorama_open", state);
    box = panoramaControls;
    RadioGroup sweep = new RadioGroup(this);
    sweep.setOrientation(RadioGroup.HORIZONTAL);
    RadioButton horizontal = new RadioButton(this);
    horizontal.setText("左右横扫");
    verticalSweep = new RadioButton(this);
    verticalSweep.setText("从下往上");
    sweep.addView(horizontal);
    sweep.addView(verticalSweep);
    box.addView(sweep);
    boolean vertical = getPreferences(MODE_PRIVATE).getBoolean("pano_vertical", false);
    (vertical ? verticalSweep : horizontal).setChecked(true);
    TextView sweepHelp = new TextView(this);
    String up = "站在原地，从底部慢慢抬头扫到顶部。起止各停一秒，不用扫回来。";
    String across = "站在原地，向左或向右缓慢横扫。起止各停一秒。";
    sweepHelp.setText(vertical ? up : across);
    sweepHelp.setTextSize(14);
    box.addView(sweepHelp);
    sweep.setOnCheckedChangeListener((group, id) -> {
      boolean on = id == verticalSweep.getId();
      getPreferences(MODE_PRIVATE).edit().putBoolean("pano_vertical", on).apply();
      sweepHelp.setText(on ? up : across);
    });
    rotation = new CheckBox(this);
    rotation.setText("眼镜原片向左旋转 90°（画面横躺时开启）");
    rotation.setChecked(getPreferences(MODE_PRIVATE).getBoolean("pano_rotate", false));
    rotation.setOnCheckedChangeListener(
        (b, on) -> getPreferences(MODE_PRIVATE).edit().putBoolean("pano_rotate", on).commit());
    box.addView(rotation);
    addButton(
        box,
        "选择视频并生成全景",
        () -> {
          Intent pick = new Intent(Intent.ACTION_OPEN_DOCUMENT);
          pick.setType("video/*");
          pick.addCategory(Intent.CATEGORY_OPENABLE);
          startActivityForResult(pick, 713);
        });
    panoramaStatus = new TextView(this);
    panoramaStatus.setText("按拍摄方向选好模式，再选择视频，合成一张全景照片。");
    panoramaStatus.setTextSize(14);
    box.addView(panoramaStatus);
    panoramaImage = new ImageView(this);
    panoramaImage.setAdjustViewBounds(true);
    panoramaImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
    box.addView(panoramaImage, new LinearLayout.LayoutParams(-1, tabs.dp(150)));
    panoramaImage.setVisibility(android.view.View.GONE);
    panoMark = new CheckBox(this);
    panoMark.setText("全景添加眼镜水印");
    panoMark.setChecked(getPreferences(0).getBoolean("pano_mark", false));
    panoMark.setOnCheckedChangeListener(
        (v, on) -> getPreferences(0).edit().putBoolean("pano_mark", on).apply());
    box.addView(panoMark);
    addButton(
        box,
        "取消全景处理",
        () -> {
          if (panoJob != null) {
            cancelPanorama();
            panoramaStatus.setText("已取消");
          }
        });
    addButton(
        box,
        "保存全景到手机相册",
        () -> {
          if (panoramaJpeg != null)
            panoramaStatus.setText(
                savePanorama(
                        this,
                        panoMark.isChecked()
                            ? PanoramaExport.watermark(panoramaJpeg)
                            : panoramaJpeg)
                    ? "全景已保存到手机相册"
                    : "保存失败，请重试");
        });
    box = createPage;
    for (int i = 0; i < CameraLab.MODES.length; i++) {
      final int index = i;
      addButton(
          box,
          CameraLab.MODES[i],
          () -> startActivity(new Intent(this, CameraLab.class).putExtra("mode", index)));
    }
    box = tabs.page(AssistantTabs.Page.AUDIO);
    for (String mode : new String[] {"本地练唱", "眼镜对讲机"})
      addButton(
          box,
          mode,
          () -> startActivity(new Intent(this, AudioStudio.class).putExtra("mode", mode)));
    tabs.heading(box, "眼镜录音");
    addButton(
        box,
        "开始眼镜录音",
        () -> {
          if (ready()) {
            if (sessionHasMicrophone) {
              recorder.start(link);
            } else {
              pendingRecord = true;
              authorize(true);
            }
          }
        });
    addButton(box, "停止并保存录音", () -> recorder.stop());
    addButton(box, "播放最近录音", () -> recorder.play());
    addButton(box, "分享最近录音", () -> recorder.share());
    tabs.heading(box, "蓝牙音频");
    addButton(box, "蓝牙音频输出", this::chooseAudioRoute);
    addButton(box, "查看眼镜连接的音频设备", () -> audioCommand("AUDIO_BT_INFO"));
    addButton(box, "暂停眼镜当前音频", () -> audioCommand("AUDIO_BT_PAUSE"));
    addButton(box, "打开眼镜蓝牙设置", () -> audioCommand("AUDIO_BLUETOOTH_SETTINGS"));
    box = tabs.page(AssistantTabs.Page.LIFE);
    health = new HealthPanel(this,tabs,box,new HealthPanel.Host(){
      public boolean open(){ if(!ready())return false;openGlasses();return true; }
      public boolean send(String cmd){ return sendCommand(cmd); }
    });
    tabs.heading(box, "便签与日程");
    organizerText = new TextView(this);
    organizerText.setText("刷新后显示已同步至眼镜的便签和日程。");
    organizerText.setTextSize(15);
    box.addView(organizerText);
    addButton(
        box,
        "刷新便签和日程",
        () -> {
          if (ready()) {
            openGlasses();
            new android.os.Handler(getMainLooper())
                .postDelayed(
                    () -> {
                      if (ready()) organizer.start();
                    },
                    1200);
          }
        });
    addButton(box, "浏览、编辑系统日程", () -> openCalendar(false));
    addButton(box, "新增系统日程", () -> openCalendar(true));
    addButton(
        box,
        "在日程小组件显示系统日历",
        () -> {
          if (checkSelfPermission(android.Manifest.permission.READ_CALENDAR) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[] {android.Manifest.permission.READ_CALENDAR}, 87);
          else OrganizerWidget.updateAll(this);
        });
    tabs.heading(box, "Home Assistant");
    home = new TextView(this);
    home.setText("输入家居服务令牌后刷新；令牌将加密保存在手机上。");
    home.setTextSize(15);
    box.addView(home);
    homeToken = new EditText(this);
    homeToken.setHint("家居服务令牌");
    homeToken.setSingleLine();
    homeToken.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
    try {
      homeToken.setText(SecureHomeToken.load(this));
    } catch (Exception ignored) {
      home.setText("已保存的家居令牌无法读取，请重新输入");
    }
    box.addView(homeToken);
    addButton(
        box,
        "同步 Home Assistant 数据",
        () -> {
          if (ready()) {
            openGlasses();
            refreshHome();
          }
        });
    addButton(
        box,
        "查看眼镜当前数据",
        () -> {
          if (ready()) {
            openGlasses();
            new android.os.Handler(getMainLooper())
                .postDelayed(() -> sendCommand("PREVIEW_START"), 1200);
            home.setText("正在读取眼镜当前画面…");
          }
        });
    setContentView(tabs);
    tabs.restore(state);
    camera =
        new CameraTransfer(
            new CameraTransfer.Host() {
              public String address() throws Exception {
                return network.address();
              }

              public boolean send(String command) {
                return sendCommand(command);
              }

              public void status(String text) {
                ui(() -> showViewfinderStatus(text));
              }

              public void frame(Bitmap bitmap) {
                ui(
                    () -> {
                      if (camera.isPreviewReady() && !oneShotActive) {
                        keepPreviewAwake(true);
                        preview.setImageBitmap(bitmap);
                        if (fullscreen != null) fullscreen.frame(bitmap);
                      }
                    });
              }

              public boolean save(byte[] jpeg) {
                return savePhoto(jpeg);
              }

              public void cursor(String device, long value) {
                getPreferences(MODE_PRIVATE)
                    .edit()
                    .putLong("album_cursor." + device, value)
                    .apply();
              }

              public boolean saveScreenshot(byte[] png) {
                return savePhotoData(png, true);
              }
            });
    camera.albumCursor = getPreferences(MODE_PRIVATE).getLong("album_cursor", 0);
    timelapse =
        new GlassesTimelapse(
            this,
            camera,
            new GlassesTimelapse.Host() {
              public void status(String text) {
                ui(
                    () -> {
                      status.setText(text);
                      if (timelapse != null && timelapse.isActive())
                        getWindow()
                            .addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                      else
                        getWindow()
                            .clearFlags(
                                android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                    });
              }

              public boolean send(String command) {
                return sendCommand(command);
              }
            });
    recorder = new GlassesRecorder(this, text -> ui(() -> status.setText(text)));
    organizer =
        new GlassesOrganizer(
            new GlassesOrganizer.Host() {
              public boolean send(String text) {
                return sendCommand(text);
              }

              public void show(String text) {
                ui(
                    () -> {
                      organizerText.setText(text);
                      OrganizerWidget.store(MainActivity.this, text);
                    });
              }
            });
    if (state == null) receiveAction(getIntent());
    else pendingAction = state.getString("pending_camera_action");
    if (android.os.Build.VERSION.SDK_INT == 28
        && checkSelfPermission(android.Manifest.permission.WRITE_EXTERNAL_STORAGE) != android.content.pm.PackageManager.PERMISSION_GRANTED)
      requestPermissions(new String[] {android.Manifest.permission.WRITE_EXTERNAL_STORAGE}, 88);
    android.content.SharedPreferences auth = getPreferences(0);
    if (getSharedPreferences("home-token", 0).contains("rokid")) {
      auth.edit().putBoolean("rokid_authorized", true).apply();
      getSharedPreferences("home-token", 0).edit().remove("rokid").apply();
    }
    if (auth.getBoolean("rokid_authorized", false)) authorize();
  }

  private void copyHotspotPassword() {
    LocalViewfinderNetwork.Credentials c = network.credentials();
    if (c == null) return;
    android.content.ClipData clip = android.content.ClipData.newPlainText("直连热点密码", c.password);
    android.os.PersistableBundle extras = new android.os.PersistableBundle();
    extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
    clip.getDescription().setExtras(extras);
    getSystemService(android.content.ClipboardManager.class).setPrimaryClip(clip);
    if (android.os.Build.VERSION.SDK_INT < 33)
      Toast.makeText(this, "热点密码已复制", Toast.LENGTH_SHORT).show();
  }

  private boolean startViewfinder() {
    if (!ready()) return false;
    if (oneShotActive || (timelapse != null && timelapse.isActive())) {
      status.setText("请等待当前拍摄完成");
      return false;
    }
    if (camera.isRunning() || viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)) return true;
    if (viewfinderLink.pendingFor(ViewfinderLink.Operation.ALBUM)
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.SCREENSHOT)) {
      status.setText("正在为相册或截图联网，请稍后再试");
      return false;
    }
    prepareCamera();
    return true;
  }

  private void prepareCamera() {
    preview.setImageDrawable(null);
    openGlasses();
    if (setup.supportsAutoJoin()) viewfinderLink.start(ViewfinderLink.Operation.CAMERA);
    else camera.start();
  }

  private void openFullscreen() {
    if (fullscreen != null || !startViewfinder()) return;
    int orientation = getRequestedOrientation();
    FullscreenViewfinder dialog = new FullscreenViewfinder(this, () -> {
      if (ready() && camera.isPreviewReady()) camera.shutter();
      else showViewfinderStatus("取景尚未就绪，请等待实时画面或退出重试");
    });
    fullscreen = dialog;
    dialog.setOnDismissListener(ignored -> {
      if (fullscreen != dialog) return;
      fullscreen = null;
      if (!isFinishing() && !isDestroyed()) setRequestedOrientation(orientation);
    });
    setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR);
    dialog.show();
    dialog.status(status.getText().toString());
    if (camera.isPreviewReady() && preview.getDrawable() instanceof android.graphics.drawable.BitmapDrawable)
      dialog.frame(((android.graphics.drawable.BitmapDrawable) preview.getDrawable()).getBitmap());
  }

  private void showViewfinderStatus(String text) {
    status.setText(text);
    if (fullscreen != null) fullscreen.status(text);
  }

  private void keepPreviewAwake(boolean active) {
    if (previewActive == active) return;
    previewActive = active;
    tabs.setKeepScreenOn(active || albumActive);
  }

  private void addButton(LinearLayout box, String label, Runnable action) {
    tabs.action(box, label, action, false);
  }

  private void waitForCameraAndStart(int interval, int duration, int attempts, int generation) {
    if (generation != timelapseStartGeneration) return;
    preparingTimelapse = false;
    if (camera != null && camera.isPreviewReady()) {
      if (timelapse != null) timelapse.start(interval, duration, timeMark.isChecked());
      return;
    }
    boolean connecting = viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA);
    if (!connecting && !camera.isRunning()) return;
    if (!connecting && attempts >= 60) {
      camera.stop();
      status.setText("眼镜相机启动超时，请确认眼镜端授权后重试");
      return;
    }
    preparingTimelapse = true;
    linkTimer.postDelayed(
        () -> waitForCameraAndStart(interval, duration, connecting ? 0 : attempts + 1, generation), 500);
  }

  private void cancelPanorama() {
    panoRun++;
    if (panoJob != null) {
      panoJob.interrupt();
      panoJob = null;
    }
  }

  private void processPanorama(Uri uri) {
    cancelPanorama();
    int run = panoRun;
    boolean rotate = rotation.isChecked();
    boolean vertical = verticalSweep.isChecked();
    panoramaJpeg = null;
    panoramaImage.setImageDrawable(null);
    panoramaImage.setVisibility(android.view.View.GONE);
    panoramaStatus.setText("正在读取视频并分析画面…");
    panoJob =
        new Thread(
            () -> {
              try {
                VideoPanorama.Result result;
                try {
                  result =
                      VideoPanorama.make(
                          this,
                          uri,
                          rotate,
                          vertical,
                          text ->
                              ui(
                                  () -> {
                                    if (run == panoRun) panoramaStatus.setText(text);
                                  }));
                } catch (InterruptedException e) {
                  throw e;
                } catch (Exception e) {
                  if (Thread.currentThread().isInterrupted()) return;
                  result = PanoramaExport.bestFrame(this, uri, rotate, vertical);
                }
                final VideoPanorama.Result done = result;
                ui(
                    () -> {
                      if (run != panoRun) return;
                      panoJob = null;
                      panoramaJpeg = done.jpeg;
                      panoramaImage.getLayoutParams().height = tabs.dp(vertical ? 340 : 150);
                      panoramaImage.setVisibility(android.view.View.VISIBLE);
                      panoramaImage.setImageBitmap(
                          BitmapFactory.decodeByteArray(done.jpeg, 0, done.jpeg.length));
                      panoramaStatus.setText(
                          (done.frames == 1 ? "未能拼接，仅选出清晰单帧"
                              : (vertical ? "竖向全景" : "横向全景") + "已合成 · " + done.frames + " 帧")
                              + " · "
                              + done.width
                              + " × "
                              + done.height
                              + done.timeSummary());
                    });
              } catch (Exception e) {
                ui(
                    () -> {
                      if (run == panoRun) {
                        panoJob = null;
                        panoramaStatus.setText("无法从这段视频生成全景");
                      }
                    });
              }
            },
            "leqi-video-panorama");
    panoJob.start();
  }

  private void authorize() {
    authorize(getPreferences(0).getBoolean("rokid_mic_scope",false));
  }

  private void authorize(boolean microphone) {
    if (screen != null) { status.setText("请先结束录屏"); return; }
    if (!AuthorizationHelper.INSTANCE.isRequiredRokidAppInstalled(this)) {
      pendingRecord = false;
      status.setText("请先安装 Rokid AI");
      return;
    }
    com.rokid.sprite.aiapp.externalapp.auth.GlassPermission[] requested =
        microphone
            ? new com.rokid.sprite.aiapp.externalapp.auth.GlassPermission[] {
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.CAMERA,
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.MICROPHONE,
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.MEDIA,
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.DEVICE_MANAGE
            }
            : new com.rokid.sprite.aiapp.externalapp.auth.GlassPermission[] {
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.CAMERA,
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.MEDIA,
              com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.DEVICE_MANAGE
            };
    requestingMicrophone = microphone;
    android.util.Pair<Integer, Intent> immediate =
        AuthorizationHelper.INSTANCE.requestAuthorization(this, requested, 712);
    if (immediate != null) onActivityResult(712, immediate.first, immediate.second);
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode == HealthPanel.SCAN) {
      if (resultCode == RESULT_OK && data != null) health.imported(data.getStringExtra("sample"));
      return;
    }
    if (requestCode == 713) {
      if (resultCode == RESULT_OK && data != null && data.getData() != null)
        processPanorama(data.getData());
      return;
    }
    if (requestCode != 712) return;
    AuthResult result = AuthorizationHelper.INSTANCE.parseAuthorizationResult(resultCode, data);
    if (!(result instanceof AuthResult.AuthSuccess)) {
      pendingRecord = false;
      pendingAction = null;
      getPreferences(0).edit().remove("rokid_authorized").remove("rokid_mic_scope").apply();
      sessionHasMicrophone = false;
      status.setText("授权未完成");
      return;
    }
    String token = ((AuthResult.AuthSuccess) result).getToken();
    getPreferences(0).edit().putBoolean("rokid_authorized", true)
        .putBoolean("rokid_mic_scope",requestingMicrophone).apply();
    sessionHasMicrophone = requestingMicrophone || AuthorizationHelper.INSTANCE.hasGlassPermission(
        com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.MICROPHONE);
    if (requestingMicrophone && !pendingRecord)
      screenStatus("麦克风已授权，连接完成后可点开始录屏");
    connect(token);
  }

  private void connect(String token) {
    if (setup != null) setup.close();
    final int attempt = ++connectAttempt;
    if (link != null) link.disconnect();
    connected = false;
    bluetooth = false;
    showConnections();
    link = new CXRLink(this);
    final CXRLink session = link;
    setup = newSetup(session);
    link.configCXRSession(new CxrDefs.CXRSession(CxrDefs.CXRSessionType.CUSTOMAPP, GLASSES));
    link.setCXRLinkCbk(
        new ICXRLinkCbk() {
          public void onCXRLConnected(boolean b) {
            ui(
                () -> {
                  if (attempt == connectAttempt) {
                    connected = b;
                    updateStatus();
                  }
                });
          }

          public void onGlassBtConnected(boolean b) {
            ui(
                () -> {
                  if (attempt == connectAttempt) {
                    bluetooth = b;
                    updateStatus();
                  }
                });
          }

          public void onGlassAiAssistStart() {}

          public void onGlassAiAssistStop() {}

          public void onGlassDeviceInfo(com.rokid.cxr.link.utils.GlassInfo info) {
            ui(
                () -> {
                  if (attempt != connectAttempt || info == null || !connected || !bluetooth) return;
                  glassesBattery = info.batteryLevel >= 0 && info.batteryLevel <= 100 ? info.batteryLevel : -1;
                  glassesCharging = info.ischarging;
                  showConnections();
                  if (info.deviceName != null && !info.deviceName.equals(deviceName)) {
                    deviceName = info.deviceName;
                    camera.selectDevice(
                        deviceName,
                        getPreferences(MODE_PRIVATE).getLong("album_cursor." + deviceName, 0));
                  }
                });
          }

          public void onGlassWearingStatus(boolean b) {}

          public void onGlassAiInterrupt(boolean b) {}

          public void onGlassLauncherResume() {}
        });
    link.setCXRImageCbk(
        new IImageStreamCbk() {
          public void onImageReceived(byte[] data) {
            ui(
                () -> {
                  if (session != link || !sdkPhotoPending) return;
                  sdkPhotoPending = false;
                  if (data == null || data.length == 0) {
                    status.setText("眼镜没有返回照片");
                    return;
                  }
                  new Thread(
                          () -> {
                            boolean ok = savePhoto(data);
                            ui(() -> status.setText(ok ? "蓝牙照片已保存到手机相册" : "手机保存失败"));
                          },
                          "leqi-bt-photo")
                      .start();
                });
          }

          public void onImageError(int code, String message) {
            ui(
                () -> {
                  if (session == link && sdkPhotoPending) {
                    sdkPhotoPending = false;
                    status.setText("眼镜快门失败（" + code + "）");
                  }
                });
          }
        });
    link.setCXRCustomCmdCbk(
        (key, bytes) -> {
          if (session != link || !"rk_custom_key".equals(key) || bytes == null) return;
          try {
            Caps caps = Caps.fromBytes(bytes);
            for (int i = 0; i < caps.size(); i++) {
              Caps.Value v = caps.at(i);
              if (v.type() == Caps.Value.TYPE_STRING) {
                String msg = v.getString();
                if(msg.startsWith("LEQI_HEALTH_OK:")) ui(()->health.ack(msg));
                else if ("HOME_SCREEN_ON".equals(msg))
                  ui(
                      () -> {
                        if (homeToken.length() > 0) refreshHome();
                      });
                else if (msg.startsWith("GLASSES_PREVIEW:"))
                  ui(
                      () -> {
                        if (session == link && !setup.preview(msg.substring(16)))
                          showGlassesHome(msg);
                      });
                else if (msg.contains("LEQI_SYSTEM_DATA:") || msg.contains("LEQI_SYSTEM_ERROR:"))
                  ui(() -> organizer.event(msg));
                else if (msg.startsWith("LEQI_VERSION:"))
                  ui(
                      () -> {
                        if (session == link) setup.version(msg);
                      });
                else if (msg.startsWith(party.xiaoyu.leqi.media.ViewfinderRoute.STATE))
                  ui(() -> { if (session == link) viewfinderLink.state(msg); });
                else if (msg.startsWith("MEDIA_ALBUM_ERROR:")) album.event(msg);
                else if (msg.startsWith("TIMELAPSE_")) ui(() -> timelapse.event(msg));
                else if (msg.startsWith("AUDIO_BT_")) ui(() -> audioEvent(msg));
                else if (msg.startsWith("LEQI_DISPLAY_ERROR:"))
                  ui(() -> { if (session == link && screen != null) screen.failure(msg); });
                else camera.event(msg);
              }
            }
          } catch (Exception ignored) {
          }
        });
    status.setText("正在连接眼镜…");
    if (!link.connect(token)) status.setText("连接请求未能发出");
    new android.os.Handler(getMainLooper())
        .postDelayed(
            () -> {
              if (attempt == connectAttempt && !(connected && bluetooth))
                status.setText("连接超时，请确认 Rokid AI 已连接眼镜后重试");
            },
            15000);
  }

  private CompanionSetup newSetup(CXRLink session) {
    return new CompanionSetup(
        this,
        session,
        new CompanionSetup.Host() {
          public void status(String message) {
            MainActivity.this.status.setText(message);
          }

          public boolean send(String command) {
            return sendCommand(command);
          }

          public void ready() {
            if (sessionHasMicrophone && screen == null)
              screenHelp.setText(SCREEN_HELP);
            if (pendingRecord) {
              pendingRecord = false;
              recorder.start(session);
            }
            runPendingAction();
          }
        });
  }

  private void updateStatus() {
    showConnections();
    int action = LeqiCore.linkAction(connected, bluetooth, !setup.idle(), setup.ready());
    if (action >= LeqiCore.OPEN) {
      if (action == LeqiCore.OPEN) {
        link.getGlassDeviceInfo();
        setup.begin();
      }
    } else {
      if (!setup.idle()) {
        setup.close();
        setup = newSetup(link);
      }
      cancelShotPreparation();
      if (viewfinderLink != null) viewfinderLink.cancel();
      if (screen != null) screen.stop();
      if (recorder != null) recorder.stop();
      if (timelapse != null) timelapse.disconnect();
      status.setText("等待眼镜连接…");
    }
  }

  private void toggleScreen() {
    if (screen != null) {
      screenButton.setEnabled(false);
      screen.stop();
      screenStatus("正在结束录屏…");
      return;
    }
    if (!connected || !bluetooth) {
      screenStatus("请授权并连接眼镜，然后再次点开始录屏");
      authorize(true);
      return;
    }
    if (!ready()) {screenStatus("请等待眼镜配套连接完成"); return;}
    if (!setup.supportsRecording()) {
      screenStatus("请在设备页重新连接，升级眼镜配套到 0.73");
      return;
    }
    if (recorder.isRecording() || camera.isRunning() || camera.busy() || albumActive
        || sdkPhotoPending || oneShotActive || preparingTimelapse || timelapse.isActive()
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.ALBUM)
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.SCREENSHOT)) {
      screenStatus("请先结束录音、拍摄或传输");
      return;
    }
    if (!sessionHasMicrophone) {
      screenStatus("授权眼镜麦克风后，请再次点开始录屏");
      authorize(true);
      return;
    }
    String ip;
    try {ip = network.address();}
    catch (Exception e) {screenStatus("请连接同一 Wi-Fi 或建立手机直连网络"); return;}
    screen = new DisplayRecording(this,link,ip,new DisplayRecording.Host() {
      public boolean send(String cmd) { return sendCommand(cmd); }
      public void status(String text, boolean finished) {
        ui(() -> {
          if (isDestroyed()) return;
          if (finished) {
            screen=null;
            screenButton.setEnabled(true);
            screenButton.setKeepScreenOn(false);
            screenButton.setText(START_SCREEN);
          }
          screenStatus(text);
        });
      }
    });
    screenStatus("正在连接眼镜屏幕…");
    screenButton.setKeepScreenOn(true);
    screenButton.setText("停止录屏并保存");
    screen.start();
  }

  private boolean ready() {
    if (screen != null) {status.setText("请先结束眼镜录屏"); return false;}
    if (setup != null && setup.ready() && connected && bluetooth) return true;
    status.setText("请在「设备」页连接并设置眼镜");
    return false;
  }

  private void captureDisplay(boolean allowNetworkRecovery) {
    if (oneShotActive || sdkPhotoPending || timelapse.isActive() || camera.busy()
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)
        || viewfinderLink.pendingFor(ViewfinderLink.Operation.ALBUM)) {
      status.setText("请等待当前拍摄或传输完成");
      return;
    }
    // Screenshot requests go to the background service. Opening the companion
    // here could replace the exact screen the user is trying to save.
    CXRLink session = link;
    camera.screenshot(allowNetworkRecovery && setup.supportsAutoJoin() && !camera.isRunning()
        ? () -> {
          if (isDestroyed() || isFinishing() || !hasWindowFocus() || session != link || !ready()
              || camera.busy() || camera.isRunning() || albumActive || timelapse.isActive()) return;
          viewfinderLink.start(ViewfinderLink.Operation.SCREENSHOT);
        } : null);
  }

  private void openScreenshotSettings() {
    if (!ready()) return;
    status.setText("请在眼镜上选择「打开设置」，开启「乐奇助手截图」后回到要截取的画面");
    // SETUP is handled by the companion Activity, unlike the capture command.
    CXRLink session = link;
    openGlasses();
    linkTimer.postDelayed(() -> {
      if (!isDestroyed() && !isFinishing() && session == link && hasWindowFocus()
          && !sendCommand("PHOTO_SCREENSHOT_SETUP"))
        status.setText("未能打开截图设置，请检查眼镜连接");
    }, 1200);
  }

  private void requestAlbumSync() {
    if (screen != null) {status.setText("请先结束眼镜录屏"); return;}
    if (albumActive || viewfinderLink.pendingFor(ViewfinderLink.Operation.SCREENSHOT)) return;
    if (oneShotActive || viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)) {
      status.setText("请等待拍摄完成再同步相册");
      return;
    }
    albumStatus.setVisibility(android.view.View.GONE);
    if (setup == null || !setup.ready() || !connected || !bluetooth) {
      pendingAction = "album";
      status.setText("正在连接眼镜，连接后将同步相册…");
      if (link == null || !connected || !bluetooth) authorize();
      return;
    }
    openGlasses();
    if (setup.supportsAutoJoin()) viewfinderLink.start(ViewfinderLink.Operation.ALBUM);
    else album.start(getPreferences(0).getBoolean("album_original", false));
  }

  private void openGlasses() {
    if (ready()) link.appStart(GLASSES + ".MainActivity", appCallback);
  }

  private void bluetoothPhoto() {
    if (!ready()) return;
    if (oneShotActive || sdkPhotoPending || camera.busy() || timelapse.isActive()) {
      status.setText("请等待当前拍摄完成");
      return;
    }
    if (!com.rokid.sprite.aiapp.externalapp.auth.AuthorizationHelper.INSTANCE.hasGlassPermission(
        com.rokid.sprite.aiapp.externalapp.auth.GlassPermission.CAMERA)) {
      pendingAction = "sdk-photo";
      authorize();
      return;
    }
    sdkPhotoPending = true;
    int run = ++sdkPhotoRun;
    if (!link.takePhoto(1024, 768, 80)) {
      sdkPhotoPending = false;
      status.setText("官方快门请求未发出");
      return;
    }
    status.setText("正在通过蓝牙接收照片…");
    new android.os.Handler(getMainLooper())
        .postDelayed(
            () -> {
              if (run == sdkPhotoRun && sdkPhotoPending) {
                sdkPhotoPending = false;
                status.setText("未收到蓝牙照片");
              }
            },
            15000);
  }

  private void captureAndTransfer() {
    oneShot(true);
  }

  private void takePhoto() {
    oneShot(false);
  }

  private void oneShot(boolean transfer) {
    if (!ready()) return;
    if (oneShotActive || sdkPhotoPending || camera.busy() || preparingTimelapse
        || timelapse.isActive() || albumActive || viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)) {
      status.setText("请等待当前拍摄或传输完成");
      return;
    }
    boolean temporary = !camera.isRunning();
    // Use the same wake + verified route as the viewfinder, including hotspot fallback.
    if (temporary && !startViewfinder()) return;
    oneShotActive = preparingOneShot = true;
    awaitOneShot(++shotGeneration, transfer, temporary, 0, false);
  }

  private void cancelShotPreparation() {
    if (!preparingOneShot) return;
    ++shotGeneration;
    preparingOneShot = oneShotActive = false;
  }

  private void awaitOneShot(int run, boolean transfer, boolean temporary, long deadline,
      boolean retried) {
    if (run != shotGeneration || !preparingOneShot) return;
    if (viewfinderLink.pendingFor(ViewfinderLink.Operation.CAMERA)) {
      // The network step has its own timeout. Don't charge it to the first-frame budget.
      linkTimer.postDelayed(() -> awaitOneShot(run, transfer, temporary, 0, retried), 120);
      return;
    }
    if (!camera.isPreviewReady()) {
      if (temporary && camera.closedDuringStartup() && connected && bluetooth) {
        camera.stop();
        if (!retried) {
          status.setText("眼镜刚唤醒，正在重新连接相机…");
          linkTimer.postDelayed(() -> {
            if (run != shotGeneration || !preparingOneShot) return;
            prepareCamera();
            awaitOneShot(run, transfer, true, 0, true);
          }, 600);
          return;
        }
        status.setText("眼镜相机启动中断，请点亮眼镜再拍照");
      }
      if (!camera.isRunning()) {
        // Keep the specific network, permission or cancellation message.
        cancelShotPreparation();
        return;
      }
      long now = android.os.SystemClock.elapsedRealtime();
      long until = deadline == 0 ? now + 18000 : deadline;
      if (now >= until) {
        cancelShotPreparation();
        if (temporary) camera.stop();
        status.setText("未收到取景画面，请点亮眼镜并检查连接");
        return;
      }
      linkTimer.postDelayed(() -> awaitOneShot(run, transfer, temporary, until, retried), 120);
      return;
    }
    // Never retry after dispatch: a lost write receipt does not mean the shutter failed.
    preparingOneShot = false;
    camera.shutterForTimelapse(
        photo -> {
          if (run != shotGeneration) return;
          if (temporary) {
            camera.stop();
            keepPreviewAwake(false);
          }
          if (photo <= 0) {
            oneShotActive = false;
            status.setText("眼镜未确认写入原片");
            return;
          }
          if (!transfer) {
            oneShotActive = false;
            status.setText("原片已保存到眼镜相册");
            return;
          }
          status.setText("眼镜已保存，正在取回这张原片…");
          camera.readOriginal(
              photo,
              new CameraTransfer.PhotoCallback() {
                public void onPhoto(byte[] jpeg) {
                  boolean saved = savePhoto(jpeg);
                  ui(
                      () -> {
                        oneShotActive = false;
                        status.setText(saved ? "眼镜原片已同步到手机相册" : "原片在眼镜上，手机保存失败");
                      });
                }

                public void onError(String reason) {
                  ui(
                      () -> {
                        oneShotActive = false;
                        status.setText("原片已留在眼镜上。" + reason);
                      });
                }
              });
        });
  }

  private synchronized boolean savePhoto(byte[] data) {
    String digest = MediaFiles.digest(data);
    android.content.SharedPreferences receipts =
        getSharedPreferences("photo-receipts", MODE_PRIVATE);
    if (receipts.contains(digest)) return true;
    if (!savePhotoData(data, false)) return false;
    return receipts.edit().putBoolean(digest, true).commit();
  }

  private boolean savePhotoData(byte[] data, boolean screenshot) {
    android.net.Uri uri = null;
    try {
      ContentValues values = new ContentValues();
      values.put(
          MediaStore.Images.Media.DISPLAY_NAME,
          (screenshot ? "乐奇截图-" : "乐奇眼镜-")
              + System.currentTimeMillis()
              + (screenshot ? ".png" : ".jpg"));
      values.put(MediaStore.Images.Media.MIME_TYPE, screenshot ? "image/png" : "image/jpeg");
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/乐奇助手");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
      }
      uri = getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
      if (uri == null) throw new Exception();
      try (OutputStream out = getContentResolver().openOutputStream(uri)) {
        if (out == null) throw new Exception();
        out.write(data);
      }
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        if (getContentResolver().update(uri, done, null, null) != 1) throw new Exception();
      }
      return true;
    } catch (Exception e) {
      if (uri != null)
        try {
          getContentResolver().delete(uri, null, null);
        } catch (Exception ignored) {
        }
      ui(() -> status.setText("照片保存失败"));
      return false;
    }
  }

  static boolean savePanorama(android.content.Context context, byte[] data) {
    Uri uri = null;
    try {
      ContentValues v = new ContentValues();
      v.put(MediaStore.Images.Media.DISPLAY_NAME, "乐奇全景-" + System.currentTimeMillis() + ".jpg");
      v.put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg");
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        v.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/乐奇助手");
        v.put(MediaStore.Images.Media.IS_PENDING, 1);
      }
      uri = context.getContentResolver().insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v);
      if (uri == null) throw new Exception();
      try (OutputStream out = context.getContentResolver().openOutputStream(uri)) {
        if (out == null) throw new Exception();
        out.write(data);
      }
      if (android.os.Build.VERSION.SDK_INT >= 29) {
        ContentValues done = new ContentValues();
        done.put(MediaStore.Images.Media.IS_PENDING, 0);
        if (context.getContentResolver().update(uri, done, null, null) != 1) throw new Exception();
      }
      return true;
    } catch (Exception e) {
      if (uri != null)
        try {
          context.getContentResolver().delete(uri, null, null);
        } catch (Exception ignored) {
        }
      return false;
    }
  }

  private void showGlassesHome(String message) {
    try {
      byte[] data =
          android.util.Base64.decode(
              message.substring("GLASSES_PREVIEW:".length()), android.util.Base64.DEFAULT);
      org.json.JSONArray fields =
          new JSONObject(new String(data, StandardCharsets.UTF_8)).getJSONArray("fields");
      StringBuilder text = new StringBuilder();
      for (int i = 0; i < fields.length(); i++) {
        String v = fields.getJSONObject(i).optString("text", "");
        if (v.startsWith("家居\n") || v.contains("眼镜直连：")) text.append(v).append("\n");
      }
      if (text.length() > 0) {
        sendCommand("PREVIEW_STOP");
        ui(() -> home.setText(text.toString().trim()));
      }
    } catch (Exception ignored) {
    }
  }

  private boolean sendCommand(String command) {
    if (link == null || !connected || !bluetooth) return false;
    try {
      Caps c = new Caps();
      c.write("rk_custom_key");
      c.write(command);
      return link.sendCustomCmd("rk_custom_client", c) != null;
    } catch (Exception e) {
      return false;
    }
  }

  private static String value(JSONObject devices, String name) {
    JSONObject obj = devices.optJSONObject(name);
    String x = obj == null || obj.isNull("state") ? "" : obj.optString("state", "");
    return LeqiCore.homeAvailable(x) ? x : "--";
  }

  private void refreshHome() {
    if (!ready() || fetching) return;
    if (HOME.isEmpty()) {
      home.setText("请先在本地构建配置中设置家居服务地址");
      return;
    }
    String token = homeToken.getText().toString().trim();
    if (token.isEmpty()) {
      home.setText("请先输入家居服务令牌");
      return;
    }
    fetching = true;
    home.setText("正在读取家居数据…");
    new Thread(
            () -> {
              try {
                HttpURLConnection c = (HttpURLConnection) new URL(HOME).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                c.setRequestProperty("Authorization", "Bearer " + token);
                c.setUseCaches(false);
                int code = c.getResponseCode();
                if (code != 200) throw new Exception("家居服务返回 " + code);
                SecureHomeToken.save(this, token);
                byte[] data;
                try (java.io.InputStream in = c.getInputStream()) {
                  java.io.ByteArrayOutputStream body = new java.io.ByteArrayOutputStream();
                  byte[] buf = new byte[8192];
                  int count;
                  while ((count = in.read(buf)) != -1) {
                    if (body.size() + count > 256 * 1024) throw new java.io.IOException("家居数据过大");
                    body.write(buf, 0, count);
                  }
                  data = body.toByteArray();
                } finally {
                  c.disconnect();
                }
                JSONObject devices =
                    new JSONObject(new String(data, StandardCharsets.UTF_8))
                        .getJSONObject("devices");
                String temp = value(devices, "temperature"),
                    humidity = value(devices, "humidity"),
                    voc = value(devices, "tvoc");
                if (temp.equals("--") && humidity.equals("--") && voc.equals("--"))
                  throw new Exception("家居服务已连接，但温湿度与空气质量均无数据，请检查上游设备");
                JSONObject v = devices.optJSONObject("tvoc");
                if (v != null && !voc.equals("--")) {
                  String unit = v.optString("unit", "");
                  if (unit.equals("μg/m³") || unit.equals("µg/m³") || unit.equals("ug/m³"))
                    voc =
                        String.format(Locale.ROOT, "%.2f mg/m³", Double.parseDouble(voc) / 1000.0);
                  else voc = voc + (unit.isEmpty() ? "" : " " + unit);
                }
                JSONObject dashboard = new JSONObject();
                dashboard.put("temperature", temp);
                dashboard.put("humidity", humidity);
                dashboard.put("tvoc", voc);
                dashboard.put(
                    "updated_at",
                    new SimpleDateFormat("MM-dd HH:mm", Locale.CHINA).format(new Date()));
                JSONObject heater = devices.optJSONObject("heater");
                if (heater != null) {
                  dashboard.put("heater_state", heater.opt("state"));
                  dashboard.put("heater_current", heater.opt("current_temperature"));
                  dashboard.put("heater_target", heater.opt("temperature"));
                  dashboard.put("heater_mode", heater.opt("preset_mode"));
                }
                for (String k :
                    new String[] {
                      "living_temperature",
                      "living_humidity",
                      "washer_status",
                      "washer_run_status",
                      "washer_remaining",
                      "washer_door",
                      "washer_finished",
                      "footbath_power",
                      "footbath_temperature",
                      "cooker_status",
                      "cooker_stage",
                      "cooker_pressure_stage",
                      "cooker_remaining",
                      "cooker_total",
                      "washer_waiting"
                    }) dashboard.put(k, value(devices, k));
                Caps caps = new Caps();
                caps.write("rk_custom_key");
                caps.write("HOME_JSON:" + dashboard);
                Integer result = link.sendCustomCmd("rk_custom_client", caps);
                if (result == null) throw new Exception("家居数据发送失败，请检查眼镜连接");
                final String summary =
                    "床头 " + temp + "°C · 湿度 " + humidity + "%\n卧室 eTVOC " + voc + "\n已提交至眼镜，等待实机确认";
                ui(() -> home.setText(summary));
              } catch (Exception e) {
                ui(() -> home.setText(e.getMessage() != null ? e.getMessage() : "读取家居数据失败"));
              } finally {
                fetching = false;
              }
            })
        .start();
  }

  @Override
  protected void onStart() {
    super.onStart();
    health.foreground();
    registerReceiver(phonePower, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
    linkTimer.post(refreshHotspot);
    appUpdate.check();
  }

  @Override
  protected void onStop() {
    if (!network.waitingForPermission()) {
      cancelShotPreparation();
      ++timelapseStartGeneration;
      preparingTimelapse = false;
    }
    WatchSync.attach(health,false);
    health.stop();
    unregisterReceiver(phonePower);
    linkTimer.removeCallbacks(refreshHotspot);
    super.onStop();
    if (fullscreen != null) fullscreen.dismiss();
    if (viewfinderLink != null && !network.waitingForPermission()) viewfinderLink.cancel();
    if (screen != null) screen.stop();
    if (recorder != null) recorder.stop();
    if (timelapse != null && timelapse.isActive()) timelapse.background();
    else if (camera != null && !oneShotActive) {
      camera.stop();
      keepPreviewAwake(false);
    }
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    super.onSaveInstanceState(state);
    tabs.save(state);
    state.putString("pending_camera_action", pendingAction);
    state.putBoolean(
        "timelapse_open", timelapseControls.getVisibility() == android.view.View.VISIBLE);
    state.putBoolean(
        "panorama_open", panoramaControls.getVisibility() == android.view.View.VISIBLE);
  }

  private void receiveAction(Intent intent) {
    Uri data = intent.getData();
    if (data == null
        || !"leqiassistant".equals(data.getScheme())
        || data.getQuery() != null
        || data.getFragment() != null
        || !"".equals(data.getPath())) return;
    String host = data.getHost();
    if ("memos".equals(host) || "schedule".equals(host)) {
      tabs.select(AssistantTabs.Page.LIFE);
      organizerText.post(
          () ->
              organizerText.requestRectangleOnScreen(
                  new android.graphics.Rect(
                      0, 0, organizerText.getWidth(), organizerText.getHeight())));
      android.content.SharedPreferences p = getSharedPreferences("organizer", 0);
      organizerText.setText(p.getString(host, "请刷新便签和日程"));
    } else if ("capture".equals(host) || "photo".equals(host)) {
      tabs.select(AssistantTabs.Page.CAMERA);
      pendingAction = host;
    }
  }

  private void runPendingAction() {
    String action = pendingAction;
    pendingAction = null;
    if ("album".equals(action)) requestAlbumSync();
    if ("capture".equals(action)) takePhoto();
    if ("photo".equals(action)) captureAndTransfer();
    if ("sdk-photo".equals(action)) bluetoothPhoto();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    receiveAction(intent);
    if (setup != null && setup.ready()) runPendingAction();
  }

  @Override
  public void onRequestPermissionsResult(int r, String[] ps, int[] results) {
    super.onRequestPermissionsResult(r, ps, results);
    if(r==HealthPanel.BLE) health.permissionResult();
    if(r==HealthPanel.REQUEST) health.refresh(false);
    if (r == 87) OrganizerWidget.updateAll(this);
    if (r == 89) {
      network.permissionResult(results.length > 0 && results[0] == 0);
    }
  }

  private void openCalendar(boolean insert) {
    Intent calendar =
        Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_CALENDAR);
    try {
      if (!insert) {
        startActivity(calendar);
        return;
      }
      Intent edit =
          new Intent(Intent.ACTION_INSERT)
              .setDataAndType(
                  android.provider.CalendarContract.Events.CONTENT_URI,
                  "vnd.android.cursor.dir/event");
      android.content.pm.ResolveInfo app =
          getPackageManager()
              .resolveActivity(calendar, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
      if (app != null && app.activityInfo != null) {
        Intent preferred = new Intent(edit).setPackage(app.activityInfo.packageName);
        if (preferred.resolveActivity(getPackageManager()) != null) edit = preferred;
      }
      startActivity(edit);
    } catch (android.content.ActivityNotFoundException e) {
      try {
        Uri uri = android.provider.CalendarContract.Events.CONTENT_URI;
        if (!insert)
          uri =
              android.content.ContentUris.withAppendedId(
                  android.provider.CalendarContract.CONTENT_URI
                      .buildUpon()
                      .appendPath("time")
                      .build(),
                  System.currentTimeMillis());
        startActivity(new Intent(insert ? Intent.ACTION_INSERT : Intent.ACTION_VIEW, uri));
      } catch (android.content.ActivityNotFoundException missing) {
        status.setText("请先安装可编辑系统日程的日历应用");
      }
    }
  }

  private void chooseAudioRoute() {
    android.media.MediaRouter router =
        (android.media.MediaRouter) getSystemService(MEDIA_ROUTER_SERVICE);
    java.util.List<android.media.MediaRouter.RouteInfo> routes = new java.util.ArrayList<>();
    for (int i = 0; i < router.getRouteCount(); i++) {
      android.media.MediaRouter.RouteInfo route = router.getRouteAt(i);
      if (((route.getSupportedTypes() & android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO) != 0)
          && route.isEnabled()) routes.add(route);
    }
    String[] names = new String[routes.size() + 1];
    for (int i = 0; i < routes.size(); i++) names[i] = routes.get(i).getName().toString();
    names[routes.size()] = "系统蓝牙设置";
    new android.app.AlertDialog.Builder(this)
        .setTitle(
            "当前输出 · "
                + router
                    .getSelectedRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO)
                    .getName())
        .setItems(
            names,
            (d, i) -> {
              if (i == routes.size())
                startActivity(new Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS));
              else
                router.selectRoute(android.media.MediaRouter.ROUTE_TYPE_LIVE_AUDIO, routes.get(i));
            })
        .show();
  }

  private void audioCommand(String cmd) {
    if (!ready()) return;
    audioRequest = java.util.UUID.randomUUID().toString().replace("-", "");
    if (sendCommand(cmd + ":" + audioRequest)) status.setText("正在等待眼镜音频回应…");
    else status.setText("音频请求未发出");
  }

  private void audioEvent(String msg) {
    String[] p = msg.split(":", 3);
    if (p.length != 3 || !audioRequest.equals(p[1])) return;
    String value = p[2];
    if (p[0].equals("AUDIO_BT_SOURCES"))
      try {
        org.json.JSONArray devices =
            new org.json.JSONArray(
                new String(
                    android.util.Base64.decode(value, android.util.Base64.URL_SAFE),
                    StandardCharsets.UTF_8));
        value = devices.length() == 0 ? "没有已连接的播放设备" : devices.join("、").replace("\"", "");
      } catch (Exception e) {
        value = "无法读取设备列表";
      }
    if (!p[0].equals("AUDIO_BT_SOURCES")) {
      switch (LeqiCore.audioStatus(value)) {
        case LeqiCore.OPENED: value = "已打开眼镜蓝牙设置"; break;
        case LeqiCore.PAUSED: value = "播放已暂停"; break;
        case LeqiCore.NO_PLAYBACK: value = "眼镜没有正在播放的音频"; break;
        case LeqiCore.UNCONFIRMED: value = "已请求暂停，等待眼镜确认"; break;
        case LeqiCore.BUSY: value = "上一条暂停操作仍在处理"; break;
      }
    }
    status.setText(value);
  }

  @Override
  protected void onDestroy() {
    if(health!=null)health.close();
    cancelPanorama();
    if (album != null) album.close();
    if (viewfinderLink != null) viewfinderLink.close();
    if (network != null) network.close();
    if (setup != null) setup.close();
    if (recorder != null) recorder.close();
    if (organizer != null) organizer.close();
    if (timelapse != null) timelapse.close();
    if (camera != null) camera.stop();
    connectAttempt++;
    if (link != null) link.disconnect();
    shotGeneration++;
    super.onDestroy();
  }
}
