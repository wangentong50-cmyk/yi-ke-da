package com.example.ykdsummer.ai.orchestration;

import java.util.Collections;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Single, typed source of truth for tools that the wardrobe Agent may expose.
 *
 * <p>The {@code @Tool} annotation remains the schema source consumed by Spring AI. This catalog owns
 * the policy facts that must not be inferred from a package name: membership, domain, risk, required
 * evidence, route capabilities and terminal behavior.</p>
 */
public final class AgentToolCatalog {

    public enum Domain {
        TIME_AND_WEATHER,
        IMAGE,
        REMINDER,
        WARDROBE,
        FASHION_SEARCH,
        OUTFIT_RECOMMENDATION,
        TRY_ON,
        USER_PROFILE
    }

    public enum Risk {
        READ_ONLY,
        USER_DATA_WRITE,
        EXTERNAL_SIDE_EFFECT
    }

    public enum ExecutionMode {
        SYNCHRONOUS,
        ASYNC_TASK
    }

    /** Model-facing groups; these describe business capabilities, not permissions. */
    public enum CapabilityPackage {
        VISUAL_REFERENCE,
        TEMPORARY_GARMENT_SEARCH,
        WARDROBE_SEARCH,
        CROSS_SOURCE_OUTFIT,
        OUTFIT_BOARD,
        TRY_ON,
        IMAGE_TASK_STATUS,
        CONVERSATION_MEMORY
    }

    public enum Evidence {
        USER_SCOPE,
        CURRENT_IMAGE,
        REFERENCE_IMAGES,
        WARDROBE_CANDIDATE,
        WARDROBE_ITEM,
        EXTERNAL_CANDIDATE,
        SELECTED_OUTFIT,
        PERSON_TEMPLATE
    }

    /** Route-level capabilities. A tool can participate in more than one route. */
    public enum Capability {
        COMMON,
        WEATHER,
        SAFE_ACKNOWLEDGEMENT,
        SELECTED,
        SELECT_OUTFIT,
        SHOW_OUTFIT,
        EXPLAIN_OUTFIT_SOURCE,
        TRY_ON_OUTFIT,
        DIRECT_TRY_ON,
        TRY_ON_STATUS,
        PERSON_TEMPLATE,
        PERSONAL_SEARCH,
        PERSONAL_VISUAL_SEARCH,
        PERSONAL_RECOMMEND,
        PERSONAL_SCENE_RECOMMEND,
        EXTERNAL_SEARCH,
        CROSS_SOURCE,
        EXTERNAL_SCENARIO,
        REVIEW,
        IMAGE_TASK_STATUS,
        FASHION_HISTORY,
        REMINDER,
        SOURCE_SCOPE,
        CONCEPT_IMAGE_GENERATION,
        WARDROBE_CAPTURE,
        WARDROBE_DRAFT_REVIEW,
        WARDROBE_INTAKE,
        MULTI_IMAGE_EDIT,
        TEMPORARY_IMAGE_ANALYSIS
    }

    public record Definition(
            String name,
            Domain domain,
            Risk risk,
            Set<Evidence> requiredEvidence,
            Set<Capability> capabilities,
            boolean routeTerminal,
            ExecutionMode executionMode
    ) {
        public Definition {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("Tool name must not be blank");
            if (domain == null) throw new IllegalArgumentException("Tool domain must not be null: " + name);
            if (risk == null) throw new IllegalArgumentException("Tool risk must not be null: " + name);
            if (executionMode == null) throw new IllegalArgumentException("Execution mode is required: " + name);
            requiredEvidence = immutableEnumSet(requiredEvidence);
            capabilities = immutableEnumSet(capabilities);
        }
    }

    private static final Map<String, Definition> DEFINITIONS = buildDefinitions();

    private AgentToolCatalog() { }

    public static Optional<Definition> find(String name) {
        return Optional.ofNullable(DEFINITIONS.get(name));
    }

