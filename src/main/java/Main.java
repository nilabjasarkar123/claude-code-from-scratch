import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.openai.models.chat.completions.ChatCompletionTool;

import java.util.List;
import java.util.Map;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;

public class Main {
    public static void main(String[] args) throws IOException {
        if (args.length < 2 || !"-p".equals(args[0])) {
            System.err.println("Usage: program -p <prompt>");
            System.exit(1);
        }

        String prompt = args[1];
        List<Skill> skills = discoverSkills();
        if (prompt.startsWith("/")) {
            String requestedName = prompt.substring(1).split("\\s+", 2)[0];
            for (Skill skill : skills) {
                if (skill.name.equals(requestedName)) {
                    prompt = skill.body;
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

        ChatCompletionCreateParams.Builder params = ChatCompletionCreateParams.builder()
                        .model("anthropic/claude-haiku-4.5");
        if (!skills.isEmpty()) {
            StringBuilder skillIndex = new StringBuilder("You have access to the following skills:\n\n");
            for (Skill skill : skills) {
                skillIndex.append("- ").append(skill.name).append(": ")
                        .append(skill.description).append('\n');
            }
            params.addSystemMessage(skillIndex.toString().stripTrailing());
        }
        ChatCompletion response = client.chat().completions().create(
                params.addUserMessage(prompt)
                        .addTool(ChatCompletionTool.builder()
                                .function(
                                        FunctionDefinition.builder()
                                                .name("Read")
                                                .description("Read and return the contents of a file")
                                                .parameters(
                                                        JsonValue.from(Map.of(
                                                                "type", "object",
                                                                "properties", Map.of(
                                                                        "file_path", Map.of(
                                                                                "type", "string",
                                                                                "description", "The path to the file to read"
                                                                        )
                                                                ),
                                                                "required", List.of("file_path")
                                                        ))
                                                )
                                                .build()
                                )
                                .build())
                        .build()
        );
        if (response.choices().isEmpty()) {
            throw new RuntimeException("no choices in response");
        }

        // we can use print statements as follows for debugging, they'll be visible when running tests.
        System.err.println("Logs from your program will appear here!");

        // TODO: Uncomment the line below to pass the first stage
        System.out.print(response.choices().get(0).message().content().orElse(""));
    }

    private static List<Skill> discoverSkills() throws IOException {
        Path skillsDirectory = Path.of(".claude", "skills");
        List<Skill> skills = new ArrayList<>();
        if (!Files.isDirectory(skillsDirectory)) return skills;
        try (var paths = Files.list(skillsDirectory)) {
            for (Path directory : paths.filter(Files::isDirectory).toList()) {
                Path skillFile = directory.resolve("SKILL.md");
                if (!Files.isRegularFile(skillFile)) continue;
                Skill skill = parseSkill(Files.readString(skillFile));
                if (skill != null) skills.add(skill);
            }
        }
        return skills;
    }

    private static Skill parseSkill(String content) {
        String normalized = content.replace("\r\n", "\n");
        if (!normalized.startsWith("---\n")) return null;
        int closing = normalized.indexOf("\n---", 4);
        if (closing < 0) return null;
        String name = null;
        String description = null;
        for (String line : normalized.substring(4, closing).split("\n")) {
            int colon = line.indexOf(':');
            if (colon < 0) continue;
            String key = line.substring(0, colon).trim();
            String value = line.substring(colon + 1).trim();
            if (key.equals("name")) name = value;
            if (key.equals("description")) description = value;
        }
        if (name == null || description == null) return null;
        int bodyStart = closing + 4;
        if (bodyStart < normalized.length() && normalized.charAt(bodyStart) == '\n') bodyStart++;
        return new Skill(name, description, normalized.substring(bodyStart).strip());
    }

    private record Skill(String name, String description, String body) {}
}
