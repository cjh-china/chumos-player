package com.chumosplayer.util;

import android.content.Context;
import android.content.pm.ApplicationInfo;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

/**
 * 借助 Root 权限把本应用安装为系统应用。
 *
 * 目标位置：/system/framework/ChumoPlayer.apk（PackageManager 会扫描系统 framework 目录）。
 * 两种安装方式：
 * 1. 直接写入：重新挂载 /system 为可写后复制 APK，设置 644 权限与 system_file SELinux 上下文；
 * 2. 系统模块（系统分区只读时，如 Magisk / KernelSU / APatch 环境）：
 *    在 /data/adb/modules/chumo_player_system/ 下建立标准模块，重启后由 Root 框架挂载到
 *    /system/framework/ChumoPlayer.apk。
 * 两种方式都需要重启设备后生效。
 */
public final class SystemAppInstaller {

    /** 安装到 /system/framework 下的文件名 */
    public static final String TARGET_NAME = "ChumoPlayer.apk";
    public static final String TARGET_PATH = "/system/framework/" + TARGET_NAME;

    /** Magisk / KernelSU / APatch 通用的模块目录 */
    private static final String MODULE_ID = "chumo_player_system";
    private static final String MODULE_DIR = "/data/adb/modules/" + MODULE_ID;

    /** 首次授权时 Root 管理器会弹窗，给足用户操作时间 */
    private static final long ROOT_TIMEOUT_MS = 60_000L;
    private static final long COPY_TIMEOUT_MS = 60_000L;

    private SystemAppInstaller() { }

    /** 安装结果 */
    public static final class Result {
        public final boolean ok;
        public final String message;

        Result(boolean ok, String message) {
            this.ok = ok;
            this.message = message;
        }
    }