    public static Definition require(String name) {
        Definition definition = DEFINITIONS.get(name);
        if (definition == null) throw new IllegalArgumentException("Unknown Agent tool: " + name);
        return definition;
    }

    public static Set<String> names() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(DEFINITIONS.keySet()));
    }

    public static Set<String> names(Capability capability) {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        DEFINITIONS.values().stream()
                .filter(definition -> definition.capabilities().contains(capability))
                .map(Definition::name)
                .forEach(names::add);
        return Collections.unmodifiableSet(names);
    }

    public static Set<String> terminalNames() {
        LinkedHashSet<String> names = new LinkedHashSet<>();
        DEFINITIONS.values().stream()
                .filter(Definition::routeTerminal)
                .map(Definition::name)
                .forEach(names::add);
        return Collections.unmodifiableSet(names);
    }

    public static Set<CapabilityPackage> packages(String toolName) {
        Definition definition = DEFINITIONS.get(toolName);
        if (definition == null) return Set.of();
        EnumSet<CapabilityPackage> result = EnumSet.noneOf(CapabilityPackage.class);
        for (Capability capability : definition.capabilities()) {
            switch (capability) {
                case WARDROBE_CAPTURE, MULTI_IMAGE_EDIT ->
                        result.add(CapabilityPackage.VISUAL_REFERENCE);
                case PERSONAL_SEARCH, PERSONAL_VISUAL_SEARCH, PERSONAL_RECOMMEND,
                        PERSONAL_SCENE_RECOMMEND -> result.add(CapabilityPackage.WARDROBE_SEARCH);
                case CROSS_SOURCE, EXTERNAL_SCENARIO ->
                        result.add(CapabilityPackage.CROSS_SOURCE_OUTFIT);
                case SELECTED, SELECT_OUTFIT, SHOW_OUTFIT, EXPLAIN_OUTFIT_SOURCE ->
                        result.add(CapabilityPackage.OUTFIT_BOARD);
                case TRY_ON_OUTFIT, DIRECT_TRY_ON, TRY_ON_STATUS, PERSON_TEMPLATE ->
                        result.add(CapabilityPackage.TRY_ON);
                case IMAGE_TASK_STATUS -> result.add(CapabilityPackage.IMAGE_TASK_STATUS);
                case COMMON -> {
                    if (definition.domain() == Domain.USER_PROFILE
                            && (toolName.contains("conversation_history")
                            || toolName.equals("read_conversation_excerpt"))) {
                        result.add(CapabilityPackage.CONVERSATION_MEMORY);
                    }
                }
                default -> { }
            }
        }
        if (toolName.equals("review_temporary_garment_photo")
                || toolName.equals("resolve_quoted_garments")
                || toolName.equals("analyze_image_garments")
                || toolName.equals("inspect_image")
                || toolName.equals("show_temporary_garment_candidates")
                || toolName.equals("select_temporary_garment_candidate")
                || toolName.equals("get_temporary_garment_cutout_status")) {
            result.add(CapabilityPackage.VISUAL_REFERENCE);
        }
        if (toolName.equals("search_temporary_garment_candidates")) {
            result.add(CapabilityPackage.TEMPORARY_GARMENT_SEARCH);
        }
        if (toolName.equals("search_fashion_products") || toolName.equals("search_fashion_references")
                || toolName.equals("recommend_external_companion_garments")
                || toolName.equals("find_external_outfits")) {
            result.add(CapabilityPackage.CROSS_SOURCE_OUTFIT);
        }
        if (toolName.equals("compose_temporary_garment_outfit_board")
                || toolName.equals("list_retained_garments") || toolName.equals("compose_retained_outfit")
                || toolName.equals("compose_external_outfit_board")
                || toolName.equals("show_selected_outfit_board")) {
            result.add(CapabilityPackage.OUTFIT_BOARD);
        }
        return result.isEmpty() ? Set.of() : Collections.unmodifiableSet(result);
    }

    public static Map<String, Definition> definitions() {
        return DEFINITIONS;
    }

    private static Map<String, Definition> buildDefinitions() {
        Builder builder = new Builder();

        builder.read("get_current_weather", Domain.TIME_AND_WEATHER);
        builder.read("resolve_quoted_garments",Domain.OUTFIT_RECOMMENDATION,Evidence.USER_SCOPE,Evidence.CURRENT_IMAGE);
        builder.read("search_quoted_companions",Domain.OUTFIT_RECOMMENDATION,Evidence.USER_SCOPE);
        builder.write("compose_quoted_outfit",Domain.OUTFIT_RECOMMENDATION,Evidence.USER_SCOPE,Evidence.CURRENT_IMAGE);
        builder.external("try_on_quoted_outfit",Domain.TRY_ON,Evidence.USER_SCOPE,Evidence.CURRENT_IMAGE,Evidence.PERSON_TEMPLATE);
        builder.read("search_conversation_history", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.read("search_conversation_history_precise", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.read("read_conversation_excerpt", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.write("remember_user_preference", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.write("forget_user_preference", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.write("clear_chat_history", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.read("get_current_china_time", Domain.TIME_AND_WEATHER);
        builder.read("get_running_tasks", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("check_image_task", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("search_successful_fashion_history", Domain.TRY_ON, Evidence.USER_SCOPE);
        builder.external("retry_last_image_task", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.external("generate_image", Domain.IMAGE);
        builder.read("get_current_image", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("list_recent_images", Domain.IMAGE, Evidence.USER_SCOPE);
        // Historical assets can be inspected without a new upload. ImageTools still resolves
        // ownership and expiry through the user-scoped asset store before reading any pixels.
        builder.read("inspect_image", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("analyze_image_garments", Domain.IMAGE, Evidence.USER_SCOPE, Evidence.CURRENT_IMAGE);
        builder.read("show_temporary_garment_candidates", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("select_temporary_garment_candidate", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("search_temporary_garment_candidates", Domain.FASHION_SEARCH, Evidence.USER_SCOPE);
        builder.read("review_temporary_garment_photo", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.read("get_temporary_garment_cutout_status", Domain.IMAGE, Evidence.USER_SCOPE);
        builder.external("compose_temporary_garment_outfit_board", Domain.OUTFIT_RECOMMENDATION,
                Evidence.USER_SCOPE, Evidence.EXTERNAL_CANDIDATE);
        builder.external("create_image_revision", Domain.IMAGE, Evidence.CURRENT_IMAGE);
        builder.external("create_multi_image_revision", Domain.IMAGE, Evidence.REFERENCE_IMAGES, Evidence.USER_SCOPE);
        builder.write("restore_image_version", Domain.IMAGE, Evidence.CURRENT_IMAGE);
        builder.write("create_scheduled_agent_task", Domain.REMINDER, Evidence.USER_SCOPE);
        builder.read("list_wechat_reminders", Domain.REMINDER, Evidence.USER_SCOPE);
        builder.write("cancel_wechat_reminder", Domain.REMINDER, Evidence.USER_SCOPE);

        builder.read("search_fashion_products", Domain.FASHION_SEARCH);
        builder.read("recommend_cross_source_companion", Domain.OUTFIT_RECOMMENDATION,
                Evidence.WARDROBE_ITEM, Evidence.EXTERNAL_CANDIDATE);
        // This composes verified catalog images in memory and does not mutate state or call a provider.
        builder.read("compose_external_outfit_board", Domain.OUTFIT_RECOMMENDATION,
                Evidence.EXTERNAL_CANDIDATE);
        // Exact journey selections and pinned image versions; local rendering, no paid provider.
        builder.read("list_retained_garments", Domain.OUTFIT_RECOMMENDATION, Evidence.USER_SCOPE);
        builder.read("compose_retained_outfit", Domain.OUTFIT_RECOMMENDATION, Evidence.USER_SCOPE);
        builder.read("recommend_external_companion_garments", Domain.OUTFIT_RECOMMENDATION,
                Evidence.EXTERNAL_CANDIDATE);
        builder.write("select_external_companion_garment", Domain.OUTFIT_RECOMMENDATION,
                Evidence.EXTERNAL_CANDIDATE);
        builder.read("find_external_outfits", Domain.OUTFIT_RECOMMENDATION,
                Evidence.USER_SCOPE);
        builder.write("record_fashion_search_feedback", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.read("review_current_outfits", Domain.OUTFIT_RECOMMENDATION,
                Evidence.SELECTED_OUTFIT, Evidence.USER_SCOPE);
        builder.read("explain_current_outfit_sources", Domain.OUTFIT_RECOMMENDATION,
                Evidence.SELECTED_OUTFIT);
        builder.read("get_outfit_recommendation_status", Domain.OUTFIT_RECOMMENDATION,
                Evidence.USER_SCOPE);
        builder.write("recommend_outfits_from_wardrobe", Domain.OUTFIT_RECOMMENDATION,
                Evidence.WARDROBE_ITEM);
        builder.write("select_recommended_outfit", Domain.OUTFIT_RECOMMENDATION,
                Evidence.USER_SCOPE);
        builder.read("show_current_recommended_wardrobe_items", Domain.OUTFIT_RECOMMENDATION,
                Evidence.WARDROBE_ITEM);
        builder.read("list_person_tryon_templates", Domain.TRY_ON, Evidence.USER_SCOPE);
        builder.write("save_person_tryon_template", Domain.TRY_ON, Evidence.CURRENT_IMAGE);
        builder.write("select_person_tryon_template", Domain.TRY_ON, Evidence.PERSON_TEMPLATE);
        builder.read("search_fashion_references", Domain.FASHION_SEARCH);
        builder.write("select_current_outfit", Domain.OUTFIT_RECOMMENDATION,
                Evidence.USER_SCOPE);
        builder.read("show_selected_outfit_board", Domain.OUTFIT_RECOMMENDATION,
                Evidence.SELECTED_OUTFIT);
        builder.read("check_selected_outfit_tryon_status", Domain.TRY_ON,
                Evidence.SELECTED_OUTFIT);
        builder.external("virtual_try_on_selected_outfit", Domain.TRY_ON,
                Evidence.SELECTED_OUTFIT, Evidence.PERSON_TEMPLATE);
        builder.external("virtual_try_on_temporary_outfit", Domain.TRY_ON,
                Evidence.USER_SCOPE, Evidence.EXTERNAL_CANDIDATE, Evidence.PERSON_TEMPLATE);
        builder.read("check_temporary_outfit_tryon_status", Domain.TRY_ON,
                Evidence.USER_SCOPE, Evidence.EXTERNAL_CANDIDATE, Evidence.PERSON_TEMPLATE);
        builder.external("retry_temporary_outfit_tryon", Domain.TRY_ON,
                Evidence.USER_SCOPE, Evidence.EXTERNAL_CANDIDATE, Evidence.PERSON_TEMPLATE);
        builder.external("replace_selected_outfit_garment", Domain.TRY_ON,
                Evidence.SELECTED_OUTFIT, Evidence.WARDROBE_ITEM, Evidence.PERSON_TEMPLATE);
        builder.read("search_wardrobe_semantic", Domain.WARDROBE, Evidence.USER_SCOPE);
        builder.write("add_wardrobe_item", Domain.WARDROBE, Evidence.USER_SCOPE);
        builder.read("get_fashion_profile", Domain.USER_PROFILE, Evidence.USER_SCOPE);
        builder.read("search_wardrobe", Domain.WARDROBE, Evidence.USER_SCOPE);
        builder.read("check_virtual_tryon_status", Domain.TRY_ON, Evidence.WARDROBE_ITEM);
        builder.external("virtual_try_on_wardrobe_item", Domain.TRY_ON,
                Evidence.WARDROBE_ITEM, Evidence.PERSON_TEMPLATE);
        builder.write("select_wardrobe_preview_item", Domain.WARDROBE, Evidence.WARDROBE_ITEM);
        builder.read("show_current_tryon_template", Domain.TRY_ON, Evidence.PERSON_TEMPLATE);
        builder.read("show_wardrobe_items", Domain.WARDROBE, Evidence.USER_SCOPE);
        builder.write("analyze_wardrobe_photo", Domain.WARDROBE, Evidence.CURRENT_IMAGE);
        builder.write("cancel_wardrobe_candidate", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.write("confirm_wardrobe_candidate", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.read("get_wardrobe_confirmation_result", Domain.WARDROBE, Evidence.USER_SCOPE);
        builder.external("edit_garment_draft", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.read("get_garment_cutout_status", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.read("list_garment_draft_versions", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.read("list_wardrobe_photo_candidates", Domain.WARDROBE, Evidence.CURRENT_IMAGE);
        builder.read("preview_garment_draft_version", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.external("retry_garment_cutout", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.external("submit_garment_cutout", Domain.WARDROBE, Evidence.WARDROBE_CANDIDATE);
        builder.write("update_wardrobe_candidate_labels", Domain.WARDROBE,
                Evidence.WARDROBE_CANDIDATE);

        builder.capability(Capability.COMMON,
                "search_conversation_history", "search_conversation_history_precise", "read_conversation_excerpt",
                "get_current_weather", "get_current_china_time",
                "record_fashion_search_feedback");
        builder.capability(Capability.WEATHER, "get_current_weather");
        builder.capability(Capability.SAFE_ACKNOWLEDGEMENT,
                "record_fashion_search_feedback");
        builder.capability(Capability.SELECTED,
                "select_current_outfit", "show_selected_outfit_board", "virtual_try_on_selected_outfit",
                "replace_selected_outfit_garment",
                "check_selected_outfit_tryon_status", "get_outfit_recommendation_status",
                "explain_current_outfit_sources", "select_recommended_outfit",
                "save_person_tryon_template", "list_person_tryon_templates",
                "select_person_tryon_template", "show_current_tryon_template");
        builder.capability(Capability.SELECT_OUTFIT, "select_current_outfit");
        builder.capability(Capability.SHOW_OUTFIT, "select_current_outfit", "show_selected_outfit_board");
        builder.capability(Capability.EXPLAIN_OUTFIT_SOURCE, "explain_current_outfit_sources");
        builder.capability(Capability.TRY_ON_OUTFIT,
                "select_current_outfit", "virtual_try_on_selected_outfit",
                "virtual_try_on_temporary_outfit", "check_temporary_outfit_tryon_status",
                "retry_temporary_outfit_tryon",
                "replace_selected_outfit_garment",
                "check_selected_outfit_tryon_status", "show_current_tryon_template",
                "list_person_tryon_templates", "select_person_tryon_template");
        builder.capability(Capability.DIRECT_TRY_ON,
                "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items",
                "show_current_tryon_template", "list_person_tryon_templates",
                "select_person_tryon_template", "virtual_try_on_wardrobe_item",
                "check_virtual_tryon_status");
        builder.capability(Capability.TRY_ON_STATUS, "check_selected_outfit_tryon_status");
        builder.capability(Capability.PERSON_TEMPLATE,
                "show_current_tryon_template", "list_person_tryon_templates",
                "select_person_tryon_template", "save_person_tryon_template");
        builder.capability(Capability.PERSONAL_SEARCH,
                "search_wardrobe", "search_wardrobe_semantic", "show_wardrobe_items",
                "select_wardrobe_preview_item", "get_fashion_profile");
        builder.capability(Capability.PERSONAL_VISUAL_SEARCH, "show_wardrobe_items");
        builder.capability(Capability.PERSONAL_RECOMMEND,
                "recommend_outfits_from_wardrobe", "get_outfit_recommendation_status");
        builder.capability(Capability.PERSONAL_SCENE_RECOMMEND, "recommend_outfits_from_wardrobe");
        builder.capability(Capability.EXTERNAL_SEARCH,
                "search_fashion_products", "search_fashion_references", "search_temporary_garment_candidates");
        builder.capability(Capability.CROSS_SOURCE, "recommend_cross_source_companion");
        builder.capability(Capability.EXTERNAL_SCENARIO, "find_external_outfits");
        builder.capability(Capability.REVIEW,
                "search_conversation_history", "search_conversation_history_precise",
                "read_conversation_excerpt", "get_outfit_recommendation_status",
                "show_current_recommended_wardrobe_items", "show_selected_outfit_board",
                "explain_current_outfit_sources", "review_current_outfits");
        builder.capability(Capability.REMINDER,
                "create_scheduled_agent_task", "list_wechat_reminders", "cancel_wechat_reminder");
        builder.capability(Capability.CONCEPT_IMAGE_GENERATION, "generate_image");
        builder.capability(Capability.MULTI_IMAGE_EDIT, "create_multi_image_revision");
        builder.capability(Capability.IMAGE_TASK_STATUS,
                "get_running_tasks", "check_image_task", "retry_last_image_task");
        builder.capability(Capability.TEMPORARY_IMAGE_ANALYSIS, "analyze_image_garments", "review_temporary_garment_photo");
        builder.capability(Capability.TEMPORARY_IMAGE_ANALYSIS,
                "show_temporary_garment_candidates", "select_temporary_garment_candidate",
                "search_temporary_garment_candidates", "get_temporary_garment_cutout_status",
                "compose_temporary_garment_outfit_board");
        builder.capability(Capability.FASHION_HISTORY, "search_successful_fashion_history");
        builder.capability(Capability.WARDROBE_CAPTURE,
                "get_current_image", "inspect_image", "analyze_wardrobe_photo",
                "list_wardrobe_photo_candidates", "submit_garment_cutout",
                "get_garment_cutout_status", "cancel_wardrobe_candidate",
                "update_wardrobe_candidate_labels");
        builder.capability(Capability.WARDROBE_DRAFT_REVIEW,
                "get_garment_cutout_status", "cancel_wardrobe_candidate",
                "update_wardrobe_candidate_labels", "confirm_wardrobe_candidate",
                "get_wardrobe_confirmation_result",
                "edit_garment_draft", "retry_garment_cutout",
                "list_garment_draft_versions", "preview_garment_draft_version");
        builder.capability(Capability.WARDROBE_INTAKE,
                "get_current_image", "inspect_image", "analyze_wardrobe_photo",
                "list_wardrobe_photo_candidates", "submit_garment_cutout",
                "get_garment_cutout_status", "cancel_wardrobe_candidate",
                "update_wardrobe_candidate_labels", "confirm_wardrobe_candidate",
                "get_wardrobe_confirmation_result",
                "edit_garment_draft", "retry_garment_cutout",
                "list_garment_draft_versions", "preview_garment_draft_version");

        builder.capability(Capability.COMMON,"resolve_quoted_garments","compose_quoted_outfit","try_on_quoted_outfit");
        builder.capability(Capability.COMMON,"search_quoted_companions");
        builder.terminal("search_quoted_companions");
        builder.capability(Capability.COMMON,"list_retained_garments","compose_retained_outfit");
        builder.capability(Capability.SHOW_OUTFIT,"list_retained_garments","compose_retained_outfit");
        builder.terminal("compose_retained_outfit");
        builder.capability(Capability.SHOW_OUTFIT,"compose_quoted_outfit");
        builder.capability(Capability.TRY_ON_OUTFIT,"try_on_quoted_outfit");
        builder.terminal("compose_quoted_outfit","try_on_quoted_outfit");
        builder.async("try_on_quoted_outfit");
        builder.terminal(
                "recommend_outfits_from_wardrobe",
                "find_external_outfits", "recommend_cross_source_companion", "show_wardrobe_items",
                "select_wardrobe_preview_item", "select_current_outfit", "show_selected_outfit_board",
                "virtual_try_on_selected_outfit", "check_selected_outfit_tryon_status",
                "virtual_try_on_temporary_outfit", "check_temporary_outfit_tryon_status",
                "retry_temporary_outfit_tryon",
                "replace_selected_outfit_garment", "explain_current_outfit_sources",
                "review_current_outfits", "virtual_try_on_wardrobe_item",
                "save_person_tryon_template",
                "generate_image", "create_image_revision", "create_multi_image_revision",
                "show_temporary_garment_candidates", "select_temporary_garment_candidate",
                "get_temporary_garment_cutout_status", "compose_temporary_garment_outfit_board");
        builder.async(
                "generate_image", "create_image_revision", "create_multi_image_revision", "virtual_try_on_selected_outfit",
                "virtual_try_on_temporary_outfit", "retry_temporary_outfit_tryon",
                "replace_selected_outfit_garment",
                "virtual_try_on_wardrobe_item", "edit_garment_draft", "retry_garment_cutout",
                "submit_garment_cutout");
        return builder.build();
    }

    private static <E extends Enum<E>> Set<E> immutableEnumSet(Set<E> values) {
        if (values == null || values.isEmpty()) return Set.of();
        return Collections.unmodifiableSet(EnumSet.copyOf(values));
    }

    private static final class Builder {
        private final Map<String, MutableDefinition> definitions = new LinkedHashMap<>();

        void read(String name, Domain domain, Evidence... evidence) {
            add(name, domain, Risk.READ_ONLY, evidence);
        }

        void write(String name, Domain domain, Evidence... evidence) {
            add(name, domain, Risk.USER_DATA_WRITE, evidence);
        }

        void external(String name, Domain domain, Evidence... evidence) {
            add(name, domain, Risk.EXTERNAL_SIDE_EFFECT, evidence);
        }

        private void add(String name, Domain domain, Risk risk, Evidence... evidence) {
            MutableDefinition value = new MutableDefinition(name, domain, risk);
            Collections.addAll(value.evidence, evidence);
            if (definitions.putIfAbsent(name, value) != null) {
                throw new IllegalStateException("Duplicate Agent tool definition: " + name);
            }
        }

        void capability(Capability capability, String... toolNames) {
            for (String toolName : toolNames) requireMutable(toolName).capabilities.add(capability);
        }

        void terminal(String... toolNames) {
            for (String toolName : toolNames) requireMutable(toolName).routeTerminal = true;
        }

        void async(String... toolNames) {
            for (String toolName : toolNames) requireMutable(toolName).executionMode = ExecutionMode.ASYNC_TASK;
        }

        Map<String, Definition> build() {
            LinkedHashMap<String, Definition> result = new LinkedHashMap<>();
            definitions.values().forEach(value -> result.put(value.name, new Definition(
                    value.name, value.domain, value.risk, value.evidence,
                    value.capabilities, value.routeTerminal, value.executionMode)));
            return Collections.unmodifiableMap(result);
        }

        private MutableDefinition requireMutable(String toolName) {
            MutableDefinition value = definitions.get(toolName);
            if (value == null) throw new IllegalStateException("Capability references unknown tool: " + toolName);
            return value;
        }
    }

    private static final class MutableDefinition {
        private final String name;
        private final Domain domain;
        private final Risk risk;
        private final Set<Evidence> evidence = EnumSet.noneOf(Evidence.class);
        private final Set<Capability> capabilities = EnumSet.noneOf(Capability.class);
        private boolean routeTerminal;
        private ExecutionMode executionMode = ExecutionMode.SYNCHRONOUS;

        private MutableDefinition(String name, Domain domain, Risk risk) {
            this.name = name;
            this.domain = domain;
            this.risk = risk;
        }
    }
}
