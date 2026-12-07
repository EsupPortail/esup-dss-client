package org.esupportail.esupdssclient.opensc;

import org.junit.Test;

import java.util.List;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;

import static org.junit.Assert.*;

public class OpenSCCommandTest {
    @Test
    public void executesFromDirectoryWithSpacesOnLinux() throws Exception {
        org.junit.Assume.assumeTrue(System.getProperty("os.name").equals("Linux"));
        Path directory = Files.createTempDirectory("OpenSC tools ");
        Path executable = directory.resolve("pkcs11-tool");
        try {
            Files.writeString(executable, "#!/bin/sh\nprintf '%s\\n' \"$@\"\n");
            assertTrue(executable.toFile().setExecutable(true));
            String input = "/tmp/Jean Dupont's folder/toSign";
            String pin = "12 $HOME;&%34";
            Process process = new ProcessBuilder(OpenSCCommand.arguments(
                    OpenSCCommand.format("pkcs11-tool --input-file {0} -p {1}", input, pin),
                    directory.toString(), false)).start();
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.waitFor());
            assertEquals("--input-file\n" + input + "\n-p\n" + pin + "\n", output);
        } finally {
            Files.deleteIfExists(executable);
            Files.deleteIfExists(directory);
        }
    }

    @Test
    public void preservesWindowsPathsAndPin() {
        String pin = "12 \"'&%PATH%!$;34";
        String input = "C:\\Users\\Jean Dupont\\Temp\\toSign";
        String output = "C:\\Users\\Jean Dupont\\Temp\\signed";
        String module = "C:\\Program Files\\Vendor\\pkcs11.dll";
        String command = OpenSCCommand.format(
                "pkcs11-tool --sign --id {0} -p {1} --input-file {2} --output-file {3}",
                "2075fa", pin, input, output) + " --module " + OpenSCCommand.quote(module);
        assertEquals(List.of("C:\\Program Files\\OpenSC\\tools\\pkcs11-tool",
                "--sign", "--id", "2075fa", "-p", pin, "--input-file", input,
                "--output-file", output, "--module", module),
                OpenSCCommand.arguments(command, "C:\\Program Files\\OpenSC\\tools", true));
        String masked = OpenSCSignatureToken.maskSensitiveCommand(command);
        assertFalse(masked.contains("PATH"));
        assertTrue(masked.contains("******"));
    }

    @Test
    public void preservesLinuxPathsAndShellCharacters() {
        String input = "/tmp/Jean Dupont's folder/toSign";
        String command = OpenSCCommand.format(
                "pkcs11-tool --input-file \"{0}\" -p {1}", input, "12 $HOME;&34")
                + " --module " + OpenSCCommand.quote("/opt/vendor's module/pkcs11.so");
        assertEquals(List.of("/opt/OpenSC tools/pkcs11-tool", "--input-file", input,
                "-p", "12 $HOME;&34", "--module", "/opt/vendor's module/pkcs11.so"),
                OpenSCCommand.arguments(command, "/opt/OpenSC tools", false));
    }

    @Test
    public void supportsLegacyIdQuotesAndPathLookup() {
        String command = OpenSCCommand.format("pkcs11-tool -r --id ''{0}'' --type cert", "2075fa");
        assertEquals(List.of("pkcs11-tool", "-r", "--id", "2075fa", "--type", "cert"),
                OpenSCCommand.arguments(command, "", false));
        assertEquals(List.of("pkcs11-tool", "--pin=12 34"),
                OpenSCCommand.split("pkcs11-tool --pin='12 34'"));
    }

    @Test(expected = IllegalArgumentException.class)
    public void rejectsUnclosedQuotes() {
        OpenSCCommand.split("pkcs11-tool --module \"unfinished");
    }
}
