package org.fuin.porelo.simulated.model;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Harm: a script of another repository starts the program and waits for files that never come. */
class MainTest {

    private static final String KEY = "invented-key";

    @TempDir private Path folder;

    @Test
    void runsByItselfAndLeavesWhatATestReads() throws Exception {
        final TestCertificate tls = TestCertificate.in(folder);
        final Path one = folder.resolve("one.yml");
        Files.writeString(
                one,
                """
                conversations:
                  - name: greeting
                    first: Add a greeting
                    answers: [{name: done, newest: greeting, text: Done.}]
                """);
        final Path two = folder.resolve("two.yml");
        Files.writeString(
                two,
                "refused: [{name: wrong key, key: "
                        + KEY
                        + "}, {name: not allowed, first: Refuse}]");
        final Path results = folder.resolve("results");
        final Process program =
                program(
                        "--answers", one.toString(),
                        "--answers", two.toString(),
                        "--certificate", tls.certificate().toString(),
                        "--key", tls.key().toString(),
                        "--results", results.toString(),
                        "--port", "0");
        try {
            final Path address = results.resolve("address");
            final long limit = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (!Files.exists(address) && program.isAlive() && System.nanoTime() < limit) {
                Thread.sleep(50);
            }
            assertThat(address).as("the address; the program said: %s", output()).exists();
            final String url = Files.readString(address).strip();

            final Agent agent = new Agent(tls.trusting(), url, "a-key", true);
            assertThat(agent.says("Add a greeting").asks().status()).as("answered").isEqualTo(200);
            assertThat(new Agent(tls.trusting(), url, KEY, true).says("Hello").asks().status())
                    .as("the refused key of the second file")
                    .isEqualTo(401);
            assertThat(new Agent(tls.trusting(), url, "a-key", true).says("Refuse").asks().status())
                    .as("the refused conversation")
                    .isEqualTo(401);
            assertThat(agent.says("More").asks().status()).as("the missing one").isEqualTo(400);

            assertThat(results.resolve("requests.jsonl"))
                    .as("the list")
                    .hasContent(
                            """
                            {"conversation":"greeting","number":1,"answer":"done"}
                            {"conversation":null,"number":null,"answer":"wrong key"}
                            {"conversation":null,"number":null,"answer":"not allowed"}
                            {"conversation":"greeting","number":2,"answer":null}
                            """);
            assertThat(results.resolve("missing.json"))
                    .as("the missing request")
                    .content()
                    .contains("\"number\":2", "\"newest\":", "More");
        } finally {
            program.destroy();
            program.waitFor(20, TimeUnit.SECONDS);
        }
        assertThat(output()).as("the output of the program").doesNotContain(KEY, "a-key");
    }

    @Test
    void endsAtOnceWithACodeAndAMessageWhenItCannotStart() throws Exception {
        final Process program = program("--answers", folder.resolve("none.yml").toString());

        assertThat(program.waitFor(60, TimeUnit.SECONDS)).as("the program ended").isTrue();
        assertThat(program.exitValue()).as("its exit code").isEqualTo(2);
        assertThat(output()).as("its message").contains("--certificate is missing");
    }

    private Process program(final String... args) throws Exception {
        final List<String> command =
                new ArrayList<>(
                        List.of(
                                Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                                "-cp",
                                System.getProperty("java.class.path"),
                                Main.class.getName()));
        command.addAll(List.of(args));
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(folder.resolve("output").toFile())
                .start();
    }

    private String output() throws Exception {
        return Files.readString(folder.resolve("output"));
    }
}
