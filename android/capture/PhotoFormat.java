package io.github.englandlobster.lutcamera;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** The format menu and the capture session resolve preferences against the same camera capabilities. */
final class PhotoFormat {
    static final String ASPECT = "image-aspect";
    static final String SIZE = "image-size";
    static final String PICTURE = "picture-size";
    static final String QUALITY = CaptureJpegQuality.KEY;
    static final String APS_C = "apsc-mode";
    static final String OPTIONS = "photo_format";
    static final String HIGHEST_QUALITY = "highest";
    static final String LARGE = "large";
    static final String MEDIUM = "midium";
    static final String SMALL = "small";
    private static final String[] ASPECTS = {"3:2", "16:9", "4:3", "1:1"};
    private static final String[] TIERS = {LARGE, MEDIUM, SMALL};
    private static final String[] QUALITY_TIERS = {"95", "50", "25"};

    static final class Choice {
        final String aspect, size, quality;

        Choice(String aspect, String size, String quality) {
            this.aspect = aspect;
            this.size = size;
            this.quality = quality;
        }
    }

    final boolean logicalAspect, logicalSize;
    /** Platform rule for Scale/Crop outputs; when not allowed, only the native
     * aspect at L is offered, so no capture ever needs a Sony filter. */
    final FilterStorePolicy filterStore;
    final List<String> aspects, qualities;
    final String nativeAspect;
    final CaptureGeometry nativeMaximum;
    private final Map<String,String> parameters;
    private final List<CaptureGeometry> sizes = new ArrayList<CaptureGeometry>();
    private final Map<String,Map<String,CaptureGeometry>> tiers =
        new LinkedHashMap<String,Map<String,CaptureGeometry>>();

    PhotoFormat(Map<String,String> parameters, CaptureGeometry sensorMaximum, FilterStorePolicy filterStore) {
        if (filterStore == null) throw new IllegalArgumentException("filter store policy required");
        this.parameters = parameters;
        this.filterStore = filterStore;
        CaptureGeometry current = parse(parameters.get(PICTURE));
        for (String value : tokens(parameters.get(PICTURE+"-values"))) {
            CaptureGeometry candidate = parse(value);
            if (candidate != null) sizes.add(candidate);
        }
        Collections.sort(sizes, new Comparator<CaptureGeometry>() {
            public int compare(CaptureGeometry a, CaptureGeometry b) { return b.area() - a.area(); }
        });
        List<String> aspectTokens = tokens(parameters.get(ASPECT+"-values"));
        List<String> sizeTokens = tokens(parameters.get(SIZE+"-values"));
        logicalAspect = parameters.get(ASPECT) != null;
        logicalSize = parameters.get(SIZE) != null;
        CaptureGeometry maximum = sensorMaximum;
        if (maximum == null) {
            maximum = sizes.isEmpty() ? current : sizes.get(0);
            for (String aspect : ASPECTS)
                for (String tier : TIERS) {
                    CaptureGeometry candidate = tableSize(parameters, tier, aspect);
                    if (candidate != null && (maximum == null || candidate.area() > maximum.area()))
                        maximum = candidate;
                }
        }
        nativeMaximum = maximum;
        String originalAspect = parameters.get(ASPECT);
        String physicalAspect = aspectOf(maximum);
        nativeAspect = physicalAspect != null ? physicalAspect : originalAspect;

        List<String> availableAspects = new ArrayList<String>();
        for (String aspect : ASPECTS) {
            List<CaptureGeometry> matching = new ArrayList<CaptureGeometry>();
            for (CaptureGeometry candidate : sizes) if (aspect.equals(aspectOf(candidate))) matching.add(candidate);
            boolean advertised = logicalAspect
                ? aspectTokens.contains(aspect) || (aspectTokens.isEmpty() && aspect.equals(originalAspect))
                : logicalSize ? aspect.equals(aspectOf(current)) : !matching.isEmpty();
            if (!advertised) continue;
            availableAspects.add(aspect);
            Map<String,CaptureGeometry> byTier = new LinkedHashMap<String,CaptureGeometry>();
            tiers.put(aspect, byTier);
            if (logicalSize) {
                for (String tier : TIERS) {
                    if (!sizeTokens.contains(tier) && !(sizeTokens.isEmpty() && tier.equals(parameters.get(SIZE)))) continue;
                    CaptureGeometry dimensions = tableSize(parameters, tier, aspect);
                    if (dimensions == null && tier.equals(parameters.get(SIZE)) && aspect.equals(originalAspect))
                        dimensions = current;
                    byTier.put(tier, dimensions);
                }
            } else if (!logicalAspect && !matching.isEmpty()) {
                // With no logical tiers, only an unambiguous size list can label M/S.
                byTier.put(LARGE, matching.get(0));
                if (matching.size() == 2) byTier.put(SMALL, matching.get(1));
                if (matching.size() == 3) {
                    byTier.put(MEDIUM, matching.get(1));
                    byTier.put(SMALL, matching.get(2));
                }
            }
        }
        if (!filterStore.allowed) {
            // M/S need ScaleImageFilter and another aspect needs CropImageFilter.
            // Keep only the native aspect at L; old preferences resolve to it.
            String kept = availableAspects.contains(nativeAspect) ? nativeAspect
                : availableAspects.contains(originalAspect) ? originalAspect
                : availableAspects.isEmpty() ? null : availableAspects.get(0);
            availableAspects.clear();
            tiers.keySet().retainAll(Collections.singleton(kept));
            if (kept != null) {
                availableAspects.add(kept);
                Map<String,CaptureGeometry> byTier = tiers.get(kept);
                if (byTier != null) byTier.keySet().retainAll(Collections.singleton(LARGE));
            }
        }
        aspects = Collections.unmodifiableList(availableAspects);
        List<String> availableQualities = new ArrayList<String>();
        List<String> advertisedQualities = tokens(parameters.get(CaptureJpegQuality.VALUES));
        // Preserve the existing conservative rule: only offer writes the session can restore.
        if (advertisedQualities.contains(parameters.get(QUALITY)))
            for (String quality : QUALITY_TIERS) if (advertisedQualities.contains(quality)) availableQualities.add(quality);
        qualities = Collections.unmodifiableList(availableQualities);
    }

