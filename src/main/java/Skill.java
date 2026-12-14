import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonPropertyDescription;

public class Skill {
    @JsonPropertyDescription("The name of the skill")
    @JsonProperty("name")
    public String name;

    @JsonPropertyDescription("Description of when to use this skill")
    @JsonProperty("description")
    public String description;

    @JsonPropertyDescription("Body of the skill - instructions for the model")
    @JsonProperty("body")
    public String body;

    @JsonPropertyDescription("Context for subagent execution (fork runs in separate agent)")
    @JsonProperty("context")
    public String context;

    public Skill() {}
}