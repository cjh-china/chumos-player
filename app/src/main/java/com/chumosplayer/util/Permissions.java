package com.chumosplayer.util;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.Settings;

import androidx.core.content.ContextCompat;

/**
 * 存储 / 媒体权限统一适配。
 *
 * Android 13（API 33）起，targetSdk >= 33 的应用无法再获得 READ_EXTERNAL_STORAGE，
 * 读取本地音乐要改用 READ_MEDIA_AUDIO（系统设置里显示为「音乐和音频」）；
 * Android 11（API 30）起，写公共目录要改用「所有文件访问」(MANAGE_EXTERNAL_STORAGE)，
 * WRITE_EXTERNAL_STORAGE 同样不再授予。
 * 另外已获得「所有文件访问」时本就包含媒体读取能力，无需再额外要求 READ_MEDIA_AUDIO。
 */
public final class Permissions {

    private Permissions() { }

    /** 是否具备读取本地音频的权限 */
    public static boolean hasAudioRead(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT < 23) return true;
        if (canManageAllFiles(ctx)) return true;
        String p = Build.VERSION.SDK_INT >= 33
                ? Manifest.permission.READ_MEDIA_AUDIO
                : Manifest.permission.READ_EXTERNAL_STORAGE;
        return ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED;
    }

    /** 读取本地音频需要申请的运行时权限（空数组表示当前系统无需申请） */
    public static String[] audioReadRequest() {
        if (Build.VERSION.SDK_INT >= 33) return new String[]{Manifest.permission.READ_MEDIA_AUDIO};
        if (Build.VERSION.SDK_INT >= 23) return new String[]{Manifest.permission.READ_EXTERNAL_STORAGE};
        return new String[0];
    }

    /** 是否具备「所有文件访问」权限（Android 11+） */
    public static boolean canManageAllFiles(Context ctx) {
        return Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager();
    }

    /** 是否可以向公共存储目录写入（下载保存）：Android 11+ 靠所有文件访问，旧版靠存储写入权限 */
    public static boolean canWritePublicStorage(Context ctx) {
        if (ctx == null) return false;
        if (Build.VERSION.SDK_INT >= 30) return Environment.isExternalStorageManager();
        if (Build.VERSION.SDK_INT >= 23) {
            return ContextCompat.checkSelfPermission(ctx, Manifest.permission.WRITE_EXTERNAL_STORAGE)
                    == PackageManager.PERMISSION_GRANTED;
        }
        return true;
    }

    /** 写公共存储需要申请的运行时权限（仅 Android 10 及以下；Android 11+ 返回空，应引导去设置页） */
    public static String[] writePublicRequest() {
        if (Build.VERSION.SDK_INT >= 23 && Build.VERSION.SDK_INT < 30) {
            return new String[]{Manifest.permission.WRITE_EXTERNAL_STORAGE};
        }
        return new String[0];
    }

    /** 跳到系统「所有文件访问」授权页 */
    public static void openAllFilesSettings(Context ctx) {
        if (ctx == null) return;
        try {
            ctx.startActivity(new Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION,
                    Uri.parse("package:" + ctx.getPackageName()))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Exception e) {
            try {
                ctx.startActivity(new Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
            } catch (Exception ignore) { }
        }
    }

    /** 读取本地音乐未授权时的提示文案 */
    public static String audioDeniedMessage(Context ctx) {
        if (Build.VERSION.SDK_INT >= 33 && !canManageAllFiles(ctx)) {
            return "需要「音乐和音频」权限才能读取本地音乐，请到系统设置中允许访问音乐和音频";
        }
        if (Build.VERSION.SDK_INT >= 30) {
            return "需要「所有文件访问」或「音乐和音频」权限才能读取本地音乐";
        }
        return "需要存储权限才能读取本地音乐";
    }

    /** 下载写入公共目录未授权时的提示文案 */
    public static String writeDeniedMessage() {
        if (Build.VERSION.SDK_INT >= 30) {
            return "需要「所有文件访问」权限才能下载到公共目录";
        }
        return "需要存储权限才能下载";
    }
}
