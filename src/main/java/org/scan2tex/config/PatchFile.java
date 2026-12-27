package org.scan2tex.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.util.List;

@JsonIgnoreProperties(ignoreUnknown = true)
public record PatchFile(
        String version,
        List<PatchRule> rules
) {
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record PatchRule(
            String id,
            int page,
            String regionType,
            BoundingBoxMm boundingBoxMm,
            MatchCondition match,
            String replacement,
            boolean enabled,
            String comment
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record BoundingBoxMm(
            double x,
            double y,
            double width,
            double height,
            double toleranceMm
    ) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MatchCondition(
            MatchMode mode,
            String expectedOcrText,
            int maxLevenshteinDistance
    ) {}

    public enum MatchMode {
        EXACT,
        CONTAINS,
        REGEX
    }
}
