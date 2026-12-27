package org.scan2tex.cli;

import picocli.CommandLine.Option;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

public class PageRangeOption {

    @Option(
        names = {"-p", "--pages"},
        description = "Диапазон страниц (например: 1,2,3,7 или 1-10,50-). По умолчанию — все."
    )
    private String pagesSpec;

    public List<Integer> resolvePages(int maxPage) {
        if (pagesSpec == null || pagesSpec.isBlank()) {
            List<Integer> all = new ArrayList<>(maxPage);
            for (int i = 1; i <= maxPage; i++) {
                all.add(i);
            }
            return all;
        }

        Set<Integer> result = new TreeSet<>();
        for (String part : pagesSpec.split(",")) {
            String token = part.trim();
            if (token.isEmpty()) continue;

            if (token.contains("-")) {
                String[] bounds = token.split("-", -1);
                int start = bounds[0].isEmpty() ? 1 : Integer.parseInt(bounds[0].trim());
                int end = bounds[1].isEmpty() ? maxPage : Integer.parseInt(bounds[1].trim());
                for (int p = Math.max(1, start); p <= Math.min(maxPage, end); p++) {
                    result.add(p);
                }
            } else {
                int p = Integer.parseInt(token);
                if (p >= 1 && p <= maxPage) {
                    result.add(p);
                }
            }
        }
        return new ArrayList<>(result);
    }
}
