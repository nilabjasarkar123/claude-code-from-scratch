
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

public class BashTool {

    @JsonPropertyDescription("The command to execute")
    @JsonProperty("command")
    public String command;

    public String execute() throws IOException, InterruptedException {

        ProcessBuilder processBuilder = new ProcessBuilder(
                "/bin/bash",
                "-c",
                command
        );

        processBuilder.redirectErrorStream(true);

        Process process = processBuilder.start();

        String output = new String(
                process.getInputStream().readAllBytes(),
                StandardCharsets.UTF_8
        );

        int exitCode = process.waitFor();

        if (exitCode != 0) {
            return output + "\nCommand exited with code: " + exitCode;
        }

        return output;
    }
}
