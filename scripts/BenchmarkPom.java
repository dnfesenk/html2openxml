import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPathFactory;
import java.io.File;

/** Read only the project's own version before Maven resolves any build extensions. */
public class BenchmarkPom {
    public static void main(String[] args) throws Exception {
        var factory = DocumentBuilderFactory.newInstance();
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        var project = factory.newDocumentBuilder().parse(new File(args[0]));
        System.out.println(XPathFactory.newInstance().newXPath().evaluate("/project/version", project).trim());
    }
}
