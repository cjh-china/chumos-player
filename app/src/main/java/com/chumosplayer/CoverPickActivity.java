package com.chumosplayer;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;
import android.os.Bundle;
import android.widget.Toast;

import com.chumosplayer.model.Song;
import com.chumosplayer.util.CoverLoader;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;

/**
 * 设置自定义封面（对应 APlayer 的「自定义封面」能力）：
 * 调系统图片选择器选一张图，压成 1024px 内的 JPEG，写成与音频同目录同名的 .jpg 侧车文件。
 * CoverLoader 读取本地封面时本来就优先读侧车图，写好后无需改媒体库即可生效。
 */
public class CoverPickActivity extends Activity {

    private static final int REQ_PICK = 1;
    private String path;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        path = getIntent() == null ? null : getIntent().getStringExtra("path");
        if (path == null || path.isEmpty()) {
            finish();
            return;
        }
        try {
            Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType("image/*");
            startActivityForResult(i, REQ_PICK);
        } catch (Exception e) {
            Toast.makeText(this, "无法打开图片选择器", Toast.LENGTH_SHORT).show();
            finish();
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PICK) return;
        if (resultCode != RESULT_OK || data == null || data.getData() == null) {
            finish();
            return;
        }
        final Uri uri = data.getData();
        new Thread(() -> {
            final boolean ok = saveCover(uri);
            runOnUiThread(() -> {
                Toast.makeText(this, ok ? "封面已设置" : "设置封面失败", Toast.LENGTH_SHORT).show();
                finish();
            });
        }, "save-cover").start();
    }

    private boolean saveCover(Uri uri) {
        try {
            File audio = new File(path);
            File dir = audio.getParentFile();
            if (dir == null || !dir.exists() || !dir.canWrite()) return false;
            String name = audio.getName();
            int dot = name.lastIndexOf('.');
            String base = dot > 0 ? name.substring(0, dot) : name;
            File out = new File(dir, base + ".jpg");

            // 先读尺寸，再按 2 的幂采样到 <= 1024px，避免大图 OOM
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return false;
                BitmapFactory.decodeStream(in, null, bounds);
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return false;
            int sample = 1;
            while (bounds.outWidth / sample > 1024 || bounds.outHeight / sample > 1024) sample *= 2;
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = Math.max(1, sample);
            Bitmap bmp;
            try (InputStream in = getContentResolver().openInputStream(uri)) {
                if (in == null) return false;
                bmp = BitmapFactory.decodeStream(in, null, opts);
            }
            if (bmp == null) return false;

            File tmp = new File(dir, base + ".jpg.tmp");
            boolean compressed;
            FileOutputStream fos = new FileOutputStream(tmp);
            try {
                compressed = bmp.compress(Bitmap.CompressFormat.JPEG, 90, fos);
            } finally {
                fos.close();
            }
            bmp.recycle();
            if (!compressed) {
                tmp.delete();
                return false;
            }
            if (out.exists()) out.delete();
            if (!tmp.renameTo(out)) {
                tmp.delete();
                return false;
            }
            Song s = new Song();
            s.path = path;
            CoverLoader.evict(s);
            return true;
        } catch (Exception e) {
            return false;
        }
    }
}
