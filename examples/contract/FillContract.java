import com.denisfesenko.converter.HtmlToOpenXMLConverter;
import org.docx4j.openpackaging.packages.WordprocessingMLPackage;

import java.nio.file.Files;
import java.nio.file.Path;

public class FillContract {
    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("Usage: FillContract <directory>");
        Path directory = Path.of(args[0]);
        Path html = Path.of("examples/contract");
        var contract = WordprocessingMLPackage.load(directory.resolve("template.docx").toFile());
        var converter = new HtmlToOpenXMLConverter();

        String terms = Files.readString(html.resolve("terms.html"));
        String payments = Files.readString(html.resolve("payments.html"));
        converter.replaceContentControl(contract, "contract_terms", terms);
        converter.replaceContentControl(contract, "payment_schedule", payments);

        contract.save(directory.resolve("contract.docx").toFile());
    }
}
