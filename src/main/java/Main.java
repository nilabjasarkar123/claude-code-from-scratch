import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionTool;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.openai.models.chat.completions.ChatCompletionToolMessageParam;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.LinkedHashMap;

public class Main {
    private static final Pattern SKILL_ARGUMENT_PLACEHOLDER =
            Pattern.compile("\\$ARGUMENTS(?:\\[(\\d+)\\])?|\\$(\\d+)");

    // Skill tool schema for model-invoked skills
    static class SkillExecuteTool {
        public static final String NAME = "Skill";

        public static ChatCompletionTool build() {
            return ChatCompletionTool.builder()
                    .function(
                            FunctionDefinition.builder()
                                    .name("Skill")
                                    .description(
                                            "Execute a skill. Skills can have context: fork to run in a subagent, or context: default to include in the main conversation."
                                    )
                                    .parameters(
                                            JsonValue.from(Map.of(
                                                    "type", "object",
                                                    "properties", Map.of(
                                                            "name", Map.of(
                                                                    "type", "string",
                                                                    "description",
                                                                    "The name of the skill to execute"
                                                            ),
                                                            "arguments", Map.of(
                                                                    "type", "string",
                                                                    "description",
                                                                    "Optional arguments for the skill"
                                                            )
                                                    ),
                                                    "required", List.of("name")
                                            ))
                                    )
                                    .build()
                    )
                    .build();
        }
    }

    private static final String LSP_SYSTEM_MESSAGE =
            "Use the LSP tool to find where a symbol is defined (goToDefinition) or referenced (findReferences). " +
            "For both operations, provide a file path and the symbol's 1-based line and character position.";

    // LSP tool schema
    static class LSPExecuteTool {
        public static final String NAME = "LSP";

        public static ChatCompletionTool build() {
            return ChatCompletionTool.builder()
                    .function(
                            FunctionDefinition.builder()
                                    .name("LSP")
                                    .description("Returns the file, line, and character locations where a symbol is defined or referenced.")
                                    .parameters(
                                            JsonValue.from(Map.of(
                                                    "type", "object",
                                                    "properties", Map.of(
                                                            "operation", Map.of(
                                                                    "type", "string",
                                                                    "enum", List.of("goToDefinition", "findReferences"),
                                                                    "description", "The LSP operation to perform: goToDefinition or findReferences."
                                                            ),
                                                            "filePath", Map.of(
                                                                    "type", "string",
                                                                    "description", "Absolute path, or a path relative to the agent's current working directory."
                                                            ),
                                                            "line", Map.of(
                                                                    "type", "integer",
                                                                    "minimum", 1,
                                                                    "description", "1-based line number of the symbol."
                                                            ),
                                                            "character", Map.of(
                                                                    "type", "integer",
                                                                    "minimum", 1,
                                                                    "description", "1-based character offset in UTF-16 code units (same as character count for ASCII)."
                                                            )
                                                    ),
                                                    "required", List.of("operation", "filePath", "line", "character")
                                            ))
                                    )
                                    .build()
                    )
                    .build();
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];
        List<Skill> skills = discoverSkills();
        List<String> skillPrompts = expandSkillPrompt(prompt, skills);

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

        // Initialize LSP client
        LSPClient lspClient = null;
        try {
            lspClient = LSPClient.fromEnvironment();
            if (lspClient != null) {
                System.err.println("LSP client connected");
            }
        } catch (Exception e) {
            throw new RuntimeException("LSP client initialization failed", e);
        }

        ChatCompletionCreateParams.Builder params =
                ChatCompletionCreateParams.builder()
                        .model("anthropic/claude-haiku-4.5")
                        .addTool(readTool)
                        .addTool(writeTool)
                        .addTool(bashTool)
                        .addTool(SkillExecuteTool.build());

        if (lspClient != null) {
            params.addTool(LSPExecuteTool.build());
            params.addSystemMessage(LSP_SYSTEM_MESSAGE);
        }


        if (!skills.isEmpty()) {
            StringBuilder skillIndex = new StringBuilder("You have access to the following skills:\n\n");
            for (Skill skill : skills) {
                skillIndex.append("- ").append(skill.name).append(": ")
                        .append(skill.description).append('\n');
            }
            skillIndex.append("\nWhen a skill matches the user's request, call the Skill tool with its name and follow the instructions it returns.");
            params.addSystemMessage(skillIndex.toString().stripTrailing());
        }
        for (String skillPrompt : skillPrompts) {
            params.addUserMessage(skillPrompt);
        }

        ObjectMapper objectMapper = new ObjectMapper();
        Set<String> openDocuments = new HashSet<>();

        String answer = runAgent(client, params, objectMapper, skills,
                readTool, writeTool, bashTool, lspClient, openDocuments);
        System.out.print(answer);
    }

