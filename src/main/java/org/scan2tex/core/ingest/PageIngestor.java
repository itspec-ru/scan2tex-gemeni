package org.scan2tex.core.ingest;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.util.GeometryUtils;

public class PageIngestor {

    private static final Set<String> SUPPORTED_EXT = Set.of(".png", ".jpg", ".jpeg", ".tif", ".tiff", ".bmp");
    private final ImagePreprocessor preprocessor = new ImagePreprocessor();

    public int ingest(
            BookConfig config,
            LayoutProfile profile,
            Path outputImagesDir,
            boolean binarize,
            Integer startPage,
            Integer endPage
    ) throws IOException {
        Files.createDirectories(outputImagesDir);
        Path input = Path.of(config.inputPath());

        if (!Files.exists(input)) {
            throw new IOException("Входной путь не существует: " + input.toAbsolutePath());
        }

        if (Files.isDirectory(input)) {
            return ingestDirectory(input, config, profile, outputImagesDir, binarize, startPage, endPage);
        } else if (input.toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            return ingestPdf(input, config, profile, outputImagesDir, binarize, startPage, endPage);
        } else {
            throw new IOException("Неподдерживаемый формат входных данных (ожидается PDF или папка со сканами): " + input);
        }
    }

    private int ingestPdf(
            Path pdfPath,
            BookConfig config,
            LayoutProfile profile,
            Path outputDir,
            boolean binarize,
            Integer startPage,
            Integer endPage
    ) throws IOException {
        int targetDpi = config.targetDpi() > 0 ? config.targetDpi() : profile.dpiReference();
        try (PDDocument document = Loader.loadPDF(pdfPath.toFile())) {
            PDFRenderer renderer = new PDFRenderer(document);
            renderer.setSubsamplingAllowed(false);

            int totalPages = document.getNumberOfPages();
            int from = (startPage != null && startPage >= 1) ? startPage : 1;
            int to = (endPage != null && endPage <= totalPages) ? endPage : totalPages;

            int processedCount = 0;
            for (int pageNum = from; pageNum <= to; pageNum++) {
                int pageIdx = pageNum - 1;
                BufferedImage raw = renderer.renderImageWithDPI(pageIdx, targetDpi, ImageType.RGB);
                BufferedImage processed = preprocessor.process(raw, config.deskewEnabled(), binarize);
                Path outFile = outputDir.resolve(String.format("page_%04d.png", pageNum));
                ImageIO.write(processed, "png", outFile.toFile());
                processedCount++;
                System.out.printf("  [ingest] Страница %d/%d -> %s (%dx%d px)%n",
                        pageNum, totalPages, outFile.getFileName(), processed.getWidth(), processed.getHeight());
            }
            return processedCount;
        }
    }

    private int ingestDirectory(
            Path dir,
            BookConfig config,
            LayoutProfile profile,
            Path outputDir,
            boolean binarize,
            Integer startPage,
            Integer endPage
    ) throws IOException {
        List<Path> files;
        try (Stream<Path> stream = Files.list(dir)) {
            files = stream
                    .filter(Files::isRegularFile)
                    .filter(this::isSupportedImage)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString()))
                    .toList();
        }

        if (files.isEmpty()) {
            throw new IOException("В директории не найдено изображений поддерживаемых форматов: " + dir);
        }

        int targetDpi = config.targetDpi() > 0 ? config.targetDpi() : profile.dpiReference();
        int expectedW = GeometryUtils.mmToPx(profile.pageGeometry().trimWidthMm(), targetDpi);
        int expectedH = GeometryUtils.mmToPx(profile.pageGeometry().trimHeightMm(), targetDpi);

        int from = (startPage != null && startPage >= 1) ? startPage : 1;
        int to = (endPage != null && endPage <= files.size()) ? endPage : files.size();

        int processedCount = 0;
        for (int pageNum = from; pageNum <= to; pageNum++) {
            Path file = files.get(pageNum - 1);
            BufferedImage raw = ImageIO.read(file.toFile());
            if (raw == null) {
                throw new IOException("Не удалось прочитать изображение: " + file);
            }

            BufferedImage scaled = normalizeScaleIfNeeded(raw, expectedW, expectedH);
            BufferedImage processed = preprocessor.process(scaled, config.deskewEnabled(), binarize);

            Path outFile = outputDir.resolve(String.format("page_%04d.png", pageNum));
            ImageIO.write(processed, "png", outFile.toFile());
            processedCount++;
            System.out.printf("  [ingest] Файл %s -> %s (%dx%d px)%n",
                    file.getFileName(), outFile.getFileName(), processed.getWidth(), processed.getHeight());
        }
        return processedCount;
    }

    private BufferedImage normalizeScaleIfNeeded(BufferedImage img, int targetW, int targetH) {
        if (targetW <= 0 || targetH <= 0) return img;
        double ratioW = Math.abs(img.getWidth() - targetW) / (double) targetW;
        double ratioH = Math.abs(img.getHeight() - targetH) / (double) targetH;
        if (ratioW < 0.10 && ratioH < 0.10) {
            return img;
        }
        BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_3BYTE_BGR);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(img, 0, 0, targetW, targetH, null);
        g.dispose();
        return resized;
    }

    private boolean isSupportedImage(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String ext : SUPPORTED_EXT) {
            if (name.endsWith(ext)) return true;
        }
        return false;
    }
}
