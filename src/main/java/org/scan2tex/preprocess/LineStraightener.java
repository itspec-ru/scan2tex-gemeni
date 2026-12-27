package org.scan2tex.preprocess;

import nu.pattern.OpenCV;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.MatOfPoint;
import org.opencv.core.Point;
import org.opencv.core.Rect;
import org.opencv.core.Scalar;
import org.opencv.core.Size;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * Finds text lines on preprocessed grayscale pages, fits a robust quadratic baseline
 * ignoring Cyrillic descenders (р, у, ф, д, ц, щ, з), physically shifts pixel columns
 * vertically to straighten curved lines, and writes a debug overlay image.
 */
public class LineStraightener {

    static {
        OpenCV.loadLocally();
    }

    private static final int MIN_PAGE_INK = 50;
    private static final int MIN_LINE_WIDTH = 40;
    private static final int MIN_LINE_HEIGHT = 10;
    private static final int MAX_LINE_HEIGHT = 200;
    private static final int MIN_LINE_INK = 30;
    private static final int MIN_ANCHORS = 5;
    private static final double MIN_LINE_SPAN_PX = 120.0;
    private static final double MIN_SHIFT_TO_WARP_PX = 0.75;
    private static final double MAX_SAFE_SHIFT_PX = 25.0;
    private static final double MAX_SAFE_RMS_PX = 5.0;
    private static final int DEBUG_MAX_HEIGHT = 1400;
    private static final int IRLS_ITERATIONS = 5;
    private static final int LOCAL_NEIGHBORS = 7;
    private static final int MAX_GLYPH_SNAP_UP_PX = 2;
    private static final int MAX_GLYPH_SNAP_DOWN_PX = 3;
    private static final int ANTI_ALIAS_INK_THRESHOLD = 245;

    public record StraightenResult(int pageNum, int linesFound, int linesStraightened, double maxShiftPx) {}

    private record Anchor(double x, double y) {}

    private record LineCandidate(Rect box, List<Anchor> anchors, double medianHeight) {}

    private record LineFit(
            Rect box,
            int xMin,
            int xMax,
            double[] coeffs,
            double yTarget,
            double maxAbsShift,
            double rms,
            boolean warp,
            boolean skipped
    ) {}

    public StraightenResult straightenPage(int pageNum, Path inputPng, Path outputDir, Path debugDir) throws IOException {
        Files.createDirectories(outputDir);
        Files.createDirectories(debugDir);

        Mat gray = Imgcodecs.imread(inputPng.toString(), Imgcodecs.IMREAD_GRAYSCALE);
        if (gray.empty()) {
            throw new IOException("Не удалось загрузить изображение: " + inputPng);
        }

        Path outPath = outputDir.resolve(String.format("page_%04d_clean.png", pageNum));
        Path dbgPath = debugDir.resolve(String.format("lines_%04d.jpg", pageNum));

        Mat binaryInv = new Mat();
        try {
            Imgproc.threshold(gray, binaryInv, 128, 255, Imgproc.THRESH_BINARY_INV);
            if (Core.countNonZero(binaryInv) < MIN_PAGE_INK) {
                Imgcodecs.imwrite(outPath.toString(), gray);
                saveDebugOverlay(gray, List.of(), "LINES | empty/skipped", dbgPath);
                return new StraightenResult(pageNum, 0, 0, 0.0);
            }

            List<Rect> lineBoxes = detectLineBoxes(binaryInv);
            List<LineFit> fits = new ArrayList<>();
            int warpedCount = 0;
            double pageMaxShift = 0.0;

            for (Rect box : lineBoxes) {
                LineCandidate candidate = extractAnchors(binaryInv, box);
                if (candidate == null) {
                    continue;
                }
                LineFit fit = fitLine(candidate);
                if (fit == null) {
                    continue;
                }
                fits.add(fit);
                if (fit.warp()) {
                    warpedCount++;
                    pageMaxShift = Math.max(pageMaxShift, fit.maxAbsShift());
                }
            }

            Mat macroStraightened = warpLines(gray, lineBoxes, fits);
            Mat straightened = snapGlyphBaselines(macroStraightened, lineBoxes, fits);
            macroStraightened.release();
            try {
                Imgcodecs.imwrite(outPath.toString(), straightened);
            } finally {
                straightened.release();
            }

            String label = String.format("LINES | found=%d | warped=%d | maxShift=%.1fpx",
                    fits.size(), warpedCount, pageMaxShift);
            saveDebugOverlay(gray, fits, label, dbgPath);

            return new StraightenResult(pageNum, fits.size(), warpedCount, pageMaxShift);
        } finally {
            binaryInv.release();
            gray.release();
        }
    }

