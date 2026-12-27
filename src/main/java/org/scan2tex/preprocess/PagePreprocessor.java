package org.scan2tex.preprocess;

import nu.pattern.OpenCV;
import org.opencv.core.*;
import org.opencv.imgcodecs.Imgcodecs;
import org.opencv.imgproc.Imgproc;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.scan2tex.preprocess.ImageSegmenterUtils.*;

public class PagePreprocessor {

    static {
        OpenCV.loadLocally();
    }

    public enum PageType {
        BLANK,
        BINARY_TEXT,
        GRAYSCALE_OR_PHOTO
    }

    public record PreprocessResult(
        int pageNum,
        PageType type,
        double skewAngleDeg,
        List<Rect> imageRegions,
        List<Rect> textRegions
    ) {}

    public PreprocessResult processPage(int pageNum, Path inputPng, Path outputDir, Path debugDir) throws IOException {
        Files.createDirectories(outputDir);
        Files.createDirectories(debugDir);

        Mat src = Imgcodecs.imread(inputPng.toString(), Imgcodecs.IMREAD_UNCHANGED);
        if (src.empty()) {
            throw new IOException("Не удалось прочитать изображение: " + inputPng);
        }

        Mat gray = new Mat();
        if (src.channels() == 3) {
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGR2GRAY);
        } else if (src.channels() == 4) {
            Imgproc.cvtColor(src, gray, Imgproc.COLOR_BGRA2GRAY);
        } else {
            gray = src.clone();
        }

        boolean isPhotoLike = detectGrayscalePhoto(gray);

        Mat binaryInv = new Mat();
        if (isPhotoLike) {
            Imgproc.adaptiveThreshold(
                gray, binaryInv, 255,
                Imgproc.ADAPTIVE_THRESH_GAUSSIAN_C,
                Imgproc.THRESH_BINARY_INV, 25, 12
            );
        } else {
            Imgproc.threshold(gray, binaryInv, 128, 255, Imgproc.THRESH_BINARY_INV | Imgproc.THRESH_OTSU);
        }

        double inkRatio = (double) Core.countNonZero(binaryInv) / (binaryInv.rows() * binaryInv.cols());
        if (inkRatio < 0.0005) {
            Mat blank = new Mat(gray.size(), CvType.CV_8UC1, new Scalar(255));
            Imgcodecs.imwrite(outputDir.resolve(String.format("page_%04d_clean.png", pageNum)).toString(), blank);
            blank.release();
            saveMetadata(pageNum, PageType.BLANK, 0.0, gray.cols(), gray.rows(), List.of(), List.of(), outputDir);
            saveDebugOverlay(pageNum, src, List.of(), List.of(), "BLANK (ink=" + String.format("%.4f%%", inkRatio * 100) + ")", debugDir);
            return new PreprocessResult(pageNum, PageType.BLANK, 0.0, List.of(), List.of());
        }

        if (isPhotoLike && isIllustrationPage(gray)) {
            return processIllustrationPage(pageNum, src, gray, outputDir, debugDir);
        }

        List<Rect> imageRegions = new ArrayList<>();
        Mat workingSrc = src.clone();
        Mat workingInv = binaryInv.clone();
        int imgIdx = 1;

        if (src.channels() >= 3) {
            Mat rawColorMask = extractColorAccentMask(src);
            // Убираем цветную пыль (мелкие.connected components < 25 px),
            // чтобы она не растягивала красную рамку до низа страницы.
            Mat colorMask = removeSmallNoise(rawColorMask, 25);
            rawColorMask.release();
            double colorRatio = (double) Core.countNonZero(colorMask) / (src.rows() * src.cols());
            if (colorRatio > 0.0005 && colorRatio < 0.25) {
                Rect colorBounds = Imgproc.boundingRect(colorMask);
                if (colorBounds.width > 20 && colorBounds.height > 20) {
                    Mat accentCrop = new Mat(colorBounds.size(), CvType.CV_8UC3, new Scalar(255, 255, 255));
                    Mat srcRoi = new Mat(src, colorBounds);
                    Mat maskRoi = new Mat(colorMask, colorBounds);
                    srcRoi.copyTo(accentCrop, maskRoi);

                    String imgName = String.format("page_%04d_img_%02d.png", pageNum, imgIdx++);
                    Imgcodecs.imwrite(outputDir.resolve(imgName).toString(), accentCrop);
                    imageRegions.add(colorBounds);

                    workingInv.setTo(new Scalar(0), colorMask);
                    workingSrc.setTo(new Scalar(255, 255, 255), colorMask);
                }
            }
        }

        Mat denoisedInv = removeSmallNoise(workingInv, 2);
        double angle = estimateSkewAngle(denoisedInv);
        Mat deskewedInv = Math.abs(angle) > 0.05 ? rotateImage(denoisedInv, angle, 0) : denoisedInv;
        Mat deskewedSrc = Math.abs(angle) > 0.05 ? rotateImage(workingSrc, angle, 255) : workingSrc;

        if (Math.abs(angle) > 0.05 && !imageRegions.isEmpty()) {
            List<Rect> rotatedRegions = new ArrayList<>();
            for (Rect r : imageRegions) {
                rotatedRegions.add(rotateRect(r, src.cols(), src.rows(), angle));
            }
            imageRegions = rotatedRegions;
        }

        List<Rect> textRegions = new ArrayList<>();
        segmentRegions(deskewedInv, imageRegions, textRegions, deskewedSrc, outputDir, pageNum, imgIdx);

