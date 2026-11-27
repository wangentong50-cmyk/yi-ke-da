package com.example.ykdsummer.ai.service;

import static org.assertj.core.api.Assertions.assertThat;
import static com.example.ykdsummer.ai.service.StructuredJsonOutput.Failure.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

class StructuredJsonOutputTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final StructuredJsonOutput output = new StructuredJsonOutput(mapper);

    static Stream<Arguments> malformed() {
        return Stream.of(
            Arguments.of("", EMPTY_RESPONSE),
            Arguments.of("   ", EMPTY_RESPONSE),
            Arguments.of("[]", ROOT_NOT_OBJECT),
            Arguments.of("null", ROOT_NOT_OBJECT),
            Arguments.of("true", ROOT_NOT_OBJECT),
            Arguments.of("好的，{}", INVALID_JSON),
            Arguments.of("{}说明", INVALID_JSON),
            Arguments.of("{} {}", INVALID_JSON),
            Arguments.of("{} false", INVALID_JSON),
            Arguments.of("```json\n{}\n```", INVALID_JSON),
            Arguments.of("{'action':'SEARCH'}", INVALID_JSON),
            Arguments.of("{\"a\":1,}", INVALID_JSON),
            Arguments.of("{\"action\":\"SEARCH\",\"action\":\"OTHER\"}", INVALID_JSON),
            Arguments.of("{\"query\":{\"color\":\"BLACK\",\"color\":\"WHITE\"}}", INVALID_JSON),
            Arguments.of("{\"action\":\"SEARCH\"", INVALID_JSON));
    }

    @ParameterizedTest @MethodSource("malformed")
    void rejectsAmbiguousOrIncompleteJson(String raw, StructuredJsonOutput.Failure failure) {
        var result = output.read(raw, JsonOutputContract.GENERIC, false);
        assertThat(result.failure()).isEqualTo(failure);
        assertThat(result.optional()).isEmpty();
    }

    @Test void parsesNestedObjectsAndBracesWithinStringsWithoutRegex() {
        var result = output.read(" \n{\"text\":\"衣服 {编号} 与 \\\"标签\\\"\",\"nested\":{\"items\":[1,2]}}\n",
            JsonOutputContract.GENERIC, false);
        assertThat(result.failure()).isEqualTo(NONE);
        assertThat(result.value().path("nested").path("items")).hasSize(2);
    }

    @Test void limitsSizeAndDepthWithoutChangingTheSharedMapper() throws Exception {
        assertThat(output.read(" ".repeat(StructuredJsonOutput.MAX_CHARACTERS) + "{}",
            JsonOutputContract.GENERIC, false).failure()).isEqualTo(TOO_LARGE);
        String deep = "{\"a\":".repeat(50) + "{}" + "}".repeat(50);
        assertThat(output.read(deep, JsonOutputContract.GENERIC, false).failure()).isEqualTo(INVALID_JSON);
        assertThat(mapper.readTree("{\"a\":1,\"a\":2}").path("a").asInt()).isEqualTo(2);
    }

    @Test void sharedLenientSettingsCannotRelaxStructuredOutputSyntax() throws Exception {
        var lenient = new ObjectMapper().enable(com.fasterxml.jackson.core.JsonParser.Feature.ALLOW_SINGLE_QUOTES)
            .enable(com.fasterxml.jackson.core.JsonParser.Feature.ALLOW_COMMENTS);
        var strict = new StructuredJsonOutput(lenient);
        assertThat(strict.read("{'a':1}", JsonOutputContract.GENERIC, false).failure()).isEqualTo(INVALID_JSON);
        assertThat(strict.read("{/* comment */\"a\":1}", JsonOutputContract.GENERIC, false).failure()).isEqualTo(INVALID_JSON);
        assertThat(lenient.readTree("{'a':1}").path("a").asInt()).isEqualTo(1);
    }

    static Stream<Arguments> finishes() {
        return Stream.of(Arguments.of("LENGTH", TRUNCATED), Arguments.of("length", TRUNCATED),
            Arguments.of("content_filter", CONTENT_FILTER), Arguments.of("tool_calls", UNEXPECTED_TOOL_CALL),
            Arguments.of("future_unknown_reason", UNEXPECTED_FINISH));
    }
    @ParameterizedTest @MethodSource("finishes")
    void rejectsNonSuccessfulFinishEvenWithCompleteJson(String reason, StructuredJsonOutput.Failure failure) {
        var response = new ChatResponse(List.of(new Generation(new AssistantMessage("{}"),
            ChatGenerationMetadata.builder().finishReason(reason).build())));
        assertThat(output.read(response, JsonOutputContract.GENERIC, false).failure()).isEqualTo(failure);
    }

    @Test void checksRefusalBeforeAttemptingToParseAndHandlesMissingResponses() {
        var message = AssistantMessage.builder().content("{}").properties(Map.of("refusal", "refused")).build();
        assertThat(output.read(new ChatResponse(List.of(new Generation(message))),
            JsonOutputContract.GENERIC, false).failure()).isEqualTo(REFUSAL);
        assertThat(output.read((ChatResponse) null, JsonOutputContract.GENERIC, false).failure()).isEqualTo(EMPTY_RESPONSE);
        assertThat(output.read(new ChatResponse(List.of()), JsonOutputContract.GENERIC, false).failure()).isEqualTo(EMPTY_RESPONSE);
    }

    @Test void closedReviewSchemaRejectsMissingExtraAndMistypedFields() {
        String valid = "{\"decision\":\"PASS\",\"approvedProposalHash\":\"hash\",\"issues\":[]}";
        assertThat(output.read(valid, JsonOutputContract.EXPERT_REVIEW, true).failure()).isEqualTo(NONE);
        for (String invalid : List.of(
                "{\"decision\":\"PASS\",\"issues\":[]}",
                valid.replace("\"hash\"", "1"),
                valid.replace("\"PASS\"", "\"ALLOW\""),
                valid.replace("[]", "[\"MADE_UP_ISSUE\"]"),
                valid.replace("[]", "[],\"tools\":[]"))) {
            assertThat(output.read(invalid, JsonOutputContract.EXPERT_REVIEW, true).failure())
                .as(invalid).isEqualTo(SCHEMA_VIOLATION);
        }
    }

    @Test void toolCallsAndContentFiltersAreRejectedEvenWithStopFinishReason() {
        var message = AssistantMessage.builder().content("{}")
            .toolCalls(List.of(new AssistantMessage.ToolCall("call-1", "function", "delete_item", "{}"))).build();
        assertThat(output.read(new ChatResponse(List.of(new Generation(message))),
            JsonOutputContract.GENERIC, false).failure()).isEqualTo(UNEXPECTED_TOOL_CALL);
        var filtered = new ChatResponse(List.of(new Generation(new AssistantMessage("{}"),
            ChatGenerationMetadata.builder().finishReason("stop").contentFilter("filtered").build())));
        assertThat(output.read(filtered, JsonOutputContract.GENERIC, false).failure()).isEqualTo(CONTENT_FILTER);
    }

    @Test void strictContractShapesAreDifferentAndNestedObjectsAreClosed() {
        String proposal = "{\"decision\":\"PASS\",\"rankedCandidates\":[{\"candidateId\":\"candidate-1\",\"assetVersion\":1}],\"issues\":[]}";
        assertThat(output.read(proposal, JsonOutputContract.EXPERT_PROPOSAL, true).failure()).isEqualTo(NONE);
        assertThat(output.read(proposal, JsonOutputContract.EXPERT_REVIEW, true).failure()).isEqualTo(SCHEMA_VIOLATION);
        assertThat(output.read(proposal.replace("\"assetVersion\":1", "\"assetVersion\":\"1\""),
            JsonOutputContract.EXPERT_PROPOSAL, true).failure()).isEqualTo(SCHEMA_VIOLATION);
        for (var contract : JsonOutputContract.values()) if (contract.supportsStrictSchema()) {
            var schema = mapper.valueToTree(contract.schema());
            assertThat(schema.path("additionalProperties").asBoolean()).isFalse();
            assertThat(schema.path("required").size()).isEqualTo(schema.path("properties").size());
        }
    }
}
