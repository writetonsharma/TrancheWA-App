package com.tranche.bakery.marketing;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Website product photos offered as marketing header images. The list is generated from the site's
 * Images/Products folder (temp/make_marketing_photos_*.py); paths keep the case-sensitive host's exact case.
 */
@Component
public class MarketingPhotos {

    public record Photo(String group, String label, String url, String thumbUrl) { }
    private record Entry(String group, String label, String path) { }

    private final List<Photo> photos;

    public MarketingPhotos(ObjectMapper mapper,
                           @Value("${bakery.marketing.site-url:https://www.tranchebakery.in}") String siteUrl) throws IOException {
        String base = siteUrl.endsWith("/") ? siteUrl : siteUrl + "/";
        try (InputStream in = new ClassPathResource("marketing-photos.json").getInputStream()) {
            List<Entry> entries = mapper.readValue(in, new TypeReference<List<Entry>>() { });
            photos = entries.stream()
                    .map(e -> new Photo(e.group(), e.label(), base + e.path(),
                            base + e.path().replaceFirst("\\.jpg$", "-thumb.jpg")))
                    .toList();
        }
    }

    public Map<String, List<Photo>> byGroup() {
        Map<String, List<Photo>> groups = new LinkedHashMap<>();
        for (Photo p : photos) groups.computeIfAbsent(p.group(), g -> new ArrayList<>()).add(p);
        return groups;
    }

    public boolean contains(String url) {
        return photos.stream().anyMatch(p -> p.url().equals(url));
    }
}
