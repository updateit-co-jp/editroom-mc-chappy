package jp.updateit.editroom.mcchappy.ui;

import java.nio.file.Path;

/** Captures ownership when a link is rendered; switching threads cannot retarget it. */
record HistoricalChangeReference(String threadId, String turnId, String itemId,
        String path, String kind, Path resolvedPath, Path cwd) { }
