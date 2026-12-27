package org.scan2tex.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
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
            Map<String, TextStyle> styles
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TextStyle(
            String fontFamily,
            String fontWeight, // normal, bold
            String fontStyle,  // normal, italic
            double fontSizePt,
            double lineHeightPt,
            boolean autoDetect
    ) {}
}
