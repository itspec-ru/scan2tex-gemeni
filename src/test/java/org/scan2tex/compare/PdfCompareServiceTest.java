package org.scan2tex.compare;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.scan2tex.core.compare.PdfCompareService;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PdfCompareServiceTest {

    @Test
    void compareGeneratesThreeImagesAndHtmlReport(@TempDir Path tmp) throws IOException {
        Path pdfPath = tmp.resolve("main.pdf");
        try (PDDocument doc = new PDDocument()) {
            PDPage page = new PDPage(PDRectangle.A4);
            doc.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(doc, page)) {
                cs.setNonStrokingColor(Color.BLACK);
                cs.addRect(50, 700, 200, 40);
                cs.fill();
            }
            doc.save(pdfPath.toFile());
        }

        Path scansDir = tmp.resolve("scans");
        Files.createDirectories(scansDir);
        BufferedImage scan = new BufferedImage(595, 842, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = scan.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, scan.getWidth(), scan.getHeight());
        g.setColor(Color.BLACK);
        g.fillRect(50, 102, 200, 40);
        g.dispose();
        ImageIO.write(scan, "PNG", scansDir.resolve("page_0001_clean.png").toFile());

        Path outDir = tmp.resolve("05_compare");
        PdfCompareService service = new PdfCompareService();
        PdfCompareService.CompareReport report = service.compare(
                new PdfCompareService.CompareOptions(pdfPath, scansDir, outDir, List.of(1), 72, 0.75)
        );

        assertEquals(1, report.pagesCompared());
        assertTrue(Files.isRegularFile(report.htmlPath()));
        assertTrue(Files.isRegularFile(outDir.resolve("images/scan_0001.png")));
        assertTrue(Files.isRegularFile(outDir.resolve("images/pdf_0001.png")));
        assertTrue(Files.isRegularFile(outDir.resolve("images/overlay_0001.png")));

        String html = Files.readString(report.htmlPath(), StandardCharsets.UTF_8);
        assertTrue(html.contains("images/scan_0001.png"));
        assertTrue(html.contains("images/pdf_0001.png"));
        assertTrue(html.contains("images/overlay_0001.png"));
    }
}