    private static String runAgent(
            OpenAIClient client,
            ChatCompletionCreateParams.Builder params,
            ObjectMapper objectMapper,
            List<Skill> skills,
            ChatCompletionTool readTool,
            ChatCompletionTool writeTool,
            ChatCompletionTool bashTool,
            LSPClient lspClient,
            Set<String> openDocuments) throws Exception {
        while (true) {
            ChatCompletion response = client.chat().completions().create(params.build());
            if (response.choices().isEmpty()) {
                throw new RuntimeException("No choices in response");
            }

            var message = response.choices().get(0).message();
            params.addMessage(message);
            var toolCalls = message.toolCalls().orElse(List.of());
            if (toolCalls.isEmpty()) {
                return message.content().orElse("");
            }

            for (var toolCall : toolCalls) {
                String toolName = toolCall.function().name();
                String argumentsJson = toolCall.function().arguments();
                String result;

                switch (toolName) {
                    case "Read":
                        result = objectMapper.readValue(argumentsJson, ReadFileTool.class).execute();
                        break;
                    case "Write":
                        result = objectMapper.readValue(argumentsJson, WriteFileTool.class).execute();
                        break;
                    case "Bash":
                        result = objectMapper.readValue(argumentsJson, BashTool.class).execute();
                        break;
                    case "Skill":
                        SkillCall skillCall = objectMapper.readValue(argumentsJson, SkillCall.class);
                        result = executeSkill(skillCall, skills, objectMapper, client, params,
                                readTool, writeTool, bashTool, lspClient, openDocuments);
                        break;
                    case "LSP":
                        LSPCall lspCall = objectMapper.readValue(argumentsJson, LSPCall.class);
                        result = executeLSP(lspCall, lspClient, objectMapper, openDocuments);
                        break;
                    default:
                        throw new IllegalArgumentException("Unknown tool: " + toolName);
                }

                params.addMessage(ChatCompletionToolMessageParam.builder()
                        .toolCallId(toolCall.id())
                        .content(result)
                        .build());
            }
        }
    }

    private static String executeSkill(
            SkillCall skillCall,
            List<Skill> skills,
            ObjectMapper objectMapper,
            OpenAIClient client,
            ChatCompletionCreateParams.Builder params,
            ChatCompletionTool readTool,
            ChatCompletionTool writeTool,
            ChatCompletionTool bashTool,
            LSPClient lspClient,
            Set<String> openDocuments) throws Exception {
        Skill skill = skills.stream()
                .filter(candidate -> candidate.name.equals(skillCall.name()))
                .findFirst()
                .orElse(null);
        if (skill == null) {
            return "Skill not found: " + skillCall.name();
        }

        String arguments = skillCall.arguments() == null ? "" : skillCall.arguments();
        String[] argumentList = arguments.isBlank() ? new String[0] : arguments.trim().split("\\s+");
        String body = substituteSkillArguments(skill.body, argumentList, arguments.trim());
        if ("fork".equals(skill.context)) {
            ChatCompletionCreateParams.Builder subagentParams =
                    ChatCompletionCreateParams.builder()
                            .model("anthropic/claude-haiku-4.5")
                            .addTool(readTool)
                            .addTool(writeTool)
                            .addTool(bashTool)
                            .addTool(SkillExecuteTool.build())
                            .addUserMessage(body);
            if (lspClient != null) {
                subagentParams.addTool(LSPExecuteTool.build());
                subagentParams.addSystemMessage(LSP_SYSTEM_MESSAGE);
            }
            String answer = runAgent(client, subagentParams, objectMapper, skills,
                    readTool, writeTool, bashTool, lspClient, openDocuments);
            return "Skill " + skill.name + " ran in a separate context and returned: " + answer;
        }

        params.addUserMessage(body);
        return "Skill " + skill.name + " instructions added to the conversation.";
    }

