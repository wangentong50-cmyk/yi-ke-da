package com.example.ykdsummer.fashion.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.ykdsummer.ai.service.AiChatService;
import com.example.ykdsummer.ai.orchestration.ToolRegistry;
import com.example.ykdsummer.testsupport.IsolatedMySqlTestDatabase;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

@EnabledIfEnvironmentVariable(named = "PERSISTENCE_INTEGRATION", matches = "true")
@SpringBootTest(
        properties = {
                "ilink.enabled=false",
                "app.persistence.enabled=true",
                "app.persistence.redis.enabled=false",
                "app.admin.enabled=false",
                "app.fashion.semantic.enabled=false",
                "app.reminder.enabled=false"
        },
        webEnvironment = SpringBootTest.WebEnvironment.NONE
)
class FashionPersistenceApplicationContextTest {
    private static IsolatedMySqlTestDatabase database;

    @DynamicPropertySource
    static void isolatedPersistence(DynamicPropertyRegistry registry) {
        database = IsolatedMySqlTestDatabase.openFromEnvironment();
        registry.add("app.persistence.jdbc-url", database::jdbcUrl);
        registry.add("app.persistence.username", database::username);
        registry.add("app.persistence.password", database::password);
    }

    @AfterAll
    static void closeDatabase() {
        if (database != null) database.close();
    }

    @Autowired
    private FashionAgentWorkflowContextProvider workflowContext;

    @Autowired
    private AiChatService chatService;

    @Autowired
    private ToolRegistry toolRegistry;

    @Test
    void injectsTheDurableFashionWorkflowContextIntoTheChatService() {
        assertThat(ReflectionTestUtils.getField(chatService, "fashionWorkflowContext"))
                .isSameAs(workflowContext);
    }

    @Test
    void exposesThePersistenceBackedFashionToolChainWithoutDuplicateNames() {
        List<String> names = toolRegistry.allToolMeta().stream().map(ToolRegistry.ToolMeta::name).toList();

        assertThat(names).contains("search_wardrobe", "show_wardrobe_items",
                "search_fashion_references", "search_fashion_products",
                "recommend_external_companion_garments", "select_external_companion_garment");
        // Semantic/Qdrant tools have their own opt-in live probes. This MySQL context test must stay hermetic
        // when Qdrant is intentionally absent, while still proving the durable fashion chain is wired.
        assertThat(names).doesNotContain("search_wardrobe_semantic", "recommend_outfits_from_wardrobe");
        assertThat(names).hasSizeGreaterThanOrEqualTo(39);
        assertThat(names).doesNotHaveDuplicates();
    }
}
