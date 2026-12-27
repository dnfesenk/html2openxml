import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import javax.xml.xpath.XPathExpressionException;
import javax.xml.xpath.XPathFactory;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Probe the requested JVM options and converter before resolving Maven build extensions. */
public class BenchmarkPom {
    private static final int MAX_ROUNDS = 100_000;

    public static void main(String[] args) {
        try {
            rounds("benchmark.measurements", 21, 5);
            rounds("benchmark.warmups", 0, 1);
            Path output = outputPath();
            // This is an early diagnostic. The benchmark reserves the file with CREATE_NEW after Maven.
            if (output != null && (Files.exists(output, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(output.getParent()))) {
                throw new IllegalArgumentException("benchmark.output must name a new file in an existing directory");
            }
            checkVersion(new File(args[0]));
        } catch (IllegalArgumentException e) {
            reject(e.getMessage());
        } catch (IOException | ParserConfigurationException | SAXException | XPathExpressionException e) {
            reject("Cannot parse pom.xml: " + e.getMessage());
        }
        System.out.println("Benchmark preflight OK");
    }

    static int rounds(String property, int fallback, int minimum) {
        String value = System.getProperty(property);
        if (value == null) {
            return fallback;
        }
        if (value.isBlank()) {
            throw new IllegalArgumentException("Missing value for -D" + property + ". Use -D" + property + "=" + minimum);
        }
        int count;
        try {
            count = Integer.parseInt(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(property + " must be an integer, got '" + value + "'");
        }
        if (count < minimum || count > MAX_ROUNDS) {
            throw new IllegalArgumentException(property + " must be between " + minimum + " and " + MAX_ROUNDS
                    + ", got " + count);
        }
        return count;
    }

    static Path outputPath() {
        String output = System.getProperty("benchmark.output");
        if (output == null) {
            return null;
        }
        try {
            if (output.isBlank()) {
                throw new IllegalArgumentException("benchmark.output must name a new file in an existing directory");
            }
            return Path.of(output).toAbsolutePath();
        } catch (InvalidPathException e) {
            throw new IllegalArgumentException("Invalid benchmark.output: " + e.getMessage());
        }
    }

    private static void checkVersion(File pom)
            throws ParserConfigurationException, IOException, SAXException, XPathExpressionException {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        var project = builder.parse(pom);
        String version = XPathFactory.newInstance().newXPath().evaluate("/project/version", project).trim();
        if (version.startsWith("1.")) {
            reject("This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported.");
        }
        if (version.contains("${") || !version.matches("([2-9]|[1-9][0-9]+)([.-].*)?")) {
            reject("Expected an explicit project version of 2 or later in pom.xml.");
        }
    }

    private static void reject(String message) {
        System.err.println(message);
        System.exit(2);
    }
}
