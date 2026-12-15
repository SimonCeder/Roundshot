package com.roundshot.data;

import java.nio.file.Path;

/** `./run.sh validate`: validates all data files. Exit nonzero only on hard errors. */
public final class ValidateMain {
    private ValidateMain() {}

    public static void main(String[] args) {
        Path dataDir = args.length > 0 ? Path.of(args[0]) : Path.of("data");
        DataLoader.ValidationReport report = DataLoader.validate(dataDir);
        for (String warning : report.warnings()) System.out.println("WARNING: " + warning);
        for (String error : report.errors()) System.out.println("ERROR: " + error);
        if (report.ok()) {
            System.out.println("Validation OK (" + report.warnings().size() + " warning(s))");
        } else {
            System.out.println("Validation FAILED (" + report.errors().size() + " error(s), "
                    + report.warnings().size() + " warning(s))");
            System.exit(1);
        }
    }
}
