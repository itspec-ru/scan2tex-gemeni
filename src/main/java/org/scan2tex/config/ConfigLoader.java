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
            return new PatchFile("1.0", java.util.List.of());
        }
        return MAPPER.readValue(patchPath.toFile(), PatchFile.class);
    }

    public static void savePatchFile(Path patchPath, PatchFile patchFile) throws IOException {
        MAPPER.writeValue(patchPath.toFile(), patchFile);
    }

    /**
     * Возвращает эффективный профиль для книги с учётом переопределений шрифтов в book-config.json.
     */
    public static LayoutProfile resolveEffectiveProfile(LayoutProfile baseProfile, BookConfig bookConfig) {
        if (bookConfig.styleOverrides() == null || bookConfig.styleOverrides().isEmpty()) {
            return baseProfile;
        }
        Map<String, LayoutProfile.TextStyle> mergedStyles = new HashMap<>();
        if (baseProfile.typography() != null && baseProfile.typography().styles() != null) {
            mergedStyles.putAll(baseProfile.typography().styles());
        }
        mergedStyles.putAll(bookConfig.styleOverrides());

        LayoutProfile.Typography updatedTypography = new LayoutProfile.Typography(
                baseProfile.typography().gridLinesPerPage(),
                baseProfile.typography().baselineSkipPt(),
                baseProfile.typography().firstLineIndentMm(),
                baseProfile.typography().defaultLanguage(),
                Map.copyOf(mergedStyles)
        );

        return new LayoutProfile(
                baseProfile.profileId(),
                baseProfile.description(),
                baseProfile.dpiReference(),
                baseProfile.pageGeometry(),
                baseProfile.zonesMm(),
                updatedTypography
        );
    }
}
