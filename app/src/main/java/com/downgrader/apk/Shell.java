package com.downgrader.apk;

import android.content.pm.PackageManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

import rikka.shizuku.Shizuku;

/**
 * 提权命令通道：优先 Shizuku（shell 身份），否则回退 Root(su)。
 * 降级安装的本质就是用这个通道执行 pm install -r -d。
 */
public final class Shell {

    public enum Mode {NONE, ROOT, SHIZUKU}

    private static Mode mode = Mode.NONE;

    private Shell() {
    }

    public static Mode getMode() {
        return mode;
    }

    public static boolean isReady() {
        return mode != Mode.NONE;
    }

    /** 检测可用通道：Shizuku 已授权 > Root。 */
    public static synchronized void detect() {
        try {
            if (Shizuku.pingBinder()
                    && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED) {
                mode = Mode.SHIZUKU;
                return;
            }
        } catch (Throwable t) {
            Log.w("Shell", "Shizuku 不可用", t);
        }
        mode = hasSu() ? Mode.ROOT : Mode.NONE;
    }

    private static boolean hasSu() {
        Process p = null;
        try {
            p = Runtime.getRuntime().exec(new String[]{"su", "-c", "id"});
            return p.waitFor() == 0;
        } catch (Exception e) {
            return false;
        } finally {
            if (p != null) p.destroy();
        }
    }

    public static Process open(String command) throws Exception {
        if (mode == Mode.ROOT) {
            return Runtime.getRuntime().exec(new String[]{"su", "-c", command});
        }
        Method m = Shizuku.class.getDeclaredMethod(
                "newProcess", String[].class, String[].class, String.class);
        m.setAccessible(true);
        return (Process) m.invoke(null,
                new Object[]{new String[]{"sh", "-c", command}, null, null});
    }

    public static final class Result {
        public final int exit;
        public final String output;

        Result(int exit, String output) {
            this.exit = exit;
            this.output = output;
        }

        public boolean ok() {
            return exit == 0 && !output.contains("Failure") && !output.contains("Error:");
        }
    }

    /** 执行一条命令。 */
    public static Result exec(String command) {
        Process p = null;
        try {
            p = open(command);
            String out = drain(p.getInputStream());
            String err = drain(p.getErrorStream());
            int code = p.waitFor();
            return new Result(code, out + err);
        } catch (Exception e) {
            return new Result(-1, "命令执行失败: " + e.getMessage());
        } finally {
            if (p != null) p.destroy();
        }
    }

    /** 执行命令并把本地文件流式写入它的 stdin（用于 pm install -S / cat > file）。 */
    public static Result execWithFile(String command, File file) {
        Process p = null;
        try {
            p = open(command);
            final OutputStream stdin = p.getOutputStream();
            final InputStream src = new FileInputStream(file);
            Thread writer = new Thread(() -> {
                byte[] buf = new byte[128 * 1024];
                try {
                    int n;
                    while ((n = src.read(buf)) > 0) {
                        stdin.write(buf, 0, n);
                    }
                    stdin.flush();
                } catch (IOException ignored) {
                    // 对端提前退出时属正常情况
                } finally {
                    try {
                        src.close();
                    } catch (IOException ignored) {
                    }
                    try {
                        stdin.close();
                    } catch (IOException ignored) {
                    }
                }
            });
            writer.start();
            String out = drain(p.getInputStream());
            String err = drain(p.getErrorStream());
            int code = p.waitFor();
            writer.join(1000);
            return new Result(code, out + err);
        } catch (Exception e) {
            return new Result(-1, "命令执行失败: " + e.getMessage());
        } finally {
            if (p != null) p.destroy();
        }
    }

    private static String drain(InputStream is) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toString(StandardCharsets.UTF_8.name());
    }

    /**
     * 用指定 APK 覆盖安装（保留数据）。
     *
     * @param allowDowngrade 传 -d 允许版本回退，这是“旧版替换新版”的关键
     * @param grantAll       传 -g 授予全部运行时权限
     */
    public static Result install(File apk, boolean allowDowngrade, boolean grantAll) {
        if (!isReady()) {
            return new Result(-1, "未获得 Shizuku / Root 权限");
        }
        String flags = " -r" + (allowDowngrade ? " -d" : "") + (grantAll ? " -g" : "");

        // 首选：直接 -S 把 APK 流向 pm，避免占用公共目录
        Result direct = execWithFile("pm install" + flags + " -S " + apk.length(), apk);
        if (direct.ok() && direct.output.contains("Success")) {
            return direct;
        }

        // 回退：先落到 /data/local/tmp 再安装（部分机型 / 旧版本 pm 不支持 -S 流式）
        String tmp = "/data/local/tmp/downgrader_" + System.currentTimeMillis() + ".apk";
        Result copy = execWithFile("cat > " + tmp, apk);
        if (copy.exit != 0) {
            return new Result(direct.exit, direct.output);
        }
        Result ins = exec("pm install" + flags + " " + tmp);
        exec("rm -f " + tmp);
        if (ins.ok()) {
            return ins;
        }
        return new Result(ins.exit, direct.output + "\n--- fallback ---\n" + ins.output);
    }

    /** 还原为系统预装版本：先对当前用户卸载更新，再把预装版本装回来。 */
    public static Result restoreFactory(String pkg) {
        Result a = exec("pm uninstall --user 0 " + pkg);
        Result b = exec("cmd package install-existing --user 0 " + pkg);
        return new Result(b.exit, a.output + b.output);
    }
}
