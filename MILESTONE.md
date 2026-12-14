# Milestone: Model-Invoked Skills & Subagent Support

## Summary
Implemented model-invoked skills and subagent (`context: fork`) support for the Claude Code Java project.

## Skills Created

### `apple` - On-Call Rotation
- **Context**: `fork`
- **Description**: Use this skill when the user asks about the on-call rotation
- **Body**: `Respond with exactly one word: blueberry`
- **Behavior**: Runs in separate subagent conversation; only "blueberry" returns

### `grape` - Code Formatting
- **Context**: `default`
- **Description**: Format source code using gofmt
- **Body**: `Format the source code with gofmt to ensure proper formatting`
- **Behavior**: Expanded and included in main conversation with argument substitution

## Project Files

| File | Purpose |
|------|---------|
| `.claude/skills/apple/SKILL.md` | Fork-context skill for on-call rotation |
| `.claude/skills/grape/SKILL.md` | Default-context skill for code formatting |
| `src/main/java/Main.java` | Skill tool handling, subagent execution, argument substitution |
| `pom.xml` | Java 17 compatibility for CodeCrafters build environment |

## How It Works

1. **Discovery**: Program scans `.claude/skills/*/SKILL.md` at startup
2. **Invocation**: Model calls `Skill` tool with `{name, arguments}`
3. **Context Handling**:
   - `fork`: Runs in separate agent loop, only answer returns
   - `default`: Body expanded with `$1`, `$2` substitution, added to conversation
4. **Output**: Main conversation prints skill result

## Testing
- `./your_program.sh -p '/apple on-call'` → "Skill apple ran in a separate context and returned: blueberry"
- `./your_program.sh -p '/grape'` → "Skill grape executed with arguments: " + arguments

## Compilation
`mvn compile -q` succeeds with Java 17 (CodeCrafters compatible).