    private static List<String> tokens(String list) {
        List<String> values = new ArrayList<String>();
        if (list != null) for (String part : list.split(",")) {
            String value = part.trim();
            if (!value.isEmpty() && !values.contains(value)) values.add(value);
        }
        return values;
    }

    private static CaptureGeometry parse(String value) {
        try { return CaptureGeometry.parse(value); }
        catch (java.io.IOException ignored) { return null; }
    }

    static CaptureGeometry readbackDimensions(Map<String,String> parameters) {
        return tableSize(parameters,parameters.get(SIZE),parameters.get(ASPECT));
    }

    static CaptureGeometry sameAspectTier(Map<String,String> parameters, CaptureGeometry source) {
        return tableSize(parameters, parameters.get(SIZE), aspectOf(source));
    }

    private static CaptureGeometry tableSize(Map<String,String> parameters,String tier,String aspect) {
        String label=sizeLabel(tier);
        if(label.isEmpty()||aspect==null)return null;
        return parse(parameters.get("image-pixel-size-"+label.toLowerCase(java.util.Locale.US)
            +"-"+aspect.replace(':','-')));
    }

    static String aspectOf(CaptureGeometry size) {
        if (size != null) {
            if (size.nearRatio(3, 2)) return "3:2";
            if (size.nearRatio(4, 3)) return "4:3";
            if (size.nearRatio(16, 9)) return "16:9";
            if (size.nearRatio(1, 1)) return "1:1";
        }
        return null;
    }

    List<String> sizes(String aspect) {
        Map<String,CaptureGeometry> byTier = tiers.get(aspect);
        return byTier == null ? Collections.<String>emptyList() : new ArrayList<String>(byTier.keySet());
    }

    CaptureGeometry dimensions(String aspect, String size) {
        Map<String,CaptureGeometry> byTier = tiers.get(aspect);
        return byTier == null ? null : byTier.get(size);
    }

    boolean variable(Choice choice) {
        return aspects.size() > 1 || sizes(resolve(choice).aspect).size() > 1 || qualities.size() > 1;
    }

    Choice resolve(Choice choice) {
        String fallbackAspect = aspects.contains(nativeAspect) ? nativeAspect : first(aspects, parameters.get(ASPECT));
        String aspect = aspects.contains(choice.aspect) ? choice.aspect : fallbackAspect;
        List<String> availableSizes = sizes(aspect);
        String size = availableSizes.contains(choice.size) ? choice.size : first(availableSizes, parameters.get(SIZE));
        String quality = qualities.contains(choice.quality) ? choice.quality : first(qualities, parameters.get(QUALITY));
        return new Choice(aspect, size, quality);
    }

    List<String> qualityOptions() {
        if (qualities.size() < 2) return qualities;
        List<String> options = new ArrayList<String>(qualities);
        options.add(0, HIGHEST_QUALITY);
        return options;
    }

    Choice menuChoice(Choice preference) {
        Choice resolved = resolve(preference);
        if (qualities.size() < 2 || qualities.contains(preference.quality)) return resolved;
        return new Choice(resolved.aspect, resolved.size, HIGHEST_QUALITY);
    }

    private static String first(List<String> values, String fallback) {
        return values.isEmpty() ? fallback : values.get(0);
    }

    Map<String,String> patch(Choice resolved) {
        Map<String,String> patch = new LinkedHashMap<String,String>();
        if (logicalAspect && aspects.contains(resolved.aspect)) patch.put(ASPECT, resolved.aspect);
        if (logicalSize && sizes(resolved.aspect).contains(resolved.size)) patch.put(SIZE, resolved.size);
        CaptureGeometry dimensions = dimensions(resolved.aspect, resolved.size);
        if (!logicalAspect && !logicalSize && dimensions != null) patch.put(PICTURE, dimensions.toString());
        return patch;
    }

    static String sizeLabel(String size) {
        return LARGE.equals(size) ? "L" : MEDIUM.equals(size) ? "M" : SMALL.equals(size) ? "S" : "";
    }

    String sizeOption(String aspect, String size) {
        CaptureGeometry dimensions = dimensions(aspect, size);
        return sizeLabel(size) + (dimensions == null ? "" : " (" + Math.round(dimensions.area()/1000000f) + "M)");
    }

    static String describe(Map<String,String> values) {
        return ASPECT+"="+values.get(ASPECT)+" "+SIZE+"="+values.get(SIZE)+" "+PICTURE+"="+values.get(PICTURE)
            +" "+QUALITY+"="+values.get(QUALITY)+" "+APS_C+"="+values.get(APS_C);
    }
}
