package org.scan2tex.core.ingest;

import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import nu.pattern.OpenCV;
import org.opencv.core.Core;
import org.opencv.core.CvType;
import org.opencv.core.Mat;
import org.opencv.core.Point;
import org.opencv.core.Scalar;
import org.opencv.imgproc.Imgproc;

public final class ImagePreprocessor {

    private static volatile boolean opencvLoaded = false;

    public static void ensureOpenCvLoaded() {
        if (!opencvLoaded) {
            synchronized (ImagePreprocessor.class) {
                if (!opencvLoaded) {
                    OpenCV.loadLocally();
                    opencvLoaded = true;
                }
            }
        }
    }

    public BufferedImage process(BufferedImage source, boolean deskewEnabled, boolean binarize) {
        ensureOpenCvLoaded();

        Mat src = bufferedImageToMat(source);
        Mat gray = new Mat();
        Mat rotated = null;
        Mat grayForBin = null;
        Mat binary = null;
        try {
            if (src.channels() == 3) {
                Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY);
            } else {
                gray = src.clone();
            }

            double angle = 0.0;
            if (deskewEnabled) {
                angle = estimateSkewAngleProjection(gray);
            }

            Mat current = src;
            if (Math.abs(angle) >= 0.10 && Math.abs(angle) <= 5.0) {
                rotated = rotateImage(src, angle);
                current = rotated;
            }

            if (binarize) {
                if (current.channels() == 3) {
                    grayForBin = new Mat();
                    Imgproc.cvtColor(current, grayForBin, Imgproc.COLOR_BGR2GRAY);
                } else {
                    grayForBin = current.clone();
                }
                binary = new Mat();
                Imgproc.adaptiveThreshold(
                        grayForBin,
                        binary,
                        255,
                        Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                        Imgproc.THRESH_BINARY,
                        31,
                        12
                );
                current = binary;
            }

            return matToBufferedImage(current);
        } finally {
            releaseQuietly(binary, grayForBin, rotated, gray, src);
        }
    }

    private double estimateSkewAngleProjection(Mat gray) {
        double scale = Math.min(1.0, 1000.0 / Math.max(gray.cols(), gray.rows()));
        Mat small = new Mat();
        Mat binaryInv = new Mat();
        try {
            if (scale < 1.0) {
                Imgproc.resize(gray, small, new org.opencv.core.Size(), scale, scale, Imgproc.INTER_AREA);
            } else {
                small = gray.clone();
            }

            Imgproc.threshold(small, binaryInv, 0, 255, Imgproc.THRESH_BINARY_INV | Imgproc.THRESH_OTSU);

            int nonZero = Core.countNonZero(binaryInv);
            if (nonZero < (small.rows() * small.cols() * 0.002)) {
                return 0.0;
            }

            double bestAngle = 0.0;
            double bestScore = -1.0;

            for (double a = -5.0; a <= 5.0; a += 0.5) {
                double score = computeProjectionScore(binaryInv, a);
                if (score > bestScore) {
                    bestScore = score;
                    bestAngle = a;
                }
            }

            double start = Math.max(-5.0, bestAngle - 0.5);
            double end = Math.min(5.0, bestAngle + 0.5);
            for (double a = start; a <= end; a += 0.1) {
                double score = computeProjectionScore(binaryInv, a);
                if (score > bestScore) {
                    bestScore = score;
                    bestAngle = a;
                }
            }

            return bestAngle;
        } finally {
            releaseQuietly(binaryInv, small);
        }
    }

    private double computeProjectionScore(Mat binaryInv, double angle) {
        Mat rotated = (Math.abs(angle) < 1e-6) ? null : rotateImageBlackBg(binaryInv, angle);
        Mat target = (rotated != null) ? rotated : binaryInv;
        Mat rowSums = new Mat();
        try {
            Core.reduce(target, rowSums, 1, Core.REDUCE_SUM, CvType.CV_64F);

            int rows = rowSums.rows();
            double[] vals = new double[rows];
            rowSums.get(0, 0, vals);

            double score = 0.0;
            for (int i = 1; i < rows; i++) {
                double diff = vals[i] - vals[i - 1];
                score += diff * diff;
            }
            return score;
        } finally {
            releaseQuietly(rowSums, rotated);
        }
    }

    private Mat rotateImage(Mat src, double angleDegrees) {
        Point center = new Point(src.cols() / 2.0, src.rows() / 2.0);
        Mat rotMat = Imgproc.getRotationMatrix2D(center, angleDegrees, 1.0);
        Mat dst = new Mat();
        try {
            Scalar bg = (src.channels() == 3) ? new Scalar(255, 255, 255) : new Scalar(255);
            int interp = (src.channels() == 3) ? Imgproc.INTER_CUBIC : Imgproc.INTER_LINEAR;
            Imgproc.warpAffine(src, dst, rotMat, src.size(), interp, Core.BORDER_CONSTANT, bg);
            return dst;
        } finally {
            rotMat.release();
        }
    }

    private Mat rotateImageBlackBg(Mat src, double angleDegrees) {
        Point center = new Point(src.cols() / 2.0, src.rows() / 2.0);
        Mat rotMat = Imgproc.getRotationMatrix2D(center, angleDegrees, 1.0);
        Mat dst = new Mat();
        try {
            Imgproc.warpAffine(src, dst, rotMat, src.size(), Imgproc.INTER_NEAREST, Core.BORDER_CONSTANT, new Scalar(0));
            return dst;
        } finally {
            rotMat.release();
        }
    }

    private static Mat bufferedImageToMat(BufferedImage bi) {
        if (bi.getType() == BufferedImage.TYPE_BYTE_GRAY
                && bi.getRaster().getDataBuffer() instanceof DataBufferByte db) {
            int w = bi.getWidth(), h = bi.getHeight();
            byte[] data = db.getData();
            if (data.length == w * h) {
                Mat mat = new Mat(h, w, CvType.CV_8UC1);
                mat.put(0, 0, data);
                return mat;
            }
            Mat mat = new Mat(h, w, CvType.CV_8UC1);
            int[] row = new int[w];
            for (int y = 0; y < h; y++) {
                bi.getRaster().getPixels(0, y, w, 1, row);
                byte[] bytes = new byte[w];
                for (int x = 0; x < w; x++) bytes[x] = (byte) (row[x] & 0xFF);
                mat.put(y, 0, bytes);
            }
            return mat;
        }

        BufferedImage converted = new BufferedImage(bi.getWidth(), bi.getHeight(), BufferedImage.TYPE_3BYTE_BGR);
        var g = converted.createGraphics();
        try {
            g.drawImage(bi, 0, 0, null);
        } finally {
            g.dispose();
        }
        byte[] data = ((DataBufferByte) converted.getRaster().getDataBuffer()).getData();
        Mat mat = new Mat(converted.getHeight(), converted.getWidth(), CvType.CV_8UC3);
        mat.put(0, 0, data);
        return mat;
    }

    private static BufferedImage matToBufferedImage(Mat mat) {
        int type = (mat.channels() == 1) ? BufferedImage.TYPE_BYTE_GRAY : BufferedImage.TYPE_3BYTE_BGR;
        BufferedImage image = new BufferedImage(mat.cols(), mat.rows(), type);
        byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        mat.get(0, 0, data);
        return image;
    }

    private static void releaseQuietly(Mat... mats) {
        if (mats == null) return;
        for (Mat m : mats) {
            if (m != null) m.release();
        }
    }
}
