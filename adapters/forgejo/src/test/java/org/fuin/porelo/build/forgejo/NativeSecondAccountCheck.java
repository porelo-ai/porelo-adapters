package org.fuin.porelo.build.forgejo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Another, ordinary account of the machine that knows the socket's path gets nothing from the
 * native program, whose calls carry forge tokens. Run by the native profile alone; where the Build
 * runs, a missing second account fails it, elsewhere it leaves it out.
 */
@EnabledOnOs(
        value = {OS.MAC, OS.WINDOWS},
        disabledReason = "Porelo's own suite holds the socket's modes on Linux")
class NativeSecondAccountCheck {

    /** The password of the account {@code second}, which the Build makes on Windows, for itself. */
    private static final String PASSWORD = "PORELO_SECOND_ACCOUNT_PASSWORD";

    private static final String CALL =
            "GET /nothing HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n";

    private static final String ANSWER = "HTTP/1.1 ";

    private static final boolean WINDOWS = OS.WINDOWS.isCurrentOs();

    private Path folder;

    /** On a Mac below /tmp, which every account may enter, so nothing above the socket hides it. */
    @BeforeEach
    void folder() throws Exception {
        folder =
                WINDOWS
                        ? Files.createTempDirectory("second")
                        : Files.createTempDirectory(Path.of("/tmp").toRealPath(), "second");
        if (!WINDOWS) {
            run(List.of("chmod", "755", folder.toString()), "");
        }
        final boolean there =
                WINDOWS
                        ? System.getenv(PASSWORD) != null
                        : new ProcessBuilder("sudo", "-n", "true").start().waitFor() == 0;
        assumeTrue(
                there || "true".equals(System.getenv("CI")),
                "this machine has a second account this one may run a program as");
        assertThat(there).as("the Build's machine has the second account").isTrue();
    }

    @AfterEach
    void clear() throws IOException {
        try (Stream<Path> files = Files.walk(folder)) {
            for (final Path file : files.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(file);
            }
        }
    }

    /** Says why a connection failed, which the nc of macOS does not. */
    private static final String CALLER =
            """
            use IO::Socket::UNIX;
            alarm 10;
            my $s = IO::Socket::UNIX->new(Peer => $ARGV[0]) or do { print "FAILED $!"; exit };
            $s->autoflush(1);
            print $s do { local $/; <STDIN> };
            sysread $s, my $answer, 4096;
            print $answer;
            """;

    @Test
    void anotherAccountGetsNoAnswerFromTheNativeProgram() throws Exception {
        final Path socket = folder.resolve("a").resolve("s");
        final Process program =
                new ProcessBuilder(
                                System.getProperty("porelo.adapter.native"),
                                "serve",
                                socket.toString())
                        .redirectError(ProcessBuilder.Redirect.INHERIT)
                        .start();
        try (var said =
                new BufferedReader(
                        new InputStreamReader(program.getInputStream(), StandardCharsets.UTF_8))) {
            assertThat(said.readLine()).as("the program serves").startsWith("ready ");
            assertThat(callAsOwner(socket)).as("the owner, before").startsWith(ANSWER);

            assertThat(callAsAnother(socket))
                    .as("what another account gets from the adapter's socket")
                    .containsIgnoringCase("denied")
                    .doesNotContain(ANSWER);

            assertThat(callAsOwner(socket)).as("the owner, after").startsWith(ANSWER);
        } finally {
            program.destroy();
            if (!program.waitFor(10, TimeUnit.SECONDS)) {
                program.destroyForcibly().waitFor();
            }
        }
        assertThat(callAsAnother(open()))
                .as("the same account and call, and a socket open to everybody")
                .contains(ANSWER);
    }

    /** A socket every account may call, which answers one call. */
    private Path open() throws Exception {
        final Path socket = folder.resolve("o");
        final ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX);
        server.bind(UnixDomainSocketAddress.of(socket));
        run(
                WINDOWS
                        ? List.of("icacls", socket.toString(), "/grant", "*S-1-1-0:F")
                        : List.of("chmod", "666", socket.toString()),
                "");
        Thread.ofVirtual()
                .start(
                        () -> {
                            try (server;
                                    SocketChannel call = server.accept()) {
                                call.read(ByteBuffer.allocate(1024));
                                call.write(
                                        StandardCharsets.US_ASCII.encode(
                                                ANSWER + "200 OK\r\n\r\n"));
                            } catch (IOException ex) {
                                throw new java.io.UncheckedIOException(ex);
                            }
                        });
        return socket;
    }

    private static String callAsOwner(final Path socket) throws IOException {
        try (SocketChannel call = SocketChannel.open(UnixDomainSocketAddress.of(socket))) {
            call.write(StandardCharsets.US_ASCII.encode(CALL));
            final ByteBuffer answer = ByteBuffer.allocate(4096);
            call.read(answer);
            return StandardCharsets.US_ASCII.decode(answer.flip()).toString();
        }
    }

    private static String callAsAnother(final Path socket) throws Exception {
        if (!WINDOWS) {
            return run(
                    List.of("sudo", "-n", "-u", "nobody", "perl", "-e", CALLER, "" + socket), CALL);
        }
        // In a file every account may read: a command line for another account holds 1024
        // characters.
        final Path script =
                Files.createTempFile(Path.of(System.getenv("PUBLIC")), "porelo-", ".ps1");
        try {
            Files.writeString(
                    script,
                    """
                    try {
                      $s = [Net.Sockets.Socket]::new([Net.Sockets.AddressFamily]::Unix, [Net.Sockets.SocketType]::Stream, [Net.Sockets.ProtocolType]::Unspecified)
                      $s.ReceiveTimeout = 5000
                      $s.Connect([Net.Sockets.UnixDomainSocketEndPoint]::new('%s'))
                      [void]$s.Send([Text.Encoding]::ASCII.GetBytes("%s"))
                      $b = [byte[]]::new(4096)
                      $n = $s.Receive($b)
                      [Text.Encoding]::ASCII.GetString($b, 0, $n)
                    } catch { 'FAILED ' + $_.Exception.GetBaseException().SocketErrorCode }
                    """
                            .formatted(socket, CALL.replace("\r", "`r").replace("\n", "`n")));
            final String start =
                    """
                    $ErrorActionPreference = 'Stop'; $ProgressPreference = 'SilentlyContinue'
                    $p = ConvertTo-SecureString $env:%s -AsPlainText -Force
                    $c = [Management.Automation.PSCredential]::new("$env:COMPUTERNAME\\second", $p)
                    $o = New-TemporaryFile
                    Start-Process pwsh -ArgumentList '-NoProfile','-ExecutionPolicy','Bypass','-File','%s' -Credential $c -WorkingDirectory C:\\ -Wait -RedirectStandardOutput $o
                    Get-Content -Raw $o
                    """
                            .formatted(PASSWORD, script);
            // The one form that needs no quoting on the way through two command lines.
            return run(
                    List.of(
                            "pwsh",
                            "-NoProfile",
                            "-EncodedCommand",
                            Base64.getEncoder()
                                    .encodeToString(start.getBytes(StandardCharsets.UTF_16LE))),
                    "");
        } finally {
            Files.delete(script);
        }
    }

    private static String run(final List<String> command, final String input) throws Exception {
        final Process running =
                new ProcessBuilder(command)
                        .directory(Path.of(WINDOWS ? "C:\\" : "/").toFile())
                        .redirectErrorStream(true)
                        .start();
        try (var in = running.getOutputStream()) {
            in.write(input.getBytes(StandardCharsets.US_ASCII));
        }
        final String said =
                new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        running.waitFor();
        return said;
    }
}
