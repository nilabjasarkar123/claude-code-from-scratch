
import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;

import java.util.List;
import java.util.Map;

public class Main {
    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];

        String apiKey = System.getenv("OPENROUTER_API_KEY");
        String baseUrl = System.getenv("OPENROUTER_BASE_URL");

        if (baseUrl == null || baseUrl.isEmpty()) {
            baseUrl = "https://openrouter.ai/api/v1";
        }

        if (apiKey == null || apiKey.isEmpty()) {
            throw new RuntimeException("OPENROUTER_API_KEY is not set");
        }

        OpenAIClient client = OpenAIOkHttpClient.builder()
                .apiKey(apiKey)
                .baseUrl(baseUrl)
                .build();

        ChatCompletionTool readTool = ChatCompletionTool.builder()
                .function(
                        FunctionDefinition.builder()
                                .name("Read")
                                .description(
                                        "Read and return the contents of a file")
                                .parameters(
                                        JsonValue.from(Map.of(
                                                "type", "object",
                                                "properties", Map.of(
                                                        "file_path", Map.of(
                                                                "type", "string",
                                                                "description",
                                                                "The path to the file to read"
                                                        )
                                                ),
                                                "required", List.of("file_path")
                                        ))
                                )
                                .build()
                )
                .build();


        ChatCompletionTool writeTool = ChatCompletionTool.builder()
                .function(
                        FunctionDefinition.builder()
                                .name("Write")
                                .description("Write content to a file")
                                .parameters(
                                        JsonValue.from(Map.of(
                                                "type", "object",
                                                "required", List.of(
                                                        "file_path",
                                                        "content"
                                                ),
                                                "properties", Map.of(
                                                        "file_path", Map.of(
                                                                "type", "string",
                                                                "description",
                                                                "The path of the file to write to"
                                                        ),
                                                        "content", Map.of(
                                                                "type", "string",
                                                                "description",
                                                                "The content to write to the file"
                                                        )
                                                )
                                        ))
                                )
                                .build()
                )
                .build();


        ChatCompletionTool bashTool = ChatCompletionTool.builder()
                .function(
                        FunctionDefinition.builder()
                                .name("Bash")
                                .description("Execute a shell command")
                                .parameters(
                                        JsonValue.from(Map.of(
                                                "type", "object",
                                                "required", List.of("command"),
                                                "properties", Map.of(
                                                        "command", Map.of(
                                                                "type", "string",
                                                                "description",
                                                                "The command to execute"
                                                        )
                                                )
                                        ))
                                )
                                .build()
                )
                .build();



        ChatCompletionCreateParams.Builder params =
                ChatCompletionCreateParams.builder()
                        .model("anthropic/claude-haiku-4.5")
                        .addUserMessage(prompt)
                        .addTool(readTool)
                        .addTool(writeTool)
                        .addTool(bashTool);;

        ObjectMapper objectMapper = new ObjectMapper();

        while (true) {

            // 1. Call the model.
            ChatCompletion response =
                    client.chat().completions().create(params.build());

            if (response.choices().isEmpty()) {
                throw new RuntimeException("No choices in response");
            }
            // 2. Get assistant message.
            var message = response.choices().get(0).message();

            // 3. Save assistant message.
            params.addMessage(message);

            // 4. Check tool calls.
            var toolCalls = message.toolCalls().orElse(List.of());

            if (toolCalls.isEmpty()) {
                System.out.print(message.content().orElse(""));
                break;
            }

            // 5. Execute all tool calls.
            for (var toolCall : toolCalls) {

                String toolName = toolCall.function().name();
                String argumentsJson = toolCall.function().arguments();

                String result;

                switch (toolName) {

                    case "Read": {
                        ReadFileTool readFileTool =
                                objectMapper.readValue(
                                        argumentsJson,
                                        ReadFileTool.class
                                );

                        result = readFileTool.execute();
                        break;
                    }

                    case "Write": {
                        WriteFileTool writeFileTool =
                                objectMapper.readValue(
                                        argumentsJson,
                                        WriteFileTool.class
                                );

                        result = writeFileTool.execute();
                        break;
                    }

                    case "Bash": {
                        BashTool tool =
                                objectMapper.readValue(argumentsJson, BashTool.class);
                        result = tool.execute();
                        break;
                    }

                    default:
                        throw new IllegalArgumentException(
                                "Unknown tool: " + toolName
                        );
                }
                params.addMessage(
                        ChatCompletionToolMessageParam.builder()
                                .toolCallId(toolCall.id())
                                .content(result)
                                .build()
                );
            }
        }
       // System.out.println(response.content().orElse("could not find an answer"));

    }
}
