package com.rideshare.tvplayer;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.URL;
import java.net.URLConnection;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Downloads posters and logos, scaled down and cached in memory. */
class Images {
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final LruCache<String, Bitmap> CACHE =
            new LruCache<String, Bitmap>((int) (Runtime.getRuntime().maxMemory() / 8)) {
                @Override
                protected int sizeOf(String key, Bitmap b) { return b.getByteCount(); }
            };

    static void load(ImageView view, String url) {
        view.setTag(url);
        view.setImageDrawable(null);
        if (url == null || !url.startsWith("http")) return;
        Bitmap cached = CACHE.get(url);
        if (cached != null) {
            view.setImageBitmap(cached);
            return;
        }
        POOL.execute(() -> {
            if (!url.equals(view.getTag())) return;
            try {
                URLConnection c = new URL(url).openConnection();
                c.setConnectTimeout(8000);
                c.setReadTimeout(8000);
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buffer = new byte[16384];
                    for (int n; (n = in.read(buffer)) > 0; ) {
                        out.write(buffer, 0, n);
                        if (out.size() > 5_000_000) return;
                    }
                }
                byte[] data = out.toByteArray();
                BitmapFactory.Options o = new BitmapFactory.Options();
                o.inJustDecodeBounds = true;
                BitmapFactory.decodeByteArray(data, 0, data.length, o);
                o.inSampleSize = 1;
                while (o.outWidth / o.inSampleSize > 500) o.inSampleSize *= 2;
                o.inJustDecodeBounds = false;
                Bitmap b = BitmapFactory.decodeByteArray(data, 0, data.length, o);
                if (b == null) return;
                CACHE.put(url, b);
                MAIN.post(() -> {
                    if (url.equals(view.getTag())) view.setImageBitmap(b);
                });
            } catch (Exception ignored) {
                // a missing picture just stays blank
            }
        });
    }
}