    private List<Rect> detectLineBoxes(Mat binaryInv) {
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(45, 3));
        Mat dilated = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.dilate(binaryInv, dilated, kernel);
            Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);

            List<Rect> boxes = new ArrayList<>();
            for (MatOfPoint contour : contours) {
                Rect r = Imgproc.boundingRect(contour);
                contour.release();
                if (r.width < MIN_LINE_WIDTH || r.height < MIN_LINE_HEIGHT || r.height > MAX_LINE_HEIGHT) {
                    continue;
                }
                Mat roi = binaryInv.submat(r);
                try {
                    if (Core.countNonZero(roi) >= MIN_LINE_INK) {
                        boxes.add(r);
                    }
                } finally {
                    roi.release();
                }
            }
            boxes.sort(Comparator.comparingDouble(r -> r.y + r.height / 2.0));
            return boxes;
        } finally {
            kernel.release();
            dilated.release();
            hierarchy.release();
        }
    }

    private LineCandidate extractAnchors(Mat binaryInv, Rect box) {
        Mat roi = binaryInv.submat(box);
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        try {
            int count = Imgproc.connectedComponentsWithStats(roi, labels, stats, centroids, 8, CvType.CV_32S);
            if (count <= 1) {
                return null;
            }
            int[] statsData = new int[count * 5];
            stats.get(0, 0, statsData);

            List<Double> heightsForMedian = new ArrayList<>();
            for (int i = 1; i < count; i++) {
                int base = i * 5;
                int w = statsData[base + Imgproc.CC_STAT_WIDTH];
                int h = statsData[base + Imgproc.CC_STAT_HEIGHT];
                int area = statsData[base + Imgproc.CC_STAT_AREA];
                if (area < 8 || h < 5 || w < 2) {
                    continue;
                }
                if (h >= 8) {
                    heightsForMedian.add((double) h);
                }
            }
            if (heightsForMedian.size() < MIN_ANCHORS) {
                return null;
            }

            double medH = percentile(heightsForMedian, 0.50);
            double minH = 0.55 * medH;
            double maxH = 1.80 * medH;

            List<Anchor> anchors = new ArrayList<>();
            double minX = Double.POSITIVE_INFINITY;
            double maxX = Double.NEGATIVE_INFINITY;
            for (int i = 1; i < count; i++) {
                int base = i * 5;
                int left = statsData[base + Imgproc.CC_STAT_LEFT];
                int top = statsData[base + Imgproc.CC_STAT_TOP];
                int w = statsData[base + Imgproc.CC_STAT_WIDTH];
                int h = statsData[base + Imgproc.CC_STAT_HEIGHT];
                int area = statsData[base + Imgproc.CC_STAT_AREA];
                if (w < 3 || area < 20 || h < minH || h > maxH) {
                    continue;
                }
                double ax = box.x + left + w / 2.0;
                double ay = box.y + top + h;
                anchors.add(new Anchor(ax, ay));
                minX = Math.min(minX, ax);
                maxX = Math.max(maxX, ax);
            }

            if (anchors.size() < MIN_ANCHORS || (maxX - minX) < MIN_LINE_SPAN_PX) {
                return null;
            }
            return new LineCandidate(box, anchors, medH);
        } finally {
            roi.release();
            labels.release();
            stats.release();
            centroids.release();
        }
    }

    private LineFit fitLine(LineCandidate candidate) {
        List<Anchor> anchors = candidate.anchors();
        int n = anchors.size();
        double[] xs = new double[n];
        double[] ys = new double[n];
        for (int i = 0; i < n; i++) {
            xs[i] = anchors.get(i).x();
            ys[i] = anchors.get(i).y();
        }

        double[] coeffs = fitQuadraticRobust(xs, ys, candidate.medianHeight());
        if (coeffs == null) {
            return null;
        }

        double downTol = Math.max(2.5, 0.14 * candidate.medianHeight());
        double upTol = Math.max(3.5, 0.22 * candidate.medianHeight());

        double sumSq = 0.0;
        int inliers = 0;
        for (int i = 0; i < n; i++) {
            double res = ys[i] - evalCurve(coeffs, xs[i]);
            if (res >= -upTol && res <= downTol) {
                sumSq += res * res;
                inliers++;
            }
        }
        double rms = inliers > 0 ? Math.sqrt(sumSq / inliers) : Double.POSITIVE_INFINITY;

        Rect box = candidate.box();
        int xMin = box.x;
        int xMax = box.x + box.width;

        double sumY = 0.0;
        int samples = 0;
        for (int x = xMin; x <= xMax; x += 4) {
            sumY += evalCurve(coeffs, x);
            samples++;
        }
        if (samples == 0) {
            return null;
        }
        double yTarget = sumY / samples;

        double maxAbsShift = 0.0;
        for (int x = xMin; x <= xMax; x += 2) {
            maxAbsShift = Math.max(maxAbsShift, Math.abs(yTarget - evalCurve(coeffs, x)));
        }
        maxAbsShift = Math.max(maxAbsShift, Math.abs(yTarget - evalCurve(coeffs, xMax)));

        boolean unsafe = maxAbsShift > MAX_SAFE_SHIFT_PX || rms > MAX_SAFE_RMS_PX;
        boolean warp = !unsafe && maxAbsShift >= MIN_SHIFT_TO_WARP_PX;

        return new LineFit(box, xMin, xMax, coeffs, yTarget, maxAbsShift, rms, warp, unsafe);
    }

    /**
     * Fits a robust quadratic baseline y(t) = c0 + c1*t + c2*t^2 where t = (x - xCenter) / xScale,
     * rejecting downward descender outliers and upward floating glyphs.
     *
     * @return {c0, c1, c2, xCenter, xScale}, or null if fitting is not possible.
     */
    static double[] fitQuadraticRobust(double[] xs, double[] ys) {
        return fitQuadraticRobust(xs, ys, 18.0);
    }

    static double[] fitQuadraticRobust(double[] xs, double[] ys, double medianHeight) {
        int n = xs.length;
        if (n < MIN_ANCHORS || ys.length != n) {
            return null;
        }

        double minX = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY;
        for (double x : xs) {
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
        }
        double xCenter = (minX + maxX) / 2.0;
        double xScale = (maxX - minX) / 2.0;
        if (xScale <= 1e-6) {
            return null;
        }

        double downTol = Math.max(2.5, 0.14 * medianHeight);
        double upTol = Math.max(3.5, 0.22 * medianHeight);

        double[] ts = new double[n];
        for (int i = 0; i < n; i++) {
            ts[i] = (xs[i] - xCenter) / xScale;
        }

        double[] weights = new double[n];
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) {
            order[i] = i;
        }
        Arrays.sort(order, Comparator.comparingDouble(i -> xs[i]));

        int[] posOf = new int[n];
        for (int pos = 0; pos < n; pos++) {
            posOf[order[pos]] = pos;
        }

        int halfWin = LOCAL_NEIGHBORS / 2;
        for (int i = 0; i < n; i++) {
            int pos = posOf[i];
            int lo = Math.max(0, pos - halfWin);
            int hi = Math.min(n - 1, pos + halfWin);
            if (hi - lo + 1 < Math.min(n, LOCAL_NEIGHBORS)) {
                if (lo == 0) {
                    hi = Math.min(n - 1, LOCAL_NEIGHBORS - 1);
                } else {
                    lo = Math.max(0, n - LOCAL_NEIGHBORS);
                }
            }
            List<Double> localYs = new ArrayList<>(hi - lo + 1);
            for (int k = lo; k <= hi; k++) {
                localYs.add(ys[order[k]]);
            }
            double localQ30 = percentile(localYs, 0.30);
            double dy = ys[i] - localQ30;
            weights[i] = (dy >= -upTol && dy <= downTol) ? 1.0 : 0.0;
        }

        double[] lastValid = null;
        for (int iter = 0; iter < IRLS_ITERATIONS; iter++) {
            int active = 0;
            for (double w : weights) {
                if (w > 0.0) active++;
            }
            if (active < MIN_ANCHORS) {
                break;
            }
            double[] beta = solveWeightedQuadratic(ts, ys, weights);
            if (beta == null) {
                break;
            }
            lastValid = new double[]{beta[0], beta[1], beta[2], xCenter, xScale};

            for (int i = 0; i < n; i++) {
                double yHat = beta[0] + beta[1] * ts[i] + beta[2] * ts[i] * ts[i];
                double res = ys[i] - yHat;
                weights[i] = (res >= -upTol && res <= downTol) ? 1.0 : 0.0;
            }
        }

        if (lastValid == null) {
            double[] uniform = new double[n];
            Arrays.fill(uniform, 1.0);
            double[] beta = solveWeightedQuadratic(ts, ys, uniform);
            if (beta == null) {
                return null;
            }
            return new double[]{beta[0], beta[1], beta[2], xCenter, xScale};
        }
        return lastValid;
    }

    private static double[] solveWeightedQuadratic(double[] ts, double[] ys, double[] weights) {
        double[][] a = new double[3][3];
        double[] b = new double[3];

        for (int i = 0; i < ts.length; i++) {
            double w = weights[i];
            if (w <= 0.0) continue;
            double t = ts[i];
            double t2 = t * t;
            double t3 = t2 * t;
            double t4 = t2 * t2;
            double y = ys[i];

            a[0][0] += w;
            a[0][1] += w * t;
            a[0][2] += w * t2;
            a[1][2] += w * t3;
            a[2][2] += w * t4;

            b[0] += w * y;
            b[1] += w * t * y;
            b[2] += w * t2 * y;
        }
        a[1][0] = a[0][1];
        a[1][1] = a[0][2];
        a[2][0] = a[0][2];
        a[2][1] = a[1][2];

        return solve3x3(a, b);
    }

    private static double[] solve3x3(double[][] a, double[] b) {
        double[][] m = {
                {a[0][0], a[0][1], a[0][2], b[0]},
                {a[1][0], a[1][1], a[1][2], b[1]},
                {a[2][0], a[2][1], a[2][2], b[2]}
        };

        for (int col = 0; col < 3; col++) {
            int pivot = col;
            double maxAbs = Math.abs(m[col][col]);
            for (int row = col + 1; row < 3; row++) {
                double val = Math.abs(m[row][col]);
                if (val > maxAbs) {
                    maxAbs = val;
                    pivot = row;
                }
            }
            if (maxAbs < 1e-10) {
                return null;
            }
            if (pivot != col) {
                double[] tmp = m[col];
                m[col] = m[pivot];
                m[pivot] = tmp;
            }
            for (int row = col + 1; row < 3; row++) {
                double factor = m[row][col] / m[col][col];
                for (int k = col; k < 4; k++) {
                    m[row][k] -= factor * m[col][k];
                }
            }
        }

        double[] x = new double[3];
        for (int row = 2; row >= 0; row--) {
            double sum = m[row][3];
            for (int k = row + 1; k < 3; k++) {
                sum -= m[row][k] * x[k];
            }
            x[row] = sum / m[row][row];
        }
        return x;
    }

    static double evalCurve(double[] coeffs, double x) {
        double t = (x - coeffs[3]) / coeffs[4];
        return coeffs[0] + coeffs[1] * t + coeffs[2] * t * t;
    }

    private static double percentile(List<Double> values, double p) {
        List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        if (sorted.size() == 1) {
            return sorted.get(0);
        }
        double idx = p * (sorted.size() - 1);
        int lo = (int) Math.floor(idx);
        int hi = Math.min(sorted.size() - 1, lo + 1);
        double frac = idx - lo;
        return sorted.get(lo) * (1.0 - frac) + sorted.get(hi) * frac;
    }

    private Mat warpLines(Mat gray, List<Rect> allLineBoxes, List<LineFit> fits) {
        int rows = gray.rows();
        int cols = gray.cols();
        byte[] srcData = new byte[rows * cols];
        gray.get(0, 0, srcData);
        byte[] dstData = Arrays.copyOf(srcData, srcData.length);

        for (LineFit fit : fits) {
            if (!fit.warp()) {
                continue;
            }
            Rect r = fit.box();
            int xStart = Math.max(0, r.x - 4);
            int xEnd = Math.min(cols - 1, r.x + r.width + 4);
            int padY = Math.max(4, (int) Math.ceil(fit.maxAbsShift()) + 2);
            int yTop = Math.max(0, r.y - padY);
            int yBottom = Math.min(rows, r.y + r.height + padY);

            double currCenterY = r.y + r.height / 2.0;
            for (Rect other : allLineBoxes) {
                if (other == r) continue;
                int otherRight = other.x + other.width;
                if (otherRight < xStart || other.x > xEnd) continue;

                double otherCenterY = other.y + other.height / 2.0;
                if (otherCenterY < currCenterY) {
                    int mid = (other.y + other.height + r.y) / 2;
                    yTop = Math.max(yTop, mid);
                } else if (otherCenterY > currCenterY) {
                    int mid = (r.y + r.height + other.y) / 2;
                    yBottom = Math.min(yBottom, mid);
                }
            }
            if (yBottom <= yTop + 1) {
                continue;
            }

            for (int x = xStart; x <= xEnd; x++) {
                double shift = fit.yTarget() - evalCurve(fit.coeffs(), x);
                for (int dstY = yTop; dstY < yBottom; dstY++) {
                    double srcY = dstY - shift;
                    int val;
                    if (srcY < yTop || srcY > yBottom - 1) {
                        val = 255;
                    } else {
                        int y0 = (int) Math.floor(srcY);
                        int y1 = Math.min(yBottom - 1, y0 + 1);
                        double frac = srcY - y0;
                        int p0 = srcData[y0 * cols + x] & 0xFF;
                        int p1 = srcData[y1 * cols + x] & 0xFF;
                        val = (int) Math.round(p0 * (1.0 - frac) + p1 * frac);
                    }
                    dstData[dstY * cols + x] = (byte) Math.max(0, Math.min(255, val));
                }
            }
        }

        Mat result = new Mat(rows, cols, CvType.CV_8UC1);
        result.put(0, 0, dstData);
        return result;
    }

    /**
     * Pass 2 (micro-alignment): snaps individual non-descender glyph components vertically
     * by small integer shifts so that every baseline letter in a line sits on the exact same
     * pixel row, while leaving Cyrillic descenders (Д, Ц, Щ, д, р, у, ф, ц, щ, з) and
     * punctuation untouched.
     */
    private Mat snapGlyphBaselines(Mat gray, List<Rect> allLineBoxes, List<LineFit> fits) {
        int rows = gray.rows();
        int cols = gray.cols();
        byte[] srcData = new byte[rows * cols];
        gray.get(0, 0, srcData);
        byte[] dstData = Arrays.copyOf(srcData, srcData.length);

        Mat binaryInv = new Mat();
        try {
            Imgproc.threshold(gray, binaryInv, 128, 255, Imgproc.THRESH_BINARY_INV);

            for (LineFit fit : fits) {
                if (fit.skipped()) {
                    continue;
                }
                Rect r = fit.box();
                int xStart = Math.max(0, r.x - 4);
                int xEnd = Math.min(cols, r.x + r.width + 5);
                int padY = Math.max(4, MAX_GLYPH_SNAP_DOWN_PX + 2);
                int yTop = Math.max(0, r.y - padY);
                int yBottom = Math.min(rows, r.y + r.height + padY);

                double currCenterY = r.y + r.height / 2.0;
                for (Rect other : allLineBoxes) {
                    if (other == r) continue;
                    int otherRight = other.x + other.width;
                    if (otherRight < xStart || other.x >= xEnd) continue;

                    double otherCenterY = other.y + other.height / 2.0;
                    if (otherCenterY < currCenterY) {
                        yTop = Math.max(yTop, (other.y + other.height + r.y) / 2);
                    } else if (otherCenterY > currCenterY) {
                        yBottom = Math.min(yBottom, (r.y + r.height + other.y) / 2);
                    }
                }
                if (yBottom <= yTop + 1 || xEnd <= xStart + 1) {
                    continue;
                }

                Rect band = new Rect(xStart, yTop, xEnd - xStart, yBottom - yTop);
                Mat roi = binaryInv.submat(band);
                Mat labels = new Mat();
                Mat stats = new Mat();
                Mat centroids = new Mat();
                try {
                    int count = Imgproc.connectedComponentsWithStats(roi, labels, stats, centroids, 8, CvType.CV_32S);
                    if (count <= 2) {
                        continue;
                    }
                    int bandW = band.width;
                    int bandH = band.height;
                    int[] labelBuf = new int[bandW * bandH];
                    labels.get(0, 0, labelBuf);
                    int[] statsBuf = new int[count * 5];
                    stats.get(0, 0, statsBuf);

                    List<Double> heights = new ArrayList<>();
                    for (int i = 1; i < count; i++) {
                        int base = i * 5;
                        int w = statsBuf[base + Imgproc.CC_STAT_WIDTH];
                        int h = statsBuf[base + Imgproc.CC_STAT_HEIGHT];
                        int area = statsBuf[base + Imgproc.CC_STAT_AREA];
                        if (area >= 8 && w >= 2 && h >= 8) {
                            heights.add((double) h);
                        }
                    }
                    if (heights.size() < MIN_ANCHORS) {
                        continue;
                    }
                    double medH = percentile(heights, 0.50);
                    double minGlyphH = 0.60 * medH;
                    double maxGlyphH = 1.85 * medH;

                    int approxBaseline = (int) Math.round(fit.yTarget());
                    List<Integer> baselineBottoms = new ArrayList<>();
                    boolean[] isMainGlyph = new boolean[count];
                    int[] compBottom = new int[count];
                    int[] compTop = new int[count];
                    int[] compLeft = new int[count];
                    int[] compRight = new int[count];

                    for (int i = 1; i < count; i++) {
                        int base = i * 5;
                        int left = statsBuf[base + Imgproc.CC_STAT_LEFT];
                        int top = statsBuf[base + Imgproc.CC_STAT_TOP];
                        int w = statsBuf[base + Imgproc.CC_STAT_WIDTH];
                        int h = statsBuf[base + Imgproc.CC_STAT_HEIGHT];
                        int area = statsBuf[base + Imgproc.CC_STAT_AREA];

                        compLeft[i] = left;
                        compRight[i] = left + w;
                        compTop[i] = top;
                        compBottom[i] = yTop + top + h - 1;

                        if (w >= 3 && area >= 20 && h >= minGlyphH && h <= maxGlyphH) {
                            isMainGlyph[i] = true;
                            if (Math.abs(compBottom[i] - approxBaseline) <= MAX_GLYPH_SNAP_DOWN_PX + 1) {
                                baselineBottoms.add(compBottom[i]);
                            }
                        }
                    }
                    if (baselineBottoms.size() < MIN_ANCHORS) {
                        continue;
                    }

                    int targetBaselineY = pickBaselineRow(baselineBottoms);
                    int[] shiftY = new int[count];
                    boolean anyShift = false;
                    for (int i = 1; i < count; i++) {
                        if (!isMainGlyph[i]) continue;
                        int dy = targetBaselineY - compBottom[i];
                        if (dy != 0 && dy >= -MAX_GLYPH_SNAP_UP_PX && dy <= MAX_GLYPH_SNAP_DOWN_PX) {
                            shiftY[i] = dy;
                            anyShift = true;
                        }
                    }
                    if (!anyShift) {
                        continue;
                    }

                    // Keep small detached diacritics (e.g., breve over Й/й, dots over ё) attached
                    // to the main glyph below them.
                    for (int i = 1; i < count; i++) {
                        if (isMainGlyph[i]) continue;
                        int base = i * 5;
                        int w = statsBuf[base + Imgproc.CC_STAT_WIDTH];
                        int h = statsBuf[base + Imgproc.CC_STAT_HEIGHT];
                        int area = statsBuf[base + Imgproc.CC_STAT_AREA];
                        if (area < 4 || h >= minGlyphH) continue;
                        int cx = compLeft[i] + w / 2;
                        int bottomLocal = compTop[i] + h;
                        int bestHost = -1;
                        int bestGap = Integer.MAX_VALUE;
                        for (int j = 1; j < count; j++) {
                            if (!isMainGlyph[j] || shiftY[j] == 0) continue;
                            if (cx < compLeft[j] - 2 || cx > compRight[j] + 2) continue;
                            int gap = compTop[j] - bottomLocal;
                            if (gap >= -2 && gap <= (int) Math.ceil(0.55 * medH) && gap < bestGap) {
                                bestGap = gap;
                                bestHost = j;
                            }
                        }
                        if (bestHost > 0) {
                            shiftY[i] = shiftY[bestHost];
                        }
                    }

                    // Assign 1px anti-aliased fringe pixels (< ANTI_ALIAS_INK_THRESHOLD) to their
                    // nearest 4-neighbor component label so moving glyphs leaves no gray halos.
                    int[] ownerBuf = Arrays.copyOf(labelBuf, labelBuf.length);
                    for (int ly = 0; ly < bandH; ly++) {
                        int gy = yTop + ly;
                        for (int lx = 0; lx < bandW; lx++) {
                            int idx = ly * bandW + lx;
                            if (ownerBuf[idx] != 0) continue;
                            int gx = xStart + lx;
                            if ((srcData[gy * cols + gx] & 0xFF) >= ANTI_ALIAS_INK_THRESHOLD) continue;
                            if (ly > 0 && labelBuf[idx - bandW] != 0) ownerBuf[idx] = labelBuf[idx - bandW];
                            else if (ly + 1 < bandH && labelBuf[idx + bandW] != 0) ownerBuf[idx] = labelBuf[idx + bandW];
                            else if (lx > 0 && labelBuf[idx - 1] != 0) ownerBuf[idx] = labelBuf[idx - 1];
                            else if (lx + 1 < bandW && labelBuf[idx + 1] != 0) ownerBuf[idx] = labelBuf[idx + 1];
                        }
                    }

                    // Clear old positions of moved pixels first, then composite them at shifted y.
                    for (int ly = 0; ly < bandH; ly++) {
                        int gy = yTop + ly;
                        for (int lx = 0; lx < bandW; lx++) {
                            int lbl = ownerBuf[ly * bandW + lx];
                            if (lbl > 0 && shiftY[lbl] != 0) {
                                dstData[gy * cols + (xStart + lx)] = (byte) 255;
                            }
                        }
                    }
                    for (int ly = 0; ly < bandH; ly++) {
                        int gy = yTop + ly;
                        for (int lx = 0; lx < bandW; lx++) {
                            int lbl = ownerBuf[ly * bandW + lx];
                            if (lbl <= 0 || shiftY[lbl] == 0) continue;
                            int newY = gy + shiftY[lbl];
                            if (newY < yTop || newY >= yBottom) continue;
                            int gx = xStart + lx;
                            int srcVal = srcData[gy * cols + gx] & 0xFF;
                            int dstIdx = newY * cols + gx;
                            int curVal = dstData[dstIdx] & 0xFF;
                            dstData[dstIdx] = (byte) Math.min(curVal, srcVal);
                        }
                    }
                } finally {
                    roi.release();
                    labels.release();
                    stats.release();
                    centroids.release();
                }
            }
        } finally {
            binaryInv.release();
        }

        Mat result = new Mat(rows, cols, CvType.CV_8UC1);
        result.put(0, 0, dstData);
        return result;
    }

    /**
     * Picks the consensus integer baseline row (mode, breaking ties toward median).
     */
    private static int pickBaselineRow(List<Integer> bottoms) {
        List<Integer> sorted = new ArrayList<>(bottoms);
        sorted.sort(Integer::compareTo);
        int median = sorted.get(sorted.size() / 2);

        int bestRow = median;
        int bestCount = -1;
        int i = 0;
        while (i < sorted.size()) {
            int val = sorted.get(i);
            int j = i + 1;
            while (j < sorted.size() && sorted.get(j) == val) {
                j++;
            }
            int freq = j - i;
            if (freq > bestCount || (freq == bestCount && Math.abs(val - median) < Math.abs(bestRow - median))) {
                bestCount = freq;
                bestRow = val;
            }
            i = j;
        }
        return bestRow;
    }

    private void saveDebugOverlay(Mat gray, List<LineFit> fits, String label, Path debugPath) {
        Mat bgr = new Mat();
        Mat white = new Mat(gray.size(), CvType.CV_8UC3, new Scalar(255, 255, 255));
        Mat overlay = new Mat();
        Mat preview = new Mat();
        try {
            Imgproc.cvtColor(gray, bgr, Imgproc.COLOR_GRAY2BGR);
            Core.addWeighted(bgr, 0.55, white, 0.45, 0.0, overlay);

            for (LineFit fit : fits) {
                if (fit.skipped()) {
                    Imgproc.rectangle(overlay, fit.box(), new Scalar(0, 200, 255), 1);
                }

                Imgproc.line(
                        overlay,
                        new Point(fit.xMin(), fit.yTarget()),
                        new Point(fit.xMax(), fit.yTarget()),
                        new Scalar(255, 0, 0),
                        2,
                        Imgproc.LINE_AA
                );

                List<Point> pts = new ArrayList<>();
                for (int x = fit.xMin(); x < fit.xMax(); x += 4) {
                    pts.add(new Point(x, evalCurve(fit.coeffs(), x)));
                }
                pts.add(new Point(fit.xMax(), evalCurve(fit.coeffs(), fit.xMax())));
                MatOfPoint curve = new MatOfPoint();
                try {
                    curve.fromList(pts);
                    Imgproc.polylines(overlay, List.of(curve), false, new Scalar(0, 0, 255), 2, Imgproc.LINE_AA);
                } finally {
                    curve.release();
                }
            }

            Imgproc.rectangle(overlay, new Point(0, 0), new Point(overlay.cols(), 44), new Scalar(30, 30, 30), -1);
            Imgproc.putText(overlay, label, new Point(16, 30), Imgproc.FONT_HERSHEY_SIMPLEX, 0.9,
                    new Scalar(255, 255, 255), 2, Imgproc.LINE_AA);

            Mat toSave = overlay;
            if (overlay.rows() > DEBUG_MAX_HEIGHT) {
                double scale = (double) DEBUG_MAX_HEIGHT / overlay.rows();
                int newW = Math.max(1, (int) Math.round(overlay.cols() * scale));
                Imgproc.resize(overlay, preview, new Size(newW, DEBUG_MAX_HEIGHT));
                toSave = preview;
            }
            Imgcodecs.imwrite(debugPath.toString(), toSave);
        } finally {
            bgr.release();
            white.release();
            overlay.release();
            preview.release();
        }
    }
}
