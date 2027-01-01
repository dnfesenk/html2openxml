package com.denisfesenko.internal;

import com.denisfesenko.util.RunUtils;
import org.docx4j.XmlUtils;
import org.docx4j.wml.CTBackground;
import org.docx4j.wml.Document;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Keeps the enclosing background object unless the cell changed its value.
 * @hidden
 */
public final class BackgroundSnapshot {
    private final Document original;
    private final List<?> before;

    public BackgroundSnapshot(Document original) {
        this.original = original;
        before = values(original.getBackground());
    }

    public void applyChangesFrom(Document current) {
        var background = current.getBackground();
        if (Objects.equals(before, values(background))) return;
        original.setBackground(background);
        if (background != null) background.setParent(original);
    }

    // Picture elements have identity equality and can be edited in place. Snapshot their
    // XML without serializing the body or paying that cost for plain color backgrounds.
    private static List<?> values(CTBackground background) {
        if (background == null) return null;
        if (!background.getAnyAndAny().isEmpty()) {
            var document = RunUtils.getObjectFactory().createDocument();
            document.setBackground(background);
            return List.of(XmlUtils.marshaltoString(document));
        }
        return Arrays.asList(background.getColor(), background.getThemeColor(), background.getThemeTint(),
                background.getThemeShade());
    }
}
