package com.devrag.api.mcp;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.constructors;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.domain.JavaConstructor;
import com.tngtech.archunit.core.domain.JavaParameter;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.lang.ArchCondition;
import com.tngtech.archunit.lang.ConditionEvents;
import com.tngtech.archunit.lang.SimpleConditionEvent;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.annotation.Qualifier;

/**
 * Enforces architectural invariant #16: MCP tools may inject only the {@code @Qualifier(
 * "mcpStateless")} ChatClient — never the default (memory-bearing) one. The current design injects
 * {@code RagService} rather than any ChatClient, so this is a safety net that fails the build the
 * moment someone wires a default ChatClient into {@code com.devrag.api.mcp}.
 */
class McpToolArchitectureTest {

    private static final String MCP_PACKAGE = "com.devrag.api.mcp";
    private static final String MCP_STATELESS = "mcpStateless";

    @Test
    void mcpToolsMustNotInjectDefaultChatClient() {
        JavaClasses mcpClasses =
                new ClassFileImporter()
                        .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
                        .importPackages(MCP_PACKAGE);

        constructors()
                .that()
                .areDeclaredInClassesThat()
                .resideInAPackage(MCP_PACKAGE + "..")
                .should(notInjectDefaultChatClient())
                .because(
                        "invariant #16: only the @Qualifier(\"mcpStateless\") ChatClient is allowed"
                                + " in MCP tools")
                .check(mcpClasses);
    }

    private static ArchCondition<JavaConstructor> notInjectDefaultChatClient() {
        return new ArchCondition<>(
                "not inject a default (non-@Qualifier(\"mcpStateless\")) ChatClient") {
            @Override
            public void check(JavaConstructor ctor, ConditionEvents events) {
                for (JavaParameter param : ctor.getParameters()) {
                    if (!param.getRawType().isAssignableTo(ChatClient.class)) {
                        continue;
                    }
                    boolean stateless =
                            param.tryGetAnnotationOfType(Qualifier.class)
                                    .map(q -> MCP_STATELESS.equals(q.value()))
                                    .orElse(false);
                    if (!stateless) {
                        events.add(
                                SimpleConditionEvent.violated(
                                        ctor,
                                        ctor.getFullName()
                                                + " injects a default ChatClient (missing"
                                                + " @Qualifier(\"mcpStateless\"))"));
                    }
                }
            }
        };
    }
}
