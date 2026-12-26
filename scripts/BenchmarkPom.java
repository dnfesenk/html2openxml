import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import java.io.File;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;

/** Probe the requested JVM options and converter before resolving Maven build extensions. */
public class BenchmarkPom {
    public static void main(String[] args) throws Exception {
        String output = System.getProperty("benchmark.output");
        if (output != null) {
            Path path = Path.of(output).toAbsolutePath();
            if (output.isBlank() || Files.exists(path, LinkOption.NOFOLLOW_LINKS)
                    || !Files.isDirectory(path.getParent())) {
                reject("benchmark.output must name a new file in an existing directory");
            }
        }
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var project = factory.newDocumentBuilder().parse(new File(args[0]));
        String version = XPathFactory.newInstance().newXPath().evaluate("/project/version", project).trim();
        if (version.startsWith("1.")) {
            reject("This benchmark requires html2openxml v2.x with docx4j Texts. Version 1.x is unsupported.");
        }
        if (version.contains("${") || !version.matches("([2-9]|[1-9][0-9]+)([.-].*)?")) {
            reject("Expected an explicit project version of 2 or later in pom.xml.");
        }
        System.out.println("Benchmark preflight OK");
    }

    private static void reject(String message) {
        System.err.println(message);
        System.exit(2);
    }
}
