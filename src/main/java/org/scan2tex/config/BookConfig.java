package org.scan2tex.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BookConfig(
        String bookId,
        String title,
        String profileId,
        String inputPath,
        String ocrEngine,
        String ocrLanguages, // например: "rus+eng" или "rus_old"
        int targetDpi,
        boolean deskewEnabled,
        boolean lineDewarpEnabled,
        Map<String, LayoutProfile.TextStyle> styleOverrides
) {}
