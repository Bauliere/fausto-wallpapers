package local.crtwallpaper.syzygy;

import java.util.Arrays;

/** The React Bits CRT Warp signal, sampled at the resolution of the phosphor grid. */
final class CrtField {
    static final int COLUMNS = 80;
    static final int ROWS = 25;
    private static final double FREQUENCY = 2.5;
    private static final double AMPLITUDE = 0.3;
    private final double[] xValues = new double[COLUMNS];
    private final double[] yValues = new double[ROWS];
    private final float[] phosphor = new float[COLUMNS * ROWS];
    private final int[] pixels = new int[phosphor.length];

    CrtField() {
        for (int col = 0; col < COLUMNS; col++) xValues[col] = coordinate(col, COLUMNS);
        for (int row = 0; row < ROWS; row++) yValues[row] = coordinate(row, ROWS);
    }

    private static double coordinate(int cell, int count) {
        return ((cell + 0.5) / count - 0.5) * FREQUENCY + 0.5;
    }

    void clear() {
        Arrays.fill(phosphor, 0);
    }

    int[] sample(double phase, double seconds, double[] seed) {
        double xShift = 0.5 * Math.sin(phase * 0.5 + seed[3]);
        double yShift = 0.5 * Math.cos(phase * 0.25 + seed[0] * 0.7);
        double yWave = Math.sin(phase * 0.5 + seed[2]);
        double xWave = Math.cos(phase * 0.2);
        double timeWave = Math.sin(phase);
        float decay = (float) Math.pow(0.4, seconds * 60);
        int index = 0;

        for (double y : yValues) {
            double yBase = 3 * Math.sin(1.6 * y + phase * 0.2 + seed[1]);
            double cy = y + yShift;
            double cy2 = cy * cy;
            for (double x : xValues) {
                double cx = x + xShift;
                double cx2 = cx * cx;
                double signal = 0.7 * Math.sin(0.5 * x + phase * 0.2 + seed[0]) + yBase
                        + Math.sin(10 * (y * yWave + x * xWave) + phase * 0.5)
                        + 0.4 * Math.sin(Math.sqrt(100 * cx2 + 100 * cy2 + 1) + phase)
                        + 0.9 * Math.sin(Math.sqrt(75 * cx2 + 25 * cy2 + 1) + phase)
                        - 1.4 * Math.sin(Math.sqrt(256 * cx2 + 25 * cy2 + 1) + phase)
                        + 0.3 * Math.sin(0.5 * y + x + timeWave);
                double wave = 0.5 + 0.499 * Math.sin(signal * AMPLITUDE);
                float level = (float) (Math.floor(wave * 3) * 0.5);
                float light = Math.max(level, phosphor[index] * decay - 0.004f);
                phosphor[index] = light;
                pixels[index++] = 0xff000000 | (Math.round(255 * light) << 16)
                        | (Math.round(255 * light * light) << 8);
            }
        }
        return pixels;
    }
}
