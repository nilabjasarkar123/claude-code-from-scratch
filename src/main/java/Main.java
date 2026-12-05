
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
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;
import java.util.ArrayList;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class Main {
    private static final Pattern SKILL_ARGUMENT_PLACEHOLDER =
            Pattern.compile("\\$ARGUMENTS(?:\\[(\\d+)\\])?|\\$(\\d+)");

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];
        List<Skill> skills = discoverSkills();
        if (prompt.startsWith("/")) {
            String[] invocation = prompt.substring(1).split("\\s+", 2);
            String requestedName = invocation[0];
            String argumentText = invocation.length == 2
                    ? invocation[1].trim()
                    : "";
            String[] skillArguments = argumentText.isEmpty()
                    ? new String[0]
                    : argumentText.split("\\s+");
            String allArguments = String.join(" ", skillArguments);
            for (Skill skill : skills) {
                if (skill.name.equals(requestedName)) {
                    prompt = substituteSkillArguments(
                            skill.body, skillArguments, allArguments);
                    break;
                }
            }
        }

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
                        .addTool(readTool)
                        .addTool(writeTool)
                        .addTool(bashTool);;

        if (!skills.isEmpty()) {
            StringBuilder skillIndex = new StringBuilder("You have access to the following skills:\n\n");
            for (Skill skill : skills) {
                skillIndex.append("- ").append(skill.name).append(": ")
                        .append(skill.description).append('\n');
            }
            params.addSystemMessage(skillIndex.toString().stripTrailing());
        }
        params.addUserMessage(prompt);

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

    private static List<Skill> discoverSkills() throws IOException {
        Path skillsDirectory = Path.of(".claude", "skills");
        List<Skill> skills = new ArrayList<>();
        if (!Files.isDirectory(skillsDirectory)) {
            return skills;
        }

        try (var paths = Files.list(skillsDirectory)) {
            for (Path directory : paths.filter(Files::isDirectory).toList()) {
                Path skillFile = directory.resolve("SKILL.md");
                if (!Files.isRegularFile(skillFile)) {
                    continue;
                }
                String content = Files.readString(skillFile);
                Skill skill = parseSkill(content);
                if (skill != null) {
                    skills.add(skill);
                }
            }
        }
        return skills;
    }

    private static Skill parseSkill(String content) {
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) {
            return null;
        }
        int closing = normalized.indexOf("\n---", 4);
        if (closing < 0) {
            return null;
        }
        String frontmatter = normalized.substring(4, closing);
        String name = null;
        String description = null;
        for (String line : frontmatter.split("\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (key.equals("name")) name = value;
            if (key.equals("description")) description = value;
        }
        if (name == null || description == null) {
            return null;
        }
        int bodyStart = closing + 4;
        if (bodyStart < normalized.length() && normalized.charAt(bodyStart) == '\n') {
            bodyStart++;
        }
        return new Skill(name, description, normalized.substring(bodyStart).strip());
    }

    private static String substituteSkillArguments(
            String body, String[] arguments, String allArguments) {
        Matcher matcher = SKILL_ARGUMENT_PLACEHOLDER.matcher(body);
        StringBuffer result = new StringBuffer();
        while (matcher.find()) {
            String replacement;
            if (matcher.group(1) != null) {
                replacement = argumentAt(arguments, matcher.group(1));
            } else if (matcher.group(2) != null) {
                replacement = argumentAt(arguments, matcher.group(2));
            } else {
                replacement = allArguments;
            }
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result);
        return result.toString();
    }

    private static String argumentAt(String[] arguments, String indexText) {
        try {
            int index = Integer.parseInt(indexText);
            return index < arguments.length ? arguments[index] : "";
        } catch (NumberFormatException exception) {
            return "";
        }
    }

    private record Skill(String name, String description, String body) {}
}
