package org.scan2tex.cli;

import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.core.ocr.TesseractOcrEngine;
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

@Command(name = "ocr", description = "Распознаёт выпрямленные страницы через Tesseract и пишет PAGE XML в 02_pagexml_raw")
public class OcrCommand implements Callable<Integer> {

    private static final Pattern PAGE_PATTERN = Pattern.compile("page_(\\d{4})(?:_clean)?\\.png");

    @Option(names = {"-w", "--work-dir"}, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"-i", "--input"}, description = "Папка со страницами (по умолчанию 01_straightened, иначе 01_preprocessed)")
    private Path inputDir;

    @Option(names = {"-o", "--output"}, description = "Папка для PAGE XML (по умолчанию 02_pagexml_raw)")
    private Path outputDir;

    @Option(names = {"--meta-dir"}, description = "Папка с page_XXXX_meta.json (по умолчанию 01_preprocessed)")
    private Path metaDir;

    @Option(names = {"--patches-dir"}, description = "Папка для постраничных файлов патчей (по умолчанию <work-dir>/patches)")
    private Path patchesDir;

    @Option(names = {"--tessdata"}, description = "Папка tessdata (иначе TESSDATA_PREFIX или системные пути)")
    private Path tessdata;

    @Option(names = {"--lang"}, description = "Языки OCR (по умолчанию из book-config.json)")
    private String lang;

    @Option(names = {"--psm"}, defaultValue = "3", description = "Tesseract PageSegMode (3 = auto)")
    private int psm;

    @Option(names = {"--dpi"}, description = "DPI (по умолчанию из book-config.json / профиля)")
    private Integer dpi;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path in = inputDir;
        Path out = outputDir;
        Path meta = metaDir;
        Path patches = patchesDir;
        BookConfig cfg = null;
        LayoutProfile profile = null;

        if (workDir != null) {
            Path cfgPath = workDir.resolve("book-config.json");
            if (Files.exists(cfgPath)) {
                cfg = ConfigLoader.loadBookConfig(cfgPath);
                try {
                    LayoutProfile base = ConfigLoader.loadProfile(Path.of("profiles"), cfg.profileId());
                    profile = ConfigLoader.resolveEffectiveProfile(base, cfg);
                } catch (Exception ignored) {
                    // профиль может отсутствовать — не блокируем OCR
                }
            }
            if (in == null) {
                Path straight = workDir.resolve("01_straightened");
                in = Files.isDirectory(straight) ? straight : workDir.resolve("01_preprocessed");
            }
            if (out == null) {
                out = workDir.resolve("02_pagexml_raw");
            }
            if (meta == null) {
                meta = workDir.resolve("01_preprocessed");
            }
            if (patches == null) {
                patches = workDir.resolve("patches");
            }
        }

        if (in == null) {
            System.err.println("Ошибка: укажите --work-dir или --input.");
            return 1;
        }
        if (out == null) {
            out = Path.of("work", "02_pagexml_raw");
        }
        if (patches == null && out.getParent() != null) {
            patches = out.getParent().resolve("patches");
        }
        if (!Files.isDirectory(in)) {
            System.err.println("Ошибка: папка не найдена: " + in);
            return 1;
        }
        Files.createDirectories(out);

        int maxPage = 0;
        try (Stream<Path> files = Files.list(in)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Matcher m = PAGE_PATTERN.matcher(p.getFileName().toString());
                if (m.matches()) {
                    maxPage = Math.max(maxPage, Integer.parseInt(m.group(1)));
                }
            }
        }
        if (maxPage == 0) {
            System.err.println("Ошибка: в " + in + " не найдено page_XXXX[_clean].png");
            return 1;
        }

        String language = lang != null ? lang
                : (cfg != null && cfg.ocrLanguages() != null && !cfg.ocrLanguages().isBlank()
                        ? cfg.ocrLanguages() : "rus");
        int useDpi = dpi != null ? dpi
                : (cfg != null && cfg.targetDpi() > 0 ? cfg.targetDpi()
                : (profile != null && profile.dpiReference() > 0 ? profile.dpiReference() : 300));

        List<Integer> pages = pageRange.resolvePages(maxPage);
        try (TesseractOcrEngine engine = new TesseractOcrEngine(tessdata, language, useDpi, psm)) {
            System.out.printf("Tesseract: datapath=%s | lang=%s | dpi=%d | psm=%d%n",
                    engine.getTessdataDir(), engine.getLanguage(), engine.getDpi(), psm);
            for (int p : pages) {
                Path img = resolveImage(in, p);
                if (img == null) {
                    System.err.println("Стр. " + p + ": изображение не найдено, пропуск");
                    continue;
                }
                Path xml = out.resolve(String.format("page_%04d.xml", p));
                TesseractOcrEngine.OcrResult r = engine.recognizePage(p, img, meta, xml);
                String patchStatus = "";
                if (patches != null) {
                    boolean updated = ConfigLoader.syncPagePatchAfterOcr(patches, p);
                    patchStatus = updated ? " | patch: обновлён" : " | patch: сохранён (manualEdit)";
                }
                System.out.printf(
                        "Стр. %04d -> img=%d text=%d | строк: %d | слов: %d | глифов: %d | conf: %.1f%%%s%n",
                        r.pageNum(), r.imageRegions(), r.textRegions(),
                        r.lines(), r.words(), r.glyphs(), r.avgConfidence(), patchStatus);
            }
        }
        return 0;
    }

    private Path resolveImage(Path in, int page) {
        Path clean = in.resolve(String.format("page_%04d_clean.png", page));
        if (Files.isRegularFile(clean)) return clean;
        Path plain = in.resolve(String.format("page_%04d.png", page));
        return Files.isRegularFile(plain) ? plain : null;
    }
}
