package org.scan2tex.cli;

import net.sourceforge.tess4j.ITessAPI;
import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.ocr.TesseractOcrEngine;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

@Command(
        name = "ocr",
        description = "OCR через Tess4J по выпрямленным страницам и экспорт в PRImA PAGE XML (02_pagexml_raw)"
)
public class OcrCommand implements Callable<Integer> {

    private static final Pattern PAGE_FILE_PATTERN = Pattern.compile("page_(\\d{4})_clean\\.png");

    @Option(names = {"-w", "--work-dir"}, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"-i", "--input"}, description = "Папка с выпрямленными page_XXXX_clean.png")
    private Path inputDir;

    @Option(names = {"-m", "--meta"}, description = "Папка предобработки с page_XXXX_meta.json и page_XXXX_img_YY.png")
    private Path metaDir;

    @Option(names = {"-o", "--output"}, description = "Папка для сырых PRImA PAGE XML")
    private Path outputDir;

    @Option(names = {"-l", "--lang"}, description = "Язык OCR (по умолчанию из book-config.json или rus)")
    private String language;

    @Option(names = {"--tessdata"}, description = "Путь к директории tessdata (автоопределение если не задано)")
    private Path tessdataDir;

    @Option(names = {"--dpi"}, description = "DPI входных сканов (по умолчанию из book-config.json или 300)")
    private Integer dpi;

    @Option(names = {"--psm"}, defaultValue = "" + ITessAPI.TessPageSegMode.PSM_AUTO,
            description = "Режим сегментации Tesseract PSM (по умолчанию: ${DEFAULT-VALUE})")
    private int psm;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path resolvedInput = inputDir;
        Path resolvedMeta = metaDir;
        Path resolvedOutput = outputDir;
        String resolvedLang = language;
        int resolvedDpi = dpi != null ? dpi : 300;

        if (workDir != null) {
            if (resolvedInput == null) {
                resolvedInput = workDir.resolve("01_straightened");
            }
            if (resolvedMeta == null) {
                resolvedMeta = workDir.resolve("01_preprocessed");
            }
            if (resolvedOutput == null) {
                resolvedOutput = workDir.resolve("02_pagexml_raw");
            }
            Path configPath = workDir.resolve("book-config.json");
            if (Files.exists(configPath)) {
                BookConfig config = ConfigLoader.loadBookConfig(configPath);
                if (resolvedLang == null && config.ocrLanguages() != null && !config.ocrLanguages().isBlank()) {
                    resolvedLang = config.ocrLanguages();
                }
                if (dpi == null && config.targetDpi() > 0) {
                    resolvedDpi = config.targetDpi();
                }
            }
        } else {
            if (resolvedInput == null) {
                System.err.println("Ошибка: укажите --work-dir или --input.");
                return 1;
            }
            if (resolvedMeta == null) {
                resolvedMeta = resolvedInput;
            }
            if (resolvedOutput == null) {
                resolvedOutput = Path.of("work", "02_pagexml_raw");
            }
        }

        if (resolvedLang == null || resolvedLang.isBlank()) {
            resolvedLang = "rus";
        }

        if (!Files.isDirectory(resolvedInput)) {
            System.err.println("Ошибка: папка со страницами не найдена: " + resolvedInput);
            return 1;
        }

        int maxPage = 0;
        try (Stream<Path> files = Files.list(resolvedInput)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Matcher m = PAGE_FILE_PATTERN.matcher(p.getFileName().toString());
                if (m.matches()) {
                    maxPage = Math.max(maxPage, Integer.parseInt(m.group(1)));
                }
            }
        }
        if (maxPage == 0) {
            System.err.println("Ошибка: в папке " + resolvedInput + " не найдено файлов page_XXXX_clean.png");
            return 1;
        }

        List<Integer> pages = pageRange.resolvePages(maxPage);
        Files.createDirectories(resolvedOutput);

        try (TesseractOcrEngine engine = new TesseractOcrEngine(tessdataDir, resolvedLang, resolvedDpi, psm)) {
            for (int pageNum : pages) {
                Path pageFile = resolvedInput.resolve(String.format("page_%04d_clean.png", pageNum));
                if (!Files.exists(pageFile)) {
                    System.err.println("Файл не найден: " + pageFile);
                    continue;
                }
                Path xmlOut = resolvedOutput.resolve(String.format("page_%04d.xml", pageNum));
                var res = engine.recognizePage(pageNum, pageFile, resolvedMeta, xmlOut);
                System.out.printf("Стр. %04d -> img: %d | text: %d | строк: %2d | слов: %3d | глифов: %4d | conf: %.1f%%%n",
                        res.pageNum(), res.imageRegions(), res.textRegions(),
                        res.lines(), res.words(), res.glyphs(), res.avgConfidence());
            }
        }
        return 0;
    }
}
