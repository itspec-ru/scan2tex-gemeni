package org.scan2tex.cli;

import picocli.CommandLine;
import picocli.CommandLine.Command;

@Command(
        name = "scan2tex",
        mixinStandardHelpOptions = true,
        version = "scan2tex 0.1.0",
        description = "Реконструкция отсканированных книг в LuaLaTeX через PRImA PAGE XML.",
        subcommands = {
                PreprocessCommand.class,
                StraightenCommand.class,
                OcrCommand.class,
                InitCommand.class,
                IngestCommand.class,
                PatchCommand.class,
                BuildTexCommand.class,
                CompareCommand.class
        }
)
public class Scan2TexCli implements Runnable {

    @Override
    public void run() {
        CommandLine.usage(this, System.out);
    }

    public static void main(String[] args) {
        int exitCode = new CommandLine(new Scan2TexCli()).execute(args);
        System.exit(exitCode);
    }
}
