package org.scan2tex.core.pagexml;

import org.scan2tex.config.LayoutProfile;

import java.util.LinkedHashMap;
import java.util.Map;

public class RegionAttributes {
    public static final String KEY_IMAGE_FILE = "imageFile";
    public static final String KEY_TRACKING = "tracking";
    public static final String KEY_ALIGNMENT = "alignment";
    public static final String KEY_ALIGN_SCOPE = "alignScope";

    public static Map<String, String> parse(String raw) {
        Map<String, String> result = new LinkedHashMap<>();
        if (raw == null || raw.isBlank()) {
            return result;
        }
        String[] pairs = raw.split(";");
        for (String pair : pairs) {
            if (pair.isBlank()) {
                continue;
            }
            int idx = pair.indexOf('=');
            if (idx > 0) {
                String key = pair.substring(0, idx).trim();
                String val = pair.substring(idx + 1).trim();
                if (!key.isEmpty()) {
                    result.put(key, val);
                }
            } else {
                String key = pair.trim();
                if (!key.isEmpty()) {
                    result.put(key, "");
                }
            }
        }
        return result;
    }

    public static String format(Map<String, String> attrs) {
        if (attrs == null || attrs.isEmpty()) {
            return null;
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : attrs.entrySet()) {
            if (entry.getKey() == null || entry.getKey().isBlank()) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append(';');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue() != null ? entry.getValue() : "");
        }
        return sb.length() == 0 ? null : sb.toString();
    }

    public static String merge(String existingRaw, Map<String, String> updates) {
        Map<String, String> current = parse(existingRaw);
        if (updates != null) {
            for (Map.Entry<String, String> entry : updates.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()) {
                    continue;
                }
                if (entry.getValue() == null) {
                    current.remove(entry.getKey());
                } else {
                    current.put(entry.getKey(), entry.getValue());
                }
            }
        }
        return format(current);
    }

    public static Double getTracking(String raw) {
        Map<String, String> attrs = parse(raw);
        String val = attrs.get(KEY_TRACKING);
        if (val == null) {
            return null;
        }
        try {
            return Double.parseDouble(val);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    public static LayoutProfile.TextAlign getAlignment(String raw) {
        Map<String, String> attrs = parse(raw);
        String val = attrs.get(KEY_ALIGNMENT);
        if (val == null || val.isBlank()) {
            return null;
        }
        try {
            return LayoutProfile.TextAlign.valueOf(val.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    public static LayoutProfile.AlignScope getAlignScope(String raw) {
        Map<String, String> attrs = parse(raw);
        String val = attrs.get(KEY_ALIGN_SCOPE);
        if (val == null || val.isBlank()) {
            return null;
        }
        try {
            return LayoutProfile.AlignScope.valueOf(val.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
