package org.scan2tex.core.compare;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.rendering.ImageType;
import org.apache.pdfbox.rendering.PDFRenderer;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Сервис визуального сравнения страниц сгенерированного PDF со сканами.
 * Для каждой страницы формирует 3 изображения (скан, растр PDF, наложение) и HTML-отчёт.
 */
public final class PdfCompareService {

    private static final int DIFF_LUMA_THRESHOLD = 35;

    public record CompareOptions(
            Path pdfPath,
            Path scansDir,
            Path outputDir,
            List<Integer> pages,
            int dpi,
            double overlayAlpha
    ) {}

    public record PageCompareResult(
            int pageNum,
            String scanRelPath,
            String pdfRelPath,
            String overlayRelPath,
            double diffPercent
    ) {}

    public record CompareReport(
            Path htmlPath,
            int pagesCompared,
            List<PageCompareResult> pages
    ) {}

    public static int countPdfPages(Path pdfPath) throws IOException {
        try (PDDocument pdf = Loader.loadPDF(pdfPath.toFile())) {
            return pdf.getNumberOfPages();
        }
    }

    public CompareReport compare(CompareOptions options) throws IOException {
        if (!Files.isRegularFile(options.pdfPath())) {
            throw new IOException("PDF-файл не найден: " + options.pdfPath());
        }
        if (!Files.isDirectory(options.scansDir())) {
            throw new IOException("Директория сканов не найдена: " + options.scansDir());
        }

        int dpi = options.dpi() > 0 ? options.dpi() : 300;
        double alpha = Math.max(0.1, Math.min(1.0, options.overlayAlpha()));
        Path imagesDir = options.outputDir().resolve("images");
        Files.createDirectories(imagesDir);

        List<PageCompareResult> results = new ArrayList<>();
        try (PDDocument pdf = Loader.loadPDF(options.pdfPath().toFile())) {
            int totalPdfPages = pdf.getNumberOfPages();
            PDFRenderer renderer = new PDFRenderer(pdf);

            List<Integer> targetPages = resolveTargetPages(options.pages(), totalPdfPages);
            for (int pageNum : targetPages) {
                if (pageNum < 1 || pageNum > totalPdfPages) {
                    continue;
                }
                Path scanPath = resolveScanFile(options.scansDir(), pageNum);
                if (scanPath == null) {
                    System.err.printf("Стр. %04d: скан не найден в %s, пропуск%n", pageNum, options.scansDir());
                    continue;
                }

                BufferedImage scanImg = ImageIO.read(scanPath.toFile());
                if (scanImg == null) {
                    System.err.printf("Стр. %04d: не удалось прочитать %s, пропуск%n", pageNum, scanPath);
                    continue;
                }

                BufferedImage pdfRaw = renderer.renderImageWithDPI(pageNum - 1, dpi, ImageType.RGB);
                BufferedImage pdfAligned = resizeIfNeeded(pdfRaw, scanImg.getWidth(), scanImg.getHeight());

                OverlayMetrics overlay = buildOverlayAndDiff(scanImg, pdfAligned, alpha);

                String scanRel = String.format("images/scan_%04d.png", pageNum);
                String pdfRel = String.format("images/pdf_%04d.png", pageNum);
                String overlayRel = String.format("images/overlay_%04d.png", pageNum);

                ImageIO.write(scanImg, "PNG", options.outputDir().resolve(scanRel).toFile());
                ImageIO.write(pdfAligned, "PNG", options.outputDir().resolve(pdfRel).toFile());
                ImageIO.write(overlay.image(), "PNG", options.outputDir().resolve(overlayRel).toFile());

                results.add(new PageCompareResult(pageNum, scanRel, pdfRel, overlayRel, overlay.diffPercent()));
            }
        }

        Path htmlPath = options.outputDir().resolve("index.html");
        Files.writeString(htmlPath, buildHtmlReport(options, results), StandardCharsets.UTF_8);
        return new CompareReport(htmlPath, results.size(), results);
    }

