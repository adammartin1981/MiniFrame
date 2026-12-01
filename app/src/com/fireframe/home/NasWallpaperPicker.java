package com.fireframe.home;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.List;

final class NasWallpaperPicker {
    private final HomeScreen s;
    private FrameLayout gallery;
    private TextView status;

    NasWallpaperPicker(HomeScreen screen) {
        s = screen;
    }

    void open(View anchor) {
        gallery = new FrameLayout(s.ctx);
        gallery.addView(new GlassView(s, 0, 0xE6000000),
                new FrameLayout.LayoutParams(-1, -1));

        TextView title = new TextView(s.ctx);
        s.style(title, 46, s.semibold);
        title.setText("Synology NAS wallpapers");
        gallery.addView(title, s.at(110, 55, -2, -2));

        status = new TextView(s.ctx);
        s.style(status, 25, s.medium);
        status.setText("Loading images from your NAS…");
        gallery.addView(status, s.at(112, 125, 1500, 55));

        ScrollView scroll = new ScrollView(s.ctx);
        scroll.setFillViewport(false);
        gallery.addView(scroll, s.at(95, 205, 1730, 790));

        GridLayout grid = new GridLayout(s.ctx);
        grid.setColumnCount(3);
        grid.setAlignmentMode(GridLayout.ALIGN_BOUNDS);
        scroll.addView(grid);

        View first = status;
        s.openLayer(gallery, anchor, first);

        new Thread(() -> {
            try {
                List<NasWallpapers.Item> items =
                        NasWallpapers.listImages(s.ctx);

                if (items == null || items.isEmpty()) {
                    s.post(() -> status.setText("No supported images found in /wallpapers."));
                    return;
                }

                s.post(() -> {
                    status.setText(items.size() + " images found — select one to preview");
                });

                java.util.concurrent.ExecutorService workers =
                        java.util.concurrent.Executors.newFixedThreadPool(4);

                for (NasWallpapers.Item item : items) {
                    workers.execute(() -> {
                        Bitmap bitmap = null;
                        try {
                            bitmap = NasWallpapers.thumbnail(s.ctx, item);
                        } catch (Exception ignored) {
                        }

                        final Bitmap thumb = bitmap;
                        s.post(() -> addTile(grid, item, thumb));
                    });
                }

                workers.shutdown();
            } catch (Exception e) {
                s.post(() -> status.setText("NAS connection failed: " + message(e)));
            }
        }).start();
    }

    private void addTile(GridLayout grid, NasWallpapers.Item item, Bitmap bitmap) {
        FrameLayout tile = s.focusTile(24, 1.035f);
        tile.setContentDescription(item.name);

        ImageView image = new ImageView(s.ctx);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        if (bitmap != null) image.setImageBitmap(bitmap);
        tile.addView(image, new FrameLayout.LayoutParams(
                -1, s.px(220), Gravity.TOP));

        TextView label = new TextView(s.ctx);
        s.style(label, 22, s.medium);
        label.setText(item.name);
        label.setSingleLine(true);
        label.setEllipsize(android.text.TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER_VERTICAL);
        label.setPadding(s.px(18), 0, s.px(18), 0);
        tile.addView(label, new FrameLayout.LayoutParams(
                -1, s.px(65), Gravity.BOTTOM));

        tile.setOnClickListener(v -> {
            if (bitmap == null) {
                Toast.makeText(s.ctx, "Couldn't load this image preview",
                        Toast.LENGTH_SHORT).show();
                return;
            }
            showPreview(item, bitmap, tile);
        });

        GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
        lp.width = s.px(520);
        lp.height = s.px(300);
        lp.setMargins(s.px(12), s.px(12), s.px(12), s.px(12));
        grid.addView(tile, lp);
    }

    private void showPreview(NasWallpapers.Item item, Bitmap bitmap, View returnFocus) {
        FrameLayout preview = new FrameLayout(s.ctx);
        preview.addView(new GlassView(s, 0, 0xF0000000),
                new FrameLayout.LayoutParams(-1, -1));

        TextView title = new TextView(s.ctx);
        s.style(title, 38, s.semibold);
        title.setText(item.name);
        preview.addView(title, s.at(110, 55, 1500, 65));

        ImageView picture = new ImageView(s.ctx);
        picture.setImageBitmap(bitmap);
        picture.setScaleType(ImageView.ScaleType.FIT_CENTER);
        preview.addView(picture, s.at(250, 145, 1420, 650));

        TextView hint = new TextView(s.ctx);
        s.style(hint, 23, s.medium);
        hint.setText("Only this image will be downloaded to your Fire TV Stick.");
        hint.setGravity(Gravity.CENTER);
        preview.addView(hint, s.at(250, 810, 1420, 45));

        FrameLayout apply = s.focusTile(22, 1.05f);
        TextView applyText = new TextView(s.ctx);
        s.style(applyText, 27, s.semibold);
        applyText.setText("Apply wallpaper");
        applyText.setGravity(Gravity.CENTER);
        apply.addView(applyText, new FrameLayout.LayoutParams(-1, -1));
        preview.addView(apply, s.at(1450, 900, 340, 82));

        apply.setOnClickListener(v -> apply(item, applyText));

        s.openLayer(preview, returnFocus, apply);
    }

    private void apply(NasWallpapers.Item item, TextView button) {
        button.setText("Downloading…");
        button.setEnabled(false);

        new Thread(() -> {
            try {
                NasWallpapers.downloadSelected(s.ctx, item);

                s.post(() -> {
                    s.prefs.edit()
                            .putString("bg_source", "all")
                            .putString("wallpaper", NasWallpapers.NAS)
                            .putString("nas_last_name", item.name)
                            .putLong("nas_slide_at", 0L)
                            .apply();

                    Wallpapers.cachedKey = null;
                    Wallpapers.photoVersion++;
                    s.wall.showWallpaper(NasWallpapers.NAS);
                    s.wall.startNasSlideshow();

                    s.closeLayer(); // preview
                    s.closeLayer(); // gallery

                    Toast.makeText(s.ctx, "NAS wallpaper applied",
                            Toast.LENGTH_SHORT).show();
                });
            } catch (Exception e) {
                s.post(() -> {
                    button.setText("Apply wallpaper");
                    button.setEnabled(true);
                    Toast.makeText(s.ctx, "Download failed: " + message(e),
                            Toast.LENGTH_LONG).show();
                });
            }
        }).start();
    }

    private static String message(Exception e) {
        String m = e.getMessage();
        return m == null || m.trim().isEmpty() ? e.getClass().getSimpleName() : m;
    }
}
