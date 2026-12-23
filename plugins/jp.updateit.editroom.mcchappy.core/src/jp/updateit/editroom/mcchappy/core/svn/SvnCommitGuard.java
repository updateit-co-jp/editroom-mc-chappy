package jp.updateit.editroom.mcchappy.core.svn;

import java.nio.file.Files;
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
    public static void validate(ProjectScope scope,List<Path> paths,Reader backend,SvnExecutionContext context) throws SvnToolException {
        Set<Path> seen=new HashSet<>();String commonRoot=null;
        for(Path path:paths) {
            context.checkActive();
            if(!scope.allowsWrite(path)||!seen.add(path)||Files.isDirectory(path)||Files.isSymbolicLink(path))throw new SvnToolException("Commit requires distinct explicit files in Working Projects");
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
        if(paths.isEmpty())throw new SvnToolException("Commit requires explicit paths");
    }
}
