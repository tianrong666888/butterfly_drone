package com.butterfly.flyctrl;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.net.wifi.WifiNetworkSpecifier;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 单屏控制界面：WiFi/TCP 连接、扑翼控制、遥测面板、CSV 飞行记录。
 * 零第三方依赖：只用 android.* 框架 API + org.json（框架内置）。
 */
public class MainActivity extends Activity implements TcpClient.Listener {

    // ===== 协议常量（与固件/规格逐字一致） =====
    static final String WIFI_SSID = "ButterflyDrone";
    /** WiFi 口令，运行期由数字循环构造，值 = 12345678 */
    private static String wifiPass() {
        StringBuilder sb = new StringBuilder(8);
        for (int i = 1; i <= 8; i++) { sb.append((char) ('0' + i)); }
        return sb.toString();
    }
    static final String DRONE_IP_DEFAULT = "192.168.4.1";
    static final int DRONE_PORT_DEFAULT = 8080;

    private static final int REQ_PERMS = 1001;
    private static final String PREFS = "flyctrl";
    private static final String KEY_IP = "ip";
    private static final String KEY_PORT = "port";

    // ===== 控件 =====
    private TextView tvWifi, tvTcp, tvHz, tvAge, tvMsg;
    private EditText etIp, etPort;
    private Button btnConnect, btnWifiSettings, btnStart, btnStop;
    private TextView lblAmp, lblSpeed, lblBank;
    private SeekBar sbAmp, sbSpeed, sbBank;
    private Button btnBankCenter, btnTrimL, btnTrimC, btnTrimR;
    private Spinner spMission;
    private Button btnMissionGo, btnServoToggle;
    private LinearLayout pnlServo; // android.widget.LinearLayout
    private EditText etServoL, etServoR, etTelHz;
    private CheckBox cbRevL, cbRevR;
    private Button btnServoApply, btnRevApply, btnTelHzApply;
    private TextView tvRoll, tvPitch, tvVbat, tvRun, tvPwmL, tvPwmR;
    private TextView tvMissionName, tvVz, tvLink, tvExtra;
    private Button btnRecord, btnLogs;
    private TextView tvLog;
    private Button btnAdvanced;                 // "⚙ 高级" 开关
    private Button btnLeft, btnRight;           // 左转/右转 (按住压坡±20°, 松手回中)
    private boolean advOpen = false;
    /** 高级调参区视图: 收起时全部隐藏 (操作简化) */
    private final int[] ADV_IDS = {
            R.id.secIpPort, R.id.btnWifiSettings,
            R.id.lblAmp, R.id.sbAmp,
            R.id.secBank,
            R.id.lblTrim, R.id.btnTrimL, R.id.btnTrimC, R.id.btnTrimR,
            R.id.secMission, R.id.btnServoToggle, R.id.pnlServo
    };

    // ===== 状态 =====
    private ConnectivityManager cm;
    private WifiManager wm;
    private Network wifiNetwork;              // API29+ specifier 网络
    private ConnectivityManager.NetworkCallback specifierCallback;
    private TcpClient tcp;
    private final FlightRecorder recorder = new FlightRecorder();
    private final Handler handler = new Handler(Looper.getMainLooper());
    private SharedPreferences prefs;

    private int expectedHz = 10;
    private long lastTelWall = 0;
    private double lastVbat = 0;
    private boolean vbatBlinkOn = false;
    private final ArrayDeque<Long> telTimes = new ArrayDeque<Long>();
    private boolean pendingConnect = false;
    private long lastAmpAt, lastSpeedAt, lastBankAt;

