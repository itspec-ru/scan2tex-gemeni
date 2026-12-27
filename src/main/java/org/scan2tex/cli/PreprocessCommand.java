package org.scan2tex.cli;

import org.scan2tex.preprocess.PagePreprocessor;
import picocli.CommandLine.Command;
import picocli.CommandLine.Mixin;
import picocli.CommandLine.Option;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.stream.Stream;

@Command(
    name = "preprocess",
    description = "Предобработка страниц, deskew, отделение иллюстраций и генерация debug-оверлеев"
)
public class PreprocessCommand implements Callable<Integer> {

    @Option(names = {"-i", "--input"}, required = true, description = "Папка с извлечёнными page_XXXX.png")
    private Path inputDir;

    @Option(names = {"-o", "--output"}, defaultValue = "work/preprocessed", description = "Папка для очищенных страниц")
    private Path outputDir;

    @Option(names = {"-d", "--debug"}, defaultValue = "work/debug_preproc", description = "Папка для визуальных debug-оверлеев")
    private Path debugDir;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        int maxPage;
        try (Stream<Path> files = Files.list(inputDir)) {
            maxPage = (int) files.filter(p -> p.getFileName().toString().matches("page_\\d{4}\\.png")).count();
        }

        List<Integer> pages = pageRange.resolvePages(maxPage);
        PagePreprocessor preprocessor = new PagePreprocessor();

        for (int pageNum : pages) {
            Path pageFile = inputDir.resolve(String.format("page_%04d.png", pageNum));
            if (!Files.exists(pageFile)) {
                System.err.println("Файл не найден: " + pageFile);
                continue;
            }
            var res = preprocessor.processPage(pageNum, pageFile, outputDir, debugDir);
            System.out.printf("Стр. %04d -> %-18s | наклон: %+.2f° | фото: %d | текст. блоков: %d%n",
                res.pageNum(), res.type(), res.skewAngleDeg(), res.imageRegions().size(), res.textRegions().size());
        }
        return 0;
    }
}
