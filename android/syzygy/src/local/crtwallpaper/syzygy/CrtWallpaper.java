package local.crtwallpaper.syzygy;

import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.BitmapShader;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RuntimeShader;
import android.graphics.Shader;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.service.wallpaper.WallpaperService;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.SurfaceHolder;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class CrtWallpaper extends WallpaperService {
    private static final String DEFAULT_PALETTE = "oh-no-syzygy";
    private static final class Colors {
        final WallpaperColors colors;
        final int ink;
        final int paper;
        final int backdrop;
        final boolean light;

        Colors(int accent, int secondary, int ink, int paper, int backdrop, boolean light) {
            int hint = light ? WallpaperColors.HINT_SUPPORTS_DARK_TEXT : WallpaperColors.HINT_SUPPORTS_DARK_THEME;
            Color a = Color.valueOf(accent), b = Color.valueOf(secondary), c = Color.valueOf(backdrop);
            colors = android.os.Build.VERSION.SDK_INT >= 31 ? new WallpaperColors(a, b, c, hint)
                    : new WallpaperColors(a, b, c);
            this.ink = ink;
            this.paper = paper;
            this.backdrop = backdrop;
            this.light = light;
        }
    }
    private static final Map<String, Colors> PALETTES = Map.of(
            "gris-violeta", new Colors(0xFFC7A5F4, 0xFFC755F7, 0xFFC755F7, 0xFF120F17, 0xFF14131B, false),
            "plata-sobre-negro", new Colors(0xFFD9DAE4, 0xFFA8A8C1, 0xFFA8A8C1, 0xFF0A0A0C, 0xFF0A0A0C, false),
            "dante-technicolor-light", new Colors(0xFFA4433F, 0xFF773938, 0xFFA4433F, 0xFFFFFFFF, 0xFFFFFFFF, true),
            "dante-technicolor-dark", new Colors(0xFFA4433F, 0xFF614C51, 0xFFA4433F, 0xFF232223, 0xFF232223, false),
            "oh-no-syzygy", new Colors(0xFFAC9AAF, 0xFFAA324C, 0xFFAA324C, 0xFF25192A, 0xFF342D45, false)
    );
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<CrtEngine> activeEngines = new HashSet<>();
    private volatile String palette = DEFAULT_PALETTE;
    private volatile int taps;
    private PaletteLink link;

    @Override
    public Engine onCreateEngine() {
        return new CrtEngine();
    }

    private void attachPaletteLink(CrtEngine engine) {
        activeEngines.add(engine);
        if (activeEngines.size() != 1) return;
        palette = getPreferencesPalette();
        link = new PaletteLink(next -> main.post(() -> updatePalette(next)), this::status);
        link.start();
    }

    private String status() {
        WallpaperManager wallpapers = WallpaperManager.getInstance(this);
        return "version=1.4\npalette=" + palette + "\nhome=" + systemColor(wallpapers, WallpaperManager.FLAG_SYSTEM)
                + "\nlock=" + systemColor(wallpapers, WallpaperManager.FLAG_LOCK) + "\ntaps=" + taps + "\n";
    }

    private static String systemColor(WallpaperManager wallpapers, int flag) {
        WallpaperColors colors = wallpapers.getWallpaperColors(flag);
        return colors == null ? "none" : String.format(Locale.ROOT, "#%06X", colors.getPrimaryColor().toArgb() & 0xffffff);
    }

    private void updatePalette(String next) {
        if (activeEngines.isEmpty() || next.equals(palette)) return;
        palette = next;
        getSharedPreferences("wallpaper", MODE_PRIVATE).edit().putString("palette", next).apply();
        for (CrtEngine engine : activeEngines) {
            engine.requestFrame();
            engine.notifyColorsChanged();
        }
    }

    private String getPreferencesPalette() {
        return getSharedPreferences("wallpaper", MODE_PRIVATE)
                .getString("palette", DEFAULT_PALETTE);
    }

    private void detachPaletteLink(CrtEngine engine) {
        activeEngines.remove(engine);
        if (activeEngines.isEmpty() && link != null) {
            link.close();
            link = null;
        }
    }

    private final class CrtEngine extends Engine {
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Rect target = new Rect();
        private final Runnable redraw = this::drawFrame;
        private final CrtField field = new CrtField();
        private final double[] seed = new double[4];
        private final Bitmap signal = Bitmap.createBitmap(CrtField.COLUMNS, CrtField.ROWS, Bitmap.Config.ARGB_8888);
        private HandlerThread renderThread;
        private Handler render;
        private GestureDetector gestures;
        private PowerManager power;
        private volatile SurfaceHolder surface;
        private volatile boolean visible;
        private boolean linked;
        private String loadedPalette;
        private RuntimeShader shader;
        private long lastFrame;
        private double seconds;
        private double flipStart = -1;
        private boolean changedChannel;
        private int channel;
        private boolean colorsReported;
        private int frameInterval = 17;
        private long nextPowerCheck;

        @Override
        public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            // The window manager sends the foreground launcher its own event stream.
            setTouchEventsEnabled(true);
            setOffsetNotificationsEnabled(false);
            power = getSystemService(PowerManager.class);
            renderThread = new HandlerThread("CRT render", android.os.Process.THREAD_PRIORITY_BACKGROUND);
            renderThread.start();
            render = new Handler(renderThread.getLooper());
            gestures = new GestureDetector(CrtWallpaper.this, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onDown(MotionEvent event) {
                    return true;
                }

                @Override
                public boolean onSingleTapUp(MotionEvent event) {
                    if (!isPreview()) taps++;
                    render.post(() -> {
                        flipStart = seconds;
                        changedChannel = false;
                    });
                    requestFrame();
                    return true;
                }
            });
            gestures.setOnDoubleTapListener(null);
            if (!isPreview()) {
                attachPaletteLink(this);
                linked = true;
            }
        }

        @Override
        public void onTouchEvent(MotionEvent event) {
            if (visible && gestures != null) gestures.onTouchEvent(event);
        }

        @Override
        public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            surface = holder;
            requestFrame();
        }

        @Override
        public void onSurfaceRedrawNeeded(SurfaceHolder holder) {
            requestFrame();
        }

        @Override
        public void onSurfaceDestroyed(SurfaceHolder holder) {
            surface = null;
            render.removeCallbacks(redraw);
            super.onSurfaceDestroyed(holder);
        }

        @Override
        public void onVisibilityChanged(boolean shown) {
            visible = shown;
            if (shown && linked && !colorsReported) {
                colorsReported = true;
                notifyColorsChanged();
            }
            requestFrame();
        }

        @Override
        public void onDestroy() {
            visible = false;
            surface = null;
            render.removeCallbacksAndMessages(null);
            renderThread.quitSafely();
            if (linked) detachPaletteLink(this);
            super.onDestroy();
        }

        @Override
        public WallpaperColors onComputeColors() {
            String selected = isPreview() ? getPreferencesPalette() : palette;
            return PALETTES.getOrDefault(selected, PALETTES.get(DEFAULT_PALETTE)).colors;
        }

        private void requestFrame() {
            if (render == null) return;
            render.removeCallbacks(redraw);
            if (visible && surface != null) render.post(redraw);
        }

        private void drawFrame() {
            SurfaceHolder holder = surface;
            if (!visible || holder == null) return;
            long frameStart = SystemClock.uptimeMillis();
            double dt = lastFrame == 0 || frameStart - lastFrame > 150
                    ? 1.0 / 60 : (frameStart - lastFrame) * 0.001;
            lastFrame = frameStart;
            seconds += dt;
            String wanted = isPreview() ? getPreferencesPalette() : palette;
            if (!wanted.equals(loadedPalette)) loadPalette(wanted);
            updateSignal(dt);
            Canvas canvas = lockCanvas(holder);
            if (canvas != null) {
                try {
                    draw(canvas);
                } finally {
                    try {
                        holder.unlockCanvasAndPost(canvas);
                    } catch (IllegalStateException | IllegalArgumentException ignored) {
                        // Android can replace the surface while a frame is in progress.
                    }
                }
            }
            if (visible && surface == holder) {
                if (frameStart >= nextPowerCheck) {
                    nextPowerCheck = frameStart + 1500;
                    frameInterval = power.isPowerSaveMode() ? 33 : 17;
                }
                int interval = canvas == null ? 120 : frameInterval;
                render.removeCallbacks(redraw);
                render.postAtTime(redraw, Math.max(frameStart + interval, SystemClock.uptimeMillis() + 1));
            }
        }

        private Canvas lockCanvas(SurfaceHolder holder) {
            try {
                return holder.lockHardwareCanvas();
            } catch (IllegalStateException | IllegalArgumentException ex) {
                return null;
            }
        }

        private void loadPalette(String next) {
            loadedPalette = next;
            if (shader == null && android.os.Build.VERSION.SDK_INT >= 33) {
                try (InputStream code = getAssets().open("warp.agsl")) {
                    shader = new RuntimeShader(new String(code.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                    paint.setShader(shader);
                } catch (IOException | IllegalArgumentException ex) {
                    shader = null;
                    android.util.Log.w("CRT", "Could not load the animated shader", ex);
                }
            }
            if (shader != null) {
                Colors colors = PALETTES.getOrDefault(next, PALETTES.get(DEFAULT_PALETTE));
                shader.setColorUniform("ink", colors.ink);
                shader.setColorUniform("paper", colors.paper);
                shader.setColorUniform("backdrop", colors.backdrop);
                shader.setFloatUniform("lightMode", colors.light ? 1 : 0);
                return;
            }

        }

        private void updateSignal(double dt) {
            float roll = 0;
            float tear = 0;
            float staticMix = 0;
            float gain = 1;
            if (flipStart >= 0) {
                double age = seconds - flipStart;
                if (age >= 0.22 && !changedChannel) {
                    changedChannel = true;
                    channel++;
                    for (int i = 0; i < seed.length; i++) {
                        double value = Math.sin(channel * (12.9898 + 37.629 * i) + i * 1.7) * 43758.5453;
                        seed[i] = (value - Math.floor(value)) * Math.PI * 2;
                    }
                    field.clear();
                }
                if (age >= 0.8) {
                    flipStart = -1;
                } else {
                    double progress = age / 0.8;
                    roll = (float) (progress < 0.5 ? 4 * progress * progress * progress
                            : 1 - Math.pow(2 * (1 - progress), 3) * 0.5);
                    tear = pulse(age, 0.5) * 0.6f;
                    staticMix = pulse(age, 0.55) * 0.75f;
                    gain = 1 - 0.3f * pulse(age, 0.8);
                }
            }
            int[] pixels = field.sample(4.3 + seconds * 0.5, dt, seed);
            if (shader == null) {
                Colors colors = PALETTES.getOrDefault(loadedPalette, PALETTES.get(DEFAULT_PALETTE));
                for (int i = 0; i < pixels.length; i++) {
                    float level = Color.red(pixels[i]) / 255f;
                    if (staticMix > 0) level = level * (1 - staticMix) +
                            (float) Math.random() * staticMix;
                    float mix = level * gain * 0.76f;
                    pixels[i] = Color.rgb(
                        Math.round(Color.red(colors.paper) + mix*(Color.red(colors.ink)-Color.red(colors.paper))),
                        Math.round(Color.green(colors.paper) + mix*(Color.green(colors.ink)-Color.green(colors.paper))),
                        Math.round(Color.blue(colors.paper) + mix*(Color.blue(colors.ink)-Color.blue(colors.paper))));
                }
                signal.setPixels(pixels, 0, CrtField.COLUMNS, 0, 0, CrtField.COLUMNS, CrtField.ROWS);
                return;
            }
            signal.setPixels(pixels, 0, CrtField.COLUMNS, 0, 0, CrtField.COLUMNS, CrtField.ROWS);
            BitmapShader sampler = new BitmapShader(signal, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            sampler.setFilterMode(BitmapShader.FILTER_MODE_NEAREST);
            shader.setInputBuffer("signalTexture", sampler);
            shader.setFloatUniform("seconds", (float) seconds);
            shader.setFloatUniform("roll", roll);
            shader.setFloatUniform("tear", tear);
            shader.setFloatUniform("staticMix", staticMix);
            shader.setFloatUniform("changeGain", gain);
        }

        private float pulse(double age, double duration) {
            return age > 0 && age < duration ? (float) Math.sin(Math.PI * age / duration) : 0;
        }

        private void draw(Canvas canvas) {
            int width = canvas.getWidth();
            int height = canvas.getHeight();
            if (shader != null) {
                shader.setFloatUniform("screenSize", width, height);
                canvas.drawRect(0, 0, width, height, paint);
            } else {
                float cover = Math.max(width / 16f, height / 9f);
                int left = Math.round((width - cover * 16) / 2);
                int top = Math.round((height - cover * 9) / 2);
                target.set(left, top, width - left, height - top);
                paint.setFilterBitmap(false);
                canvas.drawBitmap(signal, null, target, paint);
                paint.setColor(0x38000000);
                int step = Math.max(3, height / 200);
                for (int y = 0; y < height; y += step) canvas.drawRect(0, y, width, y+1, paint);
                paint.setColor(Color.WHITE);
            }
        }
    }
}
