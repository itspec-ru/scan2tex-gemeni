package org.scan2tex.cli;

import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.core.compare.PdfCompareService;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;

@Command(
        name = "compare",
        description = "Рендерит страницы итогового PDF в растр, сравнивает со сканами и формирует HTML-отчёт"
)
public class CompareCommand implements Callable<Integer> {

    @Option(names = {"-w", "--work-dir"}, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"--pdf"}, description = "Путь к итоговому PDF (по умолчанию <work-dir>/04_tex_project/main.pdf)")
    private Path pdfPath;

    @Option(names = {"--scans-dir"}, description = "Папка со сканами для сравнения (по умолчанию 01_straightened, иначе 01_preprocessed)")
    private Path scansDir;

    @Option(names = {"-o", "--output"}, description = "Выходная папка отчёта (по умолчанию <work-dir>/05_compare)")
    private Path outputDir;

    @Option(names = {"--dpi"}, description = "DPI для рендера PDF (по умолчанию из book-config.json или 300)")
    private Integer dpi;

    @Option(names = {"--alpha"}, defaultValue = "0.75", description = "Интенсивность слоя PDF на наложении (0.1..1.0)")
    private double alpha;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path pdf = pdfPath;
        Path scans = scansDir;
        Path out = outputDir;
        BookConfig cfg = null;

        if (workDir != null) {
            Path cfgPath = workDir.resolve("book-config.json");
            if (Files.exists(cfgPath)) {
                cfg = ConfigLoader.loadBookConfig(cfgPath);
            }
            if (pdf == null) {
                pdf = workDir.resolve("04_tex_project").resolve("main.pdf");
            }
            if (scans == null) {
                Path straight = workDir.resolve("01_straightened");
                scans = Files.isDirectory(straight) ? straight : workDir.resolve("01_preprocessed");
            }
            if (out == null) {
                out = workDir.resolve("05_compare");
            }
        }

        if (pdf == null || scans == null) {
            System.err.println("Ошибка: укажите --work-dir или --pdf и --scans-dir.");
            return 1;
        }
        if (out == null) {
            out = Path.of("05_compare");
        }
        if (!Files.isRegularFile(pdf)) {
            System.err.println("Ошибка: PDF-файл не найден: " + pdf);
            return 1;
        }
        if (!Files.isDirectory(scans)) {
            System.err.println("Ошибка: директория сканов не найдена: " + scans);
            return 1;
        }

        int useDpi = dpi != null ? dpi : (cfg != null && cfg.targetDpi() > 0 ? cfg.targetDpi() : 300);
        int totalPages = PdfCompareService.countPdfPages(pdf);
        List<Integer> pages = pageRange.resolvePages(totalPages);

        PdfCompareService service = new PdfCompareService();
        PdfCompareService.CompareReport report = service.compare(
                new PdfCompareService.CompareOptions(pdf, scans, out, pages, useDpi, alpha)
        );

        for (PdfCompareService.PageCompareResult p : report.pages()) {
            System.out.printf("Стр. %04d -> расхождение пикселей: %.2f%%%n", p.pageNum(), p.diffPercent());
        }
        System.out.println("HTML-отчёт сформирован: " + report.htmlPath().toAbsolutePath()
                + " (страниц: " + report.pagesCompared() + ")");
        return 0;
    }
}
