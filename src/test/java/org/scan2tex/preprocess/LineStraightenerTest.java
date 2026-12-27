package org.scan2tex.preprocess;

import nu.pattern.OpenCV;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LineStraightenerTest {

    static {
        OpenCV.loadLocally();
    }

    private static double trueBase(double x) {
        double t = (x - 500.0) / 400.0;
        return 100.0 + 8.0 * t * t;
    }

    @Test
    void fitQuadraticRobustRecoversParabolaWithOutliers() {
        int n = 30;
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = 100.0 + i * (800.0 / (n - 1));
            ys[i] = trueBase(xs[i]);
            if (i % 3 == 0) {
                ys[i] += 10.0;
            }
        }

        double[] coeffs = LineStraightener.fitQuadraticRobust(xs, ys, 22.0);
        assertNotNull(coeffs, "Фит не вернул коэффициенты");

        for (double x : new double[]{100, 250, 400, 500, 600, 750, 900}) {
            double t = (x - coeffs[3]) / coeffs[4];
            double predicted = coeffs[0] + coeffs[1] * t + coeffs[2] * t * t;
            assertEquals(trueBase(x), predicted, 1.0,
                    "Предсказание для x=" + x + " отклоняется слишком сильно");
        }
    }

    @Test
    void fitQuadraticRobustReturnsNullForDegenerateInput() {
        double[] xs = {1, 2, 3, 4};
        double[] ys = {1, 2, 3, 4};
        assertNull(LineStraightener.fitQuadraticRobust(xs, ys));

        double[] flatXs = {5, 5, 5, 5, 5, 5};
        double[] flatYs = {1, 2, 3, 4, 5, 6};
        assertNull(LineStraightener.fitQuadraticRobust(flatXs, flatYs));
    }

    @Test
    void straightenPageProcessesSyntheticPage(@TempDir Path tmp) throws Exception {
        int rows = 600;
        int cols = 1200;
        Mat page = new Mat(rows, cols, CvType.CV_8UC1, new Scalar(255));

        double[] baselines = new double[]{200, 420};
        double curvature = 7.0;
        for (double y0 : baselines) {
            for (int i = 0; i < 24; i++) {
                double x = 120.0 + i * 40.0;
                double t = (x - 600.0) / 480.0;
                double base = y0 + curvature * t * t;
                int bottom = (int) Math.round(base);
                int top = bottom - 22;
                int extraDescender = (i % 4 == 0) ? 10 : 0;
                Imgproc.rectangle(page, new Point(x, top), new Point(x + 16, bottom + extraDescender),
                        new Scalar(0), -1);
            }
        }

        Path input = tmp.resolve("page_0001.png");
        assertTrue(Imgcodecs.imwrite(input.toString(), page));
        page.release();

        Path outputDir = tmp.resolve("out");
        Path debugDir = tmp.resolve("debug");
        LineStraightener straightener = new LineStraightener();
        var result = straightener.straightenPage(1, input, outputDir, debugDir);

        assertTrue(Files.exists(outputDir.resolve("page_0001_clean.png")));
        assertTrue(Files.exists(debugDir.resolve("lines_0001.jpg")));
        assertEquals(2, result.linesFound());
        assertEquals(2, result.linesStraightened());
        assertTrue(result.maxShiftPx() > 1.0);
    }

    @Test
    void snapGlyphBaselinesAlignsJitterWhilePreservingDescenders(@TempDir Path tmp) throws Exception {
        int rows = 200;
        int cols = 900;
        Mat page = new Mat(rows, cols, CvType.CV_8UC1, new Scalar(255));

        int baseY = 120;
        int[] jitters = {0, -2, 0, 1, 0, -2, 0, 6, 0, -1, 0, 0, 0, -2, 0, 8, 0, 0};
        for (int i = 0; i < jitters.length; i++) {
            int x = 80 + i * 42;
            int bottom = baseY + jitters[i];
            int top = (jitters[i] >= 5) ? baseY - 28 : bottom - 28;
            Imgproc.rectangle(page, new Point(x, top), new Point(x + 18, bottom), new Scalar(0), -1);
        }

        Path input = tmp.resolve("page_0001_clean.png");
        assertTrue(Imgcodecs.imwrite(input.toString(), page));
        page.release();

        Path outputDir = tmp.resolve("out");
        Path debugDir = tmp.resolve("debug");
        new LineStraightener().straightenPage(1, input, outputDir, debugDir);

        Mat out = Imgcodecs.imread(outputDir.resolve("page_0001_clean.png").toString(), Imgcodecs.IMREAD_GRAYSCALE);
        int commonBottom = -1;
        for (int i = 0; i < jitters.length; i++) {
            int x = 80 + i * 42 + 9;
            int maxY = -1;
            for (int y = 0; y < out.rows(); y++) {
                if (out.get(y, x)[0] < 128) {
                    maxY = y;
                }
            }
            if (jitters[i] >= 5) {
                assertTrue(maxY >= baseY + 5, "Descender glyph " + i + " was pulled up to " + maxY);
            } else {
                if (commonBottom == -1) {
                    commonBottom = maxY;
                } else {
                    assertEquals(commonBottom, maxY, "Non-descender glyph " + i + " not aligned");
                }
            }
        }
        out.release();
    }
}
