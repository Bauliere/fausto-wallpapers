package local.syzygy.rayos;

import android.app.WallpaperColors;
import android.app.WallpaperManager;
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
            Color a = Color.valueOf(accent), b = Color.valueOf(ink), c = Color.valueOf(paper);
            int hint = light ? WallpaperColors.HINT_SUPPORTS_DARK_TEXT : WallpaperColors.HINT_SUPPORTS_DARK_THEME;
            reported = Build.VERSION.SDK_INT >= 31 ? new WallpaperColors(a,b,c,hint) : new WallpaperColors(a,b,c);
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
    private volatile String selected = DEFAULT;
    private volatile int taps;
    private PaletteLink link;

    @Override public void onCreate() {
        super.onCreate();
        String saved = getSharedPreferences("wallpaper", MODE_PRIVATE).getString("palette", DEFAULT);
        selected = PALETTES.containsKey(saved) ? saved : DEFAULT;
    }

    @Override public Engine onCreateEngine() { return new TramaEngine(); }

    private void sync(String next) {
        if (!PALETTES.containsKey(next) || next.equals(selected) || engines.isEmpty()) return;
        selected = next;
        getSharedPreferences("wallpaper", MODE_PRIVATE).edit().putString("palette", next).apply();
        for (TramaEngine engine : engines) {
            engine.notifyColorsChanged();
            engine.refresh();
        }
    }

    private String status() {
        WallpaperManager wm = getSystemService(WallpaperManager.class);
        return "version=1.1\neffect=jr-rayos\ntaps=" + taps + "\npalette=" + selected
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
        private Bitmap fallback, cutout;
        private final Path revealPath = new Path();
        private final RectF portraitRect = new RectF();
        private RuntimeShader shader;
        private String loaded;
        private boolean initialized;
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
            if (!isPreview()) {
                engines.add(this);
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
            if (!initialized) initialize();
            if (maskPixels == null) return;
            if (cutout != null && fallback != null) {
                float fit = Math.min((float) width / fallback.getWidth(), (float) height / fallback.getHeight());
                int fw = Math.round(fallback.getWidth()*fit), fh = Math.round(fallback.getHeight()*fit);
                x -= (width-fw)/2f;
                y -= height-fh;
                width = fw;
                height = fh;
            }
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

        @Override public WallpaperColors onComputeColors() { return PALETTES.get(selected).reported; }

        @Override public void onDestroy() {
            destroyed = true;
            visible = false;
            surface = null;
            render.removeCallbacksAndMessages(null);
            worker.quitSafely();
            if (engines.remove(this) && engines.isEmpty() && link != null) {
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
                Bitmap original = bitmap("SYZYGY.jpeg");
                Bitmap mask = bitmap("silueta.png");
                photoWidth = original.getWidth();
                photoHeight = original.getHeight();
                maskHeight = Math.round(MASK_WIDTH * ((float) mask.getHeight() / mask.getWidth()));
                Bitmap grid = Bitmap.createScaledBitmap(mask, MASK_WIDTH, maskHeight, true);
                maskPixels = new int[MASK_WIDTH * maskHeight];
                grid.getPixels(maskPixels, 0, MASK_WIDTH, 0, 0, MASK_WIDTH, maskHeight);
                if (Build.VERSION.SDK_INT < 33) {
                    cutout = bitmap("portrait.webp");
                    return;
                }
                RuntimeShader effect = new RuntimeShader(new String(code.readAllBytes(), StandardCharsets.UTF_8));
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

        private void drawLegacyReveal(Canvas canvas, long now) {
            float w = target.width(), h = target.height();
            float scale = Math.min(w / photoWidth, 1.33f * h / photoHeight);
            float pw = scale * photoWidth, ph = scale * photoHeight;
            float left = target.left + (w-pw)*0.5f, bottom = target.bottom;
            portraitRect.set(left, bottom-ph, left+pw, bottom);
            double phase = (elapsed % 96000) * Math.PI / 16000.0;
            float start = bottom - ph + ph * (float)(0.65 + 0.68*Math.cos(phase));
            revealPath.rewind();
            revealPath.moveTo(left, bottom-ph);
            revealPath.lineTo(left, start);
            for (int i=1; i<=48; i++) {
                float u = i/48f;
                revealPath.lineTo(left + pw*u, start + 0.08f*ph*(float)Math.sin(6*u + phase));
            }
            revealPath.lineTo(left+pw,bottom-ph);
            revealPath.close();
            revealPath.setFillType(Path.FillType.WINDING);
            for (Pulse pulse : pulses) {
                float age = (now-pulse.start)/1000f;
                if (pulse.start < 0 || age < 0 || age >= 3.6f) continue;
                float r = w * 0.24f * (float)Math.sin(Math.PI * age / 3.6);
                revealPath.addCircle(left+pw*pulse.u, bottom-ph+ph*pulse.v, r, Path.Direction.CCW);
            }
            int restore = canvas.save();
            canvas.clipPath(revealPath);
            canvas.drawBitmap(cutout, null, portraitRect, paint);
            canvas.restoreToCount(restore);
        }

        private void drawFrame() {
            SurfaceHolder holder = surface;
            if (holder == null || !visible || destroyed) return;
            if (!initialized) initialize();
            String next = selected;
            if (!next.equals(loaded)) setPalette(next);
            long now = SystemClock.uptimeMillis();
            if (previous != 0) elapsed = (elapsed + now - previous) % PERIOD_MS;
            previous = now;
            Canvas canvas = null;
            try {
                canvas = holder.lockHardwareCanvas();
                int w = canvas.getWidth(), h = canvas.getHeight();
                if (shader != null) {
                    for (Pulse pulse : pulses) pulse.upload(now);
                    shader.setFloatUniform("screenSize", w, h);
                    shader.setFloatUniform("seconds", elapsed / 1000f);
                    canvas.drawRect(0, 0, w, h, paint);
                } else if (fallback != null) {
                    canvas.drawColor(PALETTES.get(next).paper);
                    // Fit the poster and its portrait in the same coordinate system.
                    float scale = Math.min((float) w / fallback.getWidth(), (float) h / fallback.getHeight());
                    int fw = Math.round(fallback.getWidth() * scale);
                    target.set((w-fw)/2, h-Math.round(fallback.getHeight()*scale), (w+fw)/2, h);
                    canvas.drawBitmap(fallback, null, target, paint);
                    if (cutout != null) drawLegacyReveal(canvas, now);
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
            if (shader == null && cutout == null && canvas != null) return;
            long delay = getSystemService(PowerManager.class).isPowerSaveMode() ? 67 : 33;
            render.removeCallbacks(frame);
            render.postAtTime(frame, Math.max(now + delay, SystemClock.uptimeMillis() + 1));
        }
    }
}
