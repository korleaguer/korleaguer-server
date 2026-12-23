package com.korleaguer.news;

import com.anthropic.client.AnthropicClient;
import com.anthropic.errors.AnthropicException;
import com.anthropic.errors.PermissionDeniedException;
import com.anthropic.errors.UnauthorizedException;
import com.anthropic.models.messages.Message;
import com.anthropic.models.messages.MessageCreateParams;
import com.anthropic.models.messages.OutputConfig;
import com.anthropic.models.messages.StopReason;
import com.anthropic.models.messages.TextBlock;
import com.anthropic.models.messages.ThinkingConfigDisabled;

import java.util.Optional;
import java.util.stream.Collectors;

/** API 키(ANTHROPIC_API_KEY)로 Claude API에 묻는다. 기다리는 시간과 다시 시도 횟수는 받은 클라이언트가 정한다 */
final class ClaudeApi implements ClaudeBackend {

    private final AnthropicClient client;

    ClaudeApi(AnthropicClient client) {
        this.client = client;
    }

    @Override
    public ClaudeMessages.Reply ask(String model, String system, long maxTokens, OutputConfig.Effort effort,
                                    String userMessage) {
        MessageCreateParams params = MessageCreateParams.builder()
                .model(model)
                .maxTokens(maxTokens)
                .thinking(ThinkingConfigDisabled.builder().build())
                .system(system)
                .outputConfig(OutputConfig.builder().effort(effort).build())
                .addUserMessage(userMessage)
                .build();
        Message message;
        try {
            message = client.messages().create(params);
        } catch (UnauthorizedException | PermissionDeniedException e) {
            throw new Rejected("the Claude API rejected ANTHROPIC_API_KEY (" + e.statusCode() + ")",
                    e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        } catch (AnthropicException e) {
            throw new Unavailable(e.getClass().getSimpleName() + ": " + e.getMessage(), e);
        }
        Optional<StopReason> stop = message.stopReason();
        String text = message.content().stream()
                .flatMap(block -> block.text().stream())
                .map(TextBlock::text)
                .collect(Collectors.joining("\n"));
        return new ClaudeMessages.Reply(text, stop.filter(StopReason.REFUSAL::equals).isPresent(),
                stop.filter(StopReason.MAX_TOKENS::equals).isPresent());
    }
}
