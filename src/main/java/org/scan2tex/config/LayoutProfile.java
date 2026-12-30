package org.scan2tex.config;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonValue;
import java.util.Locale;
import java.util.Map;

@JsonIgnoreProperties(ignoreUnknown = true)
public record LayoutProfile(
        String profileId,
        String description,
        int dpiReference,
        PageGeometry pageGeometry,
        ZonesMm zonesMm,
        Typography typography
) {
    public enum TextAlign {
        LEFT, CENTER, RIGHT, JUSTIFY;

        @JsonCreator
        public static TextAlign fromString(String value) {
            if (value == null) return null;
            return TextAlign.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        @JsonValue
        public String toValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    public enum AlignScope {
        PAGE, REGION;

        @JsonCreator
        public static AlignScope fromString(String value) {
            if (value == null) return null;
            return AlignScope.valueOf(value.trim().toUpperCase(Locale.ROOT));
        }

        @JsonValue
        public String toValue() {
            return name().toLowerCase(Locale.ROOT);
        }
    }
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PageGeometry(
            double trimWidthMm,
            double trimHeightMm,
            MarginsMm marginsMm,
            boolean mirrorMargins,
            boolean firstPageRecto
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MarginsMm(
            double top,
            double bottom,
            double inner,
            double outer
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record ZonesMm(
            RunningZone runningHeader,
            RunningZone runningFooter,
            FootnoteArea footnoteArea
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record RunningZone(
            boolean enabled,
            double yMin,
            double yMax,
            String pageNumberPosition // OUTER, INNER, CENTER, NONE
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FootnoteArea(
            boolean separatorLineRequired,
            double maxHeightMm
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Typography(
            int gridLinesPerPage,
            double baselineSkipPt,
            double firstLineIndentMm,
            String defaultLanguage,
            Map<String, TextStyle> styles,
            Double tracking,
            TextAlign alignment,
            AlignScope alignScope
    ) {
        public Typography(
                int gridLinesPerPage,
                double baselineSkipPt,
                double firstLineIndentMm,
                String defaultLanguage,
                Map<String, TextStyle> styles
        ) {
            this(gridLinesPerPage, baselineSkipPt, firstLineIndentMm, defaultLanguage, styles, null, null, null);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TextStyle(
            String fontFamily,
            String fontWeight, // normal, bold
            String fontStyle,  // normal, italic
            double fontSizePt,
            double lineHeightPt,
            boolean autoDetect,
            Double tracking,
            TextAlign alignment,
            AlignScope alignScope
    ) {
        public TextStyle(
                String fontFamily,
                String fontWeight,
                String fontStyle,
                double fontSizePt,
                double lineHeightPt,
                boolean autoDetect
        ) {
            this(fontFamily, fontWeight, fontStyle, fontSizePt, lineHeightPt, autoDetect, null, null, null);
        }
    }
}
