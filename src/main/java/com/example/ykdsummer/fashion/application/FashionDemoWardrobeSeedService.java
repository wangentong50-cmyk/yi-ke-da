package com.example.ykdsummer.fashion.application;

import com.example.ykdsummer.ai.service.LocalImageAssetStore;
import com.example.ykdsummer.ai.service.LocalImageAssetStore.StoredImage;
import com.example.ykdsummer.ai.service.OssImageAssetStore;
import com.example.ykdsummer.fashion.domain.FashionReferenceGarment;
import com.example.ykdsummer.fashion.domain.FashionReferenceLook;
import com.example.ykdsummer.fashion.domain.WardrobeItem;
import com.example.ykdsummer.fashion.domain.WardrobeItemDraft;
import com.example.ykdsummer.persistence.ImageAssetMetadataStore;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Random;
import java.util.Set;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Local acceptance helper that seeds traceable wardrobe items from existing public reference cutouts. */
@Service
@ConditionalOnProperty(prefix = "app.ilink.acceptance", name = "enabled", havingValue = "true")
public class FashionDemoWardrobeSeedService {
    private static final Set<String> TOP_CATEGORIES = Set.of(
            "TOP", "T_SHIRT", "SHIRT", "BLOUSE", "KNITWEAR", "SWEATER", "POLO", "POLO_SHIRT",
            "KNIT_TOP", "CARDIGAN", "HOODIE", "SWEATSHIRT", "VEST", "TANK_TOP", "CAMISOLE", "OVERSHIRT");
    private static final Set<String> BOTTOM_CATEGORIES = Set.of(
            "BOTTOM", "JEANS", "STRAIGHT_PANTS", "SKIRT", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS",
            "SWEATPANTS", "LEGGINGS", "SHORTS", "DENIM_SHORTS");
    private static final Set<String> WARDROBE_TAXONOMY_CODES = Set.of(
            "UNKNOWN", "TOP", "T_SHIRT", "SHIRT", "KNITWEAR", "OUTERWEAR", "JACKET",
            "DENIM_JACKET", "LEATHER_JACKET", "BLAZER", "TRENCH_COAT", "COAT", "DOWN_JACKET",
            "PUFFER_JACKET", "WINDBREAKER", "OTHER_OUTERWEAR", "BOTTOM", "JEANS", "STRAIGHT_PANTS",
            "SKIRT", "CASUAL_PANTS", "CARGO_PANTS", "TROUSERS", "SWEATPANTS", "LEGGINGS", "SHORTS",
            "DENIM_SHORTS", "DRESS", "SHOES", "SNEAKERS", "LOAFERS", "BAG", "ACCESSORY");

    private final FashionReferenceService references;
    private final FashionCoreService fashion;
    private final LocalImageAssetStore images;
    private final ImageAssetMetadataStore imageMetadata;

    public FashionDemoWardrobeSeedService(
            FashionReferenceService references,
            FashionCoreService fashion,
            LocalImageAssetStore images,
            ImageAssetMetadataStore imageMetadata
    ) {
        this.references = references;
        this.fashion = fashion;
        this.images = images;
        this.imageMetadata = imageMetadata;
    }

    @Transactional
    public SeedResult seedThreeOutfits(String externalUserId) {
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new IllegalArgumentException("externalUserId is required");
        }
        List<WardrobeItem> existing = fashion.activeWardrobeItems(externalUserId, 200);
        Set<String> existingSourceKeys = new HashSet<>();
        existing.stream().map(WardrobeItem::notes)
                .filter(value -> value != null && value.contains("demoSourceGarmentId="))
                .map(value -> value.substring(value.indexOf("demoSourceGarmentId=")))
                .map(value -> value.split("[;\\s]", 2)[0])
                .forEach(existingSourceKeys::add);

