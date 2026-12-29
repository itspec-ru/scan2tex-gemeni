package org.scan2tex.cli;

import org.scan2tex.config.BookConfig;
import org.scan2tex.config.ConfigLoader;
import org.scan2tex.config.LayoutProfile;
import org.scan2tex.config.PatchFile;
import org.scan2tex.core.pagexml.PageDocument;
import org.scan2tex.core.pagexml.PageXmlMapper;
import org.scan2tex.core.patch.PatchApplier;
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
        name = "patch",
        description = "Применяет постраничные патчи (patches/page_XXXX.json) к PAGE XML из 02_pagexml_raw и пишет результат в 03_pagexml_patched"
)
public class PatchCommand implements Callable<Integer> {

    private static final Pattern XML_PATTERN = Pattern.compile("page_(\\d{4})\\.xml");

    @Option(names = {"-w", "--work-dir"}, required = true, description = "Корневая рабочая директория книги")
    private Path workDir;

    @Option(names = {"--profiles-dir"}, defaultValue = "profiles", description = "Директория с профилями вёрстки")
    private Path profilesDir;

    @Option(names = {"--patches"}, description = "Путь к папке с постраничными патчами (по умолчанию <work-dir>/patches) или к единому JSON-файлу")
    private Path patchesPath;

    @Mixin
    private PageRangeOption pageRange;

    @Override
    public Integer call() throws Exception {
        Path rawDir = workDir.resolve("02_pagexml_raw");
        Path patchedDir = workDir.resolve("03_pagexml_patched");
        if (!Files.isDirectory(rawDir)) {
            System.err.println("Ошибка: не найдена директория " + rawDir);
            return 1;
        }
        Files.createDirectories(patchedDir);

        BookConfig cfg = ConfigLoader.loadBookConfig(workDir.resolve("book-config.json"));
        LayoutProfile base = ConfigLoader.loadProfile(profilesDir, cfg.profileId());
        LayoutProfile profile = ConfigLoader.resolveEffectiveProfile(base, cfg);

        Path patchesSource = patchesPath != null ? patchesPath : workDir.resolve("patches");
        PatchFile singlePatchFile = Files.isRegularFile(patchesSource)
                ? ConfigLoader.loadPatchFile(patchesSource)
                : null;

        int maxPage = 0;
        try (Stream<Path> files = Files.list(rawDir)) {
            for (Path p : (Iterable<Path>) files::iterator) {
                Matcher m = XML_PATTERN.matcher(p.getFileName().toString());
                if (m.matches()) {
                    maxPage = Math.max(maxPage, Integer.parseInt(m.group(1)));
                }
            }
        }
        if (maxPage == 0) {
            System.err.println("Ошибка: в " + rawDir + " не найдено page_XXXX.xml");
            return 1;
        }

        PatchApplier applier = new PatchApplier();
        List<Integer> pages = pageRange.resolvePages(maxPage);
        for (int pageNum : pages) {
            Path srcXml = rawDir.resolve(String.format("page_%04d.xml", pageNum));
            if (!Files.exists(srcXml)) {
                continue;
            }
            PageDocument doc = PageXmlMapper.read(srcXml);
            PatchFile patchFile = singlePatchFile != null
                    ? singlePatchFile
                    : ConfigLoader.loadPatchFile(ConfigLoader.pagePatchPath(patchesSource, pageNum));
            PatchApplier.PatchStats stats = applier.apply(pageNum, doc, profile, patchFile);
            Path dstXml = patchedDir.resolve(String.format("page_%04d.xml", pageNum));
            PageXmlMapper.write(doc, dstXml);
            System.out.printf("Стр. %04d -> применено правил: %d/%d | строк изменено: %d%n",
                    pageNum, stats.rulesApplied(), stats.rulesEvaluated(), stats.linesModified());
        }
        return 0;
    }
}
