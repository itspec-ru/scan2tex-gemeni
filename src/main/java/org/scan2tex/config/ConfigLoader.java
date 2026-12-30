package org.scan2tex.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

public final class ConfigLoader {

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(SerializationFeature.INDENT_OUTPUT);

    private ConfigLoader() {}

    public static LayoutProfile loadProfile(Path profilesDir, String profileId) throws IOException {
        Path profilePath = profilesDir.resolve(profileId + ".json");
        if (!Files.exists(profilePath)) {
            Path alt = Path.of("profiles", profileId + ".json");
            if (Files.exists(alt)) profilePath = alt;
        }
        if (!Files.exists(profilePath)) {
            throw new IOException("Профиль вёрстки не найден: " + profilePath.toAbsolutePath());
        }
        return MAPPER.readValue(profilePath.toFile(), LayoutProfile.class);
    }

    public static BookConfig loadBookConfig(Path bookConfigPath) throws IOException {
        return MAPPER.readValue(bookConfigPath.toFile(), BookConfig.class);
    }

    public static void saveBookConfig(Path bookConfigPath, BookConfig config) throws IOException {
        MAPPER.writeValue(bookConfigPath.toFile(), config);
    }

    public static PatchFile loadPatchFile(Path patchPath) throws IOException {
        if (!Files.exists(patchPath)) {
            return new PatchFile("1.0", 0, false, java.util.List.of());
        }
        return MAPPER.readValue(patchPath.toFile(), PatchFile.class);
    }

    public static void savePatchFile(Path patchPath, PatchFile patchFile) throws IOException {
        if (patchPath.getParent() != null) {
            Files.createDirectories(patchPath.getParent());
        }
        MAPPER.writeValue(patchPath.toFile(), patchFile);
    }

    public static Path pagePatchPath(Path patchesDir, int pageNum) {
        return patchesDir.resolve(String.format("page_%04d.json", pageNum));
    }

    /**
     * Создаёт или перезаписывает постраничный файл патчей после OCR.
     * Если файл уже существует и содержит manualEdit=true, он не перезаписывается.
     *
     * @return true, если файл создан или перезаписан; false, если сохранён из-за manualEdit=true
     */
    public static boolean syncPagePatchAfterOcr(Path patchesDir, int pageNum) throws IOException {
        Path pagePatch = pagePatchPath(patchesDir, pageNum);
        if (Files.exists(pagePatch)) {
            PatchFile existing = loadPatchFile(pagePatch);
            if (existing.manualEdit()) {
                return false;
            }
        }
        savePatchFile(pagePatch, new PatchFile("1.0", pageNum, false, java.util.List.of()));
        return true;
    }

    public static LayoutProfile resolveEffectiveProfile(LayoutProfile baseProfile, BookConfig bookConfig) {
        if (bookConfig.styleOverrides() == null || bookConfig.styleOverrides().isEmpty()) {
            return baseProfile;
        }
        Map<String, LayoutProfile.TextStyle> merged = new HashMap<>();
        if (baseProfile.typography() != null && baseProfile.typography().styles() != null) {
            merged.putAll(baseProfile.typography().styles());
        }
        merged.putAll(bookConfig.styleOverrides());

        LayoutProfile.Typography tp = baseProfile.typography();
        LayoutProfile.Typography updated = tp != null
                ? new LayoutProfile.Typography(tp.gridLinesPerPage(), tp.baselineSkipPt(),
                        tp.firstLineIndentMm(), tp.defaultLanguage(), Map.copyOf(merged),
                        tp.tracking(), tp.alignment(), tp.alignScope())
                : new LayoutProfile.Typography(0, 12.5, 5.0, "ru", Map.copyOf(merged),
                        null, null, null);

        return new LayoutProfile(baseProfile.profileId(), baseProfile.description(),
                baseProfile.dpiReference(), baseProfile.pageGeometry(), baseProfile.zonesMm(), updated);
    }
}