        List<FashionReferenceLook> looks = new ArrayList<>(references.search(null, 2000));
        Collections.shuffle(looks, new Random(31L * externalUserId.hashCode() + 20260805L));
        List<SeededOutfit> outfits = new ArrayList<>();
        for (FashionReferenceLook look : looks) {
            if (outfits.size() >= 3) break;
            FashionReferenceGarment top = firstRenderable(look, TOP_CATEGORIES, existingSourceKeys);
            FashionReferenceGarment bottom = firstRenderable(look, BOTTOM_CATEGORIES, existingSourceKeys);
            if (top == null || bottom == null || top.id() == bottom.id()) continue;
            SeededGarment seededTop = copyToWardrobe(externalUserId, top, "TOP");
            SeededGarment seededBottom = copyToWardrobe(externalUserId, bottom, "BOTTOM");
            existingSourceKeys.add(sourceKey(top));
            existingSourceKeys.add(sourceKey(bottom));
            outfits.add(new SeededOutfit(outfits.size() + 1, look.referenceCode(), seededTop, seededBottom));
        }
        if (outfits.size() < 3) {
            throw new IllegalStateException("Not enough renderable top-bottom reference looks to seed three outfits");
        }
        return new SeedResult(existing.size(), List.copyOf(outfits));
    }

    /**
     * Builds a larger, traceable personal-wardrobe fixture for user-pilot acceptance.
     * The source images remain public-library images, but every copied row is owned by
     * the target user and carries a unique marker so it can be archived as one batch.
     */
    @Transactional
    public FixtureResult seedWardrobeFixture(String externalUserId, String marker) {
        if (externalUserId == null || externalUserId.isBlank()) {
            throw new IllegalArgumentException("externalUserId is required");
        }
        String fixtureMarker = safe(marker);
        if (fixtureMarker.isBlank()) throw new IllegalArgumentException("fixture marker is required");
        List<WardrobeItem> existing = fashion.activeWardrobeItems(externalUserId, 1000);
        Set<Long> existingFixtureSources = new HashSet<>();
        existing.stream().map(WardrobeItem::notes)
                .filter(value -> value != null && value.contains("fixtureMarker=" + fixtureMarker))
                .map(value -> value.substring(value.indexOf("demoSourceGarmentId=")))
                .map(value -> value.split("[;\\s]", 2)[0])
                .forEach(value -> {
                    try {
                        existingFixtureSources.add(Long.parseLong(value.substring("demoSourceGarmentId=".length())));
                    } catch (RuntimeException ignored) {
                        // An old malformed marker is not allowed to block new fixture rows.
                    }
                });

        Map<String, Integer> targets = new LinkedHashMap<>();
        targets.put("TOP", 24);
        targets.put("BOTTOM", 18);
        // The current READY reference library has no dress/one-piece rows.
        // Keep the fixture honest and use the available outerwear taxonomy.
        targets.put("OUTERWEAR", 18);
        Map<String, Integer> addedByRole = new LinkedHashMap<>();
        List<Long> itemIds = new ArrayList<>();
        List<FashionReferenceGarment> garments = new ArrayList<>();
        references.search(null, 2000).stream()
                .flatMap(look -> look.garments().stream())
                .filter(this::renderable)
                .filter(garment -> garments.stream().noneMatch(existingGarment -> existingGarment.id() == garment.id()))
                .forEach(garments::add);

        Map<String, List<FashionReferenceGarment>> selectedByRole = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> target : targets.entrySet()) {
            List<FashionReferenceGarment> selected = garments.stream()
                    .filter(garment -> !existingFixtureSources.contains(garment.id()))
                    .filter(garment -> matchesFixtureRole(garment, target.getKey()))
                    .limit(target.getValue())
                    .toList();
            selectedByRole.put(target.getKey(), selected);
            if (selected.size() < target.getValue()) {
                throw new IllegalStateException("公共参考库不足以构造完整衣橱夹具：" + selected.size()
                        + "/" + target.getValue() + "，角色=" + target.getKey());
            }
            selected.forEach(garment -> existingFixtureSources.add(garment.id()));
        }

        for (Map.Entry<String, List<FashionReferenceGarment>> entry : selectedByRole.entrySet()) {
            int added = 0;
            for (FashionReferenceGarment garment : entry.getValue()) {
                SeededGarment seeded = copyToWardrobe(externalUserId, garment, entry.getKey(), fixtureMarker);
                itemIds.add(seeded.wardrobeItemId());
                added++;
            }
            addedByRole.put(entry.getKey(), added);
        }
        int addedCount = addedByRole.values().stream().mapToInt(Integer::intValue).sum();
        int expected = targets.values().stream().mapToInt(Integer::intValue).sum();
        if (addedCount < expected) {
            throw new IllegalStateException("公共参考库不足以构造完整衣橱夹具：" + addedCount + "/" + expected);
        }
        return new FixtureResult(existing.size(), addedCount, itemIds, addedByRole, fixtureMarker);
    }

    private boolean matchesFixtureRole(FashionReferenceGarment garment, String role) {
        return switch (role) {
            case "TOP" -> matchesCategory(garment, TOP_CATEGORIES);
            case "BOTTOM" -> matchesCategory(garment, BOTTOM_CATEGORIES);
            case "OUTERWEAR" -> matchesCategory(garment,
                    Set.of("OUTERWEAR", "JACKET", "BLAZER", "COAT", "TRENCH", "CARDIGAN"));
            case "DRESS" -> matchesCategory(garment, Set.of("DRESS", "ONE_PIECE", "JUMPSUIT"));
            default -> false;
        };
    }

    private FashionReferenceGarment firstRenderable(
            FashionReferenceLook look,
            Set<String> categories,
            Set<String> existingSourceKeys
    ) {
        if (look == null) return null;
        return look.garments().stream()
                .filter(this::renderable)
                .filter(garment -> matchesCategory(garment, categories))
                .filter(garment -> !existingSourceKeys.contains(sourceKey(garment)))
                .findFirst()
                .orElse(null);
    }

    private SeededGarment copyToWardrobe(
            String externalUserId,
            FashionReferenceGarment garment,
            String role
    ) {
        return copyToWardrobe(externalUserId, garment, role, "DEMO_SEED");
    }

    private SeededGarment copyToWardrobe(
            String externalUserId,
            FashionReferenceGarment garment,
            String role,
            String fixtureMarker
    ) {
        byte[] bytes = references.garmentImage(garment.cutoutAssetId(), garment.cutoutAssetVersion())
                .orElseThrow(() -> new IllegalStateException("Reference garment image is unavailable"));
        String displayName = FashionItemNamer.nameFor(
                effectiveCategory(garment), garment.colorPrimary(),
                garment.displayName() + " " + garment.attributesJson(), garment.fitCode(), garment.patternCode());
        String wardrobeCategory = wardrobeCategory(garment, role);
        StoredImage copied = images.saveIncoming(
                externalUserId,
                "验收测试衣柜单品（来自外部候选复制）：" + displayName,
                bytes,
                garment.cutoutAssetMediaType());
        imageMetadata.record(externalUserId, copied, images instanceof OssImageAssetStore ? "oss" : "local");
        WardrobeItemDraft draft = new WardrobeItemDraft(
                displayName,
                role,
                wardrobeCategory,
                safe(garment.colorPrimary()),
                garment.secondaryColors(),
                garment.styleTags(),
                safe(garment.fitCode()),
                safe(garment.patternCode()),
                garment.seasonTags(),
                garment.occasionTags(),
                garment.materialTags().isEmpty() ? "" : garment.materialTags().getFirst(),
                "DEMO_SEED",
                "验收测试衣柜单品，复制自外部候选；fixtureMarker=" + fixtureMarker + ";"
                        + sourceKey(garment)
                        + "; originalCategory=" + effectiveCategory(garment),
                "1.0.0",
                garment.attributesJson(),
                garment.confidence() == null ? BigDecimal.ONE : garment.confidence());
        WardrobeItem item = fashion.addWardrobeItemWithImage(
                externalUserId, draft, copied.assetId(), copied.version());
        return new SeededGarment(item.id(), displayName, role, bytes);
    }

    private boolean renderable(FashionReferenceGarment garment) {
        return garment != null
                && "READY".equalsIgnoreCase(safe(garment.cutoutStatus()))
                && !safe(garment.cutoutAssetId()).isBlank()
                && garment.cutoutAssetVersion() > 0;
    }

    private static boolean matchesCategory(FashionReferenceGarment garment, Set<String> categories) {
        return categories.contains(code(garment.categoryCode()))
                || categories.contains(code(garment.subCategoryCode()));
    }

    private static String effectiveCategory(FashionReferenceGarment garment) {
        String subCategory = code(garment.subCategoryCode());
        return subCategory.isBlank() || subCategory.startsWith("UNKNOWN")
                ? code(garment.categoryCode())
                : subCategory;
    }

    private static String wardrobeCategory(FashionReferenceGarment garment, String role) {
        String subCategory = code(garment.subCategoryCode());
        if (WARDROBE_TAXONOMY_CODES.contains(subCategory)) return subCategory;
        String category = code(garment.categoryCode());
        if (WARDROBE_TAXONOMY_CODES.contains(category)) return category;
        return "BOTTOM".equalsIgnoreCase(role) ? "BOTTOM" : "TOP";
    }

    private static String sourceKey(FashionReferenceGarment garment) {
        return "demoSourceGarmentId=" + garment.id();
    }

    private static String code(String value) {
        return safe(value).toUpperCase(Locale.ROOT);
    }

    private static String safe(String value) {
        return value == null ? "" : value.replace('\u0000', ' ').strip();
    }

    public record SeedResult(int existingWardrobeCount, List<SeededOutfit> outfits) {
        public SeedResult {
            outfits = outfits == null ? List.of() : List.copyOf(outfits);
        }

        public int addedGarmentCount() {
            return outfits.size() * 2;
        }
    }

    public record SeededOutfit(int rank, String referenceCode, SeededGarment top, SeededGarment bottom) { }

    public record SeededGarment(long wardrobeItemId, String displayName, String role, byte[] imageBytes) {
        public SeededGarment {
            imageBytes = imageBytes == null ? new byte[0] : imageBytes.clone();
        }

        @Override
        public byte[] imageBytes() {
            return imageBytes.clone();
        }
    }

    public record FixtureResult(
            int existingWardrobeCount,
            int addedGarmentCount,
            List<Long> itemIds,
            Map<String, Integer> addedByRole,
            String marker
    ) {
        public FixtureResult {
            itemIds = itemIds == null ? List.of() : List.copyOf(itemIds);
            addedByRole = addedByRole == null ? Map.of() : Map.copyOf(addedByRole);
        }
    }
}
