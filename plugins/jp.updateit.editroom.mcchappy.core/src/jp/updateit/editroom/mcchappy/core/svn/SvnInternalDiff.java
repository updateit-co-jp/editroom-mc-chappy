package jp.updateit.editroom.mcchappy.core.svn;

/** Bounded whole-file unified patch; never calls a configured external diff program. */
public final class SvnInternalDiff {
    private SvnInternalDiff() { }
    public static String unified(String path, String before, String after) throws SvnToolException {
        if (before.equals(after)) return "";
        var oldLines = before.lines().toList(); var newLines = after.lines().toList();
        if (oldLines.size() + newLines.size() > 4000) throw new SvnToolException("Subclipse diff exceeds the line limit; use SVN CLI");
        StringBuilder out = new StringBuilder("--- " + path + "\n+++ " + path + "\n@@ -"
                + (oldLines.isEmpty() ? "0" : "1") + "," + oldLines.size() + " +"
                + (newLines.isEmpty() ? "0" : "1") + "," + newLines.size() + " @@\n");
        for (int i = 0; i < oldLines.size(); i++) {
            out.append('-').append(oldLines.get(i)).append('\n');
            if (i == oldLines.size() - 1 && !before.endsWith("\n")) out.append("\\ No newline at end of file\n");
        }
        for (int i = 0; i < newLines.size(); i++) {
            out.append('+').append(newLines.get(i)).append('\n');
            if (i == newLines.size() - 1 && !after.endsWith("\n")) out.append("\\ No newline at end of file\n");
        }
        return out.toString();
    }
}
