package org.scan2tex.cli;

import org.scan2tex.preprocess.PagePreprocessor;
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
    name = "preprocess",
    description = "Предобработка страниц, deskew, отделение иллюстраций и генерация debug-оверлеев"
)
public class PreprocessCommand implements Callable<Integer> {

    private static final Pattern PAGE_FILE_PATTERN = Pattern.compile("page_(\\d{4})\\.png");

    @Option(names = {"-w", "--work-dir"}, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"-i", "--input"}, description = "Папка с извлечёнными page_XXXX.png")
    private Path inputDir;

    @Option(names = {"-o", "--output"}, description = "Папка для очищенных страниц")
    private Path outputDir;

    @Option(names = {"-d", "--debug"}, description = "Папка для визуальных debug-оверлеев")
    private Path debugDir;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path resolvedInput = inputDir;
        Path resolvedOutput = outputDir;
        Path resolvedDebug = debugDir;

        if (workDir != null) {
            if (resolvedInput == null) {
                resolvedInput = workDir.resolve("01_images");
            }
            if (resolvedOutput == null) {
                resolvedOutput = workDir.resolve("01_preprocessed");
            }
            if (resolvedDebug == null) {
                resolvedDebug = workDir.resolve("debug_preproc");
            }
        } else {
            if (resolvedInput == null) {
                System.err.println("Ошибка: укажите --work-dir или --input.");
                return 1;
            }
            if (resolvedOutput == null) {
                resolvedOutput = Path.of("work", "preprocessed");
            }
            if (resolvedDebug == null) {
                resolvedDebug = Path.of("work", "debug_preproc");
            }
        }

        if (!Files.isDirectory(resolvedInput)) {
            System.err.println("Ошибка: папка не найдена: " + resolvedInput);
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
            System.err.println("Ошибка: в папке " + resolvedInput + " не найдено файлов page_XXXX.png");
            return 1;
        }

        List<Integer> pages = pageRange.resolvePages(maxPage);
        PagePreprocessor preprocessor = new PagePreprocessor();

        for (int pageNum : pages) {
            Path pageFile = resolvedInput.resolve(String.format("page_%04d.png", pageNum));
            if (!Files.exists(pageFile)) {
                System.err.println("Файл не найден: " + pageFile);
                continue;
            }
            var res = preprocessor.processPage(pageNum, pageFile, resolvedOutput, resolvedDebug);
            System.out.printf("Стр. %04d -> %-18s | наклон: %+.2f° | фото: %d | текст. блоков: %d%n",
                res.pageNum(), res.type(), res.skewAngleDeg(), res.imageRegions().size(), res.textRegions().size());
        }
        return 0;
    }
}
