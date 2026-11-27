package com.example.ykdsummer.ai.orchestration;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.ApplicationContext;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextRefreshedEvent;
import org.springframework.stereotype.Component;
import org.springframework.util.ClassUtils;

import java.lang.reflect.Method;
import java.util.*;

/**
 * 微信服装 Agent 的 Tool 注册表。
 *
 * <p>容器内可能仍有历史功能的 Bean，但不能因为标了 {@code @Tool} 就自动交给模型。
 * 这里采用默认拒绝，只暴露衣橱/公共参考/外部图片候选/试衣、图片、天气、时间和提醒所需工具，避免聊天模型获得
 * 飞书、娱乐、财经、旅游等与服装主线无关的能力。</p>
 *
 * <p>在 {@link ContextRefreshedEvent} 事件中扫描，确保所有 Bean 均已初始化完成，
 * 避免循环依赖。</p>
 */
@Component
public class ToolRegistry implements ApplicationListener<ContextRefreshedEvent> {

    private static final Logger log = LoggerFactory.getLogger(ToolRegistry.class);

    private final ApplicationContext applicationContext;
    private volatile Map<String, ToolEntry> tools = Map.of();

    public ToolRegistry(ApplicationContext applicationContext) {
        this.applicationContext = applicationContext;
    }

    @Override
    public void onApplicationEvent(ContextRefreshedEvent event) {
        // 只处理 root context（避免重复扫描）
        if (event.getApplicationContext() != applicationContext) {
            return;
        }
        this.tools = collectTools(applicationContext);
    }

    /** 返回所有工具的元信息（用于构建 LLM 的 tool description prompt）。 */
    public List<ToolMeta> allToolMeta() {
        if (tools == null) return List.of();
        return tools.values().stream()
                .map(entry -> new ToolMeta(
                        entry.name,
                        entry.description,
                        entry.definition.domain(),
                        entry.definition.risk(),
                        entry.definition.requiredEvidence(),
                        entry.definition.capabilities(),
                        entry.definition.routeTerminal(),
                        entry.definition.executionMode()))
                .toList();
    }

    /** 根据工具名查找对应的 Bean 和方法。 */
    public Optional<ToolEntry> find(String actionName) {
        if (tools == null) return Optional.empty();
        return Optional.ofNullable(tools.get(actionName));
    }

    /** 获取所有工具 Bean（用于 Spring AI .tools() 注册）。 */
    public Object[] allToolBeans() {
        if (tools == null) {
            log.warn("allToolBeans() called but tools not initialized yet");
            return new Object[0];
        }
        Object[] beans = tools.values().stream()
                .map(ToolEntry::bean)
                .distinct()
                .toArray();
        log.debug("allToolBeans() returning {} beans for {} tool entries",
                beans.length, tools.size());
        return beans;
    }

    /**
     * Returns only callbacks represented by this catalog. Filtering callback-by-callback prevents a
     * provider Bean that later gains an unrelated {@code @Tool} method from accidentally widening
     * the model's authority.
     */
    public List<ToolCallback> allToolCallbacks() {
        Map<String, ToolEntry> snapshot = tools;
        if (snapshot.isEmpty()) return List.of();
        List<ToolCallback> callbacks = new ArrayList<>();
        Set<String> callbackNames = new LinkedHashSet<>();
        for (Object bean : snapshot.values().stream().map(ToolEntry::bean).distinct().toList()) {
            for (ToolCallback callback : ToolCallbacks.from(bean)) {
                String name = callback.getToolDefinition().name();
                if (!snapshot.containsKey(name)) continue;
                if (!callbackNames.add(name)) {
                    throw new IllegalStateException("Duplicate Spring AI ToolCallback name: " + name);
                }
                callbacks.add(callback);
            }
        }
        if (!callbackNames.equals(snapshot.keySet())) {
            Set<String> missing = new LinkedHashSet<>(snapshot.keySet());
            missing.removeAll(callbackNames);
            throw new IllegalStateException("Catalog tools have no Spring AI callback: " + missing);
        }
        return List.copyOf(callbacks);
    }

    private Map<String, ToolEntry> collectTools(ApplicationContext context) {
        LinkedHashMap<String, ToolEntry> collected = new LinkedHashMap<>();
        String[] beanNames = context.getBeanDefinitionNames();
        for (String name : beanNames) {
            Object bean = context.getBean(name);
            Class<?> beanClass = ClassUtils.getUserClass(bean);
            for (Method method : beanClass.getMethods()) {
                Tool annotation = method.getAnnotation(Tool.class);
                if (annotation != null) {
                    String toolName = annotation.name();
                    if (toolName.isBlank()) {
                        toolName = method.getName();
                    }
                    Optional<AgentToolCatalog.Definition> definition = AgentToolCatalog.find(toolName);
                    if (definition.isEmpty()) {
                        if (beanClass.getPackageName().startsWith("com.example.ykdsummer.fashion.tool")) {
                            throw new IllegalStateException("Fashion @Tool is missing AgentToolCatalog metadata: "
                                    + toolName + " (" + beanClass.getName() + ")");
                        }
                        log.debug("Skipped non-fashion tool: {} ({})", toolName, beanClass.getSimpleName());
                        continue;
                    }
                    String description = annotation.description();
                    ToolEntry previous = collected.putIfAbsent(toolName,
                            new ToolEntry(toolName, description, bean, method, definition.orElseThrow()));
                    if (previous != null) {
                        throw new IllegalStateException("Duplicate Agent @Tool name: " + toolName
                                + " in " + previous.bean().getClass().getName()
                                + " and " + beanClass.getName());
                    }
                    log.debug("Registered tool: {} ({})", toolName, beanClass.getSimpleName());
                }
            }
        }
        log.info("ToolRegistry collected {} tool(s): {}", collected.size(), collected.keySet());
        return Collections.unmodifiableMap(collected);
    }

    /** 单个工具的注册条目。 */
    public record ToolEntry(
            String name,
            String description,
            Object bean,
            Method method,
            AgentToolCatalog.Definition definition
    ) {}

    /** 工具的元信息（用于构建 Prompt）。 */
    public record ToolMeta(
            String name,
            String description,
            AgentToolCatalog.Domain domain,
            AgentToolCatalog.Risk risk,
            Set<AgentToolCatalog.Evidence> requiredEvidence,
            Set<AgentToolCatalog.Capability> capabilities,
            boolean routeTerminal,
            AgentToolCatalog.ExecutionMode executionMode
    ) {}
}