    /** 当前应用是否已经以系统应用身份运行 */
    public static boolean isSystemApp(Context ctx) {
        if (ctx == null) return false;
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            if (ai == null) return false;
            if ((ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0) return true;
            return ai.sourceDir != null && ai.sourceDir.startsWith("/system/");
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 主动向 Root 管理器申请超级用户权限（执行 su -c id，会触发 Magisk / KernelSU 授权弹窗）。
     * 阻塞调用，请放在子线程执行。
     */
    public static Result requestRoot() {
        ShellOut id = runSu("id", ROOT_TIMEOUT_MS);
        if (!id.started) {
            return new Result(false, "未找到 su，设备可能没有 Root。\n\n" + id.output);
        }
        if (!id.output.contains("uid=0")) {
            return new Result(false,
                    "未获得 Root 权限。\n\n"
                            + "请确认设备已 Root，并在 Root 管理器（Magisk / KernelSU 等）的弹窗中允许本应用。\n"
                            + "如果之前点过拒绝，请到 Root 管理器里重新授权后再试。\n\n"
                            + "su 输出：" + firstLine(id.output));
        }
        return new Result(true, "已获得 Root 权限。");
    }

    /**
     * 安装为系统应用（阻塞调用，请放在子线程执行）。
     * 会先检查 Root，再尝试直接写入系统分区，失败且存在系统模块目录时改用模块方式。
     */
    public static Result install(Context ctx) {
        if (ctx == null) return new Result(false, "上下文为空，无法安装。");
        if (isSystemApp(ctx)) return new Result(true, "当前应用已经是系统应用，无需重复安装。");

        String src;
        try {
            ApplicationInfo ai = ctx.getApplicationInfo();
            src = ai != null ? ai.sourceDir : null;
            String[] splits = ai != null ? ai.splitSourceDirs : null;
            if (splits != null && splits.length > 0) {
                return new Result(false,
                        "检测到拆分 APK（App Bundle），当前仅支持单个完整 APK 安装。\n"
                                + "请用 Android Studio / Gradle 直接打出的完整 APK 再试。");
            }
        } catch (Exception e) {
            return new Result(false, "无法获取当前 APK 路径：" + e.getMessage());
        }
        if (src == null || src.isEmpty()) {
            return new Result(false, "无法获取当前 APK 路径。");
        }

        // 1) 检查 Root：su 是否可用且已授权（若尚未授权，这里会触发 Root 管理器弹窗）
        Result root = requestRoot();
        if (!root.ok) return root;

        // 2) 尝试直接写入 /system/framework
        ShellOut direct = runSu(buildDirectScript(src), COPY_TIMEOUT_MS);
        if (direct.started && direct.exitCode == 0 && direct.output.contains("DIRECT_OK")) {
            return new Result(true,
                    "已直接写入系统分区：\n" + TARGET_PATH
                            + "\n\n已将文件权限设为 644，并标记为系统文件上下文。");
        }

        // 3) 系统分区不可写时，回退到 Magisk / KernelSU 模块方式
        ShellOut hasModuleDir = runSu("test -d /data/adb/modules && echo MODULES_DIR_YES || echo MODULES_DIR_NO",
                15_000L);
        if (hasModuleDir.output.contains("MODULES_DIR_YES")) {
            ShellOut mod = runSu(buildModuleScript(src), COPY_TIMEOUT_MS);
            if (mod.started && mod.exitCode == 0 && mod.output.contains("MODULE_OK")) {
                return new Result(true,
                        "系统分区为只读，已改用系统模块方式安装：\n"
                                + MODULE_DIR + "/system/framework/" + TARGET_NAME
                                + "\n\n重启后会自动挂载到 " + TARGET_PATH + "，应用即成为系统应用。");
            }
            return new Result(false,
                    "写入 " + TARGET_PATH + " 失败，系统模块方式也未能完成。\n\n"
                            + "直接写入输出：" + firstLine(direct.output) + "\n"
                            + "模块写入输出：" + firstLine(mod.output) + "\n\n"
                            + "可能原因：系统分区只读（dm-verity / EROFS）且 Root 框架不支持模块，"
                            + "或 Root 管理器拒绝了本应用的写入权限。");
        }

        return new Result(false,
                "写入 " + TARGET_PATH + " 失败：系统分区只读，且未检测到 Magisk / KernelSU 等系统模块目录。\n\n"
                        + "直接写入输出：" + firstLine(direct.output) + "\n\n"
                        + "如果是较新的 Android 设备，可以尝试在 Root 管理器中关闭 dm-verity 后重试，"
                        + "或使用 Magisk / KernelSU 环境再安装。");
    }

    /** 重启设备（借助 Root）；返回是否成功发出重启命令 */
    public static boolean reboot() {
        ShellOut out = runSu("reboot 2>/dev/null || svc power reboot 2>/dev/null || echo REBOOT_FAIL",
                15_000L);
        return out.started && !out.output.contains("REBOOT_FAIL");
    }

    // =====================================================================
    // Root 脚本
    // =====================================================================

    private static String buildDirectScript(String src) {
        return "SRC=" + shQuote(src) + "\n"
                + "DST='" + TARGET_PATH + "'\n"
                // 依次尝试常见重挂方式；失败不直接退出，交给后面 cp 判定
                + "mount -o remount,rw /system >/dev/null 2>&1"
                + " || mount -o rw,remount /system >/dev/null 2>&1"
                + " || mount -o remount,rw / >/dev/null 2>&1"
                + " || true\n"
                + "mkdir -p /system/framework >/dev/null 2>&1 || true\n"
                + "cp -f \"$SRC\" \"$DST\" 2>&1 || { echo DIRECT_CP_FAIL; exit 11; }\n"
                + "chmod 644 \"$DST\" 2>&1 || exit 12\n"
                + "chown 0:0 \"$DST\" >/dev/null 2>&1 || true\n"
                + "chcon u:object_r:system_file:s0 \"$DST\" >/dev/null 2>&1"
                + " || restorecon \"$DST\" >/dev/null 2>&1 || true\n"
                + "sync\n"
                + "test -f \"$DST\" || exit 13\n"
                + "echo DIRECT_OK\n";
    }

    private static String buildModuleScript(String src) {
        return "MOD='" + MODULE_DIR + "'\n"
                + "rm -rf \"$MOD\"\n"
                + "mkdir -p \"$MOD/system/framework\" 2>&1 || exit 21\n"
                + "cp -f " + shQuote(src) + " \"$MOD/system/framework/" + TARGET_NAME + "\" 2>&1 || exit 22\n"
                + "chmod 755 \"$MOD\" \"$MOD/system\" \"$MOD/system/framework\" || exit 23\n"
                + "chmod 644 \"$MOD/system/framework/" + TARGET_NAME + "\" || exit 24\n"
                + "cat > \"$MOD/module.prop\" <<'EOF'\n"
                + "id=" + MODULE_ID + "\n"
                + "name=初墨播放器（系统应用）\n"
                + "version=v1.0\n"
                + "versionCode=1\n"
                + "author=初墨播放器\n"
                + "description=将初墨播放器挂载为 /system/framework/" + TARGET_NAME + "，重启后成为系统应用\n"
                + "EOF\n"
                + "chmod 644 \"$MOD/module.prop\" || exit 25\n"
                + "rm -f \"$MOD/disable\" \"$MOD/remove\"\n"
                + "chcon -R u:object_r:system_file:s0 \"$MOD/system\" >/dev/null 2>&1 || true\n"
                + "sync\n"
                + "test -f \"$MOD/system/framework/" + TARGET_NAME + "\" || exit 26\n"
                + "echo MODULE_OK\n";
    }

    /** 单引号包裹路径，内部单引号转义为 '\'' */
    private static String shQuote(String s) {
        return "'" + s.replace("'", "'\\''") + "'";
    }

    private static String firstLine(String s) {
        if (s == null) return "";
        String t = s.trim();
        int nl = t.indexOf('\n');
        if (nl >= 0) t = t.substring(0, nl);
        return t.length() > 200 ? t.substring(0, 200) + "…" : t;
    }

    // =====================================================================
    // su 执行封装
    // =====================================================================

    private static final class ShellOut {
        final int exitCode;
        final String output;
        final boolean started; // 是否成功启动了 su 进程（区别于根本没找到 su）

        ShellOut(int exitCode, String output, boolean started) {
            this.exitCode = exitCode;
            this.output = output == null ? "" : output;
            this.started = started;
        }
    }

    /**
     * 执行 su -c <script>，合并 stdout/stderr 返回。
     * 注意：su 不可用（IOException）时会尝试常见的绝对路径；进程一旦启动就等待其结果。
     */
    private static ShellOut runSu(String script, long timeoutMs) {
        String[] suCandidates = {"su", "/system/bin/su", "/system/xbin/su",
                "/system_ext/bin/su", "/sbin/su"};
        for (String su : suCandidates) {
            Process p;
            try {
                ProcessBuilder pb = new ProcessBuilder(su, "-c", script);
                pb.redirectErrorStream(true);
                p = pb.start();
            } catch (IOException e) {
                continue; // 换下一个路径
            }
            final Process proc = p;
            final ByteArrayOutputStream bos = new ByteArrayOutputStream();
            Thread reader = new Thread(() -> {
                try (InputStream is = proc.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = is.read(buf)) > 0) bos.write(buf, 0, n);
                } catch (Exception ignore) { }
            }, "su-reader");
            reader.setDaemon(true);
            reader.start();
            // 关闭 stdin，避免某些 su 实现等待输入
            try { proc.getOutputStream().close(); } catch (Exception ignore) { }

            long deadline = System.currentTimeMillis() + timeoutMs;
            boolean finished = false;
            while (System.currentTimeMillis() < deadline) {
                try {
                    proc.exitValue();
                    finished = true;
                    break;
                } catch (IllegalThreadStateException notYet) {
                    try { Thread.sleep(50); } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        proc.destroy();
                        return new ShellOut(-1, "等待根权限授权时被中断", true);
                    }
                }
            }
            if (!finished) {
                proc.destroy();
                String out = bos.toString().trim();
                return new ShellOut(-1, out + "\n（等待 su 执行超时）", true);
            }
            try { reader.join(1000); } catch (InterruptedException ignore) { }
            String out = new String(bos.toByteArray(), StandardCharsets.UTF_8).trim();
            return new ShellOut(proc.exitValue(), out, true);
        }
        return new ShellOut(-1, "设备上没有可用的 su（/system/bin/su、/system/xbin/su、/sbin/su 均不存在）", false);
    }
}