        Mat ocrReady = new Mat();
        Core.bitwise_not(deskewedInv, ocrReady);
        Imgcodecs.imwrite(outputDir.resolve(String.format("page_%04d_clean.png", pageNum)).toString(), ocrReady);
        saveMetadata(pageNum, PageType.BINARY_TEXT, angle, ocrReady.cols(), ocrReady.rows(), imageRegions, textRegions, outputDir);

        String label = String.format("TEXT | skew=%.2f deg | imgs=%d | blocks=%d", angle, imageRegions.size(), textRegions.size());
        saveDebugOverlay(pageNum, deskewedSrc, imageRegions, textRegions, label, debugDir);

        return new PreprocessResult(pageNum, PageType.BINARY_TEXT, angle, imageRegions, textRegions);
    }

    private PreprocessResult processIllustrationPage(int pageNum, Mat src, Mat gray, Path outputDir, Path debugDir) throws IOException {
        Mat nonWhite = new Mat();
        Imgproc.threshold(gray, nonWhite, 215, 255, Imgproc.THRESH_BINARY_INV);

        Mat kernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(15, 15));
        Mat closed = new Mat();
        Imgproc.morphologyEx(nonWhite, closed, Imgproc.MORPH_CLOSE, kernel);

        List<MatOfPoint> contours = new ArrayList<>();
        Imgproc.findContours(closed, contours, new Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);

        Rect photoRect = new Rect(0, 0, src.cols(), src.rows());
        double maxArea = 0;
        for (MatOfPoint c : contours) {
            Rect r = Imgproc.boundingRect(c);
            double area = (double) r.width * r.height;
            if (area > maxArea && r.width > src.cols() * 0.4 && r.height > src.rows() * 0.3) {
                maxArea = area;
                photoRect = r;
            }
        }

        Mat photoCrop = new Mat(src, photoRect);
        String imgName = String.format("page_%04d_img_01.png", pageNum);
        Imgcodecs.imwrite(outputDir.resolve(imgName).toString(), photoCrop);

        Mat residualGray = gray.clone();
        Imgproc.rectangle(residualGray, photoRect, new Scalar(255), -1);

        Mat residualInv = new Mat();
        Imgproc.threshold(residualGray, residualInv, 180, 255, Imgproc.THRESH_BINARY_INV);
        residualInv = removeSmallNoise(residualInv, 3);

        List<Rect> textRegions = new ArrayList<>();
        if (Core.countNonZero(residualInv) > 50) {
            Mat textKernel = Imgproc.getStructuringElement(Imgproc.MORPH_RECT, new Size(25, 10));
            Mat textBlocks = new Mat();
            Imgproc.dilate(residualInv, textBlocks, textKernel);
            List<MatOfPoint> textContours = new ArrayList<>();
            Imgproc.findContours(textBlocks, textContours, new Mat(), Imgproc.RETR_EXTERNAL, Imgproc.CHAIN_APPROX_SIMPLE);
            for (MatOfPoint tc : textContours) {
                Rect tr = Imgproc.boundingRect(tc);
                if (tr.width > 30 && tr.height > 10) {
                    textRegions.add(tr);
                }
            }
        }

        Mat cleanOcr = new Mat();
        Core.bitwise_not(residualInv, cleanOcr);
        Imgcodecs.imwrite(outputDir.resolve(String.format("page_%04d_clean.png", pageNum)).toString(), cleanOcr);
        saveMetadata(pageNum, PageType.GRAYSCALE_OR_PHOTO, 0.0, cleanOcr.cols(), cleanOcr.rows(), List.of(photoRect), textRegions, outputDir);

        String status = String.format("PHOTO -> %s | captions=%d", imgName, textRegions.size());
        saveDebugOverlay(pageNum, src, List.of(photoRect), textRegions, status, debugDir);

        return new PreprocessResult(pageNum, PageType.GRAYSCALE_OR_PHOTO, 0.0, List.of(photoRect), textRegions);
    }

    private void saveMetadata(int pageNum, PageType type, double angle, int width, int height,
                              List<Rect> imageRegions, List<Rect> textRegions, Path outputDir) throws IOException {
        List<PageMetadata.ImageBox> imgBoxes = new ArrayList<>(imageRegions.size());
        for (int i = 0; i < imageRegions.size(); i++) {
            Rect r = imageRegions.get(i);
            String imgName = String.format("page_%04d_img_%02d.png", pageNum, i + 1);
            imgBoxes.add(new PageMetadata.ImageBox(imgName, r.x, r.y, r.width, r.height));
        }
        List<PageMetadata.TextBox> txtBoxes = new ArrayList<>(textRegions.size());
        for (Rect r : textRegions) {
            txtBoxes.add(new PageMetadata.TextBox(r.x, r.y, r.width, r.height));
        }
        PageMetadata meta = new PageMetadata(pageNum, type.name(), angle, width, height, imgBoxes, txtBoxes);
        PageMetadata.write(meta, outputDir.resolve(String.format("page_%04d_meta.json", pageNum)));
    }

    private boolean detectGrayscalePhoto(Mat gray) {
        Mat hist = new Mat();
        Imgproc.calcHist(List.of(gray), new MatOfInt(0), new Mat(), hist, new MatOfInt(256), new MatOfFloat(0, 256));
        double total = gray.rows() * gray.cols();
        double midTones = 0;
        for (int i = 30; i <= 225; i++) {
            midTones += hist.get(i, 0)[0];
        }
        return (midTones / total) > 0.15;
    }

    private boolean isIllustrationPage(Mat gray) {
        MatOfDouble mean = new MatOfDouble();
        MatOfDouble stdDev = new MatOfDouble();
        Core.meanStdDev(gray, mean, stdDev);
        return stdDev.get(0, 0)[0] > 20.0;
    }
}
