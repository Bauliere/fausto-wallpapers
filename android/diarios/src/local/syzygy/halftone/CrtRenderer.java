package local.syzygy.halftone;

import android.content.res.AssetManager;
import android.graphics.*;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;

final class CrtRenderer {
    private final AssetManager assets;
    private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG);
    private final Rect target = new Rect();
    private final CrtField field = new CrtField();
    private final double[] seed = new double[4];
    private final Bitmap signal = Bitmap.createBitmap(CrtField.COLUMNS, CrtField.ROWS, Bitmap.Config.ARGB_8888);
    private RuntimeShader shader;
    private Bitmap texture;
    private String loadedPalette;
    private double seconds, flipStart = -1;
    private int channel;
    private boolean changedChannel;
    private static final String DEFAULT_PALETTE = "oh-no-syzygy";
    private static final class Colors {
        final int ink;
        final int paper;
        final int backdrop;
        final boolean light;

        Colors(int ink, int paper, int backdrop, boolean light) {
            this.ink = ink;
            this.paper = paper;
            this.backdrop = backdrop;
            this.light = light;
        }
    }
    private static final Map<String, Colors> PALETTES = Map.of(
            "gris-violeta", new Colors(0xFFC755F7, 0xFF120F17, 0xFF14131B, false),
            "plata-sobre-negro", new Colors(0xFFA8A8C1, 0xFF0A0A0C, 0xFF0A0A0C, false),
            "dante-technicolor-light", new Colors(0xFFA4433F, 0xFFFFFFFF, 0xFFFFFFFF, true),
            "dante-technicolor-dark", new Colors(0xFFA4433F, 0xFF232223, 0xFF232223, false),
            "oh-no-syzygy", new Colors(0xFFAA324C, 0xFF25192A, 0xFF342D45, false)
    );

    CrtRenderer(AssetManager assets) { this.assets = assets; }

    void tap() { flipStart = seconds; changedChannel = false; }

    void render(Canvas canvas, String palette, long deltaMillis) {
        if (!palette.equals(loadedPalette)) loadPalette(palette);
        double dt = deltaMillis > 0 && deltaMillis < 150 ? deltaMillis / 1000.0 : 1.0 / 60.0;
        seconds += dt;
        if (shader != null) updateSignal(dt);
        draw(canvas);
    }
    private void loadPalette(String next) {
        loadedPalette = next;
        if (shader == null) {
            try (InputStream code = assets.open("crt/warp.agsl")) {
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
        try (InputStream png = assets.open("crt/" + next + ".png")) {
            texture = BitmapFactory.decodeStream(png);
        } catch (IOException ex) {
            texture = null;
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
        } else if (texture != null) {
            float scale = Math.max((float) width / texture.getWidth(), (float) height / texture.getHeight());
            int scaledWidth = Math.round(texture.getWidth() * scale);
            int scaledHeight = Math.round(texture.getHeight() * scale);
            int left = (width - scaledWidth) / 2;
            int top = (height - scaledHeight) / 2;
            target.set(left, top, left + scaledWidth, top + scaledHeight);
            canvas.drawBitmap(texture, null, target, paint);
        } else {
            canvas.drawColor(Color.rgb(20, 19, 27));
        }
    }
}
