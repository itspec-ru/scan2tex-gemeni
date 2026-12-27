package org.scan2tex.core.tex;

import java.util.Locale;

public enum LayoutMode {
    LAYOUT,
    BOOK;

    public static LayoutMode fromCli(String raw) {
        if (raw == null || raw.isBlank()) {
            return LAYOUT;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "layout", "facsimile", "coords", "scan" -> LAYOUT;
            case "book", "modern", "editorial" -> BOOK;
            default -> throw new IllegalArgumentException(
                    "Неизвестный режим вёрстки: " + raw + " (ожидается layout или book)"
            );
        };
    }
}
