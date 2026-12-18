package com.downgrader.apk;

import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.content.pm.SigningInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.widget.TextView;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.materialswitch.MaterialSwitch;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import rikka.shizuku.Shizuku;

public class MainActivity extends AppCompatActivity {

    private static final int FLAG_SIGNING = 0x08000000; // GET_SIGNING_CERTIFICATES (API 28+)

    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final StringBuilder logBuf = new StringBuilder();
    private final SimpleDateFormat timeFmt = new SimpleDateFormat("HH:mm:ss", Locale.US);

    private TextView statusBadge, tvApkName, tvApkPkg, tvInstalled, tvVerdict, tvSign, tvLog;
    private MaterialButton btnPick, btnInstall, btnRestore, btnForceStop;
    private MaterialSwitch swDowngrade, swGrant, swStopAfter;

    private File pickedApk;
    private String pickedPkg;
    private long pickedCode = -1;
    private String pickedName = null;

    private final ActivityResultLauncher<String[]> picker =
            registerForActivityResult(new ActivityResultContracts.OpenDocument(), this::onPicked);

    private final Shizuku.OnRequestPermissionResultListener permissionListener =
            (requestCode, result) -> runOnUiThread(this::refreshPermission);

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        statusBadge = findViewById(R.id.statusBadge);
        tvApkName = findViewById(R.id.tvApkName);
        tvApkPkg = findViewById(R.id.tvApkPkg);
        tvInstalled = findViewById(R.id.tvInstalled);
        tvVerdict = findViewById(R.id.tvVerdict);
        tvSign = findViewById(R.id.tvSign);
        tvLog = findViewById(R.id.tvLog);

        btnPick = findViewById(R.id.btnPick);
        btnInstall = findViewById(R.id.btnInstall);
        btnRestore = findViewById(R.id.btnRestore);
        btnForceStop = findViewById(R.id.btnForceStop);

        swDowngrade = findViewById(R.id.swDowngrade);
        swGrant = findViewById(R.id.swGrant);
        swStopAfter = findViewById(R.id.swStopAfter);

        Shizuku.addRequestPermissionResultListener(permissionListener);

        btnPick.setOnClickListener(v -> picker.launch(new String[]{"*/*"}));
        btnInstall.setOnClickListener(v -> confirmInstall());
        btnRestore.setOnClickListener(v -> confirmRestoreFactory());
        btnForceStop.setOnClickListener(v -> forceStop());

