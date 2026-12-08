package io.github.yahiasherif002.cited;

import dev.langchain4j.data.message.AiMessage;
import dev.langchain4j.model.chat.ChatModel;
import dev.langchain4j.model.chat.request.ChatRequest;
import dev.langchain4j.model.chat.response.ChatResponse;
import jakarta.inject.Singleton;
import java.util.function.Function;

@Singleton
public class ScriptedChatModel implements ChatModel {

    static volatile Function<ChatRequest, AiMessage> script = request -> AiMessage.from("");

    @Override
    public ChatResponse chat(ChatRequest request) {
        return ChatResponse.builder().aiMessage(script.apply(request)).build();
    }
}
