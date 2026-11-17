
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

public class WriteFileTool {

    @JsonPropertyDescription("The path of the file to write to")
    @JsonProperty("file_path")
    public String filePath;

    @JsonPropertyDescription("The content to write to the file")
    @JsonProperty("content")
    public String content;

    public String execute() throws IOException {

        Path path = Path.of(filePath)
                .toAbsolutePath()
                .normalize();

        Files.writeString(path, content);

        return "Successfully wrote to " + filePath;
    }
}
