package com.example.ykdsummer.ai.orchestration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.context.support.GenericApplicationContext;

class AgentToolCatalogTest {

    @Test
    void declaresTheCompleteTypedWardrobeAgentSurface() {
        assertThat(AgentToolCatalog.names()).contains("search_conversation_history_precise",
                "review_current_outfits", "create_multi_image_revision",
                "search_successful_fashion_history", "analyze_image_garments",
                "resolve_quoted_garments","compose_quoted_outfit","try_on_quoted_outfit");
        assertThat(AgentToolCatalog.require("analyze_image_garments").risk())
                .isEqualTo(AgentToolCatalog.Risk.READ_ONLY);
        assertThat(AgentToolCatalog.require("analyze_image_garments").routeTerminal()).isFalse();
        assertThat(AgentToolCatalog.require("generate_image").routeTerminal()).isTrue();
        assertThat(AgentToolCatalog.names(AgentToolCatalog.Capability.TEMPORARY_IMAGE_ANALYSIS))
                .containsExactlyInAnyOrder("analyze_image_garments", "review_temporary_garment_photo", "show_temporary_garment_candidates",
                        "select_temporary_garment_candidate", "search_temporary_garment_candidates",
                        "get_temporary_garment_cutout_status", "compose_temporary_garment_outfit_board");
        assertThat(AgentToolCatalog.names(AgentToolCatalog.Capability.TRY_ON_OUTFIT))
                .contains("virtual_try_on_temporary_outfit", "check_temporary_outfit_tryon_status",
                        "retry_temporary_outfit_tryon");
        assertThat(AgentToolCatalog.require("virtual_try_on_temporary_outfit").requiredEvidence())
                .contains(AgentToolCatalog.Evidence.EXTERNAL_CANDIDATE,
                        AgentToolCatalog.Evidence.PERSON_TEMPLATE);
        assertThat(AgentToolCatalog.packages("virtual_try_on_temporary_outfit"))
                .contains(AgentToolCatalog.CapabilityPackage.TRY_ON);
        assertThat(AgentToolCatalog.terminalNames()).contains("virtual_try_on_temporary_outfit");
        assertThat(AgentToolCatalog.require("search_successful_fashion_history").risk())
                .isEqualTo(AgentToolCatalog.Risk.READ_ONLY);
        assertThat(AgentToolCatalog.names(AgentToolCatalog.Capability.FASHION_HISTORY))
                .containsExactly("search_successful_fashion_history");
        assertThat(AgentToolCatalog.packages("analyze_image_garments"))
                .contains(AgentToolCatalog.CapabilityPackage.VISUAL_REFERENCE);
        assertThat(AgentToolCatalog.packages("search_temporary_garment_candidates"))
                .containsExactly(AgentToolCatalog.CapabilityPackage.TEMPORARY_GARMENT_SEARCH);
        assertThat(AgentToolCatalog.packages("search_wardrobe_semantic"))
                .contains(AgentToolCatalog.CapabilityPackage.WARDROBE_SEARCH);
        assertThat(AgentToolCatalog.packages("compose_temporary_garment_outfit_board"))
                .contains(AgentToolCatalog.CapabilityPackage.OUTFIT_BOARD);
        assertThat(AgentToolCatalog.packages("not_a_real_tool")).isEmpty();
        assertThat(AgentToolCatalog.definitions().values())
                .allSatisfy(definition -> {
                    assertThat(definition.name()).isNotBlank();
                    assertThat(definition.domain()).isNotNull();
                    assertThat(definition.risk()).isNotNull();
                    assertThat(definition.executionMode()).isNotNull();
                    assertThat(definition.requiredEvidence()).isNotNull();
                    assertThat(definition.capabilities()).isNotNull();
                });
        assertThat(AgentToolCatalog.names(AgentToolCatalog.Capability.WARDROBE_INTAKE))
                .containsExactlyInAnyOrder(
                        "get_current_image", "inspect_image", "analyze_wardrobe_photo",
                        "list_wardrobe_photo_candidates", "submit_garment_cutout",
                        "get_garment_cutout_status", "cancel_wardrobe_candidate",
                        "update_wardrobe_candidate_labels", "confirm_wardrobe_candidate",
                        "get_wardrobe_confirmation_result",
                        "edit_garment_draft", "retry_garment_cutout",
                        "list_garment_draft_versions", "preview_garment_draft_version");
        assertThat(AgentToolCatalog.terminalNames())
                .contains("recommend_outfits_from_wardrobe", "find_external_outfits",
                        "replace_selected_outfit_garment", "create_multi_image_revision")
                .doesNotContain("analyze_image_garments");
    }

    @Test
    void registryExposesCatalogMetadataAndOnlyCatalogCallbacks() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean("weatherProbe", WeatherProbe.class);
            context.registerBean("unrelatedProbe", UnrelatedProbe.class);
            context.refresh();
            ToolRegistry registry = new ToolRegistry(context);

            registry.onApplicationEvent(new ContextRefreshedEvent(context));

            assertThat(registry.allToolMeta()).singleElement().satisfies(meta -> {
                assertThat(meta.name()).isEqualTo("get_current_weather");
                assertThat(meta.domain()).isEqualTo(AgentToolCatalog.Domain.TIME_AND_WEATHER);
                assertThat(meta.risk()).isEqualTo(AgentToolCatalog.Risk.READ_ONLY);
                assertThat(meta.capabilities()).contains(AgentToolCatalog.Capability.WEATHER);
            });
            assertThat(registry.allToolCallbacks())
                    .extracting(callback -> callback.getToolDefinition().name())
                    .containsExactly("get_current_weather");
        }
    }

    @Test
    void duplicateToolNamesFailFastInsteadOfSilentlyOverwriting() {
        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.registerBean("weatherProbeA", WeatherProbe.class);
            context.registerBean("weatherProbeB", WeatherProbe.class);
            context.refresh();
            ToolRegistry registry = new ToolRegistry(context);

            assertThatThrownBy(() -> registry.onApplicationEvent(new ContextRefreshedEvent(context)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessageContaining("Duplicate Agent @Tool name")
                    .hasMessageContaining("get_current_weather");
        }
    }

    static final class WeatherProbe {
        @Tool(name = "get_current_weather", description = "test weather")
        public String weather() {
            return "sunny";
        }
    }

    static final class UnrelatedProbe {
        @Tool(name = "not_in_agent_catalog", description = "must remain hidden")
        public String unrelated() {
            return "hidden";
        }
    }
}
