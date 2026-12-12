package local.syzygy.halftone;

import android.app.WallpaperColors;
import android.app.WallpaperManager;
import android.content.*;
import android.graphics.*;
import android.os.*;
import android.service.wallpaper.WallpaperService;
import android.util.Log;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.SurfaceHolder;
import android.view.ViewConfiguration;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

public final class HalftoneWallpaper extends WallpaperService {
    private static final String DEFAULT = "oh-no-syzygy";
    private static final int PERIOD_MS = 8 * 96000;

    private static final class Palette {
        final int paper, ink, highlight;
        final boolean light;
        final WallpaperColors reported;

        Palette(int paper, int ink, int highlight, int accent, boolean light) {
            this.paper = paper;
            this.ink = ink;
            this.highlight = highlight;
            this.light = light;
            reported = new WallpaperColors(Color.valueOf(accent), Color.valueOf(ink),
                    Color.valueOf(paper), light ? WallpaperColors.HINT_SUPPORTS_DARK_TEXT
                                                : WallpaperColors.HINT_SUPPORTS_DARK_THEME);
        }
    }

    private static final Map<String, Palette> PALETTES = Map.of(
        "oh-no-syzygy", new Palette(0xFF25192A, 0xFFAA324C, 0xFFE3DEEE, 0xFFAC9AAF, false),
        "gris-violeta", new Palette(0xFF14131B, 0xFFC755F7, 0xFFE0C9FF, 0xFFC7A5F4, false),
        "plata-sobre-negro", new Palette(0xFF0A0A0C, 0xFFA8A8C1, 0xFFFFFFFF, 0xFFD9DAE4, false),
        "dante-technicolor-dark", new Palette(0xFF232223, 0xFFA4433F, 0xFFFBFAFB, 0xFFA4433F, false),
        "dante-technicolor-light", new Palette(0xFFFFFFFF, 0xFFA4433F, 0xFF232223, 0xFFA4433F, true));

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Set<TramaEngine> engines = new HashSet<>();
    private volatile DailyRotation rotation;
    private SharedPreferences preferences;
    private final Runnable rollover = this::checkClock;
    private final BroadcastReceiver clockChanges = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { checkClock(); }
    };
    private volatile int taps;
    private PaletteLink link;

    @Override public void onCreate() {
        super.onCreate();
        preferences = getSharedPreferences("wallpaper", MODE_PRIVATE);
        String saved = preferences.getString("palette", DEFAULT);
        DailyRotation.Scene scene = DailyRotation.Scene.CRT;
        try { scene = DailyRotation.Scene.valueOf(preferences.getString("scene", "CRT")); }
        catch (IllegalArgumentException ignored) { }
        long today = DailyRotation.date(ZonedDateTime.now()).toEpochDay();
        rotation = new DailyRotation(preferences.getLong("rotationDay", today), scene, saved,
                preferences.getString("launcherPalette", preferences.contains("palette") ? saved : ""));
        if (!preferences.contains("rotationDay")) save(rotation);
        IntentFilter clocks = new IntentFilter(Intent.ACTION_TIME_CHANGED);
        clocks.addAction(Intent.ACTION_TIMEZONE_CHANGED);
        clocks.addAction(Intent.ACTION_DATE_CHANGED);
        registerReceiver(clockChanges, clocks, Context.RECEIVER_NOT_EXPORTED);
        checkClock();
    }

    @Override public void onDestroy() {
        unregisterReceiver(clockChanges);
        main.removeCallbacks(rollover);
        super.onDestroy();
    }

    private void save(DailyRotation state) {
        preferences.edit().putLong("rotationDay", state.day).putString("scene", state.scene.name())
                .putString("palette", state.palette).putString("launcherPalette", state.launcherPalette).apply();
    }

    private void checkClock() {
        ZonedDateTime now = ZonedDateTime.now();
        publish(rotation.at(DailyRotation.date(now).toEpochDay()));
        long delay = Duration.between(now, DailyRotation.nextBoundary(now)).toMillis();
        main.removeCallbacks(rollover);
        main.postDelayed(rollover, Math.max(1, delay + 1));
    }

    @Override public Engine onCreateEngine() { return new TramaEngine(); }

    private void sync(String next) {
        if (engines.isEmpty()) return;
        publish(rotation.at(DailyRotation.date(ZonedDateTime.now()).toEpochDay()).fromLauncher(next));
    }

    private void publish(DailyRotation next) {
        DailyRotation previous = rotation;
        if (next == previous) return;
        rotation = next;
        save(next);
        if (next.scene == previous.scene && next.palette.equals(previous.palette)) return;
        for (TramaEngine engine : engines) {
            if (!engine.isPreview()) engine.notifyColorsChanged();
            engine.refresh();
        }
    }

    private String status() {
        WallpaperManager wm = getSystemService(WallpaperManager.class);
        DailyRotation state = rotation;
        return "version=2.1\neffect=" + (state.scene == DailyRotation.Scene.CRT ? "crt" : "jr-rayos")
                + "\nday=" + java.time.LocalDate.ofEpochDay(state.day)
                + "\ntaps=" + taps + "\npalette=" + state.palette
                + "\nhome=" + color(wm, WallpaperManager.FLAG_SYSTEM)
                + "\nlock=" + color(wm, WallpaperManager.FLAG_LOCK) + "\n";
    }

    private String color(WallpaperManager manager, int which) {
        WallpaperColors colors = manager.getWallpaperColors(which);
        return colors == null ? "none" : String.format(Locale.ROOT, "#%06X",
                colors.getPrimaryColor().toArgb() & 0xFFFFFF);
    }

    private final class TramaEngine extends Engine {
        private final HandlerThread worker = new HandlerThread("Trama render");
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final Runnable frame = this::drawFrame;
        private Handler render;
        private volatile SurfaceHolder surface;
        private volatile boolean visible;
        private volatile boolean destroyed;
        private Bitmap fallback;
        private RuntimeShader shader;
        private String loaded;
        private boolean initialized;
        private CrtRenderer crt;
        private long elapsed, previous;
        private final Rect target = new Rect();
        private GestureDetector gestures;
        private static final int MASK_WIDTH = 64;
        private int maskHeight;
        private int[] maskPixels;
        private int photoWidth, photoHeight;
        private final Pulse[] pulses = {new Pulse("tapA"), new Pulse("tapB")};
        private int nextPulse;

        private final class Pulse {
            final String uniform;
            float u, v, shape;
            long start = -1;
            Pulse(String uniform) { this.uniform = uniform; }

            void upload(long now) {
                float age = start < 0 ? -1f : (now - start) / 1000f;
                boolean active = age >= 0 && age < 3.6f;
                shader.setFloatUniform(uniform, u, v, active ? age : -1f, shape);
            }
        }

        @Override public void onCreate(SurfaceHolder holder) {
            super.onCreate(holder);
            setOffsetNotificationsEnabled(false);
            setTouchEventsEnabled(true);
            worker.start();
            render = new Handler(worker.getLooper());
            gestures = new GestureDetector(HalftoneWallpaper.this,
                    new GestureDetector.SimpleOnGestureListener() {
                @Override public boolean onDown(MotionEvent event) { return true; }

                @Override public boolean onSingleTapUp(MotionEvent event) {
                    SurfaceHolder holder = surface;
                    if (!visible || destroyed || holder == null ||
                            event.getEventTime() - event.getDownTime() >= ViewConfiguration.getLongPressTimeout())
                        return false;
                    Rect bounds = holder.getSurfaceFrame();
                    int width = bounds.width(), height = bounds.height();
                    if (width <= 0 || height <= 0) return false;
                    float x = event.getX(), y = event.getY();
                    if (!isPreview()) taps++;
                    render.post(() -> startPulse(x, y, width, height));
                    return true;
                }
            });
            gestures.setOnDoubleTapListener(null);
            engines.add(this);
            if (!isPreview()) {
                if (link == null) {
                    link = new PaletteLink(name -> main.post(() -> sync(name)), HalftoneWallpaper.this::status);
                    link.start();
                }
            }
        }

        @Override public void onTouchEvent(MotionEvent event) {
            if (visible && !destroyed && gestures != null) gestures.onTouchEvent(event);
        }

        private void startPulse(float x, float y, int width, int height) {
            if (!visible || destroyed || surface == null) return;
            if (rotation.scene == DailyRotation.Scene.CRT) {
                if (crt == null) crt = new CrtRenderer(getAssets());
                crt.tap();
                refresh();
                return;
            }
            if (!initialized) initialize();
            if (maskPixels == null || shader == null) return;
            float scale = Math.min(1.0f * width / photoWidth, 1.33f * height / photoHeight);
            float w = photoWidth * scale, h = photoHeight * scale;
            float u = (x - (width - w) * 0.5f) / w, v = (y - height + h) / h;
            int col = (int) Math.floor(u * MASK_WIDTH), row = (int) Math.floor(v * maskHeight);
            Pulse pulse = pulses[nextPulse];
            pulse.u = u;
            pulse.v = v;
            // Empty wallpaper taps open the nearest part of the silhouette.
            if (col < 0 || col >= MASK_WIDTH || row < 0 || row >= maskHeight ||
                    Color.red(maskPixels[row * MASK_WIDTH + col]) < 128) {
                float best = Float.POSITIVE_INFINITY;
                for (int i = 0; i < maskPixels.length; i++) {
                    if (Color.red(maskPixels[i]) < 128) continue;
                    float cx = (i % MASK_WIDTH + 0.5f) / MASK_WIDTH;
                    float cy = (i / MASK_WIDTH + 0.5f) / maskHeight;
                    float dx = (cx - u) * w, dy = (cy - v) * h;
                    float d2 = dx * dx + dy * dy;
                    if (d2 < best) {
                        best = d2;
                        pulse.u = cx;
                        pulse.v = cy;
                    }
                }
            }
            pulse.shape = (float) java.util.concurrent.ThreadLocalRandom.current().nextDouble(2 * Math.PI);
            pulse.start = SystemClock.uptimeMillis();
            nextPulse = (nextPulse + 1) % pulses.length;
            refresh();
        }

        @Override public void onSurfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            super.onSurfaceChanged(holder, format, width, height);
            surface = holder;
            refresh();
        }

        @Override public void onVisibilityChanged(boolean shown) {
            visible = shown;
            if (shown) checkClock();
            if (!shown && render != null) render.post(() -> {
                previous = 0;
                for (Pulse pulse : pulses) pulse.start = -1;
            });
            refresh();
        }

        @Override public void onSurfaceRedrawNeeded(SurfaceHolder holder) { refresh(); }

        @Override public void onSurfaceDestroyed(SurfaceHolder holder) {
            surface = null;
            refresh();
            super.onSurfaceDestroyed(holder);
        }

        @Override public WallpaperColors onComputeColors() { return PALETTES.get(rotation.palette).reported; }

        @Override public void onDestroy() {
            destroyed = true;
            visible = false;
            surface = null;
            render.removeCallbacksAndMessages(null);
            worker.quitSafely();
            engines.remove(this);
            if (engines.stream().noneMatch(engine -> !engine.isPreview()) && link != null) {
                link.close();
                link = null;
            }
            super.onDestroy();
        }

        private void refresh() {
            if (render == null) return;
            render.removeCallbacks(frame);
            if (visible && surface != null && !destroyed) render.post(frame);
        }

        private Bitmap bitmap(String filename) throws IOException {
            try (InputStream input = getAssets().open(filename)) {
                Bitmap result = BitmapFactory.decodeStream(input);
                if (result == null) throw new IOException(filename);
                return result;
            }
        }

        private BitmapShader sampler(Bitmap bitmap) {
            BitmapShader input = new BitmapShader(bitmap, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP);
            input.setFilterMode(BitmapShader.FILTER_MODE_LINEAR);
            return input;
        }

        private void initialize() {
            initialized = true;
            try (InputStream code = getAssets().open("trama.agsl")) {
                RuntimeShader effect = new RuntimeShader(new String(code.readAllBytes(), StandardCharsets.UTF_8));
                Bitmap original = bitmap("SYZYGY.jpeg");
                Bitmap mask = bitmap("silueta.png");
                photoWidth = original.getWidth();
                photoHeight = original.getHeight();
                maskHeight = Math.round(MASK_WIDTH * ((float) mask.getHeight() / mask.getWidth()));
                Bitmap grid = Bitmap.createScaledBitmap(mask, MASK_WIDTH, maskHeight, true);
                maskPixels = new int[MASK_WIDTH * maskHeight];
                grid.getPixels(maskPixels, 0, MASK_WIDTH, 0, 0, MASK_WIDTH, maskHeight);
                effect.setInputShader("photo", sampler(original));
                effect.setInputShader("matte", sampler(mask));
                effect.setFloatUniform("photoSize", original.getWidth(), original.getHeight());
                effect.setFloatUniform("matteScale", (float) mask.getWidth() / original.getWidth(),
                        (float) mask.getHeight() / original.getHeight());
                shader = effect;
                paint.setShader(shader);
            } catch (IOException | IllegalArgumentException e) {
                Log.w("SYZYGY", "Loading static halftone fallback", e);
            }
        }

        private void setPalette(String next) {
            Palette tones = PALETTES.get(next);
            loaded = next;
            if (shader != null) {
                shader.setColorUniform("paper", tones.paper);
                shader.setColorUniform("ink", tones.ink);
                shader.setColorUniform("highlight", tones.highlight);
                shader.setFloatUniform("lightPaper", tones.light ? 1f : 0f);
            } else {
                try { fallback = bitmap("poster/" + next + ".png"); }
                catch (IOException e) { Log.w("SYZYGY", "Missing poster", e); }
            }
        }

        private void drawFrame() {
            SurfaceHolder holder = surface;
            if (holder == null || !visible || destroyed) return;
            DailyRotation state = rotation;
            boolean showCrt = state.scene == DailyRotation.Scene.CRT;
            if (showCrt && crt == null) crt = new CrtRenderer(getAssets());
            String next = state.palette;
            if (!showCrt) {
                if (!initialized) initialize();
                if (!next.equals(loaded)) setPalette(next);
            }
            long now = SystemClock.uptimeMillis();
            long delta = previous == 0 ? 0 : now - previous;
            if (!showCrt) elapsed = (elapsed + delta) % PERIOD_MS;
            previous = now;
            Canvas canvas = null;
            try {
                canvas = holder.lockHardwareCanvas();
                int w = canvas.getWidth(), h = canvas.getHeight();
                if (showCrt) {
                    crt.render(canvas, next, delta);
                } else if (shader != null) {
                    for (Pulse pulse : pulses) pulse.upload(now);
                    shader.setFloatUniform("screenSize", w, h);
                    shader.setFloatUniform("seconds", elapsed / 1000f);
                    canvas.drawRect(0, 0, w, h, paint);
                } else if (fallback != null) {
                    canvas.drawColor(PALETTES.get(next).paper);
                    float scale = Math.min((float) w / fallback.getWidth(), (float) h / fallback.getHeight());
                    int fw = Math.round(fallback.getWidth() * scale);
                    target.set((w - fw) / 2, h - Math.round(fallback.getHeight() * scale), (w + fw) / 2, h);
                    canvas.drawBitmap(fallback, null, target, paint);
                } else canvas.drawColor(PALETTES.get(next).paper);
            } catch (IllegalStateException | IllegalArgumentException transientSurface) {
                // The system can switch surfaces between the visibility callback and this frame.
            } finally {
                if (canvas != null) {
                    try { holder.unlockCanvasAndPost(canvas); }
                    catch (IllegalStateException | IllegalArgumentException ignored) { }
                }
            }
            if (surface != holder || !visible || destroyed) return;
            if (!showCrt && shader == null && canvas != null) return;
            long delay = showCrt ? 17 : 33;
            if (getSystemService(PowerManager.class).isPowerSaveMode()) delay = showCrt ? 33 : 67;
            render.removeCallbacks(frame);
            render.postAtTime(frame, Math.max(now + delay, SystemClock.uptimeMillis() + 1));
        }
    }
}
