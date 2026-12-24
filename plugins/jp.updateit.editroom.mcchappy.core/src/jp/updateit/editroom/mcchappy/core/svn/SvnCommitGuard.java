package jp.updateit.editroom.mcchappy.core.svn;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import jp.updateit.editroom.mcchappy.core.ProjectScope;

/** Expands no directories and permits only explicitly named, versioned file changes. */
public final class SvnCommitGuard {
    @FunctionalInterface public interface Reader {
        SvnResult read(SvnResolvedRequest request, SvnExecutionContext context) throws SvnToolException;
    }
    private SvnCommitGuard() { }
    /**
     * Inspect paths before any normalization/real-path substitution and without following links.
     * A missing leaf (e.g. a scheduled deletion) is valid for the subsequent SVN status check.
     */
    public static void requireNonLinkedPath(Path path) throws SvnToolException {
        Path absolute=path.toAbsolutePath();
        Path current=absolute.getRoot();
        for(Path part:absolute) {
            current=current.resolve(part);
            try {
                BasicFileAttributes attrs=Files.readAttributes(current,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
                if(attrs.isSymbolicLink()||attrs.isOther())
                    throw new SvnToolException("SVN commit path must not contain a symbolic link or special filesystem entry");
            } catch(NoSuchFileException missing) {
                // Scheduled deletions can be absent on disk. Still inspect subsequent components.
            } catch(IOException | SecurityException error) {
                throw new SvnToolException("Cannot verify SVN commit path",error);
            }
        }
    }
    private static void validatePaths(ProjectScope scope,List<Path> paths,SvnExecutionContext context) throws SvnToolException {
        if(paths.isEmpty())throw new SvnToolException("Commit requires explicit paths");
        Set<Path> seen=new HashSet<>();
        for(Path path:paths) {
            context.checkActive();
            if(!scope.allowsWrite(path)||!seen.add(path)||Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))
                throw new SvnToolException("Commit requires distinct explicit files in Working Projects");
            requireNonLinkedPath(path);
        }
    }
    public static void validate(ProjectScope scope,List<Path> paths,Reader backend,SvnExecutionContext context) throws SvnToolException {
        validatePaths(scope,paths,context);
        String commonRoot=null;
        for(Path path:paths) {
            context.checkActive();
            SvnRequest info=SvnRequestParser.parse("info",Map.of("path",path.toString()));
            SvnResult result=backend.read(new SvnResolvedRequest(info,path,List.of()),context);
            if(!(result instanceof SvnResult.InfoResult details)||details.entries().size()!=1)throw new SvnToolException("Commit target must be a versioned file");
            SvnResult.InfoEntry entry=details.entries().getFirst();
            if(!"file".equals(entry.nodeKind())||entry.workingCopyRoot()==null)throw new SvnToolException("Commit target has no working-copy identity");
            if(commonRoot!=null&&!commonRoot.equals(entry.workingCopyRoot()))throw new SvnToolException("Commit cannot span working copies or externals");
            commonRoot=entry.workingCopyRoot();
            SvnRequest status=SvnRequestParser.parse("status",Map.of("path",path.toString(),"depth","empty","verbose",true));
            SvnResult state=backend.read(new SvnResolvedRequest(status,path,List.of()),context);
            if(!(state instanceof SvnResult.StatusResult statuses)||statuses.entries().size()!=1)throw new SvnToolException("Cannot verify commit target status");
            var item=statuses.entries().getFirst();
            if(item.external()||item.switched()||item.treeConflict()||"conflicted".equals(item.propertiesStatus())||!List.of("modified","added","deleted","replaced","normal").contains(item.itemStatus()))throw new SvnToolException("Commit target has an unsupported or conflicted status");
            if("normal".equals(item.itemStatus())&&!"modified".equals(item.propertiesStatus()))throw new SvnToolException("Commit target has no changes");
        }
        // Info/status reads take time. Refuse a path replaced by a link during those reads.
        validatePaths(scope,paths,context);
    }
}
