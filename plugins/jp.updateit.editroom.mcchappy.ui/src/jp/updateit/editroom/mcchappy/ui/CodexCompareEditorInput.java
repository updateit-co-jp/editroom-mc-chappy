package jp.updateit.editroom.mcchappy.ui;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;

import org.eclipse.compare.CompareConfiguration;
import org.eclipse.compare.CompareEditorInput;
import org.eclipse.compare.IEncodedStreamContentAccessor;
import org.eclipse.compare.IStreamContentAccessor;
import org.eclipse.compare.ITypedElement;
import org.eclipse.compare.structuremergeviewer.DiffNode;
import org.eclipse.compare.structuremergeviewer.Differencer;
import org.eclipse.core.runtime.IProgressMonitor;
import org.eclipse.swt.graphics.Image;

final class CodexCompareEditorInput extends CompareEditorInput {
    private final String path;
    private final String left;
    private final String right;
    private final String leftName;
    private final String rightName;

    CodexCompareEditorInput(String path, String original, String proposed) {
        this(path, original, proposed, "Current", "Codex proposal", "Codex change: " + path);
    }

    CodexCompareEditorInput(String path, String left, String right,
            String leftName, String rightName, String title) {
        super(configuration(path, leftName, rightName));
        this.path = path;
        this.left = left == null ? "" : left;
        this.right = right == null ? "" : right;
        this.leftName = leftName;
        this.rightName = rightName;
        setTitle(title);
    }

    private static CompareConfiguration configuration(String path, String leftName, String rightName) {
        CompareConfiguration config = new CompareConfiguration();
        config.setLeftLabel(leftName + ": " + path);
        config.setRightLabel(rightName + ": " + path);
        config.setLeftEditable(false);
        config.setRightEditable(false);
        return config;
    }

    @Override
    protected Object prepareInput(IProgressMonitor monitor) throws InvocationTargetException, InterruptedException {
        TextElement leftElement = new TextElement(leftName, path, left);
        TextElement rightElement = new TextElement(rightName, path, right);
        return new DiffNode(Differencer.CHANGE, null, leftElement, rightElement);
    }

    private record TextElement(String name, String path, String text)
            implements ITypedElement, IStreamContentAccessor, IEncodedStreamContentAccessor {
        @Override
        public String getName() {
            return name;
        }

        @Override
        public Image getImage() {
            return null;
        }

        @Override
        public String getType() {
            int dot = path.lastIndexOf('.');
            return dot >= 0 && dot + 1 < path.length() ? path.substring(dot + 1) : ITypedElement.TEXT_TYPE;
        }

        @Override
        public InputStream getContents() {
            return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public String getCharset() {
            return StandardCharsets.UTF_8.name();
        }
    }
}
