package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Path;
import java.util.List;
public record SvnResolvedRequest(SvnRequest request, Path path, List<Path> paths, String url) {
    public SvnResolvedRequest { paths = List.copyOf(paths); }
    public SvnResolvedRequest(SvnRequest request, Path path, List<Path> paths) { this(request, path, paths, null); }
}
