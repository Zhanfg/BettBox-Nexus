package com.zhanfg.adbtoolkit;

import android.app.Activity;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import com.cgutman.adblib.AdbConnection;
import com.cgutman.adblib.AdbCrypto;
import com.cgutman.adblib.AdbStream;
import com.cgutman.adblib.UsbChannel;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.Locale;

public class MainActivity extends Activity {
    private static final String ACTION_USB_PERMISSION = "com.zhanfg.adbtoolkit.USB_PERMISSION";
    private static final int ADB_PROTOCOL = 1;
    private static final int FASTBOOT_PROTOCOL = 3;

    private enum Mode { NONE, ADB, FASTBOOT }

    private final Handler main = new Handler(Looper.getMainLooper());
    private UsbManager usbManager;
    private TextView statusView;
    private TextView deviceView;
    private TextView logView;
    private EditText commandView;
    private ScrollView logScroll;
    private Mode mode = Mode.NONE;

    private AdbCrypto adbCrypto;
    private AdbConnection adbConnection;
    private AdbStream adbShell;
    private FastbootUsbClient fastbootClient;

    private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            String action = intent.getAction();
            UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
            if (ACTION_USB_PERMISSION.equals(action)) {
                if (device == null || !intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)) {
                    setStatus("USB 权限被拒绝");
                    return;
                }
                if (findInterface(device, ADB_PROTOCOL) != null) connectAdb(device);
                else if (findInterface(device, FASTBOOT_PROTOCOL) != null) connectFastboot(device);
            } else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action)) {
                closeConnections();
                setStatus("设备已断开");
                refreshDeviceSummary();
            } else if (UsbManager.ACTION_USB_DEVICE_ATTACHED.equals(action)) {
                refreshDeviceSummary();
                setStatus("检测到 USB 设备，可选择 ADB 或 Fastboot 连接");
            }
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
        adbCrypto = loadOrCreateAdbCrypto();
        setContentView(buildUi());

        IntentFilter filter = new IntentFilter();
        filter.addAction(ACTION_USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(usbReceiver, filter, Context.RECEIVER_EXPORTED);
        else registerReceiver(usbReceiver, filter);

        refreshDeviceSummary();
        setStatus("就绪。通过 OTG / 双 C 线连接目标设备。无需模块。 ");
    }

    private View buildUi() {
        int p = dp(18);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(p, dp(14), p, p);

        TextView title = new TextView(this);
        title.setText("ADBToolkit");
        title.setTextSize(30);
        title.setTypeface(null, 1);
        root.addView(title);

        TextView subtitle = new TextView(this);
        subtitle.setText("Android USB Host · No Module Alpha");
        subtitle.setTextSize(14);
        subtitle.setPadding(0, dp(2), 0, dp(16));
        root.addView(subtitle);

        statusView = new TextView(this);
        statusView.setTextSize(16);
        statusView.setPadding(dp(14), dp(12), dp(14), dp(12));
        statusView.setBackgroundColor(0xffeeeeee);
        root.addView(statusView, new LinearLayout.LayoutParams(-1, -2));

        deviceView = new TextView(this);
        deviceView.setTextSize(13);
        deviceView.setPadding(0, dp(12), 0, dp(10));
        root.addView(deviceView);

        LinearLayout connectRow = new LinearLayout(this);
        connectRow.setOrientation(LinearLayout.HORIZONTAL);
        Button adb = button("连接 ADB", v -> requestProtocol(ADB_PROTOCOL));
        Button fastboot = button("连接 Fastboot", v -> requestProtocol(FASTBOOT_PROTOCOL));
        Button refresh = button("刷新", v -> refreshDeviceSummary());
        connectRow.addView(adb, weight());
        connectRow.addView(fastboot, weight());
        connectRow.addView(refresh, weight());
        root.addView(connectRow);

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setPadding(0, dp(8), 0, dp(8));
        quickRow.addView(button("产品", v -> runFastboot("getvar:product")), weight());
        quickRow.addView(button("当前槽位", v -> runFastboot("getvar:current-slot")), weight());
        quickRow.addView(button("Bootloader", v -> runFastboot("reboot-bootloader")), weight());
        root.addView(quickRow);

        commandView = new EditText(this);
        commandView.setHint("ADB shell 命令；Fastboot 模式支持 getvar:/reboot/set_active:");
        commandView.setSingleLine(true);
        commandView.setInputType(InputType.TYPE_CLASS_TEXT);
        root.addView(commandView, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout commandRow = new LinearLayout(this);
        commandRow.setOrientation(LinearLayout.HORIZONTAL);
        commandRow.addView(button("执行", v -> executeInput()), weight());
        commandRow.addView(button("清空日志", v -> logView.setText("")), weight());
        root.addView(commandRow);

        TextView logTitle = new TextView(this);
        logTitle.setText("\n日志");
        logTitle.setTypeface(null, 1);
        root.addView(logTitle);

        logView = new TextView(this);
        logView.setTextSize(12);
        logView.setTextIsSelectable(true);
        logView.setTypeface(android.graphics.Typeface.MONOSPACE);
        logView.setPadding(dp(12), dp(10), dp(12), dp(16));
        logView.setBackgroundColor(0xfff5f5f5);

        logScroll = new ScrollView(this);
        logScroll.addView(logView, new ScrollView.LayoutParams(-1, -2));
        root.addView(logScroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        return root;
    }

    private Button button(String text, View.OnClickListener listener) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(listener);
        return b;
    }

    private LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, -2, 1f);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void requestProtocol(int protocol) {
        UsbDevice candidate = null;
        for (UsbDevice device : usbManager.getDeviceList().values()) {
            if (findInterface(device, protocol) != null) {
                candidate = device;
                break;
            }
        }
        if (candidate == null) {
            setStatus(protocol == ADB_PROTOCOL ? "未发现 ADB 设备" : "未发现 Fastboot 设备");
            return;
        }
        if (usbManager.hasPermission(candidate)) {
            if (protocol == ADB_PROTOCOL) connectAdb(candidate); else connectFastboot(candidate);
            return;
        }
        setStatus("等待 Android USB 授权…");
        Intent permissionIntent = new Intent(ACTION_USB_PERMISSION).setPackage(getPackageName());
        int flags = PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pendingIntent = PendingIntent.getBroadcast(this, candidate.getDeviceId(), permissionIntent, flags);
        usbManager.requestPermission(candidate, pendingIntent);
    }

    private UsbInterface findInterface(UsbDevice device, int protocol) {
        for (int i = 0; i < device.getInterfaceCount(); i++) {
            UsbInterface intf = device.getInterface(i);
            if (intf.getInterfaceClass() == 0xff && intf.getInterfaceSubclass() == 0x42 &&
                    intf.getInterfaceProtocol() == protocol) return intf;
        }
        return null;
    }

    private void connectAdb(UsbDevice device) {
        closeConnections();
        setStatus("正在连接 ADB；首次连接请在目标设备确认 RSA 授权…");
        new Thread(() -> {
            try {
                UsbInterface intf = findInterface(device, ADB_PROTOCOL);
                if (intf == null) throw new Exception("ADB interface disappeared");
                UsbDeviceConnection usb = usbManager.openDevice(device);
                if (usb == null || !usb.claimInterface(intf, true)) throw new Exception("无法打开/占用 ADB USB 接口");
                AdbConnection connection = AdbConnection.create(new UsbChannel(usb, intf), adbCrypto);
                connection.connect();
                connection.open("shell:exec date");
                AdbStream shell = connection.open("shell:");
                adbConnection = connection;
                adbShell = shell;
                mode = Mode.ADB;
                setStatus("ADB 已连接");
                appendLog("[ADB] connected: " + safeDeviceName(device) + "\n");
                startAdbReader(shell);
            } catch (Exception e) {
                setStatus("ADB 连接失败: " + e.getMessage());
                appendLog("[ADB ERROR] " + e + "\n");
                closeConnections();
            }
        }, "adb-connect").start();
    }

    private void startAdbReader(AdbStream shell) {
        new Thread(() -> {
            try {
                while (!shell.isClosed()) {
                    byte[] data = shell.read();
                    if (data != null && data.length > 0) appendLog(new String(data, StandardCharsets.UTF_8));
                }
            } catch (Exception e) {
                appendLog("\n[ADB stream closed] " + e.getMessage() + "\n");
            }
        }, "adb-reader").start();
    }

    private void connectFastboot(UsbDevice device) {
        closeConnections();
        setStatus("正在连接 Fastboot…");
        new Thread(() -> {
            try {
                fastbootClient = new FastbootUsbClient(usbManager, device);
                mode = Mode.FASTBOOT;
                setStatus("Fastboot 已连接");
                appendLog("[FASTBOOT] connected: " + safeDeviceName(device) + "\n");
                runFastboot("getvar:product");
            } catch (Exception e) {
                setStatus("Fastboot 连接失败: " + e.getMessage());
                appendLog("[FASTBOOT ERROR] " + e + "\n");
                closeConnections();
            }
        }, "fastboot-connect").start();
    }

    private void executeInput() {
        String cmd = commandView.getText().toString().trim();
        if (cmd.isEmpty()) return;
        commandView.setText("");
        if (mode == Mode.ADB && adbShell != null) {
            appendLog("\n$ " + cmd + "\n");
            new Thread(() -> {
                try {
                    adbShell.write((cmd + "\n").getBytes(StandardCharsets.UTF_8));
                } catch (Exception e) {
                    appendLog("[ADB ERROR] " + e.getMessage() + "\n");
                }
            }, "adb-write").start();
        } else if (mode == Mode.FASTBOOT) {
            String lower = cmd.toLowerCase(Locale.ROOT);
            if (!(lower.startsWith("getvar:") || lower.equals("reboot") || lower.equals("reboot-bootloader") ||
                    lower.equals("continue") || lower.startsWith("set_active:"))) {
                appendLog("[BLOCKED] Alpha 暂不允许 flash/erase/unlock 等写入命令。\n");
                return;
            }
            runFastboot(cmd);
        } else {
            appendLog("请先连接 ADB 或 Fastboot。\n");
        }
    }

    private void runFastboot(String command) {
        if (mode != Mode.FASTBOOT || fastbootClient == null) {
            appendLog("[FASTBOOT] 尚未连接。\n");
            return;
        }
        new Thread(() -> {
            try {
                appendLog("\n> fastboot " + command + "\n");
                String response = fastbootClient.command(command);
                appendLog((response.isEmpty() ? "OKAY" : response) + "\n");
                if (command.startsWith("reboot") || command.equals("continue")) {
                    setStatus("Fastboot 命令已发送，等待设备重启");
                }
            } catch (Exception e) {
                appendLog("[FASTBOOT ERROR] " + e.getMessage() + "\n");
            }
        }, "fastboot-command").start();
    }

    private AdbCrypto loadOrCreateAdbCrypto() {
        try {
            File privateKey = new File(getFilesDir(), "adbkey");
            File publicKey = new File(getFilesDir(), "adbkey.pub");
            AdbCrypto crypto = AdbCrypto.loadAdbKeyPair(new MyAdbBase64(), privateKey, publicKey);
            if (crypto == null) {
                crypto = AdbCrypto.generateAdbKeyPair(new MyAdbBase64());
                crypto.saveAdbKeyPair(privateKey, publicKey);
            }
            return crypto;
        } catch (Exception e) {
            appendEarly("ADB key init failed: " + e);
            return null;
        }
    }

    private void appendEarly(String message) {
        android.util.Log.e("ADBToolkit", message);
    }

    private void refreshDeviceSummary() {
        int adb = 0, fastboot = 0, other = 0;
        for (UsbDevice device : usbManager.getDeviceList().values()) {
            if (findInterface(device, ADB_PROTOCOL) != null) adb++;
            else if (findInterface(device, FASTBOOT_PROTOCOL) != null) fastboot++;
            else other++;
        }
        String summary = "USB: ADB " + adb + " · Fastboot " + fastboot + " · 其他 " + other;
        main.post(() -> deviceView.setText(summary));
    }

    private String safeDeviceName(UsbDevice device) {
        try {
            String serial = device.getSerialNumber();
            if (serial != null && !serial.isEmpty()) return serial;
        } catch (Exception ignored) { }
        return device.getDeviceName();
    }

    private void setStatus(String text) {
        main.post(() -> statusView.setText(text));
    }

    private void appendLog(String text) {
        main.post(() -> {
            logView.append(text);
            logScroll.post(() -> logScroll.fullScroll(View.FOCUS_DOWN));
        });
    }

    private synchronized void closeConnections() {
        mode = Mode.NONE;
        try { if (adbShell != null) adbShell.close(); } catch (Exception ignored) { }
        try { if (adbConnection != null) adbConnection.close(); } catch (Exception ignored) { }
        try { if (fastbootClient != null) fastbootClient.close(); } catch (Exception ignored) { }
        adbShell = null;
        adbConnection = null;
        fastbootClient = null;
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(usbReceiver); } catch (Exception ignored) { }
        closeConnections();
        super.onDestroy();
    }
}
