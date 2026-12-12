import java.nio.file.*;
import java.util.spi.ToolProvider;

/** Run with a full JDK 21 on each target OS and architecture after Maven package. */
class Bundle {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of("target/errs.jar");
        if (!Files.isRegularFile(jar)) throw new IllegalStateException("Build target/errs.jar first");
        Path dir = Path.of("target/ERRS");
        Files.createDirectory(dir);
        int status = ToolProvider.findFirst("jlink").orElseThrow().run(System.out,System.err,
                "--add-modules","java.se,jdk.unsupported,jdk.crypto.ec,jdk.localedata,jdk.charsets,jdk.naming.dns,jdk.zipfs,jdk.management,jdk.httpserver",
                "--strip-debug","--no-header-files","--no-man-pages","--output",dir.resolve("runtime").toString());
        if (status!=0) throw new IllegalStateException("jlink failed");
        Files.copy(jar,dir.resolve("errs.jar"));
        Files.copy(Path.of("PORTABLE.md"),dir.resolve("PORTABLE.md"));
        Files.writeString(dir.resolve("errs.cmd"),"@echo off\r\ncd /d \"%~dp0\"\r\nruntime\\bin\\java.exe -jar errs.jar %*\r\n");
        Path launcher = Files.writeString(dir.resolve("errs"),"""
                #!/bin/sh
                set -eu
                cd "$(dirname "$0")"
                exec ./runtime/bin/java -jar errs.jar "$@"
                """);
        if (!System.getProperty("os.name").startsWith("Windows") && !launcher.toFile().setExecutable(true,false))
            throw new IllegalStateException("Cannot make launcher executable");
    }
}