    // 主线程上的 UI 定时器
    private final Runnable ticker = new Runnable() {
        @Override public void run() {
            updateStatusUi();
            handler.postDelayed(this, 500);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        wm = (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        tcp = new TcpClient(this);

        bindViews();
        setupListeners();

        etIp.setText(prefs.getString(KEY_IP, DRONE_IP_DEFAULT));
        etPort.setText(String.valueOf(prefs.getInt(KEY_PORT, DRONE_PORT_DEFAULT)));

        handler.postDelayed(ticker, 500);
    }

    private void bindViews() {
        tvWifi = (TextView) findViewById(R.id.tvWifi);
        tvTcp = (TextView) findViewById(R.id.tvTcp);
        tvHz = (TextView) findViewById(R.id.tvHz);
        tvAge = (TextView) findViewById(R.id.tvAge);
        tvMsg = (TextView) findViewById(R.id.tvMsg);
        etIp = (EditText) findViewById(R.id.etIp);
        etPort = (EditText) findViewById(R.id.etPort);
        btnConnect = (Button) findViewById(R.id.btnConnect);
        btnWifiSettings = (Button) findViewById(R.id.btnWifiSettings);
        btnAdvanced = (Button) findViewById(R.id.btnAdvanced);
        btnLeft = (Button) findViewById(R.id.btnLeft);
        btnRight = (Button) findViewById(R.id.btnRight);
        btnStart = (Button) findViewById(R.id.btnStart);
        btnStop = (Button) findViewById(R.id.btnStop);
        lblAmp = (TextView) findViewById(R.id.lblAmp);
        lblSpeed = (TextView) findViewById(R.id.lblSpeed);
        lblBank = (TextView) findViewById(R.id.lblBank);
        sbAmp = (SeekBar) findViewById(R.id.sbAmp);
        sbSpeed = (SeekBar) findViewById(R.id.sbSpeed);
        sbBank = (SeekBar) findViewById(R.id.sbBank);
        btnBankCenter = (Button) findViewById(R.id.btnBankCenter);
        btnTrimL = (Button) findViewById(R.id.btnTrimL);
        btnTrimC = (Button) findViewById(R.id.btnTrimC);
        btnTrimR = (Button) findViewById(R.id.btnTrimR);
        spMission = (Spinner) findViewById(R.id.spMission);
        btnMissionGo = (Button) findViewById(R.id.btnMissionGo);
        btnServoToggle = (Button) findViewById(R.id.btnServoToggle);
        pnlServo = (android.widget.LinearLayout) findViewById(R.id.pnlServo);
        etServoL = (EditText) findViewById(R.id.etServoL);
        etServoR = (EditText) findViewById(R.id.etServoR);
        etTelHz = (EditText) findViewById(R.id.etTelHz);
        cbRevL = (CheckBox) findViewById(R.id.cbRevL);
        cbRevR = (CheckBox) findViewById(R.id.cbRevR);
        btnServoApply = (Button) findViewById(R.id.btnServoApply);
        btnRevApply = (Button) findViewById(R.id.btnRevApply);
        btnTelHzApply = (Button) findViewById(R.id.btnTelHzApply);
        tvRoll = (TextView) findViewById(R.id.tvRoll);
        tvPitch = (TextView) findViewById(R.id.tvPitch);
        tvVbat = (TextView) findViewById(R.id.tvVbat);
        tvRun = (TextView) findViewById(R.id.tvRun);
        tvPwmL = (TextView) findViewById(R.id.tvPwmL);
        tvPwmR = (TextView) findViewById(R.id.tvPwmR);
        tvMissionName = (TextView) findViewById(R.id.tvMissionName);
        tvVz = (TextView) findViewById(R.id.tvVz);
        tvLink = (TextView) findViewById(R.id.tvLink);
        tvExtra = (TextView) findViewById(R.id.tvExtra);
        btnRecord = (Button) findViewById(R.id.btnRecord);
        btnLogs = (Button) findViewById(R.id.btnLogs);
        tvLog = (TextView) findViewById(R.id.tvLog);
    }

    /** 操作简化: 主屏只保留 连接/启停/速度/记录; 调参与设置收进"高级"区 */
    private void toggleAdvanced() {
        advOpen = !advOpen;
        int vis = advOpen ? View.VISIBLE : View.GONE;
        for (int id : ADV_IDS) {
            View v = findViewById(id);
            if (v != null) v.setVisibility(vis);
        }
        btnAdvanced.setText(advOpen ? "⚙ 收起" : "⚙ 高级");
    }

    private void setupListeners() {
        // 高级调参区默认收起
        for (int id : ADV_IDS) {
            View av = findViewById(id);
            if (av != null) av.setVisibility(View.GONE);
        }
        btnAdvanced.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleAdvanced(); }
        });
        // 左转/右转: 按住 = 压坡 ∓20°, 松手/滑出 = 回中 (与 trim 左-右+ 同向约定;
        // 正压坡=右倾=右转, 由 rollErr=roll-rollSetDeg 与 ROLL_STAB_GAIN 符号链确认)
        btnLeft.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getAction();
                if (a == android.view.MotionEvent.ACTION_DOWN) send("{\"c\":\"bank\",\"deg\":-20.0}");
                else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)
                    send("{\"c\":\"bank\",\"center\":1}");
                return false;
            }
        });
        btnRight.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, android.view.MotionEvent e) {
                int a = e.getAction();
                if (a == android.view.MotionEvent.ACTION_DOWN) send("{\"c\":\"bank\",\"deg\":20.0}");
                else if (a == android.view.MotionEvent.ACTION_UP || a == android.view.MotionEvent.ACTION_CANCEL)
                    send("{\"c\":\"bank\",\"center\":1}");
                return false;
            }
        });
        btnConnect.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { onConnectClicked(); }
        });
        btnWifiSettings.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
            }
        });
        btnStart.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { send("{\"c\":\"start\"}"); }
        });
        btnStop.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { send("{\"c\":\"stop\"}"); }
        });

        // 振幅 60..130（SeekBar 0..70）
        sbAmp.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                int amp = progress + 60;
                lblAmp.setText("振幅 amp: " + amp);
                if (fromUser) sendAmp(amp, false);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                sendAmp(sb.getProgress() + 60, true);
            }
        });

        // 速度 0..0.06 step 0.001（SeekBar 0..60）
        sbSpeed.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                double v = progress / 1000.0;
                lblSpeed.setText(String.format(Locale.US, "速度 speed: %.3f", v));
                if (fromUser) sendSpeed(v, false);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                sendSpeed(sb.getProgress() / 1000.0, true);
            }
        });

        // 压坡 -45..45（SeekBar 0..90）
        sbBank.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                double deg = progress - 45;
                lblBank.setText(String.format(Locale.US, "压坡 bank: %.1f°", deg));
                if (fromUser) sendBankDeg(deg, false);
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) {
                sendBankDeg(sb.getProgress() - 45, true);
            }
        });

        btnBankCenter.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                send("{\"c\":\"bank\",\"center\":1}");
                sbBank.setProgress(45);
                lblBank.setText("压坡 bank: 0.0°");
            }
        });

        btnTrimL.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { send("{\"c\":\"nudge\",\"d\":-1}"); }
        });
        btnTrimC.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { send("{\"c\":\"nudge\",\"d\":0}"); }
        });
        btnTrimR.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { send("{\"c\":\"nudge\",\"d\":1}"); }
        });

        btnMissionGo.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String mode = String.valueOf(spMission.getSelectedItem());
                send("{\"c\":\"mission\",\"mode\":\"" + mode + "\"}");
            }
        });

        btnServoToggle.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (pnlServo.getVisibility() == View.GONE) {
                    pnlServo.setVisibility(View.VISIBLE);
                    btnServoToggle.setText("舵机设置 ▴");
                } else {
                    pnlServo.setVisibility(View.GONE);
                    btnServoToggle.setText("舵机设置 ▾");
                }
            }
        });

        btnServoApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int l = clampInt(etServoL, 500, 2500, 1520);
                int r = clampInt(etServoR, 500, 2500, 1520);
                etServoL.setText(String.valueOf(l));
                etServoR.setText(String.valueOf(r));
                send(String.format(Locale.US,
                        "{\"c\":\"servo\",\"l\":%d,\"r\":%d,\"revL\":%d,\"revR\":%d}",
                        l, r, cbRevL.isChecked() ? 1 : 0, cbRevR.isChecked() ? 1 : 0));
            }
        });

        btnRevApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                send(String.format(Locale.US, "{\"c\":\"rev\",\"left\":%d,\"right\":%d}",
                        cbRevL.isChecked() ? 1 : 0, cbRevR.isChecked() ? 1 : 0));
            }
        });

        btnTelHzApply.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                int hz = clampInt(etTelHz, 5, 50, 10);
                etTelHz.setText(String.valueOf(hz));
                expectedHz = hz;
                send(String.format(Locale.US, "{\"c\":\"cfg\",\"telHz\":%d}", hz));
            }
        });

        btnRecord.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { toggleRecord(); }
        });
        btnLogs.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                startActivity(new Intent(MainActivity.this, LogListActivity.class));
            }
        });
    }

    // ================= 连接流程 =================

    private void onConnectClicked() {
        if (tcp.isConnected()) {
            tcp.disconnect();
            return;
        }
        if (!hasNeededPerms()) {
            pendingConnect = true;
            askPerms();
            return;
        }
        beginConnect();
    }

    private boolean hasNeededPerms() {
        if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(android.Manifest.permission.NEARBY_WIFI_DEVICES)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            return false;
        }
        return true;
    }

    private void askPerms() {
        List<String> perms = new ArrayList<String>();
        perms.add(android.Manifest.permission.ACCESS_FINE_LOCATION);
        if (Build.VERSION.SDK_INT >= 33) {
            perms.add(android.Manifest.permission.NEARBY_WIFI_DEVICES);
        }
        requestPermissions(perms.toArray(new String[0]), REQ_PERMS);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        if (requestCode != REQ_PERMS) return;
        boolean all = true;
        for (int r : grantResults) {
            if (r != android.content.pm.PackageManager.PERMISSION_GRANTED) all = false;
        }
        if (all && pendingConnect) {
            beginConnect();
        } else if (!all) {
            setMsg("缺少定位/Nearby 权限，无法自动连接 WiFi（仍可手动连接）");
            pendingConnect = false;
        }
        pendingConnect = false;
    }

    private void beginConnect() {
        savePrefs();
        String targetIp = etIp.getText().toString().trim();
        if (!DRONE_IP_DEFAULT.equals(targetIp)) {
            // 自定义目标 IP (模拟器 10.0.2.2 / 跨网段调试): 跳过加入 AP 热点, 直连 TCP
            setWifi("WiFi: 跳过加入 " + WIFI_SSID + "（自定义目标 " + targetIp + "）");
            startTcpConnect(null);
            return;
        }
        setTcp("TCP: 等待 WiFi ...");
        if (Build.VERSION.SDK_INT >= 29) {
            if (wifiNetwork != null) {
                startTcpConnect(wifiNetwork);
            } else if (WIFI_SSID.equals(currentSsid())) {
                // 已经通过系统设置手动连上 AP，直接走 TCP
                setWifi("WiFi: 已连接 " + WIFI_SSID + "（手动）");
                startTcpConnect(null);
            } else {
                requestWifiSpecifier();
            }
        } else {
            String ssid = currentSsid();
            if (WIFI_SSID.equals(ssid)) {
                setWifi("WiFi: 已连接 " + WIFI_SSID);
                startTcpConnect(null);
            } else if (enableLegacyWifi()) {
                setWifi("WiFi: 正在连接 " + WIFI_SSID + " ...");
                pollLegacySsid(0);
            } else {
                failManual("addNetwork/enableNetwork 失败");
            }
        }
    }

    /** API 29+：WifiNetworkSpecifier 本地连接（系统弹确认框）。 */
    private void requestWifiSpecifier() {
        try {
            WifiNetworkSpecifier specifier = new WifiNetworkSpecifier.Builder()
                    .setSsid(WIFI_SSID)
                    .setWpa2Passphrase(wifiPass())
                    .build();
            NetworkRequest request = new NetworkRequest.Builder()
                    .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                    .setNetworkSpecifier(specifier)
                    .build();
            setWifi("WiFi: 请求连接 " + WIFI_SSID + "（请在系统弹窗确认）...");
            if (specifierCallback != null) {
                try { cm.unregisterNetworkCallback(specifierCallback); } catch (Exception ignored) {}
            }
            specifierCallback = new ConnectivityManager.NetworkCallback() {
                @Override public void onAvailable(Network network) {
                    wifiNetwork = network;
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            setWifi("WiFi: 已连接 " + WIFI_SSID);
                            startTcpConnect(wifiNetwork);
                        }
                    });
                }
                @Override public void onUnavailable() {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            failManual("系统 WiFi 请求被拒绝或超时");
                        }
                    });
                }
                @Override public void onLost(Network network) {
                    if (network == wifiNetwork) wifiNetwork = null;
                }
            };
            cm.requestNetwork(request, specifierCallback);
        } catch (Exception e) {
            failManual("requestNetwork 异常: " + e.getMessage());
        }
    }

    /** API<29：旧的 WifiManager.addNetwork + enableNetwork。 */
    @SuppressWarnings("deprecation")
    private boolean enableLegacyWifi() {
        try {
            WifiConfiguration c = new WifiConfiguration();
            c.SSID = "\"" + WIFI_SSID + "\"";
            c.preSharedKey = String.valueOf((char) 34) + wifiPass() + String.valueOf((char) 34);
            c.allowedProtocols.set(WifiConfiguration.Protocol.RSN);
            c.allowedProtocols.set(WifiConfiguration.Protocol.WPA);
            c.allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.CCMP);
            c.allowedPairwiseCiphers.set(WifiConfiguration.PairwiseCipher.TKIP);
            c.allowedGroupCiphers.set(WifiConfiguration.GroupCipher.CCMP);
            c.allowedGroupCiphers.set(WifiConfiguration.GroupCipher.TKIP);
            c.status = WifiConfiguration.Status.ENABLED;
            int id = wm.addNetwork(c);
            if (id < 0) return false;
            wm.disconnect();
            boolean ok = wm.enableNetwork(id, true);
            wm.reconnect();
            return ok;
        } catch (Exception e) {
            return false;
        }
    }

    private void pollLegacySsid(final int attempt) {
        handler.postDelayed(new Runnable() {
            @Override public void run() {
                if (WIFI_SSID.equals(currentSsid())) {
                    setWifi("WiFi: 已连接 " + WIFI_SSID);
                    startTcpConnect(null);
                } else if (attempt < 40) {
                    pollLegacySsid(attempt + 1);
                } else {
                    failManual("等待 " + WIFI_SSID + " 超时（" + (attempt * 500 / 1000) + "s）");
                }
            }
        }, 500);
    }

    private void startTcpConnect(final Network net) {
        final String ip = etIp.getText().toString().trim();
        int port0 = DRONE_PORT_DEFAULT;
        try {
            port0 = Integer.parseInt(etPort.getText().toString().trim());
        } catch (NumberFormatException ignored) {
        }
        final int port = port0;
        if (ip.isEmpty()) {
            setTcp("TCP: IP 为空");
            return;
        }
        prefs.edit().putString(KEY_IP, ip).putInt(KEY_PORT, port).apply();
        setTcp("TCP: 连接中 " + ip + ":" + port + " ...");
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    tcp.connect(ip, port, net);
                } catch (final Exception e) {
                    runOnUiThread(new Runnable() {
                        @Override public void run() {
                            setTcp("TCP: 连接失败");
                            setMsg("TCP " + ip + ":" + port + " 失败: " + e.getMessage()
                                    + " —— 可先点“WiFi设置”手动连接 " + WIFI_SSID);
                        }
                    });
                }
            }
        }, "tcp-connect").start();
    }

    private void failManual(String why) {
        setWifi("WiFi: 未连接 " + WIFI_SSID);
        setTcp("TCP: 未连接");
        setMsg(why + "：请手动打开系统 WiFi 设置，连接 " + WIFI_SSID + "（密码 " + wifiPass()
                + "），再点“连接”。");
        Toast.makeText(this, "请手动连接 " + WIFI_SSID, Toast.LENGTH_LONG).show();
    }

    @SuppressWarnings("deprecation")
    private String currentSsid() {
        try {
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return "";
            String s = info.getSSID();
            if (s == null) return "";
            s = s.replace("\"", "");
            if ("<unknown ssid>".equals(s) || s.isEmpty()) return "";
            return s;
        } catch (Exception e) {
            return "";
        }
    }

    private void savePrefs() {
        String ip = etIp.getText().toString().trim();
        int port = DRONE_PORT_DEFAULT;
        try {
            port = Integer.parseInt(etPort.getText().toString().trim());
        } catch (NumberFormatException ignored) {
        }
        prefs.edit().putString(KEY_IP, ip).putInt(KEY_PORT, port).apply();
    }

    // ================= 命令发送 =================

    private void send(String line) {
        if (tcp.isConnected()) {
            tcp.send(line);
        } else {
            Toast.makeText(this, "TCP 未连接", Toast.LENGTH_SHORT).show();
        }
    }

    private void sendAmp(int amp, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastAmpAt < 100) return;
        lastAmpAt = now;
        send(String.format(Locale.US, "{\"c\":\"set\",\"amp\":%d}", amp));
    }

    private void sendSpeed(double v, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastSpeedAt < 100) return;
        lastSpeedAt = now;
        send(String.format(Locale.US, "{\"c\":\"set\",\"speed\":%.3f}", v));
    }

    private void sendBankDeg(double deg, boolean force) {
        long now = SystemClock.elapsedRealtime();
        if (!force && now - lastBankAt < 100) return;
        lastBankAt = now;
        send(String.format(Locale.US, "{\"c\":\"bank\",\"deg\":%.1f}", deg));
    }

    private int clampInt(EditText et, int min, int max, int def) {
        try {
            int v = Integer.parseInt(et.getText().toString().trim());
            return Math.max(min, Math.min(max, v));
        } catch (Exception e) {
            return def;
        }
    }

    // ================= 记录 =================

    private void toggleRecord() {
        if (!recorder.isRecording()) {
            File ext = getExternalFilesDir(null);
            File logsDir = ext != null ? new File(ext, "logs") : new File(getFilesDir(), "logs");
            try {
                File f = recorder.start(logsDir);
                btnRecord.setText("停止记录");
                tvLog.setText("记录中: logs/" + f.getName());
                Toast.makeText(this, "开始记录 " + f.getName(), Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "记录失败: " + e.getMessage(), Toast.LENGTH_LONG).show();
            }
        } else {
            File f = recorder.getCurrentFile();
            recorder.stop();
            btnRecord.setText("开始记录");
            tvLog.setText("已保存: logs/" + (f != null ? f.getName() : ""));
        }
    }

    // ================= 状态显示 =================

    private void setWifi(String s) { tvWifi.setText(s); }
    private void setTcp(String s) { tvTcp.setText(s); }
    private void setMsg(String s) { tvMsg.setText(s); }

    private void updateStatusUi() {
        // WiFi 状态
        String ssid = currentSsid();
        if (WIFI_SSID.equals(ssid)) {
            tvWifi.setText(Build.VERSION.SDK_INT >= 29 && wifiNetwork != null
                    ? "WiFi: 已连接 " + WIFI_SSID + "（本地网络）"
                    : "WiFi: 已连接 " + WIFI_SSID);
        } else if (tvWifi.getText().toString().indexOf("请求连接") < 0
                && tvWifi.getText().toString().indexOf("正在连接") < 0) {
            boolean enabled = wm != null && wm.isWifiEnabled();
            tvWifi.setText(enabled ? "WiFi: 未连接目标 AP（当前 " + (ssid.isEmpty() ? "-" : ssid) + "）"
                    : "WiFi: 已关闭");
        }

        // 最后数据距今
        if (lastTelWall > 0) {
            long age = System.currentTimeMillis() - lastTelWall;
            tvAge.setText("最后数据: " + age + " ms 前");
        } else {
            tvAge.setText("最后数据: 无");
        }

        // 实测遥测 Hz（滑动 2 秒窗口）
        long now = System.currentTimeMillis();
        while (!telTimes.isEmpty() && now - telTimes.peekFirst() > 2000) {
            telTimes.removeFirst();
        }
        double measured = telTimes.size() / 2.0;
        tvHz.setText(String.format(Locale.US, "遥测: %.1f Hz（期望 %d Hz）", measured, expectedHz));
        tvLink.setText(String.format(Locale.US, "链路: %.1f Hz", measured));

        // 电池红闪
        if (lastVbat > 0 && lastVbat < 6.4) {
            vbatBlinkOn = !vbatBlinkOn;
            tvVbat.setTextColor(vbatBlinkOn ? android.graphics.Color.RED
                    : android.graphics.Color.rgb(90, 90, 90));
        }
    }

    // ================= TcpClient.Listener（读线程回调，除 state 外自行 post） =================

    @Override
    public void onHello(final String fw, final int telHz) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                expectedHz = telHz;
                setMsg("hello: fw=" + fw + " telHz=" + telHz);
            }
        });
    }

    @Override
    public void onTelemetry(final Telemetry t) {
        recorder.onTelemetry(t); // 读线程写盘（synchronized）
        runOnUiThread(new Runnable() {
            @Override public void run() { renderTelemetry(t); }
        });
    }

    @Override
    public void onAck(final String cmd, final boolean ok) {
        runOnUiThread(new Runnable() {
            @Override public void run() { setMsg("ack " + cmd + " ok=" + (ok ? 1 : 0)); }
        });
    }

    @Override
    public void onErr(final String msg) {
        runOnUiThread(new Runnable() {
            @Override public void run() { setMsg("err: " + msg); }
        });
    }

    @Override
    public void onPong(long ms) {
        // 保活应答，不刷屏
    }

    @Override
    public void onStateChanged(boolean connected, String detail) {
        // 已由 TcpClient post 到主线程
        if (connected) {
            tvTcp.setText(detail);
            btnConnect.setText("断开");
        } else {
            tvTcp.setText("TCP: 未连接 — " + detail);
            btnConnect.setText("连接");
            if (recorder.isRecording()) {
                File f = recorder.getCurrentFile();
                recorder.stop();
                btnRecord.setText("开始记录");
                tvLog.setText("已断开，自动保存: logs/" + (f != null ? f.getName() : ""));
            }
        }
    }

    private void renderTelemetry(Telemetry t) {
        lastTelWall = System.currentTimeMillis();
        telTimes.addLast(lastTelWall);

        tvRoll.setText(String.format(Locale.US, "%.1f°", t.roll));
        tvRoll.setTextColor(Math.abs(t.roll) > 30
                ? android.graphics.Color.RED : android.graphics.Color.rgb(0, 110, 0));
        tvPitch.setText(String.format(Locale.US, "%.1f°", t.pitch));
        tvPitch.setTextColor(Math.abs(t.pitch) > 30
                ? android.graphics.Color.RED : android.graphics.Color.rgb(0, 110, 0));

        lastVbat = t.vbat;
        tvVbat.setText(String.format(Locale.US, "%.2f V", t.vbat));
        if (t.vbat > 7.0) {
            tvVbat.setTextColor(android.graphics.Color.rgb(0, 150, 0));
        } else if (t.vbat >= 6.4) {
            tvVbat.setTextColor(android.graphics.Color.rgb(255, 165, 0));
        } // <6.4 由 ticker 红闪

        tvRun.setText(t.run == 1 ? "运行" : "停止");
        tvRun.setTextColor(t.run == 1
                ? android.graphics.Color.rgb(0, 150, 0) : android.graphics.Color.DKGRAY);
        tvPwmL.setText("PWM L: " + t.l + " µs");
        tvPwmR.setText("PWM R: " + t.r + " µs");
        tvMissionName.setText("任务: " + Telemetry.missionName(t.mission));
        tvVz.setText(String.format(Locale.US, "vz: %.2f m/s", t.vz));
        tvExtra.setText(String.format(Locale.US,
                "trim %d bank %.1f | f%.2f a%.1f d%+.3f P%+.1f D%+.1f | L%d-%d R%d-%d | %.0f/%.0fHz%s%s",
                t.trim, t.bank, t.freq, t.ampd, t.diff, t.p, t.d,
                t.lmin, t.lmax, t.rmin, t.rmax, t.loophz, t.imuhz,
                t.low != 0 ? " LOW" : "", t.crit != 0 ? " CRIT" : ""));
    }

    // ================= 生命周期 =================

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(ticker);
        if (recorder.isRecording()) recorder.stop();
        if (specifierCallback != null && cm != null) {
            try { cm.unregisterNetworkCallback(specifierCallback); } catch (Exception ignored) {}
            specifierCallback = null;
        }
        tcp.disconnect();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        savePrefs();
        super.onPause();
    }
}