    private static List<Integer> resolveTargetPages(List<Integer> requested, int totalPdfPages) {
        if (requested != null && !requested.isEmpty()) {
            return requested;
        }
        List<Integer> all = new ArrayList<>(totalPdfPages);
        for (int p = 1; p <= totalPdfPages; p++) {
            all.add(p);
        }
        return all;
    }

    public static Path resolveScanFile(Path scansDir, int pageNum) {
        String[] candidates = {
                String.format("page_%04d_clean.png", pageNum),
                String.format("page_%04d.png", pageNum),
                String.format("page_%04d.jpg", pageNum),
                String.format("page_%04d.jpeg", pageNum),
                String.format("page_%04d.tif", pageNum),
                String.format("page_%04d.tiff", pageNum)
        };
        for (String name : candidates) {
            Path p = scansDir.resolve(name);
            if (Files.isRegularFile(p)) {
                return p;
            }
        }
        return null;
    }

    private static BufferedImage resizeIfNeeded(BufferedImage src, int targetW, int targetH) {
        if (src.getWidth() == targetW && src.getHeight() == targetH) {
            return src;
        }
        BufferedImage resized = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resized.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
        g.drawImage(src, 0, 0, targetW, targetH, null);
        g.dispose();
        return resized;
    }

    private record OverlayMetrics(BufferedImage image, double diffPercent) {}

    /**
     * Строит наложение: скан в красноватом оттенке, рендер PDF в голубом оттенке (multiply).
     * Совпадающие тёмные области остаются тёмными, сдвиги/расхождения видны как красный или синий ореол.
     */
    private static OverlayMetrics buildOverlayAndDiff(BufferedImage scan, BufferedImage pdf, double alpha) {
        int w = scan.getWidth();
        int h = scan.getHeight();
        BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);

        long diffPixels = 0;
        long totalPixels = (long) w * h;

        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int sRgb = scan.getRGB(x, y);
                int pRgb = pdf.getRGB(x, y);

                int sLuma = toLuma(sRgb);
                int pLuma = toLuma(pRgb);
                if (Math.abs(sLuma - pLuma) > DIFF_LUMA_THRESHOLD) {
                    diffPixels++;
                }

                // Скан -> красный/розовый канал (белый остаётся белым, чёрный -> красный)
                int sR = 255;
                int sG = sLuma;
                int sB = sLuma;

                // PDF -> голубой/синий канал, взвешенный по alpha
                int pLumaWeighted = (int) Math.round(255.0 - alpha * (255.0 - pLuma));
                int pR = pLumaWeighted;
                int pG = pLumaWeighted;
                int pB = 255;

                int r = (sR * pR) / 255;
                int g = (sG * pG) / 255;
                int b = (sB * pB) / 255;