        setActionsEnabled(false);
        refreshPermission();
    }

    @Override
    protected void onDestroy() {
        Shizuku.removeRequestPermissionResultListener(permissionListener);
        io.shutdown();
        super.onDestroy();
    }

    // ---------------- 权限 ----------------

    private void refreshPermission() {
        io.execute(() -> {
            Shell.detect();
            if (Shell.getMode() == Shell.Mode.NONE) {
                try {
                    if (Shizuku.pingBinder() && Shizuku.checkSelfPermission() != 0) {
                        Shizuku.requestPermission(0);
                    }
                } catch (Throwable ignored) {
                }
            }
            runOnUiThread(() -> {
                switch (Shell.getMode()) {
                    case ROOT:
                        statusBadge.setText("权限：Root (su)");
                        break;
                    case SHIZUKU:
                        statusBadge.setText("权限：Shizuku");
                        break;
                    default:
                        statusBadge.setText("未授权：请启动 Shizuku 并授权，或授予 Root");
                }
                setActionsEnabled(pickedApk != null && Shell.isReady());
            });
        });
    }

    private void setActionsEnabled(boolean on) {
        btnInstall.setEnabled(on);
        btnRestore.setEnabled(on && pickedPkg != null);
        btnForceStop.setEnabled(on && pickedPkg != null);
    }

    // ---------------- 选择 APK ----------------

    private void onPicked(Uri uri) {
        if (uri == null) return;
        log("已选择文件，正在读取 APK 信息…");
        io.execute(() -> {
            String err = null;
            try {
                File dst = new File(getCacheDir(), "incoming.apk");
                try (InputStream in = getContentResolver().openInputStream(uri);
                     OutputStream out = new FileOutputStream(dst)) {
                    if (in == null) throw new IllegalStateException("无法打开所选文件");
                    byte[] buf = new byte[64 * 1024];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                }
                pickedApk = dst;
            } catch (Exception e) {
                err = e.getMessage();
            }
            final String error = err;
            runOnUiThread(() -> {
                if (error != null || pickedApk == null) {
                    log("读取失败：" + error);
                    return;
                }
                inspectApk();
            });
        });
    }

    private void inspectApk() {
        String path = pickedApk.getAbsolutePath();
        int flags = PackageManager.GET_ACTIVITIES | PackageManager.GET_META_DATA;
        if (Build.VERSION.SDK_INT >= 28) flags |= FLAG_SIGNING;
        PackageInfo apk = getPackageManager().getPackageArchiveInfo(path, flags);
        if (apk == null) {
            log("解析失败：这不是一个有效的 APK 文件。");
            pickedApk = null;
            pickedPkg = null;
            setActionsEnabled(false);
            return;
        }

        pickedPkg = apk.packageName;
        pickedCode = Build.VERSION.SDK_INT >= 28 ? apk.getLongVersionCode() : apk.versionCode;
        pickedName = apk.versionName == null ? "未知" : apk.versionName;

        String label = pickedPkg;
        if (apk.applicationInfo != null) {
            apk.applicationInfo.sourceDir = path;
            apk.applicationInfo.publicSourceDir = path;
            CharSequence cs = getPackageManager().getApplicationLabel(apk.applicationInfo);
            if (cs != null) label = cs.toString();
        }

        tvApkName.setText("所选安装包：" + label);
        tvApkPkg.setText(pickedPkg + "  ·  v" + pickedName + " (" + pickedCode + ")");

        PackageInfo cur = null;
        try {
            int curFlags = Build.VERSION.SDK_INT >= 28 ? FLAG_SIGNING : 0;
            cur = getPackageManager().getPackageInfo(pickedPkg, curFlags);
        } catch (PackageManager.NameNotFoundException ignored) {
        }

        if (cur == null) {
            tvInstalled.setText("设备上未安装该应用");
            tvVerdict.setText("→ 本次为全新安装");
            tvSign.setText("签名校验：目标应用未安装，跳过比对");
            tvSign.setTextColor(getColor(R.color.textSecondary));
        } else {
            long curCode = Build.VERSION.SDK_INT >= 28 ? cur.getLongVersionCode() : cur.versionCode;
            String curName = cur.versionName == null ? "未知" : cur.versionName;
            tvInstalled.setText("已安装版本：v" + curName + " (" + curCode + ")");

            if (pickedCode < curCode) {
                tvVerdict.setText("→ 降级：v" + curName + " 回退到 v" + pickedName);
                tvVerdict.setTextColor(getColor(R.color.warn));
            } else if (pickedCode > curCode) {
                tvVerdict.setText("→ 升级：v" + curName + " 升级到 v" + pickedName);
                tvVerdict.setTextColor(getColor(R.color.ok));
            } else {
                tvVerdict.setText("→ 版本号相同，将执行覆盖重装");
                tvVerdict.setTextColor(getColor(R.color.textSecondary));
            }

            String a = signerHash(apk);
            String b = signerHash(cur);
            if (a == null || b == null) {
                tvSign.setText("签名校验：无法读取证书，安装结果以系统返回为准");
                tvSign.setTextColor(getColor(R.color.textSecondary));
            } else if (a.equals(b)) {
                tvSign.setText("签名校验：一致，可以正常覆盖安装");
                tvSign.setTextColor(getColor(R.color.ok));
            } else {
                tvSign.setText("签名校验：不一致，系统会拒绝覆盖（INSTALL_FAILED_UPDATE_INCOMPATIBLE）");
                tvSign.setTextColor(getColor(R.color.warn));
            }
        }

        setActionsEnabled(Shell.isReady());
        log("已加载 " + pickedPkg + " v" + pickedName + " (" + pickedCode + ")");
    }

    /** 取证书 SHA-256，用于判断能否覆盖安装（签名不同必然失败）。 */
    private String signerHash(PackageInfo pi) {
        try {
            Signature[] sigs;
            if (Build.VERSION.SDK_INT >= 28) {
                SigningInfo si = pi.signingInfo;
                if (si == null) return null;
                sigs = si.hasMultipleSigners()
                        ? si.getApkContentsSigners()
                        : si.getSigningCertificateHistory();
            } else {
                sigs = pi.signatures;
            }
            if (sigs == null || sigs.length == 0) return null;
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(sigs[0].toByteArray());
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return null;
        }
    }

    // ---------------- 安装 / 还原 / 停止 ----------------

    private void confirmInstall() {
        if (pickedApk == null || pickedPkg == null) return;
        if (!Shell.isReady()) {
            log("尚未获得权限，请先授权 Shizuku 或 Root。");
            return;
        }
        String msg = "将用所选安装包覆盖 " + pickedPkg + "，并保留应用数据。\n\n"
                + "注意：系统应用的签名必须与所选 APK 一致，否则会被拒绝安装；"
                + "降级后部分应用可能出现数据不兼容，必要时请在应用内清除数据。";
        new MaterialAlertDialogBuilder(this)
                .setTitle("确认替换安装")
                .setMessage(msg)
                .setNegativeButton("取消", null)
                .setPositiveButton("开始", (d, w) -> doInstall())
                .show();
    }

    private void doInstall() {
        final File apk = pickedApk;
        final String pkg = pickedPkg;
        final boolean downgrade = swDowngrade.isChecked();
        final boolean grant = swGrant.isChecked();
        final boolean stopAfter = swStopAfter.isChecked();

        btnInstall.setEnabled(false);
        log("开始安装：" + pkg + (downgrade ? "（允许降级）" : "（不允许降级）"));

        io.execute(() -> {
            Shell.Result r = Shell.install(apk, downgrade, grant);
            boolean ok = r.output.contains("Success") || r.ok();
            if (ok && stopAfter) {
                Shell.exec("am force-stop " + pkg);
            }
            final String out = r.output.trim();
            final boolean success = ok;
            runOnUiThread(() -> {
                log((success ? "✔ 安装成功" : "✘ 安装失败") + "\n" + out);
                if (success) {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("安装完成")
                            .setMessage("已用所选版本覆盖 " + pkg + "。\n若应用异常，可在系统设置中清除其数据。")
                            .setPositiveButton("好", null)
                            .show();
                } else {
                    new MaterialAlertDialogBuilder(this)
                            .setTitle("安装失败")
                            .setMessage(hintFor(out))
                            .setPositiveButton("好", null)
                            .show();
                }
                inspectApk();
                btnInstall.setEnabled(Shell.isReady());
            });
        });
    }

    private String hintFor(String out) {
        if (out.contains("INSTALL_FAILED_UPDATE_INCOMPATIBLE")) {
            return "签名与已安装版本不一致，系统拒绝覆盖。\n只能安装签名相同的官方版本；"
                    + "若确认要换签名版本，需先彻底卸载原应用（会丢数据，系统应用还需先停用/卸载更新）。";
        }
        if (out.contains("INSTALL_FAILED_VERSION_DOWNGRADE")) {
            return "系统拒绝降级。请确认已打开「允许版本回退」开关，且设备已通过 Shizuku/Root 授权。";
        }
        if (out.contains("INSTALL_FAILED_INSUFFICIENT_STORAGE")) {
            return "存储空间不足，清理后再试。";
        }
        if (out.contains("INSTALL_PARSE_FAILED")) {
            return "APK 解析失败，文件可能不完整或已损坏。";
        }
        if (out.contains("未获得") || out.contains("Permission")) {
            return "权限不足，请确认 Shizuku 正在运行且已授权本应用。";
        }
        return out.isEmpty() ? "系统未返回详细信息，请查看日志。" : out;
    }

    private void confirmRestoreFactory() {
        if (pickedPkg == null) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle("还原为系统预装版")
                .setMessage("将对当前用户卸载 " + pickedPkg + " 的更新并恢复出厂预装版本。\n\n"
                        + "该应用的本地数据会被清除，且仅对系统预装应用有效。")
                .setNegativeButton("取消", null)
                .setPositiveButton("还原", (d, w) -> io.execute(() -> {
                    Shell.Result r = Shell.restoreFactory(pickedPkg);
                    runOnUiThread(() -> log("还原结果：\n" + r.output.trim()));
                }))
                .show();
    }

    private void forceStop() {
        if (pickedPkg == null) return;
        io.execute(() -> {
            Shell.Result r = Shell.exec("am force-stop " + pickedPkg);
            runOnUiThread(() -> log("已尝试停止 " + pickedPkg + "\n" + r.output.trim()));
        });
    }

    // ---------------- 日志 ----------------

    private void log(String line) {
        String stamp = timeFmt.format(new Date());
        logBuf.append("[").append(stamp).append("] ").append(line).append("\n\n");
        if (logBuf.length() > 12000) {
            logBuf.delete(0, logBuf.length() - 12000);
        }
        tvLog.setText(logBuf.toString());
    }
}
