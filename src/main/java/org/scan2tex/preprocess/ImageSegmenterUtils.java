package org.scan2tex.preprocess;

import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public final class ImageSegmenterUtils {

    private ImageSegmenterUtils() {}

    public static void releaseQuietly(Mat... mats) {
        if (mats == null) return;
        for (Mat m : mats) {
            if (m != null) {
                m.release();
            }
        }
    }

    public static Mat extractColorAccentMask(Mat bgrSrc) {
        Mat bgr = null;
        Mat hsv = new Mat();
        Mat mask = new Mat();
        try {
            if (bgrSrc.channels() == 4) {
                bgr = new Mat();
                Imgproc.cvtColor(bgrSrc, bgr, Imgproc.COLOR_BGRA2BGR);
            } else {
                bgr = bgrSrc;
            }
            Imgproc.cvtColor(bgr, hsv, Imgproc.COLOR_BGR2HSV);
            Core.inRange(hsv, new Scalar(0, 60, 20), new Scalar(180, 255, 250), mask);
            return mask;
        } finally {
            releaseQuietly(hsv, bgr == bgrSrc ? null : bgr);
        }
    }

    public static Mat removeSmallNoise(Mat binaryInv, int minArea) {
        Mat labels = new Mat();
        Mat stats = new Mat();
        Mat centroids = new Mat();
        Mat cleaned = Mat.zeros(binaryInv.size(), CvType.CV_8UC1);
        try {
            int numLabels = Imgproc.connectedComponentsWithStats(binaryInv, labels, stats, centroids);
            for (int i = 1; i < numLabels; i++) {
                int area = (int) stats.get(i, Imgproc.CC_STAT_AREA)[0];
                if (area >= minArea) {
                    Mat mask = new Mat();
                    try {
                        Core.compare(labels, new Scalar(i), mask, Core.CMP_EQ);
                        cleaned.setTo(new Scalar(255), mask);
                    } finally {
                        mask.release();
                    }
                }
            }
            return cleaned;
        } finally {
            releaseQuietly(centroids, stats, labels);
        }
    }

    public static double estimateSkewAngle(Mat binaryInv) {
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(25, 2));
        Mat dilated = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.dilate(binaryInv, dilated, kernel);
            Imgproc.findContours(dilated, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);

            List<Double> angles = new ArrayList<>();
            for (MatOfPoint c : contours) {
                Rect bounding = Imgproc.boundingRect(c);
                if (bounding.width > 150 && bounding.height > 8 && bounding.height < 60) {
                    MatOfPoint2f c2f = new MatOfPoint2f(c.toArray());
                    try {
                        RotatedRect box = Imgproc.minAreaRect(c2f);
                        double a = box.angle;
                        if (box.size.width < box.size.height) {
                            a += 90.0;
                        }
                        if (Math.abs(a) < 10.0) {
                            angles.add(a);
                        }
                    } finally {
                        c2f.release();
                    }
                }
                c.release();
            }
            if (angles.isEmpty()) return 0.0;
            Collections.sort(angles);
            return angles.get(angles.size() / 2);
        } finally {
            releaseQuietly(hierarchy, dilated, kernel);
        }
    }

    public static Mat rotateImage(Mat src, double angleDeg, int borderVal) {
        Point center = new Point(src.cols() / 2.0, src.rows() / 2.0);
        Mat rotMat = Imgproc.getRotationMatrix2D(center, angleDeg, 1.0);
        Mat dst = new Mat();
        try {
            Scalar borderScalar = src.channels() >= 3
                ? new Scalar(borderVal, borderVal, borderVal)
                : new Scalar(borderVal);
            Imgproc.warpAffine(src, dst, rotMat, src.size(), Imgproc.INTER_CUBIC, Core.BORDER_CONSTANT, borderScalar);
            return dst;
        } finally {
            rotMat.release();
        }
    }

    public static Rect rotateRect(Rect r, int imgW, int imgH, double angleDeg) {
        double rad = Math.toRadians(-angleDeg);
        double cx = imgW / 2.0;
        double cy = imgH / 2.0;
        double[] xs = new double[]{r.x, r.x + r.width, r.x, r.x + r.width};
        double[] ys = new double[]{r.y, r.y, r.y + r.height, r.y + r.height};
        double minX = imgW, minY = imgH, maxX = 0, maxY = 0;
        for (int i = 0; i < 4; i++) {
            double rx = cx + (xs[i] - cx) * Math.cos(rad) - (ys[i] - cy) * Math.sin(rad);
            double ry = cy + (xs[i] - cx) * Math.sin(rad) + (ys[i] - cy) * Math.cos(rad);
            minX = Math.min(minX, rx);
            minY = Math.min(minY, ry);
            maxX = Math.max(maxX, rx);
            maxY = Math.max(maxY, ry);
        }
        int x = Math.max(0, (int) Math.floor(minX));
        int y = Math.max(0, (int) Math.floor(minY));
        int w = Math.min(imgW - x, (int) Math.ceil(maxX - minX));
        int h = Math.min(imgH - y, (int) Math.ceil(maxY - minY));
        return new Rect(x, y, Math.max(1, w), Math.max(1, h));
    }

    public static void segmentRegions(Mat binaryInv, List<Rect> imageRegions, List<Rect> textRegions,
                                      Mat deskewedSrc, Path outputDir, int pageNum, int startImgIdx) {
        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(40, 14));
        Mat blocks = new Mat();
        Mat hierarchy = new Mat();
        List<MatOfPoint> contours = new ArrayList<>();
        try {
            Imgproc.dilate(binaryInv, blocks, kernel);
            Imgproc.findContours(blocks, contours, hierarchy, Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);

            int imgIdx = startImgIdx;
            for (MatOfPoint c : contours) {
                Rect r = Imgproc.boundingRect(c);
                c.release();
                if (r.width < 12 || r.height < 12) continue;

                Mat roi = new Mat(binaryInv, r);
                try {
                    double fillDensity = (double) Core.countNonZero(roi) / (r.width * r.height);

                    if (r.height > 130 && r.width > 130 && fillDensity > 0.35) {
                        Mat crop = new Mat(deskewedSrc, r);
                        try {
                            String imgName = String.format("page_%04d_img_%02d.png", pageNum, imgIdx++);
                            Imgcodecs.imwrite(outputDir.resolve(imgName).toString(), crop);
                            Imgproc.rectangle(binaryInv, r, new Scalar(0), -1);
                            imageRegions.add(r);
                        } finally {
                            crop.release();
                        }
                    } else {
                        textRegions.add(r);
                    }
                } finally {
                    roi.release();
                }
            }
        } finally {
            releaseQuietly(hierarchy, blocks, kernel);
        }
    }

    public static void saveDebugOverlay(int pageNum, Mat baseImg, List<Rect> imgRects,
                                        List<Rect> textRects, String status, Path debugDir) {
        Mat color = new Mat();
        Mat preview = new Mat();
        try {
            if (baseImg.channels() == 1) {
                Imgproc.cvtColor(baseImg, color, Imgproc.COLOR_GRAY2BGR);
            } else if (baseImg.channels() == 4) {
                Imgproc.cvtColor(baseImg, color, Imgproc.COLOR_BGRA2BGR);
            } else {
                color = baseImg.clone();
            }

            for (Rect r : textRects) {
                Imgproc.rectangle(color, r, new Scalar(0, 200, 0), 3);
            }
            for (Rect r : imgRects) {
                Imgproc.rectangle(color, r, new Scalar(0, 0, 255), 5);
            }

            double scale = 1400.0 / color.rows();
            Imgproc.resize(color, preview, new Size(color.cols() * scale, 1400));

            for (int y = 100; y < preview.rows(); y += 100) {
                Imgproc.line(preview, new Point(0, y), new Point(preview.cols(), y), new Scalar(255, 220, 180), 1);
            }

            Imgproc.putText(
                preview, String.format("Page %04d | %s", pageNum, status),
                new Point(20, 40), Imgproc.FONT_HERSHEY_SIMPLEX, 0.85, new Scalar(200, 0, 0), 2
            );

            Imgcodecs.imwrite(debugDir.resolve(String.format("debug_%04d.jpg", pageNum)).toString(), preview);
        } finally {
            releaseQuietly(preview, color);
        }
    }
}