                out.setRGB(x, y, (r << 16) | (g << 8) | b);
            }
        }

        double diffPct = totalPixels > 0 ? (diffPixels * 100.0) / totalPixels : 0.0;
        return new OverlayMetrics(out, diffPct);
    }

    private static int toLuma(int rgb) {
        int r = (rgb >> 16) & 0xFF;
        int g = (rgb >> 8) & 0xFF;
        int b = rgb & 0xFF;
        return (int) Math.round(0.299 * r + 0.587 * g + 0.114 * b);
    }

    private static String buildHtmlReport(CompareOptions options, List<PageCompareResult> pages) {
        StringBuilder sb = new StringBuilder();
        sb.append("""
                <!DOCTYPE html>
                <html lang="ru">
                <head>
                  <meta charset="UTF-8">
                  <meta name="viewport" content="width=device-width, initial-scale=1.0">
                  <title>scan2tex — сравнение сканов и PDF</title>
                  <style>
                    :root { color-scheme: dark; }
                    body { margin: 0; font-family: system-ui, -apple-system, sans-serif; background: #14161a; color: #e6e8ec; }
                    header { padding: 16px 24px; background: #1c1f26; border-bottom: 1px solid #2d323d; position: sticky; top: 0; z-index: 10; }
                    header h1 { margin: 0 0 6px; font-size: 18px; }
                    .meta { font-size: 13px; color: #9aa3b2; }
                    .legend { margin-top: 6px; font-size: 12px; color: #b5becc; }
                    .dot { display: inline-block; width: 10px; height: 10px; border-radius: 50%; margin-right: 4px; vertical-align: middle; }
                    .page-card { margin: 20px 24px; background: #1c1f26; border: 1px solid #2d323d; border-radius: 8px; overflow: hidden; }
                    .page-head { display: flex; justify-content: space-between; align-items: center; padding: 10px 16px; background: #232730; border-bottom: 1px solid #2d323d; }
                    .badge { padding: 2px 8px; border-radius: 12px; font-size: 12px; background: #2f3644; color: #d5dce6; }
                    .grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; padding: 12px; }
                    .col { text-align: center; }
                    .col-title { font-size: 12px; color: #9aa3b2; margin-bottom: 6px; }
                    .col img { width: 100%; height: auto; border: 1px solid #2d323d; background: #fff; cursor: zoom-in; border-radius: 4px; }
                    .modal { display: none; position: fixed; inset: 0; background: rgba(0,0,0,0.88); z-index: 100; justify-content: center; align-items: center; padding: 24px; }
                    .modal.open { display: flex; }
                    .modal img { max-width: 96vw; max-height: 94vh; background: #fff; border-radius: 4px; }
                  </style>
                </head>
                <body>
                  <header>
                    <h1>Визуальное сравнение: скан vs PDF</h1>
                """);
        sb.append(String.format(Locale.ROOT,
                "    <div class=\"meta\">PDF: %s | Сканы: %s | Страниц: %d | DPI: %d</div>%n",
                escapeHtml(options.pdfPath().toString()),
                escapeHtml(options.scansDir().toString()),
                pages.size(),
                options.dpi()));
        sb.append("""
                    <div class="legend">
                      Наложение: <span class="dot" style="background:#e55;"></span>только скан &nbsp;
                      <span class="dot" style="background:#49f;"></span>только PDF &nbsp;
                      <span class="dot" style="background:#222;border:1px solid #666;"></span>совпадение
                    </div>
                  </header>
                """);

        for (PageCompareResult p : pages) {
            sb.append(String.format(Locale.ROOT, """
                      <section class="page-card" id="page-%04d">
                        <div class="page-head">
                          <strong>Страница %04d</strong>
                          <span class="badge">Расхождение пикселей: %.2f%%</span>
                        </div>
                        <div class="grid">
                          <div class="col">
                            <div class="col-title">Скан</div>
                            <img src="%s" alt="Скан стр. %04d" loading="lazy" onclick="openZoom(this.src)">
                          </div>
                          <div class="col">
                            <div class="col-title">PDF (растр)</div>
                            <img src="%s" alt="PDF стр. %04d" loading="lazy" onclick="openZoom(this.src)">
                          </div>
                          <div class="col">
                            <div class="col-title">Наложение (скан + PDF)</div>
                            <img src="%s" alt="Наложение стр. %04d" loading="lazy" onclick="openZoom(this.src)">
                          </div>
                        </div>
                      </section>
                    """,
                    p.pageNum(), p.pageNum(), p.diffPercent(),
                    p.scanRelPath(), p.pageNum(),
                    p.pdfRelPath(), p.pageNum(),
                    p.overlayRelPath(), p.pageNum()));
        }

        sb.append("""
                  <div class="modal" id="zoomModal" onclick="this.classList.remove('open')">
                    <img id="zoomImg" src="" alt="">
                  </div>
                  <script>
                    function openZoom(src) {
                      document.getElementById('zoomImg').src = src;
                      document.getElementById('zoomModal').classList.add('open');
                    }
                  </script>
                </body>
                </html>
                """);
        return sb.toString();
    }

    private static String escapeHtml(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}