    private static String executeLSP(
            LSPCall lspCall,
            LSPClient lspClient,
            ObjectMapper objectMapper,
            Set<String> openDocuments) throws Exception {
        if (lspClient == null) {
            return "LSP client is not connected";
        }
        if (!"goToDefinition".equals(lspCall.operation()) && !"findReferences".equals(lspCall.operation())) {
            throw new IllegalArgumentException("Unsupported LSP operation: " + lspCall.operation());
        }

        Path cwd = Path.of("").toAbsolutePath().normalize();
        Path filePath = cwd.resolve(lspCall.filePath()).normalize();
        String uri = filePath.toUri().toString();

        if (!openDocuments.contains(uri)) {
            String fileName = filePath.getFileName().toString();
            int dot = fileName.lastIndexOf('.');
            String extension = dot >= 0 ? fileName.substring(dot) : "";
            String languageId = lspClient.extensionToLanguage == null
                    ? null
                    : lspClient.extensionToLanguage.get(extension);
            if (languageId == null || languageId.isEmpty()) {
                return "Unsupported file extension for LSP: " + extension;
            }

            String content = Files.readString(filePath, StandardCharsets.UTF_8);
            Map<String, Object> didOpenPayload = Map.of(
                    "method", "textDocument/didOpen",
                    "params", Map.of(
                            "textDocument", Map.of(
                                    "uri", uri,
                                    "languageId", languageId,
                                    "version", 1,
                                    "text", content
                            )
                    )
            );
            lspClient.call("notify", objectMapper.writeValueAsString(didOpenPayload));
            openDocuments.add(uri);
        }

        Map<String, Object> position = Map.of(
                "line", lspCall.line() - 1,
                "character", lspCall.character() - 1
        );

        if ("goToDefinition".equals(lspCall.operation())) {
            Map<String, Object> definitionPayload = Map.of(
                    "method", "textDocument/definition",
                    "params", Map.of(
                            "textDocument", Map.of("uri", uri),
                            "position", position
                    )
            );
            String responseJson = lspClient.call("request", objectMapper.writeValueAsString(definitionPayload));
            JsonNode response = objectMapper.readTree(responseJson);

            String targetUri = response.get("uri").asText();
            JsonNode start = response.path("range").path("start");
            int defLine = start.get("line").asInt() + 1;
            int defCharacter = start.get("character").asInt() + 1;

            Path targetPath = Path.of(URI.create(targetUri)).toAbsolutePath().normalize();
            String relativePath = cwd.relativize(targetPath).toString().replace('\\', '/');

            return String.format("Defined in %s:%d:%d", relativePath, defLine, defCharacter);
        }

        Map<String, Object> referencesPayload = Map.of(
                "method", "textDocument/references",
                "params", Map.of(
                        "textDocument", Map.of("uri", uri),
                        "position", position,
                        "context", Map.of("includeDeclaration", true)
                )
        );
        String responseJson = lspClient.call("request", objectMapper.writeValueAsString(referencesPayload));
        JsonNode response = objectMapper.readTree(responseJson);

        if (response == null || !response.isArray() || response.isEmpty()) {
            return "No references found.";
        }

        Map<String, List<String>> grouped = new LinkedHashMap<>();
        int totalReferences = 0;
        for (JsonNode location : response) {
            String targetUri = location.get("uri").asText();
            JsonNode start = location.path("range").path("start");
            int refLine = start.get("line").asInt() + 1;
            int refCharacter = start.get("character").asInt() + 1;

            Path targetPath = Path.of(URI.create(targetUri)).toAbsolutePath().normalize();
            String relativePath = cwd.relativize(targetPath).toString().replace('\\', '/');

            grouped.computeIfAbsent(relativePath, k -> new ArrayList<>())
                    .add(String.format("Line %d:%d", refLine, refCharacter));
            totalReferences++;
        }

        int fileCount = grouped.size();
        StringBuilder result = new StringBuilder();
        result.append(String.format(
                "Found %d %s across %d %s:",
                totalReferences,
                totalReferences == 1 ? "reference" : "references",
                fileCount,
                fileCount == 1 ? "file" : "files"
        ));
        for (Map.Entry<String, List<String>> entry : grouped.entrySet()) {
            result.append('\n').append(entry.getKey()).append(':');
            for (String lineInfo : entry.getValue()) {
                result.append('\n').append(lineInfo);
            }
        }
        return result.toString();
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
        String context = null;
        for (String line : frontmatter.split("\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (key.equals("name")) name = value;
            if (key.equals("description")) description = value;
            if (key.equals("context")) context = value;
        }
        if (name == null || description == null) {
            return null;
        }
        int bodyStart = closing + 4;
        if (bodyStart < normalized.length() && normalized.charAt(bodyStart) == '\n') {
            bodyStart++;
        }
        String body = normalized.substring(bodyStart).strip();

        return new Skill(name, description, body, context, "");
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

    private static List<String> expandSkillPrompt(String prompt, List<Skill> skills) {
        Map<String, Skill> skillsByName = new HashMap<>();
        for (Skill skill : skills) {
            skillsByName.put(skill.name, skill);
        }

        Matcher tokens = Pattern.compile("\\S+").matcher(prompt);
        List<Skill> invoked = new ArrayList<>();
        int argumentsStart = -1;
        while (tokens.find()) {
            String token = tokens.group();
            if (!token.startsWith("/") || token.length() == 1) {
                argumentsStart = tokens.start();
                break;
            }
            Skill skill = skillsByName.get(token.substring(1));
            if (skill == null) {
                argumentsStart = tokens.start();
                break;
            }
            invoked.add(skill);
            argumentsStart = tokens.end();
        }

        if (invoked.isEmpty()) {
            return List.of(prompt);
        }

        String argumentText = argumentsStart < prompt.length()
                ? prompt.substring(argumentsStart).trim()
                : "";
        String[] arguments = argumentText.isEmpty()
                ? new String[0]
                : argumentText.split("\\s+");
        List<String> expandedPrompts = new ArrayList<>();
        for (Skill skill : invoked) {
            expandedPrompts.add(substituteSkillArguments(
                    skill.body, arguments, argumentText));
        }
        return expandedPrompts;
    }

    private record Skill(
            String name,
            String description,
            String body,
            String context,
            String arguments
    ) {}

    private record SkillCall(String name, String arguments) {}

    private record LSPCall(String operation, String filePath, int line, int character) {}
}
