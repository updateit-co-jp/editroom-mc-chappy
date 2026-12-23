package jp.updateit.editroom.mcchappy.core.svn;

import java.util.List;
import java.time.Instant;

public enum SvnOperation {
    LOG("log"), DIFF("diff"), CAT("cat"), INFO("info"), STATUS("status"),
    LIST("list"), BLAME("blame"), PROPGET("propget"), PROPLIST("proplist"), COMMIT("commit");

    public static final String NAMESPACE = "eclipse_svn";
    private final String toolName;
    SvnOperation(String toolName) { this.toolName = toolName; }
    public String toolName() { return toolName; }
    public boolean readOnly() { return this != COMMIT; }

    /** 未知の名前は null。add/delete/update 等はここに無いので必ず null になる。 */
    public static SvnOperation fromToolName(String name) {
        for (SvnOperation op : values()) if (op.toolName.equals(name)) return op;
        return null;
    }
}

